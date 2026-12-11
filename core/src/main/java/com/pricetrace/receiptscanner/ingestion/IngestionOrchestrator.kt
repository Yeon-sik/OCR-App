package com.pricetrace.receiptscanner.ingestion

import com.pricetrace.receiptscanner.domain.PlaceResolutionStatus
import com.pricetrace.receiptocr.pricetrace.PriceTraceCandidatePayload
import com.pricetrace.receiptscanner.domain.ReceiptV2
import com.pricetrace.receiptscanner.domain.StableIds
import com.pricetrace.receiptscanner.export.ReceiptV2Json
import com.pricetrace.receiptscanner.input.InputOrigin
import com.pricetrace.receiptscanner.nutrition.NutritionDraftStatus
import com.pricetrace.receiptscanner.nutrition.NutritionLabelJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.OffsetDateTime
import java.util.UUID

enum class IdentityResolutionStatus { RESOLVED, AMBIGUOUS, NOT_FOUND }

data class IdentityResolution(
    val status: IdentityResolutionStatus,
    /** IDs returned by a live authority lookup; never copied from the external envelope. */
    val ids: Map<String, String> = emptyMap(),
    val message: String? = null,
)

interface IngestionIdentityResolver {
    suspend fun resolve(projection: IngestionProjection, envelope: YeonsikOcrEnvelope): IdentityResolution
}

data class ProjectionRequest(
    val ingestionId: String,
    val projection: IngestionProjection,
    val canonicalPayload: String,
    val idempotencyKey: String,
    /** Nullable until the PriceTrace authority projection has returned server-owned identity. */
    val resolvedIdentity: ProjectionIdentity? = null,
    val envelope: YeonsikOcrEnvelope? = null,
    val localDocumentId: String? = null,
    /** Projection/domain revision, not the envelope's canonical revision. */
    val revisionSeq: Long = 1,
    val canonicalFingerprint: String? = null,
    /** Durable metadata from already-uploaded dependencies, never source authority input. */
    val dependencyMetadataJson: Map<IngestionProjection, String> = emptyMap(),
    /** Existing server responses used only for exact recovery selectors. */
    val previousMetadataJson: String? = null,
    /** Read an existing owner-owned canonical import and resume publication without re-importing. */
    val recoverCanonicalImport: Boolean = false,
    /** Set by Core only after the receipt artifact matches its durable local approval. */
    val receiptUserVerified: Boolean = false,
    val brandResolutionDrafts: List<ProductBrandResolutionDraft> = emptyList(),
)

sealed interface ProjectionSubmission {
    data class Success(
        val remoteId: String,
        val metadataJson: String? = null,
        /** A single network sink may satisfy multiple durable projection targets. */
        val alsoUploaded: Set<IngestionProjection> = emptySet(),
        /** False when the sink accepted the request but did not create this target yet. */
        val primaryUploaded: Boolean = true,
        val primaryPendingReason: String? = null,
        /** PriceTrace can accept a receipt while requiring OCR-owned identity follow-up. */
        val requiresReview: Boolean = false,
    ) : ProjectionSubmission
    data class Failure(
        val message: String,
        val retryable: Boolean,
        val requiresReview: Boolean = false,
        val metadataJson: String? = null,
    ) : ProjectionSubmission
}

interface IngestionProjectionSubmitter {
    suspend fun submit(request: ProjectionRequest): ProjectionSubmission
}

/** Owner-authenticated read of an accepted PT request; never recreates receipt/menu identity. */
interface OcrProjectionResponseReader {
    suspend fun readAcceptedProjection(request: ProjectionRequest): ProjectionSubmission
}

data class OcrMerchantIdentityResolutionRequest(
    val resolutionId: String,
    val merchant: MerchantCandidate,
    val receipt: ReceiptV2,
)

/** PT-owned OCR resolution RPC; resolution ids and canonical identities come from PT metadata only. */
interface OcrMerchantIdentityResolutionSubmitter {
    suspend fun resolveMerchantIdentity(request: OcrMerchantIdentityResolutionRequest): ProjectionSubmission
}

data class OcrMenuSourceFacts(
    val itemName: String,
    val servingLabel: String? = null,
    val categoryLabel: String? = null,
    val sourceMenuCodeNamespace: String? = null,
    val sourceMenuCode: String? = null,
)

data class OcrReceiptMenuResolutionRequest(
    val resolutionId: String,
    val sourceLineId: String,
    val menuFacts: OcrMenuSourceFacts,
    val receipt: ReceiptV2,
)

data class OcrStandaloneMenuResolutionRequest(
    val resolutionId: String,
    val priceObservationClientKey: String,
    val merchant: MerchantCandidate,
    val menuFacts: OcrMenuSourceFacts,
)

data class OcrPurchaseMenuResolutionRequest(
    val purchaseRecordClientKey: String,
    val purchaseSourceId: String,
    val lineKey: String,
    val sourceNamespace: String? = null,
    val sourceLocationCode: String? = null,
    val reviewedMerchant: MerchantCandidate? = null,
    val selectedOwnerRestaurantId: String? = null,
    val selectedOwnerMenuId: String? = null,
    val resolutionAction: String? = null,
    val envelope: YeonsikOcrEnvelope? = null,
    val resolvePlatform: Boolean = true,
)

interface OcrPurchaseIdentityResolutionSubmitter {
    suspend fun resolvePurchaseMenuIdentity(request: OcrPurchaseMenuResolutionRequest): ProjectionSubmission
    suspend fun synchronizePurchaseContext(request: OcrPurchaseMenuResolutionRequest): ProjectionSubmission? = null
}

/** PriceTrace-owned owner-authenticated menu resolution RPCs for receipt and receipt-free rows. */
interface OcrMenuIdentityResolutionSubmitter {
    suspend fun resolveReceiptMenuIdentity(request: OcrReceiptMenuResolutionRequest): ProjectionSubmission
    suspend fun resolveStandaloneMenuIdentity(request: OcrStandaloneMenuResolutionRequest): ProjectionSubmission
}

interface IngestionSessionStore {
    suspend fun get(ingestionId: String): IngestionSession?
    suspend fun findByCanonicalFingerprint(fingerprint: String): IngestionSession?
    suspend fun findByImportFingerprint(fingerprint: String): IngestionSession? = findByCanonicalFingerprint(fingerprint)
    suspend fun findByBundleFingerprint(fingerprint: String): IngestionSession? = null
    suspend fun delete(ingestionId: String)
    suspend fun save(session: IngestionSession)
}

class InMemoryIngestionSessionStore : IngestionSessionStore {
    private val values = linkedMapOf<String, IngestionSession>()
    override suspend fun get(ingestionId: String): IngestionSession? = values[ingestionId]
    override suspend fun findByCanonicalFingerprint(fingerprint: String): IngestionSession? =
        values.values.firstOrNull { it.canonicalFingerprint == fingerprint }
    override suspend fun findByImportFingerprint(fingerprint: String): IngestionSession? =
        values.values.firstOrNull { it.importFingerprint == fingerprint }
    override suspend fun findByBundleFingerprint(fingerprint: String): IngestionSession? =
        values.values.firstOrNull { it.bundleFingerprint == fingerprint }
    override suspend fun delete(ingestionId: String) { values.remove(ingestionId) }
    override suspend fun save(session: IngestionSession) { values[session.ingestionId] = session }
}

sealed interface IngestionStartResult {
    data class Success(val session: IngestionSession) : IngestionStartResult
    data class Duplicate(val session: IngestionSession) : IngestionStartResult
    data class Failure(val issues: List<String>) : IngestionStartResult
}

/** Coordinates independent canonical projections without pretending that three databases share a transaction. */
class IngestionOrchestrator(
    private val store: IngestionSessionStore,
    /** Kept for source compatibility; canonical sinks resolve identity server-side. */
    @Suppress("UNUSED_PARAMETER") private val identityResolver: IngestionIdentityResolver? = null,
    private val submitters: Map<IngestionProjection, IngestionProjectionSubmitter>,
    private val now: () -> String = { OffsetDateTime.now().toString() },
) {
    suspend fun setProductBrandResolution(ingestionId: String, envelope: YeonsikOcrEnvelope, draft: ProductBrandResolutionDraft): IngestionSession {
        val session = requireNotNull(store.get(ingestionId))
        require(session.canonicalFingerprint == fingerprint(envelope)) { "brand_resolution_source_revision_changed" }
        require(envelope.productCandidates.any(draft::matches)) { "stale_brand_resolution_draft" }
        val drafts = currentBrandDrafts(session.brandResolutionDrafts,envelope.productCandidates)
            .filterNot { it.productClientKey==draft.productClientKey && it.sourceField==draft.sourceField } + draft
        val updated=session.copy(brandResolutionDrafts=drafts,updatedAt=now(),projections=session.projections.map { state ->
            if(state.projection==IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE && state.status!=ProjectionStatus.DISABLED)
                state.copy(status=ProjectionStatus.PENDING,lastError=null,updatedAt=now()) else state
        })
        store.save(updated)
        return updated
    }

    suspend fun start(
        ingestionId: String,
        localDocumentId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence> = emptyList(),
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        bundleFingerprint: String? = null,
    ): IngestionStartResult {
        require(ingestionId.isNotBlank() && localDocumentId.isNotBlank())
        require(bundleFingerprint == null || bundleFingerprint.matches(Regex("^[a-f0-9]{64}$"))) {
            "bundleFingerprint must be lowercase 64 hex"
        }
        val evidenceResult = IngestionEvidenceGate.evaluate(envelope, evidence, inputOrigin)
        val fingerprint = fingerprint(envelope)
        val existing = if (bundleFingerprint == null) {
            store.findByImportFingerprint(fingerprint)
        } else {
            store.findByBundleFingerprint(bundleFingerprint)
        }
        existing?.let { session ->
            return IngestionStartResult.Duplicate(session)
        }
        val nowValue = now()
        val enabled = enabledProjections(envelope)
        val session = IngestionSession(
            ingestionId = ingestionId,
            localDocumentId = localDocumentId,
            envelopeStorageKey = "$localDocumentId/ingestion/yeonsik-ocr.json",
            canonicalFingerprint = fingerprint,
            reviewStatus = if (evidenceResult.isAllowed) envelope.review.status else IngestionReviewStatus.BLOCKED,
            createdAt = nowValue,
            updatedAt = nowValue,
            attachments = evidence,
            revisionSeq = 1,
            importFingerprint = bundleFingerprint ?: fingerprint,
            bundleFingerprint = bundleFingerprint,
            projections = enabled.map { projection ->
                ProjectionState(
                    projection = projection,
                    status = ProjectionStatus.PENDING,
                    updatedAt = nowValue,
                    projectionRevisionSeq = 1,
                    projectionPayloadFingerprint = projectionPayloadFingerprint(projection, envelope),
                    completionContractVersion = currentCompletionContractVersion(projection, envelope),
                    acceptedReceiptFactsFingerprint = acceptedReceiptFactsFingerprint(projection, envelope),
                )
            } + disabledProjections(envelope).map { projection ->
                ProjectionState(projection = projection, status = ProjectionStatus.DISABLED, updatedAt = nowValue)
            },
        )
        store.save(session)
        return if (evidenceResult.isAllowed) IngestionStartResult.Success(session)
        else IngestionStartResult.Failure(evidenceResult.blockingIssues)
    }

    /** Reconcile older import-only checkpoints using owner reads, never a new PT ingestion. */
    suspend fun prepareExistingSession(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        restoredSnapshot: Boolean = false,
    ): IngestionSession? {
        var session = store.get(ingestionId) ?: return null
        if (session.canonicalFingerprint == fingerprint(envelope)) {
            val annotated = session.projections.map { state ->
                if (state.projection == IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE &&
                    state.status == ProjectionStatus.UPLOADED && state.metadataJson != null) {
                    state.copy(metadataJson = PriceTraceCandidatePayload.annotateCurrentLegacySource(state.metadataJson, envelope.productCandidates))
                } else state
            }
            if (annotated != session.projections) {
                session = session.copy(projections = annotated)
                store.save(session)
            }
            if (changedProductSourceArtifacts(session, envelope).isNotEmpty()) {
                session = invalidateVerification(session, envelope, "candidate_source_revision_changed")
            }
        }
        val fitness = session.projections.singleOrNull { it.projection == IngestionProjection.FITNESS_NUTRITION }
        val legacyDiningOut = diningOutItems(envelope).isNotEmpty() &&
            (envelope.receipt != null || envelope.priceObservations.isNotEmpty() || envelope.purchaseNutritionLinks.isNotEmpty()) &&
            fitness?.completionContractVersion == 0 &&
            fitness.status != ProjectionStatus.DISABLED &&
            (fitness.status == ProjectionStatus.UPLOADED || fitness.metadataJson != null || fitness.remoteId != null)
        val acceptedProjections = session.projections.filter { state ->
            state.projection in setOf(IngestionProjection.PRICETRACE_RECEIPT, IngestionProjection.PRICETRACE_PRICE_OBSERVATION) &&
                state.status != ProjectionStatus.DISABLED && state.metadataJson != null &&
                ((legacyDiningOut && state.completionContractVersion == 0) ||
                    (state.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION &&
                        PurchaseNutritionIdentity.needsAuthorityRecovery(envelope, state.metadataJson)) ||
                    PriceTraceIdentityJson.hasPendingOcrResolution(state.metadataJson) ||
                    state.lastError?.startsWith(CHECKPOINT_READ_FAILED) == true)
        }
        for (state in acceptedProjections) {
            // Receipt ingestion can also complete its price projection. Refresh that single
            // saved response once, then retain the same response for its completed sibling.
            if (state.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION && envelope.receipt != null) continue
            val reader = submitters[state.projection] as? OcrProjectionResponseReader
            // Existing custom/test adapters that do not support reads retain their current
            // resolution path; a legacy completion always requires the owner reader.
            if (reader == null && !legacyDiningOut) continue
            val result = if (reader == null) {
                ProjectionSubmission.Failure("pricetrace_checkpoint_reader_not_configured", retryable = false)
            } else {
                reader.readAcceptedProjection(ProjectionRequest(
                    ingestionId = ingestionId,
                    projection = state.projection,
                    canonicalPayload = YeonsikOcrEnvelopeCodec.encode(envelope),
                    idempotencyKey = state.idempotencyKey.orEmpty(),
                    envelope = envelope,
                    localDocumentId = session.localDocumentId,
                    revisionSeq = state.projectionRevisionSeq,
                    canonicalFingerprint = session.canonicalFingerprint,
                    previousMetadataJson = state.metadataJson,
                ))
            }
            session = requireNotNull(store.get(ingestionId))
            val refreshed = when (result) {
                is ProjectionSubmission.Success -> state.copy(
                    // A saved owner binding proves source acceptance even when the prior
                    // transport failed after PT committed a resolution. Identity review
                    // remains a separate gate; never re-ingest that accepted request.
                    status = if (envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA && !result.primaryUploaded) {
                        ProjectionStatus.BLOCKED
                    } else ProjectionStatus.UPLOADED,
                    remoteId = state.remoteId ?: result.remoteId,
                    metadataJson = result.metadataJson ?: state.metadataJson,
                    lastError = if (envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA && !result.primaryUploaded) {
                        result.primaryPendingReason
                    } else null,
                    completionContractVersion = DINING_OUT_COMPLETION_CONTRACT_VERSION,
                    updatedAt = now(),
                )
                is ProjectionSubmission.Failure -> state.copy(
                    lastError = "$CHECKPOINT_READ_FAILED${result.message}",
                    updatedAt = now(),
                )
            }
            val reviewRequired = result is ProjectionSubmission.Failure ||
                (result as? ProjectionSubmission.Success)?.requiresReview == true ||
                PriceTraceIdentityJson.hasPendingOcrResolution(refreshed.metadataJson) ||
                (diningOutItems(envelope).isNotEmpty() && !diningOutIdentityComplete(
                    session.copy(projections = session.projections.replace(refreshed)), envelope,
                ))
            session = session.copy(
                reviewStatus = if (reviewRequired) IngestionReviewStatus.NEEDS_REVIEW else session.reviewStatus,
                updatedAt = now(),
                projections = session.projections.map { current ->
                    when {
                        current.projection == state.projection -> refreshed
                        state.projection == IngestionProjection.PRICETRACE_RECEIPT &&
                            current.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION &&
                            current.status != ProjectionStatus.DISABLED && envelope.receipt != null &&
                            (current.status == ProjectionStatus.UPLOADED ||
                                (result is ProjectionSubmission.Success && current.projection in result.alsoUploaded)) -> current.copy(
                                status = if (result is ProjectionSubmission.Success && current.projection in result.alsoUploaded) {
                                    ProjectionStatus.UPLOADED
                                } else current.status,
                                remoteId = current.remoteId ?: (result as? ProjectionSubmission.Success)?.remoteId,
                                metadataJson = refreshed.metadataJson,
                                lastError = refreshed.lastError,
                                completionContractVersion = refreshed.completionContractVersion,
                                updatedAt = refreshed.updatedAt,
                            )
                        else -> current
                    }
                },
            )
            store.save(session)
        }
        val currentFitness = session.projections.singleOrNull { it.projection == IngestionProjection.FITNESS_NUTRITION }
        if (legacyDiningOut && currentFitness != null) {
            val publicationComplete = diningOutPublicationComplete(session, envelope, currentFitness.metadataJson)
            val requiresNewApproval = currentFitness.status == ProjectionStatus.UPLOADED && !publicationComplete
            val normalized = currentFitness.copy(
                status = if (requiresNewApproval) ProjectionStatus.PENDING else currentFitness.status,
                lastError = if (requiresNewApproval) LEGACY_PUBLICATION_PENDING else currentFitness.lastError,
                projectionPayloadFingerprint = if (restoredSnapshot || session.canonicalFingerprint == fingerprint(envelope)) {
                    projectionPayloadFingerprint(currentFitness.copy(
                        completionContractVersion = if (publicationComplete) DINING_OUT_COMPLETION_CONTRACT_VERSION else 0,
                    ), envelope)
                } else currentFitness.projectionPayloadFingerprint,
                completionContractVersion = if (publicationComplete) DINING_OUT_COMPLETION_CONTRACT_VERSION else 0,
                updatedAt = now(),
            )
            val nutritionKeys = envelope.nutrition.map { IngestionArtifactKeys.nutrition(it.clientKey) }.toSet()
            session = session.copy(
                reviewStatus = if (requiresNewApproval) IngestionReviewStatus.NEEDS_REVIEW else session.reviewStatus,
                verifiedCanonicalFingerprint = if (requiresNewApproval) null else session.verifiedCanonicalFingerprint,
                verifiedAt = if (requiresNewApproval) null else session.verifiedAt,
                verifiedArtifactFingerprints = if (requiresNewApproval) {
                    session.verifiedArtifactFingerprints - nutritionKeys
                } else session.verifiedArtifactFingerprints,
                projections = session.projections.replace(normalized),
                updatedAt = now(),
            )
            store.save(session)
        }
        if (restoredSnapshot || (envelope.receipt == null && session.canonicalFingerprint == fingerprint(envelope))) {
            // A durable snapshot (or a matching standalone canonical fingerprint) proves
            // this baseline belongs to the saved source. Only durable restores normalize
            // codec differences in accepted PT/CashOS request payload fingerprints.
            session = session.copy(projections = session.projections.map { state ->
                val normalized = if (restoredSnapshot && legacyDiningOut && state.status == ProjectionStatus.UPLOADED && state.projection in setOf(
                        IngestionProjection.PRICETRACE_RECEIPT,
                        IngestionProjection.PRICETRACE_PRICE_OBSERVATION,
                        IngestionProjection.CASHOS_RECEIPT,
                    )
                ) {
                    state.copy(projectionPayloadFingerprint = projectionPayloadFingerprint(state.projection, envelope))
                } else state
                if ((normalized.status == ProjectionStatus.UPLOADED ||
                        (normalized.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION &&
                            PurchaseNutritionIdentity.sourceAccepted(envelope, normalized.metadataJson))) &&
                    normalized.acceptedReceiptFactsFingerprint == null) {
                    normalized.copy(acceptedReceiptFactsFingerprint = acceptedReceiptFactsFingerprint(normalized.projection, envelope))
                } else normalized
            })
            store.save(session)
        }
        session = normalizeUnsentReceiptProductLink(session, envelope)
        val recoveredReviewStatus = reviewStatusAfterExactIdentityRecovery(session, envelope)
        if (recoveredReviewStatus != session.reviewStatus) {
            session = session.copy(reviewStatus = recoveredReviewStatus, updatedAt = now())
            store.save(session)
        }
        return session
    }

    /** An unsent catalogue-dependent link can adopt the raw-product contract after exact source approval. */
    private suspend fun normalizeUnsentReceiptProductLink(session: IngestionSession, envelope: YeonsikOcrEnvelope): IngestionSession {
        if (envelope.receipt == null || session.canonicalFingerprint != fingerprint(envelope) ||
            session.verifiedCanonicalFingerprint != session.canonicalFingerprint) return session
        val current = session.projections.singleOrNull { it.projection == IngestionProjection.FITNESS_PRODUCT_NUTRITION_LINK } ?: return session
        if (current.status !in setOf(ProjectionStatus.PENDING, ProjectionStatus.BLOCKED) || current.attemptCount != 0 ||
            current.idempotencyKey != null || current.remoteId != null ||
            current.lastError !in setOf(null, "pricetrace_product_identity_missing", "projection_payload_changed")) return session
        val artifacts = artifactFingerprints(envelope)
        if (requiredArtifactKeys(current.projection, envelope).any { session.verifiedArtifactFingerprints[it] != artifacts[it] } ||
            projectionDependencies(current.projection, envelope).any { dependency ->
                session.projections.none { it.projection == dependency && it.status == ProjectionStatus.UPLOADED }
            }) return session
        val next = current.copy(status = ProjectionStatus.PENDING, lastError = null,
            projectionPayloadFingerprint = projectionPayloadFingerprint(current.projection, envelope))
        if (next == current) return session
        val projections = session.projections.replace(next)
        val recovered = session.copy(projections = projections,
            reviewStatus = if (projections.filter { it.projection in CanonicalProjectionPlanner.deliveryProjections(envelope) }
                    .none { it.status == ProjectionStatus.BLOCKED && it.lastError != null }) IngestionReviewStatus.READY else session.reviewStatus,
            updatedAt = now())
        store.save(recovered)
        return recovered
    }

    /** Preserve source approval after delivery or the pending PT identity review has completed. */
    private fun reviewStatusAfterExactIdentityRecovery(
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
    ): IngestionReviewStatus {
        if (session.reviewStatus != IngestionReviewStatus.NEEDS_REVIEW ||
            !isVerifiedForOcrResolution(session, envelope)
        ) return session.reviewStatus
        val delivery = CanonicalProjectionPlanner.deliveryProjections(envelope)
        val artifacts = artifactFingerprints(envelope)
        if (delivery.isNotEmpty() && delivery.all { projection ->
                val state = session.projections.singleOrNull { it.projection == projection }
                state?.status == ProjectionStatus.UPLOADED && state.lastError == null &&
                    !PriceTraceIdentityJson.hasPendingOcrResolution(state.metadataJson) &&
                    requiredArtifactKeys(projection, envelope).all { key ->
                        session.verifiedArtifactFingerprints[key] == artifacts[key]
                    }
            }
        ) return IngestionReviewStatus.READY
        if (diningOutItems(envelope).isEmpty() ||
            !diningOutIdentityComplete(session, envelope)
        ) return session.reviewStatus
        if (session.projections.any {
                PriceTraceIdentityJson.hasPendingOcrResolution(it.metadataJson) ||
                    it.lastError?.startsWith(CHECKPOINT_READ_FAILED) == true ||
                    (it.status == ProjectionStatus.BLOCKED && it.lastError != null)
            }
        ) return session.reviewStatus
        return IngestionReviewStatus.READY
    }

    private fun diningOutItems(envelope: YeonsikOcrEnvelope): List<IngestionNutrition> = envelope.nutrition.filter {
        (it is IngestionNutrition.RestaurantEstimate || it is IngestionNutrition.RestaurantMenuEstimate) &&
            envelope.purchaseNutritionLinks.none { link -> link.nutritionClientKey == it.clientKey && link.relationType == PurchaseNutritionRelation.MENU_COMPONENT }
    }

    private fun diningOutIdentities(
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
    ): List<PriceTraceRestaurantMenuIdentity?> {
        val receiptMetadata = session.projections.singleOrNull {
            it.projection == IngestionProjection.PRICETRACE_RECEIPT
        }?.metadataJson
        val receiptIdentity = PriceTraceIdentityJson.tryDecode(receiptMetadata)
        val standalone = session.projections.singleOrNull {
            it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION
        }?.metadataJson?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        return diningOutItems(envelope).map { item ->
            when (item) {
                is IngestionNutrition.RestaurantEstimate -> if (envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA) {
                    PurchaseNutritionIdentity.exact(envelope, item.clientKey, standalone?.toString())
                } else item.lineId?.let { sourceLineId ->
                    receiptIdentity?.let { PriceTraceIdentityJson.exactRestaurantMenuForSourceLine(it, sourceLineId) }
                }
                is IngestionNutrition.RestaurantMenuEstimate -> if (envelope.receipt != null) {
                    item.lineId?.let { sourceLineId ->
                        receiptIdentity?.let { PriceTraceIdentityJson.exactRestaurantMenuForSourceLine(it, sourceLineId) }
                    }
                } else {
                    val row = (standalone?.get("observations") as? JsonArray)?.mapNotNull { it as? JsonObject }
                        ?.filter { it.stringValue("priceObservationClientKey", "price_observation_client_key") == item.priceObservationClientKey }
                        ?.singleOrNull()
                    (row?.get("response") as? JsonObject)?.let(PriceTraceIdentityJson::exactRestaurantMenuFromStandaloneResponse)
                }
                else -> null
            }
        }
    }

    private fun diningOutIdentityComplete(session: IngestionSession, envelope: YeonsikOcrEnvelope): Boolean {
        val metadata = session.projections.singleOrNull { it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION }?.metadataJson
        return diningOutItems(envelope).zip(diningOutIdentities(session, envelope)).all { (item, exact) ->
            exact != null || PurchaseNutritionIdentity.ownerConfirmed(envelope, item.clientKey, metadata) != null
        }
    }

    private fun diningOutPublicationComplete(
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
        metadataJson: String?,
    ): Boolean {
        val identities = diningOutIdentities(session, envelope)
        if (identities.isEmpty() || identities.any { it == null }) return false
        fun flatten(element: kotlinx.serialization.json.JsonElement): List<JsonObject> = when (element) {
            is JsonArray -> element.flatMap(::flatten)
            is JsonObject -> listOf(element)
            else -> emptyList()
        }
        val rows = metadataJson?.let { runCatching { flatten(Json.parseToJsonElement(it)) }.getOrNull() }.orEmpty()
        fun identityKey(identity: PriceTraceRestaurantMenuIdentity): List<String> = listOf(
            identity.restaurantId, identity.restaurantLocationId, identity.restaurantMenuId, identity.catalogProductId,
        )
        val publications = rows.filter { row ->
            row.stringValue("visibility") == "public" &&
                (row["publication_revision"] as? JsonPrimitive)?.intOrNull?.let { it > 0 } == true &&
                (row["nutrition_link_revision"] as? JsonPrimitive)?.intOrNull?.let { it > 0 } == true &&
                (row["food_revision"] as? JsonPrimitive)?.intOrNull?.let { it > 0 } == true &&
                row.stringValue("published_at")?.let { runCatching { OffsetDateTime.parse(it) }.isSuccess } == true &&
                row.stringValue("nutrition_food_id")?.isNotBlank() == true &&
                listOf("canonical_import_id", "nutrition_link_id", "restaurant_id", "restaurant_location_id", "restaurant_menu_id", "catalog_product_id")
                    .all { key -> row.stringValue(key)?.let { runCatching { UUID.fromString(it) }.isSuccess } == true }
        }.distinctBy { it.stringValue("nutrition_food_id") }
        val expected = identities.filterNotNull().map(::identityKey).groupingBy { it }.eachCount()
        val actual = publications.map { row ->
            listOf("restaurant_id", "restaurant_location_id", "restaurant_menu_id", "catalog_product_id").map { requireNotNull(row.stringValue(it)) }
        }.groupingBy { it }.eachCount()
        return expected.all { (identity, count) -> (actual[identity] ?: 0) >= count }
    }

    private fun currentCompletionContractVersion(projection: IngestionProjection, envelope: YeonsikOcrEnvelope): Int =
        if (projection == IngestionProjection.FITNESS_NUTRITION && diningOutItems(envelope).isNotEmpty()) {
            DINING_OUT_COMPLETION_CONTRACT_VERSION
        } else 0

    private companion object {
        const val DINING_OUT_COMPLETION_CONTRACT_VERSION = 1
        const val LEGACY_PUBLICATION_PENDING = "fitness_legacy_publication_requires_review"
        const val CHECKPOINT_READ_FAILED = "pricetrace_checkpoint_read_failed:"
        const val ACCEPTED_RECEIPT_SOURCE_REVISION_CONFLICT = "accepted_receipt_source_revision_conflict"
        const val ACCEPTED_STANDALONE_SOURCE_REVISION_CONFLICT = "accepted_standalone_price_source_revision_conflict"
    }

    /** Regenerates the persisted canonical revision and invalidates only affected artifact projections. */
    suspend fun reviseCanonicalDraft(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
    ): IngestionStartResult {
        val current = store.get(ingestionId) ?: return IngestionStartResult.Failure(listOf("ingestion_not_found"))
        acceptedSourceRevisionConflict(current, envelope)?.let { conflict ->
            return IngestionStartResult.Failure(listOf(conflict))
        }
        val nextFingerprint = fingerprint(envelope)
        if (current.canonicalFingerprint == nextFingerprint) return IngestionStartResult.Success(current)
        val nowValue = now()
        val previousArtifacts = current.verifiedArtifactFingerprints
        val nextArtifacts = artifactFingerprints(envelope)
        val changedProductSources = changedProductSourceArtifacts(current, envelope)
        val affectedArtifactKeys = changedArtifactKeys(previousArtifacts, nextArtifacts)
        val enabled = enabledProjections(envelope).toSet()
        val purchaseIdentityAmendment = envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA && current.projections.any {
            it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION &&
                PurchaseNutritionIdentity.pendingResolutions(it.metadataJson).isNotEmpty() &&
                it.acceptedReceiptFactsFingerprint != null &&
                it.acceptedReceiptFactsFingerprint == acceptedReceiptFactsFingerprint(it.projection, envelope)
        }
        val revised = current.copy(
            brandResolutionDrafts = currentBrandDrafts(current.brandResolutionDrafts, envelope.productCandidates),
            canonicalFingerprint = nextFingerprint,
            revisionSeq = current.revisionSeq + 1,
            reviewStatus = IngestionReviewStatus.NEEDS_REVIEW,
            verifiedCanonicalFingerprint = null,
            verifiedAt = null,
            verifiedArtifactFingerprints = previousArtifacts.filter { (key, value) -> nextArtifacts[key] == value && key !in changedProductSources },
            updatedAt = nowValue,
            projections = current.projections.map { state ->
                val shouldEnable = state.projection in enabled
                when {
                    state.projection == IngestionProjection.FITNESS_MEAL &&
                        !shouldEnable && state.status != ProjectionStatus.DISABLED ->
                        resetPending(state, nowValue).copy(
                            status = ProjectionStatus.DISABLED,
                            lastError = "consumption_artifact_incomplete",
                            projectionPayloadFingerprint = null,
                        )
                    state.projection == IngestionProjection.FITNESS_MEAL &&
                        state.status == ProjectionStatus.DISABLED && shouldEnable ->
                        resetPending(state, nowValue).copy(
                            projectionPayloadFingerprint = projectionPayloadFingerprint(state.projection, envelope),
                        )
                    state.status == ProjectionStatus.DISABLED -> state.copy(updatedAt = nowValue)
                    state.projection == IngestionProjection.CASHOS_TRANSACTION && purchaseIdentityAmendment -> state.copy(
                        projectionPayloadFingerprint = projectionPayloadFingerprint(state.projection, envelope), updatedAt = nowValue,
                    )
                    state.projection in setOf(
                        IngestionProjection.PRICETRACE_RECEIPT,
                        IngestionProjection.PRICETRACE_PRICE_OBSERVATION,
                    ) && PriceTraceIdentityJson.hasPendingOcrResolution(state.metadataJson) ->
                        // PT already accepted the source row and issued an OCR resolution ID.
                        // Preserve its metadata while the owner edits facts; do not replay ingestion.
                        state.copy(
                            projectionPayloadFingerprint = projectionPayloadFingerprint(state.projection, envelope),
                            updatedAt = nowValue,
                        )
                    else -> {
                        val nextProjectionFingerprint = projectionPayloadFingerprint(state, envelope)
                        val payloadChanged = (state.projectionPayloadFingerprint?.let {
                            it != nextProjectionFingerprint
                        } ?: (state.idempotencyKey != null &&
                            projectionIsAffected(state.projection, affectedArtifactKeys))) ||
                            requiredArtifactKeys(state.projection, envelope).any { it in changedProductSources }
                        if (payloadChanged) {
                            resetForPayloadChange(state, nowValue, nextProjectionFingerprint, envelope)
                        } else {
                            state.copy(
                                projectionPayloadFingerprint = state.projectionPayloadFingerprint
                                    ?: nextProjectionFingerprint,
                                updatedAt = nowValue,
                            )
                        }
                    }
                }
            },
        )
        store.save(revised)
        return IngestionStartResult.Success(revised)
    }

    /** Compatibility entry point: receipt imports verify receipt only; nutrition-only imports verify nutrition. */
    suspend fun markUserVerified(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence>,
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        explicitUserConfirmation: Boolean = false,
    ): IngestionStartResult = when {
        envelope.receipt != null -> markReceiptVerified(ingestionId, envelope, evidence, inputOrigin, verificationBasis, explicitUserConfirmation)
        envelope.purchaseRecords.isNotEmpty() -> markPurchaseRecordsVerified(
            ingestionId = ingestionId,
            envelope = envelope,
            evidence = evidence,
            inputOrigin = inputOrigin,
            verificationBasis = verificationBasis,
            explicitUserConfirmation = explicitUserConfirmation,
        )
        envelope.nutrition.isNotEmpty() -> markNutritionVerified(ingestionId, envelope, evidence, inputOrigin = inputOrigin, verificationBasis = verificationBasis, explicitUserConfirmation = explicitUserConfirmation)
        envelope.priceObservations.isNotEmpty() -> markPriceObservationsVerified(
            ingestionId = ingestionId,
            envelope = envelope,
            evidence = evidence,
            inputOrigin = inputOrigin,
            verificationBasis = verificationBasis,
            explicitUserConfirmation = explicitUserConfirmation,
        )
        envelope.productCandidates.isNotEmpty() -> markProductCandidatesVerified(ingestionId, envelope, evidence, inputOrigin = inputOrigin, verificationBasis = verificationBasis, explicitUserConfirmation = explicitUserConfirmation)
        envelope.merchantCandidate != null -> markMerchantCandidateVerified(ingestionId, envelope, evidence, inputOrigin, verificationBasis, explicitUserConfirmation)
        else -> IngestionStartResult.Failure(listOf("no_reviewable_artifact"))
    }

    suspend fun markReceiptVerified(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence>,
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        explicitUserConfirmation: Boolean = false,
    ): IngestionStartResult = markArtifactsVerified(
        ingestionId = ingestionId,
        envelope = envelope,
        evidence = evidence,
        artifactKeys = buildSet {
            add(IngestionArtifactKeys.RECEIPT)
            if (envelope.receipt != null) add(IngestionArtifactKeys.CASHOS_HINTS)
        },
        inputOrigin = inputOrigin,
        verificationBasis = verificationBasis,
        explicitUserConfirmation = explicitUserConfirmation,
    )

    suspend fun markNutritionVerified(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence>,
        nutritionClientKeys: Set<String> = envelope.nutrition.map { it.clientKey }.toSet(),
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        explicitUserConfirmation: Boolean = false,
    ): IngestionStartResult {
        val requestedKeys = nutritionClientKeys.map(IngestionArtifactKeys::nutrition).toSet()
        if (requestedKeys.isEmpty()) return IngestionStartResult.Failure(listOf("nutrition_artifact_missing"))
        val unreviewedProductLabel = envelope.nutrition
            .filter { IngestionArtifactKeys.nutrition(it.clientKey) in requestedKeys }
            .filterIsInstance<IngestionNutrition.ProductLabel>()
            .any { it.draft.status != NutritionDraftStatus.USER_VERIFIED }
        if (unreviewedProductLabel) {
            return IngestionStartResult.Failure(listOf("nutrition_artifact_not_user_verified"))
        }
        return markArtifactsVerified(
            ingestionId = ingestionId,
            envelope = envelope,
            evidence = evidence,
            artifactKeys = requestedKeys,
            inputOrigin = inputOrigin,
            verificationBasis = verificationBasis,
            explicitUserConfirmation = explicitUserConfirmation,
        )
    }

    suspend fun markPriceObservationsVerified(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence>,
        priceObservationClientKeys: Set<String> = envelope.priceObservations.map { it.clientKey }.toSet(),
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        explicitUserConfirmation: Boolean = false,
    ): IngestionStartResult {
        val requestedKeys = priceObservationClientKeys.map(IngestionArtifactKeys::priceObservation).toSet()
        if (requestedKeys.isEmpty()) return IngestionStartResult.Failure(listOf("price_observation_artifact_missing"))
        return markArtifactsVerified(
            ingestionId = ingestionId,
            envelope = envelope,
            evidence = evidence,
            artifactKeys = requestedKeys,
            inputOrigin = inputOrigin,
            verificationBasis = verificationBasis,
            explicitUserConfirmation = explicitUserConfirmation,
        )
    }

    suspend fun markPurchaseRecordsVerified(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence>,
        purchaseRecordClientKeys: Set<String> = envelope.purchaseRecords.map { it.clientKey }.toSet(),
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        explicitUserConfirmation: Boolean = false,
    ): IngestionStartResult {
        val requestedKeys = purchaseRecordClientKeys.map(IngestionArtifactKeys::purchaseRecord).toSet()
        if (requestedKeys.isEmpty()) return IngestionStartResult.Failure(listOf("purchase_record_artifact_missing"))
        return markArtifactsVerified(
            ingestionId = ingestionId,
            envelope = envelope,
            evidence = evidence,
            artifactKeys = requestedKeys,
            inputOrigin = inputOrigin,
            verificationBasis = verificationBasis,
            explicitUserConfirmation = explicitUserConfirmation,
        )
    }

    suspend fun markConsumptionVerified(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence>,
        consumptionClientKeys: Set<String> = envelope.consumption.map { it.clientKey }.toSet(),
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        explicitUserConfirmation: Boolean = false,
    ): IngestionStartResult {
        val selected = envelope.consumption.filter { it.clientKey in consumptionClientKeys }
        if (selected.isEmpty()) return IngestionStartResult.Failure(listOf("consumption_artifact_missing"))
        if (envelope.schemaVersion in setOf(YEONSIK_OCR_V2_SCHEMA, YEONSIK_OCR_V3_SCHEMA, YEONSIK_OCR_V5_SCHEMA) && selected.any { !it.isCompleteForFitnessMeal() }) {
            return IngestionStartResult.Failure(listOf("consumption_artifact_incomplete"))
        }
        if (selected.any { it.status != ConsumptionVerificationStatus.USER_VERIFIED }) {
            return IngestionStartResult.Failure(listOf("consumption_artifact_not_user_verified"))
        }
        val nutritionKeys = selected.flatMap { it.effectiveNutritionClientKeys }.map(IngestionArtifactKeys::nutrition).toSet()
        return markArtifactsVerified(
            ingestionId = ingestionId,
            envelope = envelope,
            evidence = evidence,
            artifactKeys = selected.map { IngestionArtifactKeys.consumption(it.clientKey) }.toSet() + nutritionKeys,
            inputOrigin = inputOrigin,
            verificationBasis = verificationBasis,
            explicitUserConfirmation = explicitUserConfirmation,
        )
    }

    suspend fun markProductCandidatesVerified(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence>,
        productClientKeys: Set<String> = envelope.productCandidates.map { it.clientKey }.toSet(),
        inputOrigin: InputOrigin = InputOrigin.EXTERNAL_JSON,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        explicitUserConfirmation: Boolean = false,
    ): IngestionStartResult {
        val requestedKeys = productClientKeys.map(IngestionArtifactKeys::productCandidate).toSet()
        if (requestedKeys.isEmpty()) return IngestionStartResult.Failure(listOf("product_candidate_artifact_missing"))
        return markArtifactsVerified(
            ingestionId = ingestionId,
            envelope = envelope,
            evidence = evidence,
            artifactKeys = requestedKeys,
            inputOrigin = inputOrigin,
            verificationBasis = verificationBasis,
            explicitUserConfirmation = explicitUserConfirmation,
        )
    }

    suspend fun markMerchantCandidateVerified(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence>,
        inputOrigin: InputOrigin,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        explicitUserConfirmation: Boolean = false,
    ): IngestionStartResult = markArtifactsVerified(
        ingestionId = ingestionId,
        envelope = envelope,
        evidence = evidence,
        artifactKeys = setOf(IngestionArtifactKeys.MERCHANT_CANDIDATE),
        inputOrigin = inputOrigin,
        verificationBasis = verificationBasis,
        explicitUserConfirmation = explicitUserConfirmation,
    )

    private suspend fun markArtifactsVerified(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        evidence: List<LocalEvidence>,
        artifactKeys: Set<String>,
        inputOrigin: InputOrigin,
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
        explicitUserConfirmation: Boolean = false,
    ): IngestionStartResult {
        val current = store.get(ingestionId) ?: return IngestionStartResult.Failure(listOf("ingestion_not_found"))
        val currentFingerprint = fingerprint(envelope)
        if (current.canonicalFingerprint != currentFingerprint) {
            invalidateVerification(current, envelope, "canonical_fingerprint_mismatch")
            return IngestionStartResult.Failure(listOf("canonical_fingerprint_mismatch"))
        }
        val gate = IngestionEvidenceGate.evaluate(
            envelope = envelope,
            evidence = evidence,
            inputOrigin = inputOrigin,
            artifactKeys = artifactKeys,
            verificationBasis = verificationBasis,
            explicitUserConfirmation = explicitUserConfirmation,
        )
        if (!gate.isAllowed) return IngestionStartResult.Failure(gate.blockingIssues)
        val artifacts = artifactFingerprints(envelope)
        val missingArtifacts = artifactKeys - artifacts.keys
        if (missingArtifacts.isNotEmpty()) {
            return IngestionStartResult.Failure(listOf("verification_artifact_missing"))
        }
        val nowValue = now()
        val mergedArtifactFingerprints = current.verifiedArtifactFingerprints + artifactKeys.associateWith { artifacts.getValue(it) }
        val envelopeFullyVerified = artifacts.keys.all { mergedArtifactFingerprints[it] == artifacts[it] }
        val updated = current.copy(
            reviewStatus = IngestionReviewStatus.READY,
            attachments = evidence,
            verifiedCanonicalFingerprint = currentFingerprint.takeIf { envelopeFullyVerified },
            verifiedAt = nowValue.takeIf { envelopeFullyVerified },
            verifiedArtifactFingerprints = mergedArtifactFingerprints,
            updatedAt = nowValue,
            projections = current.projections.map { state ->
                when {
                    state.status == ProjectionStatus.DISABLED || state.status == ProjectionStatus.UPLOADED -> state
                    projectionIsAffected(state.projection, artifactKeys) -> state.copy(status = ProjectionStatus.PENDING, lastError = null, updatedAt = nowValue)
                    else -> state
                }
            },
        )
        store.save(updated)
        return IngestionStartResult.Success(updated)
    }
    suspend fun submitProjection(
        ingestionId: String,
        projection: IngestionProjection,
        envelope: YeonsikOcrEnvelope,
    ): ProjectionState {
        var session = requireNotNull(prepareExistingSession(ingestionId, envelope)) { "ingestion_not_found" }
        val current = requireNotNull(session.projections.firstOrNull { it.projection == projection }) { "projection_not_configured" }
        if (current.status == ProjectionStatus.DISABLED) return current
        if (fingerprint(envelope) != session.canonicalFingerprint) {
            val invalidated = invalidateVerification(session, envelope, "canonical_fingerprint_mismatch")
            return invalidated.projections.first { it.projection == projection }
        }
        if (current.status == ProjectionStatus.UPLOADED) return current
        if (projection == IngestionProjection.FITNESS_NUTRITION &&
            session.projections.any { it.lastError?.startsWith(CHECKPOINT_READ_FAILED) == true }
        ) {
            return persistBlocked(session, projection, current, "pricetrace_checkpoint_refresh_required")
        }
        if (projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION &&
            envelope.priceObservations.isNotEmpty() &&
            envelope.priceObservations.any { it.netAmountMinor == null }
        ) {
            return persistBlocked(session, projection, current, "price_observation_net_amount_required")
        }
        if (projection == IngestionProjection.FITNESS_MEAL &&
            envelope.schemaVersion in setOf(YEONSIK_OCR_V2_SCHEMA, YEONSIK_OCR_V3_SCHEMA, YEONSIK_OCR_V5_SCHEMA) &&
            !fitnessMealValuesComplete(envelope)
        ) {
            return persistBlocked(session, projection, current, "consumption_artifact_incomplete")
        }
        if (projection == IngestionProjection.FITNESS_MEAL &&
            envelope.schemaVersion in setOf(YEONSIK_OCR_V2_SCHEMA, YEONSIK_OCR_V3_SCHEMA, YEONSIK_OCR_V5_SCHEMA) &&
            envelope.consumption.any { it.status != ConsumptionVerificationStatus.USER_VERIFIED }
        ) {
            return persistBlocked(session, projection, current, "consumption_artifact_not_user_verified")
        }
        val requiredArtifacts = requiredArtifactKeys(projection, envelope)
        val currentArtifacts = artifactFingerprints(envelope)
        if (requiredArtifacts.isEmpty() || requiredArtifacts.any {
                session.verifiedArtifactFingerprints[it] != currentArtifacts[it]
            }) {
            return persistBlocked(session, projection, current, "projection_not_reverified")
        }
        val dependencies = projectionDependencies(projection, envelope)
        val missingDependencies = dependencies.filter { dependency ->
            val dependencyState = session.projections.firstOrNull { it.projection == dependency }
            dependencyState?.status != ProjectionStatus.UPLOADED &&
                !(projection == IngestionProjection.FITNESS_NUTRITION &&
                    dependency == IngestionProjection.PRICETRACE_PRICE_OBSERVATION &&
                    PurchaseNutritionIdentity.sourceAccepted(envelope, dependencyState?.metadataJson))
        }
        if (missingDependencies.isNotEmpty()) {
            return persistBlocked(
                session,
                projection,
                current,
                "dependency_pending:" + missingDependencies.joinToString(",") { it.wireValue },
            )
        }
        val resolvedIdentity = resolvedIdentity(session)
        if (requiresPriceTraceIdentity(projection, envelope) && resolvedIdentity?.priceTrace == null) {
            return persistBlocked(session, projection, current, "pricetrace_identity_missing")
        }
        if (requiresProductCandidateIdentity(projection, envelope) &&
            (resolvedIdentity == null || resolvedIdentity.productCandidates.isEmpty())
        ) {
            return persistBlocked(session, projection, current, "pricetrace_product_identity_missing")
        }
        require(current.status in setOf(ProjectionStatus.PENDING, ProjectionStatus.BLOCKED, ProjectionStatus.FAILED)) {
            "projection_not_retryable"
        }
        val submitter = submitters[projection]
            ?: return persistBlocked(session, projection, current, "projection_not_configured")
        val payloadFingerprint = projectionPayloadFingerprint(current, envelope)
        if (current.projectionPayloadFingerprint != null &&
            current.projectionPayloadFingerprint != payloadFingerprint
        ) {
            val invalidated = resetForPayloadChange(current, now(), payloadFingerprint, envelope).copy(
                status = ProjectionStatus.BLOCKED,
                lastError = "projection_payload_changed",
            )
            store.save(session.copy(updatedAt = now(), projections = session.projections.replace(invalidated)))
            return invalidated
        }
        val projectionRevisionSeq = current.projectionRevisionSeq.coerceAtLeast(1)
        val key = current.idempotencyKey ?: StableIds.sha256(
            "projection|${projection.wireValue}|${session.localDocumentId}|" +
                "projection_revision=${projectionRevisionSeq}|payload=${payloadFingerprint}",
        )
        val attempted = current.copy(
            idempotencyKey = key,
            projectionRevisionSeq = projectionRevisionSeq,
            projectionPayloadFingerprint = payloadFingerprint,
            attemptCount = current.attemptCount + 1,
            lastError = null,
            updatedAt = now(),
        )
        session = session.copy(updatedAt = now(), projections = session.projections.replace(attempted))
        store.save(session)
        val request = ProjectionRequest(
            ingestionId = ingestionId,
            projection = projection,
            canonicalPayload = YeonsikOcrEnvelopeCodec.encode(envelope),
            resolvedIdentity = resolvedIdentity,
            idempotencyKey = key,
            envelope = envelope,
            localDocumentId = session.localDocumentId,
            revisionSeq = projectionRevisionSeq,
            canonicalFingerprint = session.canonicalFingerprint,
            dependencyMetadataJson = session.projections
                .filter { it.metadataJson != null && (it.status == ProjectionStatus.UPLOADED ||
                    (it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION &&
                        PurchaseNutritionIdentity.sourceAccepted(envelope, it.metadataJson))) }
                .associate { it.projection to it.metadataJson!! },
            previousMetadataJson = current.metadataJson,
            brandResolutionDrafts = currentBrandDrafts(session.brandResolutionDrafts,envelope.productCandidates),
            recoverCanonicalImport = projection == IngestionProjection.FITNESS_NUTRITION &&
                diningOutItems(envelope).isNotEmpty() && current.completionContractVersion == 0 &&
                (current.metadataJson != null || current.remoteId != null),
            receiptUserVerified = IngestionArtifactKeys.RECEIPT in requiredArtifacts,
        )
        return when (val result = submitter.submit(request)) {
            is ProjectionSubmission.Success -> persistSuccess(session, projection, attempted, key, result, envelope)
            is ProjectionSubmission.Failure -> if (result.retryable) {
                persistFailure(session, projection, attempted, result.message, key, result.metadataJson)
            } else {
                persistBlocked(
                    session,
                    projection,
                    attempted,
                    result.message,
                    key,
                    reviewRequired = result.requiresReview,
                    metadataJson = result.metadataJson,
                )
            }
        }
    }

    /** Completes PT-issued OCR merchant/menu reviews after the shared editor re-verifies source facts. */
    suspend fun resolvePendingOcrIdentity(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        ownerSelection: PurchaseNutritionIdentity.OwnerRestaurantSelection? = null,
    ): ProjectionSubmission? {
        var session = prepareExistingSession(ingestionId, envelope) ?: return ProjectionSubmission.Failure(
            "ingestion_not_found", retryable = false,
        )
        if (session.projections.any { it.lastError?.startsWith(CHECKPOINT_READ_FAILED) == true }) {
            return ProjectionSubmission.Failure("pricetrace_checkpoint_refresh_required", retryable = true)
        }
        acceptedSourceRevisionConflict(session, envelope)?.let { conflict ->
            return ProjectionSubmission.Failure(conflict, retryable = false, requiresReview = true)
        }
        if (ownerSelection != null) {
            val metadata = session.projections.singleOrNull { it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION }?.metadataJson
            if (!isVerifiedForOcrResolution(session, envelope)) return resolutionNeedsReview(
                "pricetrace_ocr_resolution_requires_verified_canonical_revision", metadata)
            val group = PurchaseNutritionIdentity.ownerRestaurantChoices(metadata).singleOrNull {
                it.purchaseRecordClientKey == ownerSelection.purchaseRecordClientKey && it.lineKey == ownerSelection.lineKey
            }
            if (group?.choices?.none { it.restaurantId == ownerSelection.restaurantId } != false) return resolutionNeedsReview(
                "pricetrace_owner_restaurant_choice_not_available", metadata)
        }
        var lastSuccess: ProjectionSubmission.Success? = null

        val receiptState = session.projections.singleOrNull { it.projection == IngestionProjection.PRICETRACE_RECEIPT }
        val merchantResolution = PriceTraceIdentityJson.ocrResolution(receiptState?.metadataJson)
            ?.takeIf { it.status.equals("needs_ocr_resolution", ignoreCase = true) }
        if (merchantResolution != null) {
            if (!isVerifiedForOcrResolution(session, envelope)) return resolutionNeedsReview(
                "pricetrace_ocr_resolution_requires_verified_canonical_revision", receiptState?.metadataJson,
            )
            val receipt = envelope.receipt ?: return resolutionNeedsReview(
                "pricetrace_ocr_resolution_receipt_missing", receiptState?.metadataJson,
            )
            val merchant = resolutionMerchant(envelope) ?: return resolutionNeedsReview(
                "pricetrace_ocr_resolution_merchant_facts_missing", receiptState?.metadataJson,
            )
            val submitter = submitters[IngestionProjection.PRICETRACE_RECEIPT] as? OcrMerchantIdentityResolutionSubmitter
                ?: return resolutionNeedsReview("pricetrace_ocr_resolution_not_configured", receiptState?.metadataJson)
            val attempted = beginOcrResolutionAttempt(ingestionId, IngestionProjection.PRICETRACE_RECEIPT)
                ?: return resolutionNeedsReview("pricetrace_ocr_resolution_projection_missing", receiptState?.metadataJson)
            val result = submitter.resolveMerchantIdentity(
                OcrMerchantIdentityResolutionRequest(merchantResolution.resolutionId, merchant, receipt),
            )
            val saved = persistOcrResolutionResult(
                ingestionId, envelope, IngestionProjection.PRICETRACE_RECEIPT,
                requireNotNull(receiptState), attempted, result,
                mergeReceiptResolutionMetadata(receiptState.metadataJson, result.metadataJsonOrNull()),
            )
            if (saved !is ProjectionSubmission.Success) return saved
            lastSuccess = saved
            if (saved.requiresReview) return saved
            session = requireNotNull(store.get(ingestionId))
            // Merchant resolution may create fresh line resolution IDs. Let OCR review those
            // source facts in a later editor action before calling the line RPCs.
            if (PriceTraceIdentityJson.receiptMenuOcrResolutions(
                    session.projections.single { it.projection == IngestionProjection.PRICETRACE_RECEIPT }.metadataJson,
                ).isNotEmpty()
            ) return saved.copy(requiresReview = true)
        }

        while (true) {
            session = requireNotNull(store.get(ingestionId))
            val state = session.projections.singleOrNull { it.projection == IngestionProjection.PRICETRACE_RECEIPT }
                ?: break
            val pending = PriceTraceIdentityJson.receiptMenuOcrResolutions(state.metadataJson).firstOrNull() ?: break
            if (!isVerifiedForOcrResolution(session, envelope)) return resolutionNeedsReview(
                "pricetrace_ocr_resolution_requires_verified_canonical_revision", state.metadataJson,
            )
            val receipt = envelope.receipt ?: return resolutionNeedsReview(
                "pricetrace_ocr_menu_resolution_receipt_missing", state.metadataJson,
            )
            val menuFacts = receiptMenuFacts(envelope, pending.sourceLineId) ?: return resolutionNeedsReview(
                "pricetrace_ocr_menu_source_facts_missing:${pending.sourceLineId}", state.metadataJson,
            )
            val submitter = submitters[IngestionProjection.PRICETRACE_RECEIPT] as? OcrMenuIdentityResolutionSubmitter
                ?: return resolutionNeedsReview("pricetrace_ocr_menu_resolution_not_configured", state.metadataJson)
            val attempted = beginOcrResolutionAttempt(ingestionId, IngestionProjection.PRICETRACE_RECEIPT)
                ?: return resolutionNeedsReview("pricetrace_ocr_menu_projection_missing", state.metadataJson)
            val result = submitter.resolveReceiptMenuIdentity(
                OcrReceiptMenuResolutionRequest(
                    resolutionId = pending.resolution.resolutionId,
                    sourceLineId = pending.sourceLineId,
                    menuFacts = menuFacts,
                    receipt = receipt,
                ),
            )
            val saved = persistOcrResolutionResult(
                ingestionId, envelope, IngestionProjection.PRICETRACE_RECEIPT,
                state, attempted, result,
                mergeReceiptMenuResolutionMetadata(state.metadataJson, pending.sourceLineId, result.metadataJsonOrNull()),
            )
            if (saved !is ProjectionSubmission.Success) return saved
            lastSuccess = saved
            if (saved.requiresReview) return saved
        }

        while (true) {
            session = requireNotNull(store.get(ingestionId))
            val state = session.projections.singleOrNull { it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION }
                ?: break
            val pending = PriceTraceIdentityJson.standaloneMenuOcrResolutions(state.metadataJson).firstOrNull() ?: break
            if (!isVerifiedForOcrResolution(session, envelope)) return resolutionNeedsReview(
                "pricetrace_ocr_resolution_requires_verified_canonical_revision", state.metadataJson,
            )
            val menuRequest = standaloneMenuRequest(envelope, pending.priceObservationClientKey, pending.resolution.resolutionId)
                ?: return resolutionNeedsReview(
                    "pricetrace_ocr_standalone_menu_source_facts_missing:${pending.priceObservationClientKey}",
                    state.metadataJson,
                )
            val submitter = submitters[IngestionProjection.PRICETRACE_PRICE_OBSERVATION] as? OcrMenuIdentityResolutionSubmitter
                ?: return resolutionNeedsReview("pricetrace_ocr_standalone_resolution_not_configured", state.metadataJson)
            val attempted = beginOcrResolutionAttempt(ingestionId, IngestionProjection.PRICETRACE_PRICE_OBSERVATION)
                ?: return resolutionNeedsReview("pricetrace_ocr_standalone_projection_missing", state.metadataJson)
            val result = submitter.resolveStandaloneMenuIdentity(menuRequest)
            val saved = persistOcrResolutionResult(
                ingestionId, envelope, IngestionProjection.PRICETRACE_PRICE_OBSERVATION,
                state, attempted, result,
                mergeStandaloneMenuResolutionMetadata(
                    state.metadataJson, pending.priceObservationClientKey, result.metadataJsonOrNull(),
                ),
            )
            if (saved !is ProjectionSubmission.Success) return saved
            lastSuccess = saved
            if (saved.requiresReview) return saved
        }

        while (envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA) {
            session = requireNotNull(store.get(ingestionId))
            val state = session.projections.singleOrNull { it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION } ?: break
            val pendingRows = PurchaseNutritionIdentity.pendingResolutions(state.metadataJson)
            val pending = pendingRows.firstOrNull { it.purchaseRecordClientKey == ownerSelection?.purchaseRecordClientKey && it.lineKey == ownerSelection?.lineKey }
                ?: pendingRows.firstOrNull() ?: break
            if (PurchaseIdentityReview.states(state.metadataJson).any { it.purchaseRecordClientKey == pending.purchaseRecordClientKey &&
                    it.lineKey == pending.lineKey && it.status == "deferred" && it.entity != PurchaseIdentityEntity.PLATFORM }) {
                return resolutionNeedsReview("pricetrace_purchase_identity_deferred", state.metadataJson)
            }
            if (!isVerifiedForOcrResolution(session, envelope)) return resolutionNeedsReview(
                "pricetrace_ocr_resolution_requires_verified_canonical_revision", state.metadataJson,
            )
            val record = envelope.purchaseRecords.singleOrNull { it.clientKey == pending.purchaseRecordClientKey }
                ?: return resolutionNeedsReview("pricetrace_purchase_record_missing", state.metadataJson)
            val source = Json.parseToJsonElement(requireNotNull(state.metadataJson)).jsonObject["sources"]!!.jsonArray
                .map { it.jsonObject }.single { it["purchaseRecordClientKey"]?.jsonPrimitive?.content == record.clientKey }
            PurchaseNutritionIdentity.validateLineResults(record, source)
            val submitter = submitters[IngestionProjection.PRICETRACE_PRICE_OBSERVATION] as? OcrPurchaseIdentityResolutionSubmitter
                ?: return resolutionNeedsReview("pricetrace_purchase_resolution_not_configured", state.metadataJson)
            val attempted = beginOcrResolutionAttempt(ingestionId, state.projection) ?: break
            val purchaseLine = record.lineItems.single { it.lineKey == pending.lineKey }
            val reviewedMerchant = if (purchaseLine.sellerOverride == null && record.seller != null &&
                record.sellerBusinessKind == "food_service") {
                MerchantCandidate(name = record.seller, branchName = record.sellerBranchName,
                    businessKind = com.pricetrace.receiptscanner.domain.BusinessKind.FOOD_SERVICE, sourceNamespace = record.sellerSourceNamespace,
                    sourceLocationCode = record.sellerSourceCode)
            } else null
            val result = submitter.resolvePurchaseMenuIdentity(OcrPurchaseMenuResolutionRequest(
                pending.purchaseRecordClientKey, pending.purchaseSourceId, pending.lineKey,
                record.sellerSourceNamespace.takeIf { record.lineItems.single { it.lineKey == pending.lineKey }.sellerOverride == null },
                record.sellerSourceCode.takeIf { record.lineItems.single { it.lineKey == pending.lineKey }.sellerOverride == null },
                reviewedMerchant,
                ownerSelection?.takeIf { it.purchaseRecordClientKey == pending.purchaseRecordClientKey && it.lineKey == pending.lineKey }?.restaurantId,
                resolutionAction = if (ownerSelection == null) "review" else "select_restaurant",
                envelope = envelope,
                resolvePlatform = PurchaseIdentityReview.states(state.metadataJson).none { it.purchaseRecordClientKey == record.clientKey && it.entity == PurchaseIdentityEntity.PLATFORM && it.status == "deferred" },
            ))
            val merged = mergePurchaseResolutionMetadata(state.metadataJson, pending, result.metadataJsonOrNull())
            merged?.let { metadata -> PurchaseNutritionIdentity.validateLineResults(record,
                Json.parseToJsonElement(metadata).jsonObject["sources"]!!.jsonArray.map { it.jsonObject }
                    .single { it["purchaseRecordClientKey"]?.jsonPrimitive?.content == record.clientKey }) }
            val saved = persistOcrResolutionResult(ingestionId, envelope, state.projection, state, attempted, result, merged)
            if (saved !is ProjectionSubmission.Success) return saved
            lastSuccess = saved
            // A resolved line may leave another line pending. Continue only while this exact selector made progress.
            if (saved.requiresReview && pending in PurchaseNutritionIdentity.pendingResolutions(merged)) return saved
        }
        if (envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA) {
            session = requireNotNull(store.get(ingestionId))
            if (!isVerifiedForOcrResolution(session, envelope)) return resolutionNeedsReview("pricetrace_ocr_resolution_requires_verified_canonical_revision", null)
            for (recordKey in envelope.purchaseRecords.filter { it.priceTraceSubmissionEligible }.map { it.clientKey }) {
                val state = requireNotNull(store.get(ingestionId)).projections.single { it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION }
                val source = state.metadataJson?.let { Json.parseToJsonElement(it).jsonObject["sources"] as? JsonArray }
                    ?.map { it.jsonObject }?.singleOrNull { it["purchaseRecordClientKey"] == JsonPrimitive(recordKey) } ?: continue
                if (source["platformResolutionChecked"] == JsonPrimitive(true) && envelope.purchaseNutritionLinks.none { it.purchaseRecordClientKey == recordKey && it.relationType == PurchaseNutritionRelation.MENU_COMPONENT }) continue
                val platformDeferred = PurchaseIdentityReview.states(state.metadataJson).any { it.purchaseRecordClientKey == recordKey && it.entity == PurchaseIdentityEntity.PLATFORM && it.status == "deferred" }
                if (platformDeferred && envelope.purchaseNutritionLinks.none { it.purchaseRecordClientKey == recordKey && it.relationType == PurchaseNutritionRelation.MENU_COMPONENT }) continue
                val submitter = submitters[state.projection] as? OcrPurchaseIdentityResolutionSubmitter ?: continue
                val lineKey = envelope.purchaseRecords.single { it.clientKey == recordKey }.lineItems.first().lineKey ?: "line-1"
                val sourceId = source.getValue("purchaseSourceId").jsonPrimitive.content
                val result = submitter.synchronizePurchaseContext(OcrPurchaseMenuResolutionRequest(recordKey, sourceId, lineKey, envelope = envelope,resolvePlatform = !platformDeferred)) ?: continue
                val merged = mergePurchaseResolutionMetadata(state.metadataJson, PurchaseNutritionIdentity.PendingResolution(recordKey, sourceId, lineKey), result.metadataJsonOrNull())
                val attempted = beginOcrResolutionAttempt(ingestionId, state.projection) ?: state
                val saved = persistOcrResolutionResult(ingestionId, envelope, state.projection, state, attempted, result, merged)
                if (saved !is ProjectionSubmission.Success) return saved
                lastSuccess = saved
            }
        }
        return lastSuccess
    }

    suspend fun reviewSavedIdentity(ingestionId: String, envelope: YeonsikOcrEnvelope, command: SavedIdentityCommand): ProjectionSubmission {
        val session = prepareExistingSession(ingestionId,envelope) ?: return resolutionNeedsReview("ingestion_not_found",null)
        val recordIds = SavedIdentityConnections.recordIds(session)
        if (recordIds.isEmpty()) return resolutionNeedsReview("PriceTrace에 기록을 저장한 뒤 연결할 수 있습니다.",null)
        if (recordIds.size > SavedIdentityConnections.MAX_RECORD_IDS)
            return resolutionNeedsReview("연결 대상이 ${SavedIdentityConnections.MAX_RECORD_IDS}개를 넘었습니다. 수집 기록을 나누어 확인하세요.",null)
        if (!isVerifiedForOcrResolution(session,envelope)) return resolutionNeedsReview("현재 검수 내용을 먼저 확정하세요.",null)
        acceptedSourceRevisionConflict(session,envelope)?.let { return resolutionNeedsReview(it,null) }
        val state = session.projections.firstOrNull { it.projection in SavedIdentityConnections.projections &&
            submitters[it.projection] is SavedIdentitySubmitter }
            ?: return resolutionNeedsReview("PriceTrace 연결 설정을 확인하세요.",null)
        val current = SavedIdentityConnections.state(session)
        if (command.action == SavedIdentityAction.CONNECT && (current == null || current.query != command.query ||
            current.searchEntity != command.entity || current.searchSourceId != command.sourceId ||
            current.choices.none { it.id == command.targetId })) return resolutionNeedsReview("다시 검색한 뒤 연결할 항목을 선택하세요.",state.metadataJson)
        val result = (submitters[state.projection] as SavedIdentitySubmitter).reviewSavedIdentity(SavedIdentityRequest(command,recordIds))
        if (result is ProjectionSubmission.Success) {
            val response = Json.parseToJsonElement(requireNotNull(result.metadataJson)).jsonObject
            SavedIdentityConnections.decode(response)
            val latest = requireNotNull(store.get(ingestionId))
            require(latest.canonicalFingerprint == session.canonicalFingerprint)
            val latestState = latest.projections.single { it.projection == state.projection }
            val metadata = Json.parseToJsonElement(latestState.metadataJson ?: "{}").jsonObject
            store.save(latest.copy(projections = latest.projections.replace(latestState.copy(
                metadataJson = JsonObject(metadata + ("identityConnections" to response)).toString(),updatedAt = now()))))
        }
        // Identity grouping has no effect on canonical facts, completion states, or Fitness submission.
        return result
    }

    suspend fun reviewPurchaseIdentity(ingestionId: String, envelope: YeonsikOcrEnvelope, command: PurchaseIdentityCommand): ProjectionSubmission {
        val session = prepareExistingSession(ingestionId, envelope) ?: return resolutionNeedsReview("ingestion_not_found", null)
        val state = session.projections.singleOrNull { it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION }
            ?: return resolutionNeedsReview("pricetrace_purchase_projection_missing", null)
        val record = envelope.purchaseRecords.singleOrNull { it.clientKey == command.purchaseRecordClientKey }
            ?: return resolutionNeedsReview("pricetrace_purchase_record_missing", state.metadataJson)
        require(record.lineItems.count { it.lineKey == command.lineKey } == 1)
        val current = PurchaseIdentityReview.state(state.metadataJson, command) ?: PurchaseIdentityReview.cards(envelope,state.metadataJson)
            .singleOrNull { it.command.purchaseRecordClientKey == command.purchaseRecordClientKey && it.command.lineKey == command.lineKey && it.command.entity == command.entity }?.state
        if (command.action == PurchaseIdentityAction.DEFER) {
            if (PurchaseIdentityReview.cards(envelope,state.metadataJson).singleOrNull { it.command.purchaseRecordClientKey == command.purchaseRecordClientKey && it.command.lineKey == command.lineKey && it.command.entity == command.entity }?.sourceSaved != true)
                return resolutionNeedsReview("pricetrace_purchase_source_save_required",state.metadataJson)
            val root = Json.parseToJsonElement(state.metadataJson ?: "{}").jsonObject
            val old = (root["identityReviews"] as? JsonArray).orEmpty().singleOrNull {
                val row = it.jsonObject
                row["purchaseRecordClientKey"] == JsonPrimitive(command.purchaseRecordClientKey) && row["lineKey"] == JsonPrimitive(command.lineKey) && row["entity"] == JsonPrimitive(command.entity.wireValue)
            }?.jsonObject ?: buildJsonObject { put("entity", JsonPrimitive(command.entity.wireValue)); put("query", JsonPrimitive(command.query)); put("choices", JsonArray(emptyList())); put("selected", JsonNull) }
            val metadata = PurchaseIdentityReview.merge(state.metadataJson, command, JsonObject(old + ("status" to JsonPrimitive("deferred"))))
            store.save(session.copy(projections = session.projections.replace(state.copy(metadataJson = metadata, updatedAt = now()))))
            return ProjectionSubmission.Success(state.remoteId ?: ingestionId, metadataJson = metadata, requiresReview = true)
        }
        if (!isVerifiedForOcrResolution(session, envelope)) return resolutionNeedsReview("pricetrace_ocr_resolution_requires_verified_canonical_revision", state.metadataJson)
        acceptedSourceRevisionConflict(session, envelope)?.let { return resolutionNeedsReview(it, state.metadataJson) }
        if (command.action == PurchaseIdentityAction.SELECT && (command.selectedId == null || current?.choices?.none { it.id == command.selectedId && it.identityKind == command.selectedKind } != false))
            return resolutionNeedsReview("pricetrace_identity_choice_not_available", state.metadataJson)
        if (command.action == PurchaseIdentityAction.CREATE && (current == null || current.query != command.query || current.choices.isNotEmpty() || current.status != "needs_selection"))
            return resolutionNeedsReview("pricetrace_identity_search_required_before_create", state.metadataJson)
        val source = state.metadataJson?.let { Json.parseToJsonElement(it).jsonObject["sources"] as? JsonArray }
            ?.map { it.jsonObject }?.singleOrNull { it["purchaseRecordClientKey"] == JsonPrimitive(record.clientKey) }
            ?: return resolutionNeedsReview("pricetrace_purchase_source_save_required", state.metadataJson)
        PurchaseNutritionIdentity.validateLineResults(record, source)
        require(source["sourceAcceptanceStatus"] == JsonPrimitive("accepted"))
        val sourceId = source.getValue("purchaseSourceId").jsonPrimitive.content
        val submitter = submitters[state.projection] as? PurchaseIdentityReviewSubmitter
            ?: return resolutionNeedsReview("pricetrace_purchase_resolution_not_configured", state.metadataJson)
        val result = submitter.reviewPurchaseIdentity(PurchaseIdentityReviewRequest(command, sourceId, envelope))
        if (result is ProjectionSubmission.Failure) return result
        val response = Json.parseToJsonElement(requireNotNull((result as ProjectionSubmission.Success).metadataJson)).jsonObject
        var metadata = if (response["sources"] != null) mergePurchaseResolutionMetadata(state.metadataJson,
            PurchaseNutritionIdentity.PendingResolution(record.clientKey, sourceId, command.lineKey), response.toString()) else state.metadataJson
        metadata = PurchaseIdentityReview.merge(metadata, command, response.getValue("identityReview").jsonObject)
        if (command.action == PurchaseIdentityAction.SEARCH) {
            store.save(session.copy(projections = session.projections.replace(state.copy(metadataJson = metadata, updatedAt = now()))))
            return result.copy(metadataJson = metadata)
        }
        val attempted = beginOcrResolutionAttempt(ingestionId, state.projection) ?: state
        return persistOcrResolutionResult(ingestionId, envelope, state.projection, state, attempted, result, metadata)
    }

    private fun isVerifiedForOcrResolution(session: IngestionSession, envelope: YeonsikOcrEnvelope): Boolean =
        session.canonicalFingerprint == fingerprint(envelope) &&
            session.verifiedCanonicalFingerprint == session.canonicalFingerprint &&
            envelope.review.status == IngestionReviewStatus.READY

    private suspend fun beginOcrResolutionAttempt(
        ingestionId: String,
        projection: IngestionProjection,
    ): ProjectionState? {
        val session = store.get(ingestionId) ?: return null
        val current = session.projections.singleOrNull { it.projection == projection } ?: return null
        val attempted = current.copy(attemptCount = current.attemptCount + 1, lastError = null, updatedAt = now())
        store.save(session.copy(updatedAt = now(), projections = session.projections.replace(attempted)))
        return attempted
    }

    private suspend fun persistOcrResolutionResult(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        projection: IngestionProjection,
        previous: ProjectionState,
        attempted: ProjectionState,
        result: ProjectionSubmission,
        metadataJson: String?,
    ): ProjectionSubmission {
        val key = previous.idempotencyKey ?: StableIds.sha256(
            "${projection.wireValue}|${requireNotNull(store.get(ingestionId)).localDocumentId}|ocr-resolution",
        )
        return when (result) {
            is ProjectionSubmission.Failure -> {
                val current = requireNotNull(store.get(ingestionId))
                val retainedMetadata = result.metadataJson ?: metadataJson ?: previous.metadataJson
                if (result.retryable) {
                    persistFailure(current, projection, attempted, result.message, key, retainedMetadata)
                } else {
                    persistBlocked(current, projection, attempted, result.message, key, result.requiresReview, retainedMetadata)
                }
                result.copy(metadataJson = retainedMetadata)
            }
            is ProjectionSubmission.Success -> {
                val response = metadataJson?.let {
                    runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull()
                }
                val statusRequiresReview = when (projection) {
                    IngestionProjection.PRICETRACE_RECEIPT -> response == null ||
                        !PriceTraceIdentityJson.merchantResolutionIsExact(response) ||
                        PriceTraceIdentityJson.requiresOcrReview(response)
                    IngestionProjection.PRICETRACE_PRICE_OBSERVATION -> if (envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA) {
                        response == null || PurchaseNutritionIdentity.pendingResolutions(metadataJson).isNotEmpty()
                    } else response == null ||
                        PriceTraceIdentityJson.requiresOcrReview(response) ||
                        PriceTraceIdentityJson.standaloneRestaurantIdentityNeedsReview(response)
                    else -> true
                }
                val requiresReview = result.requiresReview || !result.primaryUploaded || statusRequiresReview
                val persisted = persistSuccess(
                    session = requireNotNull(store.get(ingestionId)),
                    projection = projection,
                    previous = attempted,
                    key = key,
                    result = result.copy(metadataJson = metadataJson ?: result.metadataJson, requiresReview = requiresReview),
                    envelope = envelope,
                )
                ProjectionSubmission.Success(
                    remoteId = persisted.remoteId ?: result.remoteId,
                    metadataJson = persisted.metadataJson,
                    requiresReview = requiresReview,
                )
            }
        }
    }

    private fun receiptMenuFacts(envelope: YeonsikOcrEnvelope, sourceLineId: String): OcrMenuSourceFacts? {
        val receipt = envelope.receipt ?: return null
        val line = receipt.lineItems.singleOrNull { it.id == sourceLineId } ?: return null
        val linkedEstimates = envelope.nutrition.mapNotNull { item ->
            when (item) {
                is IngestionNutrition.RestaurantEstimate -> item.takeIf { it.lineId == sourceLineId }?.menuName
                is IngestionNutrition.RestaurantMenuEstimate -> item.takeIf { it.lineId == sourceLineId }?.menuName
                else -> null
            }
        }
        if (linkedEstimates.size > 1) return null
        val itemName = linkedEstimates.singleOrNull()?.takeIf(String::isNotBlank)
            ?: line.description?.takeIf(String::isNotBlank)
            ?: return null
        val menuCode = line.identifiers.filter { it.scheme == "merchant_sku" }.singleOrNull()?.value
        return OcrMenuSourceFacts(
            itemName = itemName,
            sourceMenuCodeNamespace = envelope.merchantCandidate?.sourceNamespace
                ?: receipt.merchant.catalogNamespace,
            sourceMenuCode = menuCode,
        )
    }

    private fun standaloneMenuRequest(
        envelope: YeonsikOcrEnvelope,
        priceObservationClientKey: String,
        resolutionId: String,
    ): OcrStandaloneMenuResolutionRequest? {
        val merchant = envelope.merchantCandidate ?: return null
        val linkedItems = envelope.nutrition.filterIsInstance<IngestionNutrition.RestaurantMenuEstimate>()
            .filter { it.priceObservationClientKey == priceObservationClientKey }
        val item = linkedItems.singleOrNull() ?: return null
        val itemName = item.menuName.takeIf(String::isNotBlank) ?: return null
        return OcrStandaloneMenuResolutionRequest(
            resolutionId = resolutionId,
            priceObservationClientKey = priceObservationClientKey,
            merchant = merchant,
            menuFacts = OcrMenuSourceFacts(itemName = itemName),
        )
    }

    private fun mergeReceiptResolutionMetadata(previous: String?, response: String?): String? =
        mergeServerMetadata(previous, response)

    private fun mergePurchaseResolutionMetadata(
        previous: String?, pending: PurchaseNutritionIdentity.PendingResolution, response: String?,
    ): String? {
        val root = previous?.let { Json.parseToJsonElement(it).jsonObject } ?: return previous
        val incoming = response?.let { Json.parseToJsonElement(it).jsonObject } ?: return previous
        val replacement = incoming["sources"]?.jsonArray?.singleOrNull()?.jsonObject ?: return previous
        require(replacement["purchaseSourceId"]?.jsonPrimitive?.content == pending.purchaseSourceId)
        require(replacement["purchaseRecordClientKey"]?.jsonPrimitive?.content == pending.purchaseRecordClientKey)
        val sources = root["sources"]!!.jsonArray.map { element ->
            if (element.jsonObject["purchaseRecordClientKey"]?.jsonPrimitive?.content == pending.purchaseRecordClientKey) replacement else element
        }
        val ids = sources.flatMap { (it.jsonObject["observationIds"] as? JsonArray).orEmpty() }
        return JsonObject(root + mapOf("sources" to JsonArray(sources), "observationIds" to JsonArray(ids),
            "observationCount" to JsonPrimitive(ids.size), "observationCreated" to JsonPrimitive(ids.isNotEmpty()))).encodeMetadata()
    }

    private fun ProjectionSubmission.metadataJsonOrNull(): String? = when (this) {
        is ProjectionSubmission.Success -> metadataJson
        is ProjectionSubmission.Failure -> metadataJson
    }

    private fun mergeReceiptMenuResolutionMetadata(previous: String?, sourceLineId: String, response: String?): String? {
        val serverResponse = response?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return previous
        if (serverResponse.stringValue("receiptId", "receipt_id") != null) return serverResponse.encodeMetadata()
        val root = previous?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return response
        val lines = (root["lines"] as? JsonArray).orEmpty().map { element ->
            val line = element as? JsonObject ?: return@map element
            if (line.stringValue("sourceLineId", "source_line_id") != sourceLineId) return@map element
            val status = serverResponse.stringValue("status")
            JsonObject(line.toMutableMap().apply {
                if (status.equals("needs_ocr_resolution", ignoreCase = true)) {
                    put("resolutionStatus", JsonPrimitive("needs_ocr_resolution"))
                    put("restaurantMenuId", JsonNull)
                    put("catalogProductId", JsonNull)
                }
                put("ocrResolution", serverResponse)
            })
        }
        return JsonObject(root.toMutableMap().apply { put("lines", JsonArray(lines)) }).encodeMetadata()
    }

    private fun mergeStandaloneMenuResolutionMetadata(
        previous: String?,
        priceObservationClientKey: String,
        response: String?,
    ): String? {
        val serverResponse = response?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } ?: return previous
        val root = previous?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return response
        val observations = (root["observations"] as? JsonArray).orEmpty().map { element ->
            val row = element as? JsonObject ?: return@map element
            if (row.stringValue("priceObservationClientKey", "price_observation_client_key") != priceObservationClientKey) {
                return@map element
            }
            JsonObject(row.toMutableMap().apply { put("response", serverResponse) })
        }
        return JsonObject(root.toMutableMap().apply { put("observations", JsonArray(observations)) }).encodeMetadata()
    }

    private fun mergeServerMetadata(previous: String?, response: String?): String? {
        if (response == null) return previous
        val parsed = runCatching { Json.parseToJsonElement(response).jsonObject }.getOrNull()
        return parsed?.encodeMetadata() ?: response
    }

    private fun JsonObject.stringValue(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
    }

    private fun JsonObject.encodeMetadata(): String = Json.encodeToString(JsonObject.serializer(), this)

    private fun resolutionNeedsReview(message: String, metadataJson: String?): ProjectionSubmission.Failure =
        ProjectionSubmission.Failure(message, retryable = false, requiresReview = true, metadataJson = metadataJson)

    private fun resolutionMerchant(envelope: YeonsikOcrEnvelope): MerchantCandidate? {
        val receiptMerchant = envelope.receipt?.merchant ?: return null
        val candidate = envelope.merchantCandidate
        val name = receiptMerchant.name?.takeIf(String::isNotBlank)
            ?: candidate?.name?.takeIf(String::isNotBlank)
            ?: return null
        return MerchantCandidate(
            name = name,
            branchName = receiptMerchant.branchName ?: candidate?.branchName,
            address = receiptMerchant.address ?: candidate?.address,
            phone = receiptMerchant.phone ?: candidate?.phone,
            businessRegistrationNumber = receiptMerchant.businessRegistrationNumber
                ?: candidate?.businessRegistrationNumber,
            sourceAttachmentIds = candidate?.sourceAttachmentIds.orEmpty(),
            sourceNamespace = candidate?.sourceNamespace ?: receiptMerchant.catalogNamespace,
            sourceLocationCode = candidate?.sourceLocationCode ?: receiptMerchant.merchantId,
            businessKind = if (receiptMerchant.businessKind != com.pricetrace.receiptscanner.domain.BusinessKind.UNKNOWN) {
                receiptMerchant.businessKind
            } else {
                candidate?.businessKind ?: com.pricetrace.receiptscanner.domain.BusinessKind.UNKNOWN
            },
        )
    }

    /** Submits retryable/ready projections in dependency order in one user action. */
    suspend fun submitAllReadyProjections(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
    ): List<ProjectionState> {
        val initial = requireNotNull(prepareExistingSession(ingestionId, envelope)) { "ingestion_not_found" }
        val ordered = initial.projections
            .map(ProjectionState::projection)
            .sortedWith(compareBy({ projectionDependencyRank(it) }, { it.wireValue }))
        ordered.forEach { projection ->
            val current = store.get(ingestionId)?.projections?.firstOrNull { it.projection == projection }
                ?: return@forEach
            val retryable = current.status == ProjectionStatus.PENDING ||
                current.status == ProjectionStatus.FAILED ||
                (current.status == ProjectionStatus.BLOCKED && current.lastError.isDependencyRetryable()) ||
                (current.status == ProjectionStatus.BLOCKED &&
                    isFixedContractRejection(current, envelope, requireNotNull(store.get(ingestionId))))
            if (retryable) submitProjection(ingestionId, projection, envelope)
        }
        return requireNotNull(store.get(ingestionId)).projections
    }

    private fun isFixedContractRejection(
        state: ProjectionState,
        envelope: YeonsikOcrEnvelope,
        session: IngestionSession,
    ): Boolean {
        val error = runCatching { Json.parseToJsonElement(state.lastError.orEmpty()).jsonObject }.getOrNull()
            ?: return false
        val code = (error["code"] as? JsonPrimitive)?.contentOrNull
        val message = (error["message"] as? JsonPrimitive)?.contentOrNull
        val fixedRejection = when (state.projection) {
            IngestionProjection.PRICETRACE_RECEIPT -> envelope.receipt != null && (
                (code == "22023" && message == "only privacy-sanitized user_verified receipt.v2 is accepted") ||
                    (code == "23502" &&
                        message == "null value in column \"product_id\" of relation \"store_products\" violates not-null constraint")
                )
            IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE -> envelope.productCandidates.isNotEmpty() &&
                code == "23505" && message == "client_key was already used for another product candidate payload"
            IngestionProjection.FITNESS_NUTRITION -> envelope.nutrition.any { it is IngestionNutrition.ProductLabel } &&
                code == "23514" && message == "A product label may carry only a resolved PriceTrace catalog_product_id."
            else -> false
        }
        if (!fixedRejection) return false
        val required = requiredArtifactKeys(state.projection, envelope)
        val current = artifactFingerprints(envelope)
        return required.isNotEmpty() && required.all { session.verifiedArtifactFingerprints[it] == current[it] }
    }

    /** Submit only user-selected eligible sinks and their required dependencies. */
    suspend fun submitSelectedProjections(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        selectedProjections: Set<IngestionProjection>,
    ): List<ProjectionState> {
        prepareExistingSession(ingestionId, envelope)
        val plan = CanonicalProjectionPlanner.plan(envelope)
        val selected = selectedProjections.intersect(plan.eligible)
        val closure = buildSet {
            fun addWithDependencies(projection: IngestionProjection) {
                if (!add(projection)) return
                projectionDependencies(projection, envelope).forEach(::addWithDependencies)
            }
            selected.forEach(::addWithDependencies)
        }
        closure.sortedWith(compareBy({ projectionDependencyRank(it) }, { it.wireValue })).forEach { projection ->
            val current = store.get(ingestionId)?.projections?.firstOrNull { it.projection == projection }
                ?: return@forEach
            val retryable = current.status == ProjectionStatus.PENDING ||
                current.status == ProjectionStatus.FAILED ||
                (current.status == ProjectionStatus.BLOCKED && current.lastError.isDependencyRetryable()) ||
                (current.status == ProjectionStatus.BLOCKED &&
                    isFixedContractRejection(current, envelope, requireNotNull(store.get(ingestionId))))
            if (retryable) submitProjection(ingestionId, projection, envelope)
        }
        return requireNotNull(store.get(ingestionId)).projections
    }

    suspend fun retrySelectedProjections(
        ingestionId: String,
        envelope: YeonsikOcrEnvelope,
        selectedProjections: Set<IngestionProjection>,
    ): List<ProjectionState> = submitSelectedProjections(ingestionId, envelope, selectedProjections)

    suspend fun retryFailed(ingestionId: String, envelope: YeonsikOcrEnvelope): List<ProjectionState> {
        val session = requireNotNull(store.get(ingestionId)) { "ingestion_not_found" }
        return session.projections.filter { it.status == ProjectionStatus.FAILED || it.status == ProjectionStatus.BLOCKED }.map {
            submitProjection(ingestionId, it.projection, envelope)
        }
    }

    /** Compatibility hook for legacy publishers; canonical flow uses submitProjection directly. */
    suspend fun recordProjectionUploaded(
        ingestionId: String,
        projection: IngestionProjection,
        remoteId: String,
        idempotencyKey: String? = null,
        metadataJson: String? = null,
    ): ProjectionState {
        val session = requireNotNull(store.get(ingestionId)) { "ingestion_not_found" }
        val current = requireNotNull(session.projections.firstOrNull { it.projection == projection }) { "projection_not_configured" }
        if (current.status == ProjectionStatus.DISABLED || current.status == ProjectionStatus.UPLOADED) return current
        val updated = current.copy(
            status = ProjectionStatus.UPLOADED,
            idempotencyKey = idempotencyKey ?: current.idempotencyKey ?: StableIds.sha256("projection-record|${projection.wireValue}|$remoteId"),
            remoteId = remoteId,
            metadataJson = metadataJson ?: current.metadataJson,
            lastError = null,
            updatedAt = now(),
        )
        store.save(session.copy(updatedAt = now(), projections = session.projections.replace(updated)))
        return updated
    }

    suspend fun recordProjectionBlocked(ingestionId: String, projection: IngestionProjection, message: String): ProjectionState {
        val session = requireNotNull(store.get(ingestionId)) { "ingestion_not_found" }
        val current = requireNotNull(session.projections.firstOrNull { it.projection == projection }) { "projection_not_configured" }
        if (current.status == ProjectionStatus.DISABLED || current.status == ProjectionStatus.UPLOADED) return current
        val updated = current.copy(status = ProjectionStatus.BLOCKED, lastError = message, updatedAt = now())
        store.save(session.copy(updatedAt = now(), projections = session.projections.replace(updated)))
        return updated
    }

    suspend fun recordProjectionFailure(
        ingestionId: String,
        projection: IngestionProjection,
        message: String,
        idempotencyKey: String? = null,
    ): ProjectionState {
        val session = requireNotNull(store.get(ingestionId)) { "ingestion_not_found" }
        val current = requireNotNull(session.projections.firstOrNull { it.projection == projection }) { "projection_not_configured" }
        if (current.status == ProjectionStatus.DISABLED || current.status == ProjectionStatus.UPLOADED) return current
        val updated = current.copy(
            status = ProjectionStatus.FAILED,
            idempotencyKey = idempotencyKey ?: current.idempotencyKey,
            attemptCount = current.attemptCount + 1,
            lastError = message,
            updatedAt = now(),
        )
        store.save(session.copy(updatedAt = now(), projections = session.projections.replace(updated)))
        return updated
    }

    private fun fingerprint(envelope: YeonsikOcrEnvelope): String =
        StableIds.sha256("ingestion|${YeonsikOcrEnvelopeCodec.canonicalize(envelope)}")

    /** Identity resolution RPCs can revise merchant/menu facts, not accepted receipt/standalone prices. */
    private fun acceptedReceiptFactsFingerprint(
        projection: IngestionProjection,
        envelope: YeonsikOcrEnvelope,
    ): String? {
        if (projection !in setOf(IngestionProjection.PRICETRACE_RECEIPT, IngestionProjection.PRICETRACE_PRICE_OBSERVATION)) return null
        if (projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION && envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA) {
            val rows = envelope.purchaseRecords.sortedBy(PurchaseRecord::clientKey).map {
                // Supplemental merchant source identity can be reviewed separately;
                // seller names, options, line keys, evidence, dates and every price stay fixed.
                YeonsikOcrV4Json.encodePurchaseRecord(it.copy(sellerSourceNamespace = null, sellerSourceCode = null))
            }
            return StableIds.sha256("accepted-purchase-facts|${JsonArray(rows)}|${cashosHintsInput(envelope)}")
        }
        if (projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION && envelope.receipt == null &&
            envelope.priceObservations.isNotEmpty()
        ) {
            // The existing nullable runtime guard also covers accepted standalone requests.
            // PT's identity RPC can correct merchant/menu names, not accepted price/source facts.
            val root = Json.parseToJsonElement(YeonsikOcrEnvelopeCodec.encode(envelope, canonicalIds = true)).jsonObject
            val rows = root.getValue("price_observations").jsonArray.map { element ->
                val observation = element.jsonObject
                if (observation["kind"]?.jsonPrimitive?.contentOrNull == StandalonePriceObservationKind.RESTAURANT_PURCHASE.wireValue) {
                    JsonObject(observation.filterKeys { it != "item_name" })
                } else observation
            }.sortedBy { it["client_key"]?.jsonPrimitive?.contentOrNull }
            return StableIds.sha256("accepted-standalone-price-facts|${JsonArray(rows)}")
        }
        val receipt = envelope.receipt ?: return null
        val root = Json.parseToJsonElement(ReceiptV2Json.encodeCanonical(receipt)).jsonObject
        val document = root.getValue("document").jsonObject
        val source = document.getValue("source").jsonObject
        val facts = JsonObject(root.toMutableMap().apply {
            remove("merchant")
            put("document", JsonObject(document.toMutableMap().apply {
                put("source", JsonObject(source.filterKeys { it != "transcription_status" }))
            }))
            put("line_items", JsonArray(root.getValue("line_items").jsonArray.map { element ->
                val line = element.jsonObject
                JsonObject(line.toMutableMap().apply {
                    remove("description")
                    remove("confidence")
                    // Only the source menu code is accepted by the PT menu resolution RPC.
                    // Other identifiers (e.g. barcodes), line IDs and source refs remain immutable.
                    put("identifiers", JsonArray(line.getValue("identifiers").jsonArray.filter { identifier ->
                        identifier.jsonObject["scheme"]?.jsonPrimitive?.contentOrNull != "merchant_sku"
                    }))
                })
            }))
        })
        return StableIds.sha256("accepted-receipt-facts|$facts")
    }

    private fun acceptedSourceRevisionConflict(
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
    ): String? {
        val conflicting = session.projections.firstOrNull { state ->
            state.status != ProjectionStatus.DISABLED &&
                (state.projection == IngestionProjection.PRICETRACE_RECEIPT ||
                    (state.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION &&
                        (envelope.receipt != null || envelope.priceObservations.isNotEmpty() ||
                            envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA || state.acceptedReceiptFactsFingerprint != null))) &&
                PriceTraceIdentityJson.hasPendingOcrResolution(state.metadataJson) &&
                (state.acceptedReceiptFactsFingerprint == null ||
                    state.acceptedReceiptFactsFingerprint != acceptedReceiptFactsFingerprint(state.projection, envelope))
        } ?: return null
        return if (envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA) {
            "accepted_purchase_source_revision_conflict"
        } else if (conflicting.projection == IngestionProjection.PRICETRACE_RECEIPT || envelope.receipt != null) {
            ACCEPTED_RECEIPT_SOURCE_REVISION_CONFLICT
        } else ACCEPTED_STANDALONE_SOURCE_REVISION_CONFLICT
    }

    private fun artifactFingerprints(envelope: YeonsikOcrEnvelope): Map<String, String> = buildMap {
        envelope.receipt?.let { receipt ->
            put(
                IngestionArtifactKeys.RECEIPT,
                StableIds.sha256("ingestion-artifact|receipt|${ReceiptV2Json.encodeCanonical(receipt)}"),
            )
        }

        if (envelope.receipt != null) {
            put(
                IngestionArtifactKeys.CASHOS_HINTS,
                StableIds.sha256("ingestion-artifact|cashos-hints|" + cashosHintsInput(envelope)),
            )
        }
        envelope.priceObservations.forEach { observation ->
            put(
                IngestionArtifactKeys.priceObservation(observation.clientKey),
                StableIds.sha256(
                    "ingestion-artifact|price-observation|" + standalonePriceObservationDependency(observation),
                ),
            )
        }
        envelope.purchaseRecords.forEach { record ->
            put(
                IngestionArtifactKeys.purchaseRecord(record.clientKey),
                StableIds.sha256(
                    "ingestion-artifact|purchase-record|" + purchaseRecordPayloadDependency(record),
                ),
            )
        }
        envelope.nutrition.forEach { item ->
            put(
                IngestionArtifactKeys.nutrition(item.clientKey),
                nutritionArtifactFingerprint(envelope, item),
            )
        }
        envelope.consumption.forEach { item ->
            put(
                IngestionArtifactKeys.consumption(item.clientKey),
                StableIds.sha256(
                    "ingestion-artifact|consumption|" +
                        consumptionPayloadDependency(
                            item,
                            includeAmountStatus = envelope.schemaVersion == YEONSIK_OCR_V2_SCHEMA ||
                                envelope.schemaVersion == YEONSIK_OCR_V3_SCHEMA,
                            includeAuthorityStatus = envelope.schemaVersion == YEONSIK_OCR_V2_SCHEMA,
                        ),
                ),
            )
        }
        envelope.productCandidates.forEach { candidate ->
            put(
                IngestionArtifactKeys.productCandidate(candidate.clientKey),
                StableIds.sha256("ingestion-artifact|product-candidate|${productCandidatePayloadDependency(candidate)}"),
            )
        }
        envelope.merchantCandidate?.let {
            put(
                IngestionArtifactKeys.MERCHANT_CANDIDATE,
                StableIds.sha256("ingestion-artifact|merchant|${merchantPayloadDependency(it)}"),
            )
        }
    }

    /**
     * Keep this dependency list aligned with the data used by
     * FitnessCanonicalProjectionSubmitter. In particular, a restaurant estimate uses the
     * receipt merchant name/branch (or merchant candidate when there is no receipt).
     */
    private fun nutritionPayloadDependency(
        envelope: YeonsikOcrEnvelope,
        item: IngestionNutrition,
        includeRestaurantSourceName: Boolean = true,
    ): String = when (item) {
        is IngestionNutrition.ProductLabel -> {
            val product = item.productClientKey?.let { productClientKey ->
                envelope.productCandidates.singleOrNull { candidate ->
                    candidate.clientKey == productClientKey
                }
            }
            "product_label|client_key=" + item.clientKey +
                "|product_client_key=" + (item.productClientKey ?: "<null>") +
                "|product=" + (product?.let(::productCandidatePayloadDependency) ?: "<missing>") +
                "|" + NutritionLabelJson.encode(
                    if (envelope.schemaVersion == YEONSIK_OCR_V3_SCHEMA) {
                        item.draft.copy(
                            status = com.pricetrace.receiptscanner.nutrition.NutritionDraftStatus.PARSED,
                            confirmedAt = null,
                        )
                    } else item.draft,
                )
        }
        is IngestionNutrition.RestaurantEstimate -> {
            if (envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA) {
                val link = envelope.purchaseNutritionLinks.single { it.nutritionClientKey == item.clientKey }
                "restaurant-purchase-estimate|" + YeonsikOcrV2Json.nutritionJson(item, true) +
                    "|link=" + link + restaurantBranchPayloadDependency(envelope, item, includeRestaurantSourceName) +
                    "|seller=" + PurchaseNutritionIdentity.sellerName(envelope, item.clientKey)
            } else {
                val artifactEnvelope = YeonsikOcrEnvelope(
                    mode = IngestionMode.RESTAURANT,
                    source = IngestionSource(producer = "fitness", sourceFiles = emptyList()),
                    nutrition = listOf(item),
                    schemaVersion = envelope.schemaVersion,
                )
                "restaurant_estimate|client_key=" + item.clientKey +
                    restaurantBranchPayloadDependency(envelope, item, includeRestaurantSourceName) +
                    "|restaurant_name=" + ((if (includeRestaurantSourceName) fitnessRestaurantName(envelope) else null) ?: "<null>") +
                    "|" + YeonsikOcrEnvelopeCodec.encode(artifactEnvelope, canonicalIds = true)
            }
        }
        is IngestionNutrition.RestaurantMenuEstimate -> {
            val artifactEnvelope = YeonsikOcrEnvelope(
                mode = IngestionMode.RESTAURANT,
                source = IngestionSource(producer = "fitness", sourceFiles = emptyList()),
                nutrition = listOf(item),
                schemaVersion = envelope.schemaVersion,
            )
            "restaurant_menu_estimate|client_key=" + item.clientKey +
                "|price_observation=" + item.priceObservationClientKey +
                "|price_observation_payload=" + (
                    envelope.priceObservations.singleOrNull {
                        it.clientKey == item.priceObservationClientKey
                    }?.let(::standalonePriceObservationDependency) ?: "<missing>"
                ) +
                restaurantBranchPayloadDependency(envelope, item, includeRestaurantSourceName) +
                "|restaurant_name=" + ((if (includeRestaurantSourceName) fitnessRestaurantName(envelope) else null) ?: "<null>") +
                "|" + YeonsikOcrEnvelopeCodec.encode(artifactEnvelope, canonicalIds = true)
        }
        is IngestionNutrition.MealComponentEstimate -> {
            if (envelope.schemaVersion == YEONSIK_OCR_V5_SCHEMA) {
                "restaurant-purchase-component|" + YeonsikOcrV2Json.nutritionJson(item, true) +
                    "|link=" + envelope.purchaseNutritionLinks.single { it.nutritionClientKey == item.clientKey } +
                    restaurantBranchPayloadDependency(envelope, item, includeRestaurantSourceName) +
                    "|seller=" + PurchaseNutritionIdentity.sellerName(envelope, item.clientKey)
            } else {
            val artifactEnvelope = YeonsikOcrEnvelope(
                mode = IngestionMode.RESTAURANT,
                source = IngestionSource(producer = "fitness", sourceFiles = emptyList()),
                nutrition = listOf(item),
                schemaVersion = envelope.schemaVersion,
            )
            "meal_component_estimate|client_key=" + item.clientKey +
                restaurantBranchPayloadDependency(envelope, item,
                    includeRestaurantSourceName && item.reference?.restaurantName == null && item.reference?.branchName == null) +
                "|restaurant_name=" + (item.reference?.restaurantName ?: fitnessRestaurantName(envelope) ?: "<null>") +
                "|branch_name=" + (item.reference?.branchName ?: "<null>") +
                "|" + YeonsikOcrEnvelopeCodec.encode(artifactEnvelope, canonicalIds = true)
            }
        }
    }

    private fun nutritionArtifactFingerprint(
        envelope: YeonsikOcrEnvelope,
        item: IngestionNutrition,
    ): String = StableIds.sha256(
        "ingestion-artifact|nutrition|" + nutritionPayloadDependency(envelope, item),
    )

    private fun fitnessRestaurantName(envelope: YeonsikOcrEnvelope): String? =
        envelope.receipt?.merchant?.name ?: envelope.merchantCandidate?.name

    private fun restaurantBranchPayloadDependency(
        envelope: YeonsikOcrEnvelope,
        item: IngestionNutrition,
        includeSource: Boolean,
    ): String = if (!includeSource) "" else {
        // Place this before the raw name so delimiters in a name cannot impersonate a branch.
        // Preserve the old dependency for null branches and the legacy publication-only path.
        RestaurantSourceSnapshot.forNutrition(envelope, item.clientKey).branchName
            ?.let { "|branch_name=" + JsonPrimitive(it) }.orEmpty()
    }

    private fun mealSourcePayloadDependency(envelope: YeonsikOcrEnvelope): String {
        val source = RestaurantSourceSnapshot.forMeal(envelope)
        if (source.branchName == null && envelope.schemaVersion != YEONSIK_OCR_V5_SCHEMA &&
            (envelope.receipt != null || envelope.mode != IngestionMode.RESTAURANT)
        ) return ""
        return "|source=" + buildJsonObject {
            source.name?.let { put("store_name", JsonPrimitive(it)) }
            source.branchName?.let { put("branch_name", JsonPrimitive(it)) }
        }
    }

    /**
     * A legacy private import is immutable. Merchant identity corrections belong to the
     * publication step, while menu, Nutrition and evidence edits require a new import.
     * The owner audit read still verifies the original import facts before publication.
     */
    private fun projectionPayloadFingerprint(state: ProjectionState, envelope: YeonsikOcrEnvelope): String {
        val legacyDiningOutRecovery = state.projection == IngestionProjection.FITNESS_NUTRITION &&
            state.completionContractVersion == 0 && diningOutItems(envelope).isNotEmpty() &&
            (state.metadataJson != null || state.remoteId != null)
        if (!legacyDiningOutRecovery) return projectionPayloadFingerprint(state.projection, envelope)
        return StableIds.sha256("fitness-legacy-publication-source|" + envelope.nutrition.joinToString("|") { item ->
            nutritionPayloadDependency(envelope, item, includeRestaurantSourceName = false)
        })
    }

    private fun projectionPayloadFingerprint(
        projection: IngestionProjection,
        envelope: YeonsikOcrEnvelope,
    ): String = StableIds.sha256(
        when (projection) {
            IngestionProjection.PRICETRACE_RECEIPT ->
                "pricetrace-receipt|" + priceTraceReceiptPayload(envelope.receipt)
            IngestionProjection.PRICETRACE_PRICE_OBSERVATION ->
                if (envelope.purchaseRecords.isNotEmpty()) {
                    "pricetrace-purchase-price-v4|" + envelope.purchaseRecords
                        .sortedBy(PurchaseRecord::clientKey)
                        .joinToString("|") { purchaseRecordPayloadDependency(it) } +
                        "|product-candidates=" + purchaseProductCandidateDependencies(envelope)
                } else if (envelope.priceObservations.isNotEmpty()) {
                    "pricetrace-standalone-price|merchant=" + merchantPayloadDependency(envelope.merchantCandidate) +
                        "|products=" + envelope.priceObservations
                        .filter { it.kind == StandalonePriceObservationKind.RETAIL_PURCHASE }
                        .mapNotNull { observation ->
                            envelope.productCandidates.singleOrNull {
                                it.clientKey == observation.productClientKey
                            }
                        }
                        .sortedBy(ProductCandidate::clientKey)
                        .joinToString("|") { productCandidatePayloadDependency(it) } +
                        "|observations=" + envelope.priceObservations
                        .sortedBy(StandalonePriceObservation::clientKey)
                        .joinToString("|", transform = ::standalonePriceObservationDependency)
                } else {
                    "pricetrace-receipt-price|" + priceTraceReceiptPayload(envelope.receipt)
                }
            IngestionProjection.CASHOS_TRANSACTION ->
                "cashos-transaction-v4|" + envelope.purchaseRecords
                    .sortedBy(PurchaseRecord::clientKey)
                    .joinToString("|") { purchaseRecordPayloadDependency(it) } +
                    "|hints=" + cashosHintsInput(envelope)
            IngestionProjection.CASHOS_RECEIPT ->
                "cashos-receipt|" +
                    (envelope.receipt?.let { ReceiptV2Json.encodeCanonical(it) } ?: "<none>") +
                    "|hints=" + cashosHintsInput(envelope) +
                    "|place=" + cashosPlaceDependency(envelope.receipt)
            IngestionProjection.FITNESS_NUTRITION ->
                "fitness|" + envelope.nutrition.joinToString("|") { item ->
                    nutritionPayloadDependency(envelope, item)
                }
            IngestionProjection.FITNESS_MEAL ->
                "fitness-meal|" + envelope.nutrition.joinToString("|") { item ->
                    nutritionPayloadDependency(envelope, item)
                } + "|consumption=" + envelope.consumption.joinToString("|") { consumption ->
                    consumptionPayloadDependency(
                        consumption,
                        includeAmountStatus = envelope.schemaVersion == YEONSIK_OCR_V2_SCHEMA ||
                            envelope.schemaVersion == YEONSIK_OCR_V3_SCHEMA,
                        includeAuthorityStatus = envelope.schemaVersion == YEONSIK_OCR_V2_SCHEMA,
                    )
                } + mealSourcePayloadDependency(envelope)
            IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE ->
                "pricetrace-product-candidate|" + envelope.productCandidates
                    .sortedBy(ProductCandidate::clientKey)
                    .joinToString("|", transform = ::productCandidatePayloadDependency)
            IngestionProjection.FITNESS_PRODUCT_NUTRITION_LINK ->
                if (envelope.receipt != null) "fitness-receipt-product-link-v1|receipt=" + priceTraceReceiptPayload(envelope.receipt) +
                    "|nutrition=" + envelope.nutrition.sortedBy(IngestionNutrition::clientKey)
                        .joinToString("|") { nutritionPayloadDependency(envelope, it) }
                else "fitness-product-nutrition-link|products=" + envelope.productCandidates
                    .sortedBy(ProductCandidate::clientKey)
                    .joinToString("|", transform = ::productCandidatePayloadDependency) +
                    "|nutrition=" + envelope.nutrition.sortedBy(IngestionNutrition::clientKey)
                    .joinToString("|") { item -> nutritionPayloadDependency(envelope, item) }
            IngestionProjection.PRICETRACE_MERCHANT_CANDIDATE ->
                "merchant|" + merchantPayloadDependency(envelope.merchantCandidate)
        },
    )

    private fun priceTraceReceiptPayload(receipt: ReceiptV2?): String =
        receipt?.let { value ->
            val sanitized = value.copy(
                document = value.document.copy(
                    source = value.document.source.copy(sourceImages = emptyList(), rawText = null),
                ),
                payments = value.payments.map { payment -> payment.copy(reference = null) },
            )
            ReceiptV2Json.encodeCanonical(sanitized)
        } ?: "<none>"

    private fun cashosHintsInput(envelope: YeonsikOcrEnvelope): String =
        envelope.classificationHints
            .filterKeys {
                it in setOf(
                    "cashos.category_hint",
                    "cashos.institution_hint",
                    "cashos.payment_method_hint",
                )
            }
            .toSortedMap()
            .entries
            .joinToString("|") { (key, value) -> key + "=" + (value ?: "<null>") }

    private fun cashosPlaceDependency(receipt: ReceiptV2?): String {
        val selected = receipt?.placeResolution?.selectedCandidate
            ?.takeIf { receipt.placeResolution.status == PlaceResolutionStatus.USER_CONFIRMED }
        return selected?.let {
            (it.restaurantId ?: "<null>") + "|" + (it.restaurantLocationId ?: "<null>")
        } ?: "<none>"
    }

    private fun merchantPayloadDependency(merchant: MerchantCandidate?): String =
        merchant?.let {
            listOf(
                it.name,
                it.branchName,
                it.businessKind.wireValue,
                it.businessRegistrationNumber,
                it.address,
                it.phone,
                it.sourceNamespace,
                it.sourceLocationCode,
            ).joinToString("|") { value -> value ?: "<null>" }
        } ?: "<none>"

    private fun consumptionPayloadDependency(
        consumption: IngestionConsumption,
        includeAmountStatus: Boolean,
        includeAuthorityStatus: Boolean,
    ): String {
        val itemDependency = consumption.items.joinToString(",") { item ->
            if (includeAmountStatus) {
                listOf(item.nutritionClientKey, item.amount, item.unit, item.confidence, item.amountStatus)
                    .joinToString("/")
            } else {
                listOf(item.nutritionClientKey, item.amount, item.unit, item.confidence)
                    .joinToString("/")
            }
        }
        return if (includeAuthorityStatus) {
            listOf(
                consumption.clientKey,
                consumption.effectiveNutritionClientKeys.toSortedSet().joinToString(","),
                consumption.consumedAt ?: "<null>",
                consumption.status.wireValue,
                itemDependency,
            ).joinToString("|")
        } else if (includeAmountStatus) {
            listOf(
                consumption.clientKey,
                consumption.effectiveNutritionClientKeys.toSortedSet().joinToString(","),
                consumption.consumedAt ?: "<null>",
                ConsumptionVerificationStatus.UNVERIFIED.wireValue,
                itemDependency,
            ).joinToString("|")
        } else {
            listOf(
                consumption.clientKey,
                consumption.effectiveNutritionClientKeys.toSortedSet().joinToString(","),
                consumption.consumedAt ?: "<null>",
                itemDependency,
            ).joinToString("|")
        }
    }

    private fun standalonePriceObservationDependency(observation: StandalonePriceObservation): String = listOf(
        observation.clientKey,
        observation.kind.wireValue,
        observation.productClientKey,
        observation.itemName,
        observation.observedOn,
        observation.observedAt,
        observation.currency,
        observation.quantity?.let { quantity -> "${quantity.value}/${quantity.unit}" },
        observation.unitPriceAmountMinor,
        observation.grossAmountMinor,
        observation.discountAmountMinor,
        observation.netAmountMinor,
        observation.sourceAttachmentIds.sorted().joinToString(","),
        observation.evidence.sortedWith(compareBy(
            { it.sourceType },
            { it.sourceAttachmentIds.joinToString(",") },
            { it.field },
        )).joinToString(",") { evidence ->
            listOf(
                evidence.sourceType,
                evidence.sourceAttachmentIds.sorted().joinToString(","),
                evidence.field,
                evidence.observedValue,
            ).joinToString("/") { it ?: "<null>" }
        },
        observation.confidence,
    ).joinToString("|") { it?.toString() ?: "<null>" }

    private fun productCandidatePayloadDependency(candidate: ProductCandidate): String = listOf<Any?>(
        candidate.clientKey,
        candidate.productName,
        candidate.brand,
        candidate.subBrand,
        candidate.manufacturer,
        candidate.specification,
        candidate.contentAmount,
        candidate.contentUnit,
        candidate.packageCount,
        candidate.variant,
        candidate.barcodes.joinToString(",") { barcode ->
            listOf(barcode.type, barcode.value).joinToString("/")
        },
        candidate.effectiveSourceAttachmentIds.sorted().joinToString(","),
        candidate.confidence,
        candidate.candidateType,
        candidate.sourceVersion,
        candidate.merchantSku,
        candidate.evidence.sortedWith(compareBy(
            { it.sourceAttachmentIds.joinToString(",") },
            { it.field },
            { it.sourceRef.orEmpty() },
        )).joinToString(",") { evidence ->
            listOf(
                evidence.sourceAttachmentIds.sorted().joinToString(","),
                evidence.source,
                evidence.sourceType,
                evidence.sourceRef,
                evidence.field,
                evidence.observedValue,
                evidence.contentHash,
            ).joinToString("/") { it ?: "<null>" }
        },
    ).joinToString("|") { it?.toString() ?: "<null>" }

    private fun purchaseRecordPayloadDependency(record: PurchaseRecord): String =
        YeonsikOcrV4Json.encodePurchaseRecord(record).toString()

    private fun purchaseProductCandidateDependencies(envelope: YeonsikOcrEnvelope): String =
        envelope.purchaseRecords
            .filter { it.purchaseKind == PurchaseKind.RETAIL }
            .flatMap { record ->
                record.lineItems.mapNotNull { line ->
                    line.productClientKey?.let { key ->
                        envelope.productCandidates.singleOrNull { it.clientKey == key }
                    }
                }
            }
            .distinctBy(ProductCandidate::clientKey)
            .sortedBy(ProductCandidate::clientKey)
            .joinToString("|", transform = ::productCandidatePayloadDependency)

    private fun requiredArtifactKeys(
        projection: IngestionProjection,
        envelope: YeonsikOcrEnvelope,
    ): Set<String> = when (projection) {
        IngestionProjection.PRICETRACE_RECEIPT -> if (envelope.receipt != null) {
            setOf(IngestionArtifactKeys.RECEIPT)
        } else emptySet()
        IngestionProjection.PRICETRACE_PRICE_OBSERVATION -> if (envelope.purchaseRecords.isNotEmpty()) {
            buildSet {
                addAll(envelope.purchaseRecords.map { IngestionArtifactKeys.purchaseRecord(it.clientKey) })
                addAll(
                    envelope.purchaseRecords
                        .filter { it.purchaseKind == PurchaseKind.RETAIL }
                        .flatMap { record ->
                            record.lineItems.mapNotNull { line ->
                                line.productClientKey
                                    ?.takeIf { key -> envelope.productCandidates.any { it.clientKey == key } }
                                    ?.let(IngestionArtifactKeys::productCandidate)
                            }
                        },
                )
            }
        } else if (envelope.priceObservations.isNotEmpty()) buildSet {
            addAll(envelope.priceObservations.map { IngestionArtifactKeys.priceObservation(it.clientKey) })
            if (envelope.merchantCandidate != null) add(IngestionArtifactKeys.MERCHANT_CANDIDATE)
            envelope.priceObservations.filter {
                it.kind == StandalonePriceObservationKind.RETAIL_PURCHASE
            }.mapNotNull { observation -> observation.productClientKey }
                .forEach { add(IngestionArtifactKeys.productCandidate(it)) }
        } else if (envelope.receipt != null) {
            setOf(IngestionArtifactKeys.RECEIPT)
        } else emptySet()
        IngestionProjection.CASHOS_RECEIPT -> if (envelope.receipt != null) {
            setOf(IngestionArtifactKeys.RECEIPT, IngestionArtifactKeys.CASHOS_HINTS)
        } else emptySet()
        IngestionProjection.CASHOS_TRANSACTION ->
            envelope.purchaseRecords.map { IngestionArtifactKeys.purchaseRecord(it.clientKey) }.toSet()
        IngestionProjection.FITNESS_NUTRITION -> buildSet {
            addAll(envelope.nutrition.map { IngestionArtifactKeys.nutrition(it.clientKey) })
            envelope.nutrition.filterIsInstance<IngestionNutrition.ProductLabel>()
                .mapNotNull { it.productClientKey }
                .forEach { add(IngestionArtifactKeys.productCandidate(it)) }
            envelope.nutrition.filterIsInstance<IngestionNutrition.RestaurantMenuEstimate>()
                .forEach { add(IngestionArtifactKeys.priceObservation(it.priceObservationClientKey)) }
        }
        IngestionProjection.FITNESS_MEAL -> buildSet {
            addAll(envelope.nutrition.map { IngestionArtifactKeys.nutrition(it.clientKey) })
            addAll(envelope.consumption.map { IngestionArtifactKeys.consumption(it.clientKey) })
        }
        IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE ->
            envelope.productCandidates.map { IngestionArtifactKeys.productCandidate(it.clientKey) }.toSet()
        IngestionProjection.FITNESS_PRODUCT_NUTRITION_LINK -> buildSet {
            if (envelope.receipt != null) add(IngestionArtifactKeys.RECEIPT)
            else addAll(envelope.productCandidates.map { IngestionArtifactKeys.productCandidate(it.clientKey) })
            addAll(envelope.nutrition.map { IngestionArtifactKeys.nutrition(it.clientKey) })
        }
        IngestionProjection.PRICETRACE_MERCHANT_CANDIDATE -> if (envelope.merchantCandidate != null && envelope.receipt == null) {
            setOf(IngestionArtifactKeys.MERCHANT_CANDIDATE)
        } else emptySet()
    }

    private fun projectionIsAffected(
        projection: IngestionProjection,
        artifactKeys: Set<String>,
    ): Boolean = when (projection) {
        IngestionProjection.PRICETRACE_RECEIPT -> IngestionArtifactKeys.RECEIPT in artifactKeys
        IngestionProjection.PRICETRACE_PRICE_OBSERVATION ->
            IngestionArtifactKeys.RECEIPT in artifactKeys ||
                IngestionArtifactKeys.MERCHANT_CANDIDATE in artifactKeys ||
                artifactKeys.any {
                    it.startsWith("${IngestionArtifactKeys.PRICE_OBSERVATION}:") ||
                        it.startsWith("${IngestionArtifactKeys.PRODUCT_CANDIDATE}:") ||
                        it.startsWith("${IngestionArtifactKeys.PURCHASE_RECORD}:")
                }
        IngestionProjection.CASHOS_RECEIPT -> IngestionArtifactKeys.RECEIPT in artifactKeys || IngestionArtifactKeys.CASHOS_HINTS in artifactKeys
        IngestionProjection.CASHOS_TRANSACTION -> artifactKeys.any {
            it.startsWith("${IngestionArtifactKeys.PURCHASE_RECORD}:")
        }
        IngestionProjection.FITNESS_NUTRITION -> artifactKeys.any {
            it.startsWith("nutrition:") ||
                it.startsWith("${IngestionArtifactKeys.PRODUCT_CANDIDATE}:") ||
                it.startsWith("${IngestionArtifactKeys.PRICE_OBSERVATION}:")
        }
        IngestionProjection.FITNESS_MEAL -> artifactKeys.any {
            it.startsWith("nutrition:") || it.startsWith("${IngestionArtifactKeys.CONSUMPTION}:")
        }
        IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE -> artifactKeys.any {
            it.startsWith("${IngestionArtifactKeys.PRODUCT_CANDIDATE}:")
        }
        IngestionProjection.FITNESS_PRODUCT_NUTRITION_LINK -> artifactKeys.any {
            it == IngestionArtifactKeys.RECEIPT ||
                it.startsWith("${IngestionArtifactKeys.PRODUCT_CANDIDATE}:") || it.startsWith("nutrition:")
        }
        IngestionProjection.PRICETRACE_MERCHANT_CANDIDATE -> IngestionArtifactKeys.MERCHANT_CANDIDATE in artifactKeys
    }

    private fun changedArtifactKeys(
        previous: Map<String, String>,
        next: Map<String, String>,
    ): Set<String> = (previous.keys + next.keys).filter { previous[it] != next[it] }.toSet()

    private fun resetPending(state: ProjectionState, updatedAt: String): ProjectionState = state.copy(
        status = ProjectionStatus.PENDING,
        idempotencyKey = null,
        remoteId = null,
        attemptCount = 0,
        lastError = null,
        metadataJson = null,
        acceptedReceiptFactsFingerprint = null,
        completionContractVersion = DINING_OUT_COMPLETION_CONTRACT_VERSION,
        updatedAt = updatedAt,
    )

    private fun resetForPayloadChange(
        state: ProjectionState,
        updatedAt: String,
        payloadFingerprint: String,
        envelope: YeonsikOcrEnvelope,
    ): ProjectionState = resetPending(state, updatedAt).copy(
        metadataJson = if (state.projection == IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE)
            PriceTraceCandidatePayload.preserveCurrentCandidateAuthorityMetadata(state.metadataJson, envelope.productCandidates)
        else null,
        projectionRevisionSeq = state.projectionRevisionSeq.coerceAtLeast(1) + 1,
        projectionPayloadFingerprint = payloadFingerprint,
    )

    private fun changedProductSourceArtifacts(session: IngestionSession, envelope: YeonsikOcrEnvelope): Set<String> {
        val metadata = session.projections.singleOrNull {
            it.projection == IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE
        }?.metadataJson
        return PriceTraceCandidatePayload.changedSourceKeys(metadata, envelope.productCandidates)
            .map(IngestionArtifactKeys::productCandidate).toSet()
    }

    private suspend fun invalidateVerification(
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
        reason: String,
    ): IngestionSession {
        val nowValue = now()
        val nextArtifacts = artifactFingerprints(envelope)
        val changedProductSources = changedProductSourceArtifacts(session, envelope)
        val preserved = session.verifiedArtifactFingerprints.filter { (key, value) -> nextArtifacts[key] == value && key !in changedProductSources }
        val affectedArtifactKeys = changedArtifactKeys(session.verifiedArtifactFingerprints, nextArtifacts)
        val updated = session.copy(
            brandResolutionDrafts = currentBrandDrafts(session.brandResolutionDrafts,envelope.productCandidates),
            reviewStatus = IngestionReviewStatus.NEEDS_REVIEW,
            verifiedCanonicalFingerprint = null,
            verifiedAt = null,
            verifiedArtifactFingerprints = preserved,
            updatedAt = nowValue,
            projections = session.projections.map { state ->
                when {
                    state.status == ProjectionStatus.DISABLED -> state
                    else -> {
                        val nextProjectionFingerprint = projectionPayloadFingerprint(state, envelope)
                        val payloadChanged = (state.projectionPayloadFingerprint?.let {
                            it != nextProjectionFingerprint
                        } ?: (state.idempotencyKey != null &&
                            projectionIsAffected(state.projection, affectedArtifactKeys))) ||
                            requiredArtifactKeys(state.projection, envelope).any { it in changedProductSources }
                        if (payloadChanged) {
                            resetForPayloadChange(state, nowValue, nextProjectionFingerprint, envelope).copy(
                                status = ProjectionStatus.BLOCKED,
                                lastError = reason,
                            )
                        } else {
                            state.copy(
                                projectionPayloadFingerprint = state.projectionPayloadFingerprint
                                    ?: nextProjectionFingerprint,
                            )
                        }
                    }
                }
            },
        )
        store.save(updated)
        return updated
    }
    private suspend fun persistSuccess(
        session: IngestionSession,
        projection: IngestionProjection,
        previous: ProjectionState,
        key: String,
        result: ProjectionSubmission.Success,
        envelope: YeonsikOcrEnvelope,
    ): ProjectionState {
        val nowValue = now()
        val targetStates = session.projections.map { state ->
            when {
                state.status == ProjectionStatus.DISABLED -> state
                state.projection in result.alsoUploaded && state.status == ProjectionStatus.UPLOADED -> state
                state.projection == projection && !result.primaryUploaded -> state.copy(
                    status = ProjectionStatus.BLOCKED,
                    idempotencyKey = key,
                    remoteId = null,
                    projectionRevisionSeq = previous.projectionRevisionSeq,
                    projectionPayloadFingerprint = previous.projectionPayloadFingerprint,
                    metadataJson = result.metadataJson,
                    lastError = result.primaryPendingReason ?: "projection_incomplete",
                    updatedAt = nowValue,
                )
                state.projection == projection || state.projection in result.alsoUploaded -> {
                    val targetPayloadFingerprint = if (state.projection == projection) {
                        if (projection == IngestionProjection.FITNESS_NUTRITION &&
                            previous.completionContractVersion == 0 && diningOutItems(envelope).isNotEmpty()
                        ) {
                            // Completion switches out of the legacy recovery fingerprint.
                            // Keep the accepted key, but store the current contract's payload hash.
                            projectionPayloadFingerprint(projection, envelope)
                        } else previous.projectionPayloadFingerprint
                    } else {
                        projectionPayloadFingerprint(state.projection, envelope)
                    }
                    val targetRevisionSeq = if (state.projection == projection) {
                        previous.projectionRevisionSeq
                    } else {
                        state.projectionRevisionSeq.coerceAtLeast(1)
                    }
                    state.copy(
                        status = ProjectionStatus.UPLOADED,
                        idempotencyKey = key,
                        remoteId = result.remoteId,
                        projectionRevisionSeq = targetRevisionSeq,
                        projectionPayloadFingerprint = targetPayloadFingerprint,
                        metadataJson = result.metadataJson,
                        acceptedReceiptFactsFingerprint = state.acceptedReceiptFactsFingerprint
                            ?: acceptedReceiptFactsFingerprint(state.projection, envelope),
                        completionContractVersion = currentCompletionContractVersion(state.projection, envelope),
                        lastError = null,
                        updatedAt = nowValue,
                    )
                }
                else -> state
            }
        }
        val responseSession = session.copy(updatedAt = nowValue, projections = targetStates)
        val updatedSession = responseSession.copy(
            reviewStatus = if (result.requiresReview) IngestionReviewStatus.NEEDS_REVIEW
                else reviewStatusAfterExactIdentityRecovery(responseSession, envelope),
        )
        store.save(updatedSession)
        return targetStates.first { it.projection == projection }
    }

    private suspend fun persistBlocked(
        session: IngestionSession,
        projection: IngestionProjection,
        previous: ProjectionState,
        message: String,
        key: String? = previous.idempotencyKey,
        reviewRequired: Boolean = false,
        metadataJson: String? = previous.metadataJson,
    ): ProjectionState {
        val updatedState = previous.copy(
            status = ProjectionStatus.BLOCKED,
            idempotencyKey = key,
            lastError = message,
            metadataJson = metadataJson,
            updatedAt = now(),
        )
        store.save(session.copy(
            reviewStatus = if (reviewRequired) IngestionReviewStatus.NEEDS_REVIEW else session.reviewStatus,
            updatedAt = now(),
            projections = session.projections.replace(updatedState),
        ))
        return updatedState
    }

    private suspend fun persistFailure(
        session: IngestionSession,
        projection: IngestionProjection,
        previous: ProjectionState,
        message: String,
        key: String? = previous.idempotencyKey,
        metadataJson: String? = previous.metadataJson,
    ): ProjectionState {
        val updatedState = previous.copy(
            status = ProjectionStatus.FAILED,
            idempotencyKey = key,
            lastError = message,
            metadataJson = metadataJson,
            updatedAt = now(),
        )
        store.save(session.copy(updatedAt = now(), projections = session.projections.replace(updatedState)))
        return updatedState
    }

    private fun List<ProjectionState>.replace(value: ProjectionState): List<ProjectionState> =
        map { if (it.projection == value.projection) value else it }

    private fun enabledProjections(envelope: YeonsikOcrEnvelope): List<IngestionProjection> =
        CanonicalProjectionPlanner.plan(envelope).eligible.sortedBy(IngestionProjection::wireValue)

    /** Shared planning API used by both Android and Desktop review surfaces. */
    fun planProjections(envelope: YeonsikOcrEnvelope): CanonicalProjectionPlan =
        CanonicalProjectionPlanner.plan(envelope)

    private fun disabledProjections(envelope: YeonsikOcrEnvelope): List<IngestionProjection> =
        IngestionProjection.entries - enabledProjections(envelope).toSet()

    private fun fitnessMealValuesComplete(envelope: YeonsikOcrEnvelope): Boolean =
        envelope.schemaVersion in setOf(YEONSIK_OCR_V2_SCHEMA, YEONSIK_OCR_V3_SCHEMA, YEONSIK_OCR_V5_SCHEMA) &&
            envelope.nutrition.isNotEmpty() &&
            envelope.consumption.isNotEmpty() &&
            envelope.consumption.all(IngestionConsumption::isCompleteForFitnessMeal)

    private fun projectionDependencies(
        projection: IngestionProjection,
        envelope: YeonsikOcrEnvelope,
    ): Set<IngestionProjection> = CanonicalProjectionPlanner.dependenciesFor(projection, envelope)

    private fun requiresPriceTraceIdentity(
        projection: IngestionProjection,
        envelope: YeonsikOcrEnvelope,
    ): Boolean = envelope.receipt != null && projection in setOf(
        IngestionProjection.CASHOS_RECEIPT,
        IngestionProjection.FITNESS_NUTRITION,
        IngestionProjection.FITNESS_MEAL,
    )

    private fun requiresProductCandidateIdentity(
        projection: IngestionProjection,
        envelope: YeonsikOcrEnvelope,
    ): Boolean = projection == IngestionProjection.FITNESS_PRODUCT_NUTRITION_LINK &&
        envelope.receipt == null && envelope.productCandidates.isNotEmpty()

    private fun resolvedIdentity(session: IngestionSession): ProjectionIdentity? {
        val receiptState = session.projections.firstOrNull { it.projection == IngestionProjection.PRICETRACE_RECEIPT }
            ?.takeIf { it.status == ProjectionStatus.UPLOADED }
        val productState = session.projections.firstOrNull { it.projection == IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE }
            ?.takeIf { it.status == ProjectionStatus.UPLOADED }
        val priceTrace = receiptState?.let { state ->
            PriceTraceIdentityJson.tryDecode(state.metadataJson)
                ?: state.remoteId?.takeIf(String::isNotBlank)?.let(::PriceTraceIdentity)
        }
        val products = productState?.let { state -> PriceTraceProductIdentityJson.tryDecode(state.metadataJson) }.orEmpty()
        return ProjectionIdentity(priceTrace = priceTrace, productCandidates = products)
            .takeIf { it.priceTrace != null || it.productCandidates.isNotEmpty() }
    }

    private fun projectionDependencyRank(projection: IngestionProjection): Int = when (projection) {
        IngestionProjection.PRICETRACE_RECEIPT,
        IngestionProjection.PRICETRACE_MERCHANT_CANDIDATE,
        IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE -> 0
        IngestionProjection.PRICETRACE_PRICE_OBSERVATION -> 1
        IngestionProjection.CASHOS_TRANSACTION -> 1
        IngestionProjection.CASHOS_RECEIPT,
        IngestionProjection.FITNESS_NUTRITION -> 2
        IngestionProjection.FITNESS_MEAL -> 3
        IngestionProjection.FITNESS_PRODUCT_NUTRITION_LINK -> 4
    }

    private fun String?.isDependencyRetryable(): Boolean = this == null ||
        startsWith("dependency_pending:") || this == "pricetrace_identity_missing" ||
        this == "pricetrace_product_identity_missing" || this == "fitness_private_purchase_link_not_deployed"
}
