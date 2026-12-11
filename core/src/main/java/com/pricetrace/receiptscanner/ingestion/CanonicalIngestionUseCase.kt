package com.pricetrace.receiptscanner.ingestion

import com.pricetrace.receiptscanner.importer.ExternalJsonImportError
import com.pricetrace.receiptscanner.importer.ExternalJsonImportOutcome
import com.pricetrace.receiptscanner.importer.ExternalJsonImporter
import com.pricetrace.receiptscanner.input.InputOrigin
import com.pricetrace.receiptscanner.domain.TranscriptionStatus
import java.time.OffsetDateTime

sealed interface CanonicalImportResult {
    data class Success(
        val imported: com.pricetrace.receiptscanner.importer.ExternalJsonImportResult,
        val envelope: YeonsikOcrEnvelope,
        val session: IngestionSession,
        val startResult: IngestionStartResult,
    ) : CanonicalImportResult

    data class Failure(
        val error: ExternalJsonImportError? = null,
        val issues: List<String> = emptyList(),
    ) : CanonicalImportResult
}

data class CanonicalArtifactValidationResult(
    val isAllowed: Boolean,
    val issues: List<String> = emptyList(),
)

data class CanonicalConfirmationResult(
    val result: IngestionStartResult,
    val envelope: YeonsikOcrEnvelope,
)

/**
 * Platform-neutral canonical ingestion use-case. Android and Desktop call this class for the
 * same strict import, review confirmation, projection planning, and retry semantics.
 */
class CanonicalIngestionUseCase(
    private val store: IngestionSessionStore,
    private val submitters: Map<IngestionProjection, IngestionProjectionSubmitter> = emptyMap(),
    private val importer: ExternalJsonImporter = ExternalJsonImporter(),
    private val now: () -> String = { OffsetDateTime.now().toString() },
) {
    suspend fun setProductBrandResolution(ingestionId: String, envelope: YeonsikOcrEnvelope, draft: ProductBrandResolutionDraft): IngestionSession =
        orchestrator.setProductBrandResolution(ingestionId,envelope,draft)
    private val orchestrator = IngestionOrchestrator(
        store = store,
        identityResolver = null,
        submitters = submitters,
        now = now,
    )

    suspend fun importJson(
        value: String,
        localDocumentId: String,
        ingestionId: String? = null,
        evidence: List<LocalEvidence> = emptyList(),
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        bundleFingerprint: String? = null,
    ): CanonicalImportResult {
        val imported = when (val outcome = importer.import(value, localDocumentId)) {
            is ExternalJsonImportOutcome.Failure -> return CanonicalImportResult.Failure(outcome.error)
            is ExternalJsonImportOutcome.Success -> outcome.result
        }
        val envelope = imported.canonicalEnvelope
        val actualIngestionId = ingestionId ?: "ingestion-${localDocumentId}"
        val current = store.get(actualIngestionId)
        if (current?.bundleFingerprint != null) {
            return if (bundleFingerprint == current.bundleFingerprint) {
                CanonicalImportResult.Success(
                    imported = imported,
                    envelope = envelope,
                    session = current,
                    startResult = IngestionStartResult.Duplicate(current),
                )
            } else {
                CanonicalImportResult.Failure(issues = listOf("bundle_legacy_transition_forbidden"))
            }
        }
        if (current != null && bundleFingerprint != null) {
            return CanonicalImportResult.Failure(issues = listOf("legacy_bundle_transition_forbidden"))
        }
        val startResult = if (current == null) {
            orchestrator.start(
                ingestionId = actualIngestionId,
                localDocumentId = localDocumentId,
                envelope = envelope,
                evidence = evidence,
                inputOrigin = inputOrigin,
                bundleFingerprint = bundleFingerprint,
            )
        } else {
            orchestrator.reviseCanonicalDraft(actualIngestionId, envelope)
        }
        val session = when (startResult) {
            is IngestionStartResult.Duplicate -> startResult.session
            else -> store.get(actualIngestionId)
        } ?: return CanonicalImportResult.Failure(issues = listOf("ingestion_session_not_persisted"))
        return CanonicalImportResult.Success(imported, envelope, session, startResult)
    }

    fun strictDecode(
        value: String,
        localDocumentId: String,
        preservePersistedVerification: Boolean = false,
    ): YeonsikOcrEnvelope = YeonsikOcrEnvelopeCodec.decode(value, localDocumentId, preservePersistedVerification)

    fun validate(
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence> = emptyList(),
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        explicitUserConfirmation: Boolean = false,
        artifactKeys: Set<String>? = null,
    ): CanonicalArtifactValidationResult {
        val result = IngestionEvidenceGate.evaluate(
            envelope = envelope,
            evidence = evidence,
            inputOrigin = inputOrigin,
            artifactKeys = artifactKeys,
            verificationBasis = verificationBasis,
            explicitUserConfirmation = explicitUserConfirmation,
        )
        return CanonicalArtifactValidationResult(result.isAllowed, result.blockingIssues)
    }

    fun plan(envelope: YeonsikOcrEnvelope): CanonicalProjectionPlan =
        CanonicalProjectionPlanner.plan(envelope)

    /**
     * Persists a source-faithful structured-review edit through the same Core path on Android
     * and Desktop. Validation happens before the orchestrator can invalidate or replace a draft.
     */
    suspend fun reviseCanonicalDraft(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
    ): IngestionStartResult {
        val issues = CanonicalEnvelopeValidator.validate(envelope)
        if (issues.isNotEmpty()) return IngestionStartResult.Failure(issues)
        return orchestrator.reviseCanonicalDraft(ingestionId, envelope)
    }

    suspend fun session(ingestionId: String): IngestionSession? = store.get(ingestionId)

    /** Shared restore hook: refresh authority responses and reopen legacy import-only completion. */
    suspend fun prepareExistingSession(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        restoredSnapshot: Boolean = false,
    ): IngestionSession? = orchestrator.prepareExistingSession(ingestionId, envelope, restoredSnapshot)

    /** Promotes only after explicit review; producer review/user_verified fields never reach here. */
    suspend fun confirm(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence> = emptyList(),
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        requireArchivedEvidence: Boolean = false,
        evidenceArchiveComplete: Boolean = false,
    ): CanonicalConfirmationResult {
        prepareExistingSession(ingestionId, envelope)
        if (requireArchivedEvidence && verificationBasis == VerificationBasis.SOURCE_EVIDENCE && !evidenceArchiveComplete) {
            return CanonicalConfirmationResult(
                IngestionStartResult.Failure(listOf("evidence_archive_required")),
                envelope,
            )
        }
        val validation = validate(
            envelope = envelope,
            evidence = evidence,
            inputOrigin = inputOrigin,
            verificationBasis = verificationBasis,
            explicitUserConfirmation = true,
        )
        if (!validation.isAllowed) {
            return CanonicalConfirmationResult(IngestionStartResult.Failure(validation.issues), envelope)
        }
        val confirmedAt = now()
        val promoted = envelope.copy(
            receipt = envelope.receipt?.let { receipt ->
                receipt.copy(document = receipt.document.copy(
                    source = receipt.document.source.copy(transcriptionStatus = TranscriptionStatus.USER_VERIFIED),
                ))
            },
            nutrition = envelope.nutrition.map { item ->
                when (item) {
                    is IngestionNutrition.ProductLabel -> item.copy(
                        draft = item.draft.asUserVerified(confirmedAt),
                    )
                    else -> item
                }
            },
            consumption = envelope.consumption.map {
                it.copy(status = ConsumptionVerificationStatus.USER_VERIFIED)
            },
            review = envelope.review.copy(
                status = IngestionReviewStatus.READY,
                blockingIssues = emptyList(),
                verificationBasis = verificationBasis,
            ),
        )
        val revised = orchestrator.reviseCanonicalDraft(ingestionId, promoted)
        if (revised is IngestionStartResult.Failure) return CanonicalConfirmationResult(revised, promoted)

        var latest = store.get(ingestionId)
            ?: return CanonicalConfirmationResult(
                IngestionStartResult.Failure(listOf("ingestion_not_found")),
                promoted,
            )
        val operations = buildList<suspend () -> IngestionStartResult> {
            if (promoted.receipt != null) {
                add {
                    orchestrator.markReceiptVerified(
                        ingestionId, promoted, evidence, inputOrigin, verificationBasis, true,
                    )
                }
            }
            if (promoted.purchaseRecords.isNotEmpty()) {
                add {
                    orchestrator.markPurchaseRecordsVerified(
                        ingestionId, promoted, evidence, inputOrigin = inputOrigin,
                        verificationBasis = verificationBasis, explicitUserConfirmation = true,
                    )
                }
            }
            if (promoted.priceObservations.isNotEmpty()) {
                add {
                    orchestrator.markPriceObservationsVerified(
                        ingestionId, promoted, evidence, inputOrigin = inputOrigin,
                        verificationBasis = verificationBasis, explicitUserConfirmation = true,
                    )
                }
            }
            if (promoted.nutrition.isNotEmpty()) {
                add {
                    orchestrator.markNutritionVerified(
                        ingestionId, promoted, evidence, inputOrigin = inputOrigin,
                        verificationBasis = verificationBasis, explicitUserConfirmation = true,
                    )
                }
            }
            if (promoted.consumption.isNotEmpty()) {
                add {
                    orchestrator.markConsumptionVerified(
                        ingestionId, promoted, evidence, inputOrigin = inputOrigin,
                        verificationBasis = verificationBasis, explicitUserConfirmation = true,
                    )
                }
            }
            if (promoted.productCandidates.isNotEmpty()) {
                add {
                    orchestrator.markProductCandidatesVerified(
                        ingestionId, promoted, evidence, inputOrigin = inputOrigin,
                        verificationBasis = verificationBasis, explicitUserConfirmation = true,
                    )
                }
            }
            if (promoted.merchantCandidate != null) {
                add {
                    orchestrator.markMerchantCandidateVerified(
                        ingestionId, promoted, evidence, inputOrigin,
                        verificationBasis, true,
                    )
                }
            }
        }
        for (operation in operations) {
            when (val result = operation()) {
                is IngestionStartResult.Success -> latest = result.session
                is IngestionStartResult.Duplicate -> latest = result.session
                is IngestionStartResult.Failure -> return CanonicalConfirmationResult(result, promoted)
            }
        }
        when (val resolution = resolvePendingMerchantIdentityAndResume(ingestionId, promoted)) {
            is ProjectionSubmission.Failure -> return CanonicalConfirmationResult(
                IngestionStartResult.Failure(listOf(resolution.message)), promoted,
            )
            is ProjectionSubmission.Success -> if (resolution.requiresReview) {
                return CanonicalConfirmationResult(
                    IngestionStartResult.Failure(listOf("pricetrace_ocr_identity_still_needs_review")), promoted,
                )
            }
            null -> Unit
        }
        latest = store.get(ingestionId) ?: latest
        return CanonicalConfirmationResult(IngestionStartResult.Success(latest), promoted)
    }

    suspend fun submitSelected(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        selectedProjections: Set<IngestionProjection>,
    ): List<ProjectionState> {
        val needsDiningOutResolution = selectedProjections.any { it in setOf(
            IngestionProjection.PRICETRACE_RECEIPT,
            IngestionProjection.PRICETRACE_PRICE_OBSERVATION,
            IngestionProjection.FITNESS_NUTRITION,
            IngestionProjection.FITNESS_MEAL,
        ) }
        if (needsDiningOutResolution) {
            when (val resolution = resolvePendingMerchantIdentityAndResume(ingestionId, envelope)) {
                is ProjectionSubmission.Failure -> return store.get(ingestionId)?.projections.orEmpty()
                is ProjectionSubmission.Success -> if (resolution.requiresReview) {
                    return store.get(ingestionId)?.projections.orEmpty()
                }
                null -> Unit
            }
        }
        return orchestrator.submitSelectedProjections(ingestionId, envelope, selectedProjections)
    }

    suspend fun retrySelected(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        selectedProjections: Set<IngestionProjection>,
    ): List<ProjectionState> = submitSelected(ingestionId, envelope, selectedProjections)

    suspend fun reviewSavedIdentity(ingestionId: String, envelope: YeonsikOcrEnvelope, command: SavedIdentityCommand): ProjectionSubmission =
        orchestrator.reviewSavedIdentity(ingestionId,envelope,command)

    /** Shared OCR-only resolution and Fitness resume path used by Android and Desktop. */
    suspend fun reviewPurchaseIdentity(ingestionId: String, envelope: YeonsikOcrEnvelope, command: PurchaseIdentityCommand): ProjectionSubmission {
        val result = orchestrator.reviewPurchaseIdentity(ingestionId, envelope, command)
        if (command.action !in setOf(PurchaseIdentityAction.SEARCH, PurchaseIdentityAction.DEFER) && result is ProjectionSubmission.Success && !result.requiresReview) {
            orchestrator.submitProjection(ingestionId, IngestionProjection.FITNESS_NUTRITION, envelope)
        }
        return result
    }

    suspend fun selectOwnerPurchaseRestaurant(ingestionId: String, envelope: YeonsikOcrEnvelope,
        selection: PurchaseNutritionIdentity.OwnerRestaurantSelection): ProjectionSubmission? =
        resolvePendingMerchantIdentityAndResume(ingestionId, envelope, selection)

    private suspend fun resolvePendingMerchantIdentityAndResume(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        ownerSelection: PurchaseNutritionIdentity.OwnerRestaurantSelection? = null,
    ): ProjectionSubmission? {
        val result = orchestrator.resolvePendingOcrIdentity(ingestionId, envelope, ownerSelection) ?: return null
        if (result is ProjectionSubmission.Success && !result.requiresReview &&
            envelope.nutrition.any {
                it is IngestionNutrition.RestaurantEstimate || it is IngestionNutrition.RestaurantMenuEstimate
            }
        ) {
            val nutritionState = orchestrator.submitProjection(
                ingestionId, IngestionProjection.FITNESS_NUTRITION, envelope,
            )
            if (nutritionState.status != ProjectionStatus.UPLOADED) {
                if (nutritionState.lastError == "fitness_private_purchase_link_not_deployed") return result
                return ProjectionSubmission.Failure(
                    message = nutritionState.lastError ?: "fitness_nutrition_projection_not_uploaded",
                    retryable = nutritionState.status == ProjectionStatus.FAILED,
                    requiresReview = nutritionState.status == ProjectionStatus.BLOCKED,
                    metadataJson = nutritionState.metadataJson,
                )
            }
        }
        return result
    }
}

typealias CanonicalIngestionController = CanonicalIngestionUseCase
