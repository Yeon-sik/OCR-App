package com.yeonsik.ingestion.desktop

import com.pricetrace.receiptocr.pricetrace.ManufacturerProductPublicationDraft
import com.pricetrace.receiptocr.pricetrace.PriceTraceCanonicalOutcome
import com.pricetrace.receiptscanner.publisher.PriceObservationFailureKind

import com.pricetrace.receiptscanner.ingestion.CanonicalProjectionPlanner

import com.pricetrace.receiptscanner.ingestion.CanonicalImportResult
import com.pricetrace.receiptscanner.ingestion.CanonicalIngestionUseCase
import com.pricetrace.receiptscanner.ingestion.IngestionArtifactKeys
import com.pricetrace.receiptscanner.ingestion.IngestionEvidenceGate
import com.pricetrace.receiptscanner.ingestion.IngestionProjection
import com.pricetrace.receiptscanner.ingestion.IngestionSession
import com.pricetrace.receiptscanner.ingestion.IngestionStartResult
import com.pricetrace.receiptscanner.input.InputOrigin
import com.pricetrace.receiptscanner.ingestion.LocalEvidence
import com.pricetrace.receiptscanner.ingestion.ProjectionState
import com.pricetrace.receiptscanner.ingestion.ProjectionStatus
import com.pricetrace.receiptscanner.ingestion.SourceAttachmentType
import com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelope
import com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelopeCodec
import com.pricetrace.receiptscanner.ingestion.VerificationBasis
import com.pricetrace.receiptscanner.ingestion.EvidenceArchiveRequest
import com.pricetrace.receiptscanner.ingestion.EvidenceArchiveResult
import com.pricetrace.receiptscanner.ingestion.EvidenceVerificationEventResult
import com.pricetrace.receiptscanner.ingestion.CanonicalRevisionArchiveRequest
import com.pricetrace.receiptscanner.ingestion.CanonicalRevisionArchiveResult
import com.pricetrace.receiptscanner.ingestion.YeonsikBundle
import com.pricetrace.receiptscanner.ingestion.YeonsikBundleManifestCodec
import com.pricetrace.receiptscanner.ingestion.YeonsikBundleReader
import com.pricetrace.receiptscanner.review.CanonicalReviewController
import com.pricetrace.receiptscanner.review.CanonicalReviewEdit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.time.OffsetDateTime
import java.util.UUID

data class DesktopArtifactState(
    val key: String,
    val label: String,
    val verified: Boolean,
    val evidenceReady: Boolean,
    val evidenceIssues: List<String>,
)

/** Safe, display-only metadata for the Windows Inbox. */
data class DesktopRecentSession(
    val ingestionId: String,
    val title: String,
    val schema: String,
    val updatedAt: String,
    val reviewStatus: com.pricetrace.receiptscanner.ingestion.IngestionReviewStatus,
    val hasError: Boolean,
    val completed: Boolean,
)

data class DesktopUiState(
    val rawJson: String = "",
    val canonicalJson: String = "",
    /** Parsed canonical input for the shared human-readable review model. */
    val envelope: YeonsikOcrEnvelope? = null,
    val schema: String? = null,
    val ingestionId: String? = null,
    val localDocumentId: String? = null,
    val session: IngestionSession? = null,
    val evidence: List<DesktopEvidenceAttachment> = emptyList(),
    val artifacts: List<DesktopArtifactState> = emptyList(),
    val bundleMetadata: DesktopBundleMetadata? = null,
    /** Keeps a rejected bundle visible even when no trusted manifest metadata exists. */
    val bundleValidationStatus: DesktopBundleValidationStatus? = null,
    val reviewEdits: List<CanonicalReviewEdit> = emptyList(),
    val reviewFieldErrors: Map<String, String> = emptyMap(),
    /** Unapplied editor text is not canonical data and must block approval and delivery. */
    val reviewDrafts: Map<String, String> = emptyMap(),
    val draftSaveError: String? = null,
    val draftRestoreNotice: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val busy: Boolean = false,
)

/** Coordinates the explicit Desktop flow while keeping all business rules in :core. */
class DesktopIngestionController(
    private val store: DesktopSessionStore = DesktopSessionStore(),
    private val bundle: DesktopProjectionBundle = DesktopProjectionBundle(),
    private val now: () -> String = { OffsetDateTime.now().toString() },
) {
    private val _state = MutableStateFlow(DesktopUiState())
    val state: StateFlow<DesktopUiState> = _state.asStateFlow()
    fun isProductBrandSearchConfigured()=bundle.priceTraceCanonicalGateway.isBrandSearchConfigured()
    suspend fun searchProductBrands(query: String)=bundle.priceTraceCanonicalGateway.searchBrands(query)
    suspend fun selectProductBrand(draft: com.pricetrace.receiptscanner.ingestion.ProductBrandResolutionDraft) {
        beginBusy()
        try {
            val current=_state.value
            require(current.reviewFieldErrors.isEmpty() && current.reviewDrafts.isEmpty()) { "관측값 수정을 먼저 적용하세요." }
            val session=requireNotNull(current.session)
            val saved=useCase.setProductBrandResolution(session.ingestionId,currentEnvelope(),draft)
            persistRecord(saved,current.rawJson,current.canonicalJson,current.evidence)
            _state.value=current.copy(session=saved,notice="브랜드 연결 선택을 저장했습니다. 제출 시 PriceTrace에 반영됩니다.",error=null)
        } catch(error: Exception) { _state.value=_state.value.copy(error=error.message,notice=null) }
        finally { endBusy() }
    }

    private val useCase = CanonicalIngestionUseCase(
        store = store,
        submitters = bundle.submitters,
        now = now,
    )
    private var structuredReviewController: CanonicalReviewController? = null
    private val reviewDraftsBySession = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()
    internal var draftStore = DesktopReviewDraftStore(store.directory.resolve("drafts"))
    private val draftFingerprints = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val draftSaveErrors = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val draftReadErrors = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun saveDrafts(state: DesktopUiState) {
        val id = state.ingestionId ?: return
        val fingerprint = state.session?.canonicalFingerprint ?: return
        draftFingerprints[id] = fingerprint
        try {
            draftStore.save(id, fingerprint, state.reviewDrafts)
            draftSaveErrors.remove(id)
        } catch (_: Exception) {
            draftSaveErrors[id] = "초안을 저장하지 못했습니다. 저장 공간과 폴더 권한을 확인한 뒤 다시 시도하세요."
        }
        _state.value = _state.value.copy(draftSaveError = draftSaveErrors[id])
    }

    /** Synchronous atomic writes finish before closing; errors keep the window open. */
    fun flushReviewDrafts(): Boolean {
        reviewDraftsBySession.forEach { (id, values) ->
            try {
                draftStore.save(id, draftFingerprints.getValue(id), values)
                draftSaveErrors.remove(id)
            } catch (_: Exception) { draftSaveErrors[id] = "초안 저장에 실패했습니다. 앱을 열어 둔 채 다시 시도하세요." }
        }
        val currentId = _state.value.ingestionId
        _state.value = _state.value.copy(draftSaveError = currentId?.let { draftReadErrors[it] ?: draftSaveErrors[it] }
            ?: draftSaveErrors.values.firstOrNull())
        return draftSaveErrors.isEmpty()
    }

    fun updateReviewDraft(path: String, value: String) {
        val current = _state.value
        if (current.busy) return
        val id = current.ingestionId ?: return
        if (current.draftSaveError != null && !reviewDraftsBySession.containsKey(id)) return
        val original = current.envelope?.let { com.pricetrace.receiptscanner.review.CanonicalFieldRegistry.value(it, path) }.orEmpty()
        val drafts = if (value == original) current.reviewDrafts - path else current.reviewDrafts + (path to value)
        reviewDraftsBySession[id] = drafts
        _state.value = current.copy(reviewDrafts = drafts)
        saveDrafts(_state.value)
    }

    fun discardReviewDraft(path: String) {
        val current = _state.value
        if (current.busy) return
        val id = current.ingestionId ?: return
        if (draftReadErrors.containsKey(id)) return
        val drafts = current.reviewDrafts - path
        reviewDraftsBySession[id] = drafts
        val errors = current.reviewFieldErrors - path
        structuredReviewController = null
        _state.value = current.copy(reviewDrafts = drafts, reviewFieldErrors = errors,
            error = errors.values.distinct().joinToString(", ").takeIf { it.isNotEmpty() })
        saveDrafts(_state.value)
    }

    fun discardAllReviewDrafts() {
        val current = _state.value
        if (current.busy) return
        val id = current.ingestionId ?: return
        if (draftReadErrors.containsKey(id)) return
        reviewDraftsBySession[id] = emptyMap()
        structuredReviewController = null
        _state.value = current.copy(reviewDrafts = emptyMap(), reviewFieldErrors = emptyMap(), error = null, draftRestoreNotice = null)
        saveDrafts(_state.value)
    }

    suspend fun applyAllReviewDrafts() {
        val original = _state.value
        if (original.busy || original.reviewDrafts.isEmpty()) return
        val fields = original.reviewDrafts.filterKeys { !it.endsWith(".option_items.new_option") }
            .mapValues { (_, value) -> value.takeIf { it.isNotBlank() } }
        val mutations = original.reviewDrafts.filterKeys { it.endsWith(".option_items.new_option") }.map { (path, value) ->
            val mutation: (CanonicalReviewController) -> Boolean = { controller ->
                if (path.endsWith(".option_items.new_option")) {
                    controller.mutatePurchaseOptions(
                        path.substringAfter("purchase_records[").substringBefore(']'),
                        path.substringAfter(".line_items[").substringBefore(']'),
                        com.pricetrace.receiptscanner.review.PurchaseOptionListMutation.Add(value),
                    )
                } else controller.updateField(path, value.takeIf { it.isNotBlank() })
            }
            mutation
        }
        if (reviseStructuredReview { it.applyBatch(fields, mutations) }) {
            val current = _state.value
            if (current.ingestionId == original.ingestionId) {
                val remaining = current.reviewDrafts.filter { (path, value) -> original.reviewDrafts[path] != value }
                reviewDraftsBySession[requireNotNull(current.ingestionId)] = remaining
                _state.value = current.copy(reviewDrafts = remaining)
                saveDrafts(_state.value)
            }
        }
    }

    suspend fun applyReviewDraft(path: String, mutation: (CanonicalReviewController) -> Boolean) {
        val original = _state.value
        if (reviseStructuredReview(mutation)) {
            val current = _state.value
            if (current.ingestionId == original.ingestionId && current.reviewDrafts[path] == original.reviewDrafts[path]) {
                discardReviewDraft(path)
            }
        }
    }

    /** Lists recent local work without surfacing canonical JSON in the standard UI. */
    fun recentSessions(limit: Int = 8): List<DesktopRecentSession> = store.recentRecords(limit).map { record ->
        val envelope = runCatching {
            YeonsikOcrEnvelopeCodec.decode(
                value = record.canonicalJson,
                localDocumentId = record.session.localDocumentId,
                preservePersistedVerification = true,
            )
        }.getOrNull()
        val title = envelope?.receipt?.merchant?.name
            ?: envelope?.merchantCandidate?.name
            ?: envelope?.productCandidates?.firstOrNull()?.productName
            ?: envelope?.nutrition?.firstOrNull()?.clientKey
            ?: envelope?.purchaseRecords?.firstOrNull()?.seller
            ?: "복구가 필요한 수집"
        DesktopRecentSession(
            ingestionId = record.session.ingestionId,
            title = title,
            schema = envelope?.schemaVersion ?: "확인 필요",
            updatedAt = record.session.updatedAt,
            reviewStatus = record.session.reviewStatus,
            hasError = record.bundle?.archiveStatus == DesktopEvidenceArchiveStatus.FAILED ||
                record.bundle?.revisionArchiveStatus == DesktopCanonicalRevisionArchiveStatus.FAILED ||
                record.session.projections.any { it.status == ProjectionStatus.FAILED },
            completed = record.session.projections.filter { it.projection in envelope?.let(CanonicalProjectionPlanner::deliveryProjections).orEmpty() }
                .let { projections -> projections.isNotEmpty() && projections.all { it.status == ProjectionStatus.UPLOADED } },
        )
    }

    /** Restores a persisted session at launch without turning an empty Inbox into an error. */
    suspend fun restoreLatestIfAvailable(): Boolean {
        val draftId = runCatching { draftStore.latestSessionId() }.getOrNull()
        val record = draftId?.let(store::loadRecord) ?: store.latestRecord() ?: return false
        beginBusy()
        return try {
            loadRecord(record, "최근 로컬 수집을 불러왔습니다.")
            true
        } catch (error: Exception) {
            _state.value = _state.value.copy(error = error.message ?: error.javaClass.simpleName, notice = null)
            false
        } finally {
            endBusy()
        }
    }

    fun updateRawJson(value: String) {
        if (_state.value.bundleMetadata != null || _state.value.bundleValidationStatus != null) {
            _state.value = _state.value.copy(
                error = "번들의 정본 JSON은 읽기 전용입니다. 별도 수집을 시작하려면 JSON을 여세요.",
                notice = null,
            )
        } else {
            _state.value = _state.value.copy(rawJson = value, envelope = null, error = null)
        }
    }

    /** Source-compatible single-bundle entry point; batch UI uses the phase-aware overload. */
    suspend fun importBundle(path: Path) {
        importBundle(path, onPhase = {})
    }

    suspend fun importBundle(
        path: Path,
        onPhase: (DesktopBundleImportPhase) -> Unit,
    ): DesktopBundleImportResult {
        beginBusy()
        var archiveAfterImport = false
        var duplicateOfIngestionId: String? = null
        onPhase(DesktopBundleImportPhase.IMPORTING)
        try {
            val localDocumentId = newLocalDocumentId()
            val ingestionId = newIngestionId()
            val materializer = store.bundleMaterializer(ingestionId)
            val importedBundle = Files.newInputStream(path).use { input ->
                YeonsikBundleReader.read(input, localDocumentId, materializer)
            }
            val evidence = importedBundle.manifest.evidence.map { item ->
                DesktopEvidenceAttachment(
                    attachmentId = item.sourceFileId,
                    type = item.type,
                    path = materializer.pathFor(item.path),
                )
            }
            val result = useCase.importJson(
                value = importedBundle.canonicalJson,
                localDocumentId = localDocumentId,
                ingestionId = ingestionId,
                evidence = localEvidence(evidence),
                inputOrigin = InputOrigin.EXTERNAL_JSON,
                bundleFingerprint = importedBundle.bundleFingerprint,
            )
            when (result) {
                is CanonicalImportResult.Failure -> error(
                    result.error?.let { "${it.code}: ${it.detail.orEmpty()}" }
                        ?: result.issues.joinToString(", "),
                )
                is CanonicalImportResult.Success -> {
                    if (result.startResult is IngestionStartResult.Duplicate) {
                        materializer.abort()
                        duplicateOfIngestionId = result.session.ingestionId
                        val existing = store.loadRecord(result.session.ingestionId)
                            ?: error("중복 번들 세션의 영속 레코드를 찾을 수 없습니다.")
                        loadRecord(existing, "중복 번들 지문을 확인해 기존의 변경 불가 세션을 불러왔습니다.")
                    } else {
                        val metadata = DesktopBundleMetadata(
                        sourcePath = path.toAbsolutePath().normalize().toString(),
                        canonicalSha256 = importedBundle.manifest.canonicalSha256,
                        manifestJson = importedBundle.manifestJson,
                        validationStatus = DesktopBundleValidationStatus.VALID,
                        archiveStatus = DesktopEvidenceArchiveStatus.NOT_STARTED,
                        )
                        val canonicalJson = YeonsikOcrEnvelopeCodec.encode(result.envelope)
                        structuredReviewController = null
                        persistRecord(result.session, importedBundle.canonicalJson, canonicalJson, evidence, metadata, emptyList())
                        publish(
                            result.session,
                            result.envelope,
                            importedBundle.canonicalJson,
                            canonicalJson,
                            evidence,
                            "번들 검증 및 증거 연결이 완료되었습니다. 보관을 시작합니다.",
                            null,
                            metadata,
                            reviewEdits = emptyList(),
                        )
                        archiveAfterImport = true
                        onPhase(DesktopBundleImportPhase.ARCHIVING)
                    }
                }
            }
        } catch (error: Exception) {
            _state.value = _state.value.copy(
                canonicalJson = "",
                schema = null,
                ingestionId = null,
                localDocumentId = null,
                session = null,
                evidence = emptyList(),
                artifacts = emptyList(),
                error = "번들이 유효하지 않습니다: ${error.message ?: error.javaClass.simpleName}",
                notice = null,
                bundleMetadata = null,
                bundleValidationStatus = DesktopBundleValidationStatus.INVALID,
                reviewEdits = emptyList(),
                reviewFieldErrors = emptyMap(),
            )
        } finally {
            endBusy()
        }
        if (archiveAfterImport) archiveEvidence()
        return DesktopBundleImportResult(
            state = _state.value,
            duplicateOfIngestionId = duplicateOfIngestionId,
        )
    }

    suspend fun archiveEvidence() {
        beginBusy()
        try {
            val current = _state.value
            val session = current.session ?: error("보관하려면 .yeonsik 번들을 먼저 가져오세요.")
            val metadata = current.bundleMetadata ?: error("보관할 번들이 없습니다.")
            val archiving = metadata.copy(archiveStatus = DesktopEvidenceArchiveStatus.ARCHIVING, archiveError = null)
            persistRecord(session, current.rawJson, current.canonicalJson, current.evidence, archiving)
            _state.value = current.copy(bundleMetadata = archiving, busy = true, error = null)
            val envelope = currentEnvelope()
            val importedBundle = YeonsikBundle(
                manifest = YeonsikBundleManifestCodec.decode(metadata.manifestJson),
                manifestJson = metadata.manifestJson,
                canonicalJson = current.rawJson,
                envelope = envelope,
                manifestSha256 = metadata.manifestSha256,
            )
            val result = bundle.evidenceArchivePort.archive(
                EvidenceArchiveRequest(importedBundle) { sourceFileId ->
                    val attachment = current.evidence.singleOrNull { it.attachmentId == sourceFileId }
                        ?: error("번들 증거를 로컬에서 찾을 수 없습니다: $sourceFileId")
                    Files.newInputStream(attachment.path)
                },
                metadata.archiveCheckpoint,
            )
            val updated = when (result) {
                is EvidenceArchiveResult.Success -> metadata.copy(
                    archiveStatus = DesktopEvidenceArchiveStatus.ARCHIVED,
                    archiveCheckpoint = result.checkpoint,
                    archiveError = null,
                )
                is EvidenceArchiveResult.Failure -> metadata.copy(
                    archiveStatus = DesktopEvidenceArchiveStatus.FAILED,
                    archiveCheckpoint = result.checkpoint,
                    archiveError = result.issue,
                )
            }
            persistRecord(session, current.rawJson, current.canonicalJson, current.evidence, updated)
            publish(
                session, envelope, current.rawJson, current.canonicalJson, current.evidence,
                if (updated.archiveStatus == DesktopEvidenceArchiveStatus.ARCHIVED) "증거 보관이 완료되었습니다."
                else null,
                updated.archiveError,
                updated,
            )
        } catch (error: Exception) {
            val current = _state.value
            val failed = current.bundleMetadata?.copy(
                archiveStatus = DesktopEvidenceArchiveStatus.FAILED,
                archiveError = error.message ?: error.javaClass.simpleName,
            )
            if (failed != null && current.session != null) {
                persistRecord(current.session, current.rawJson, current.canonicalJson, current.evidence, failed)
            }
            _state.value = current.copy(bundleMetadata = failed, error = failed?.archiveError, notice = null)
        } finally {
            endBusy()
        }
    }

    /** Opens a standalone JSON import and always gives it a new ingestion identity. */
    suspend fun importJson(value: String = _state.value.rawJson) = importJsonInternal(value, startNewIngestion = true)

    /** Parses the editor draft in-place; a bundle can never be converted through this path. */
    suspend fun parseJson() = importJsonInternal(_state.value.rawJson, startNewIngestion = false)

    /** Applies one source-faithful structured edit through the shared Core mutation API. */
    suspend fun reviseStructuredReview(
        mutation: (CanonicalReviewController) -> Boolean,
    ): Boolean {
        beginBusy()
        try {
            val current = _state.value
            val envelope = current.envelope ?: error("편집하려면 정본 JSON을 먼저 가져오세요.")
            val session = current.session ?: error("편집할 ingestion session이 없습니다.")
            require(current.bundleMetadata?.pendingRevision == null) {
                "Canonical revision archive failed; retry the preserved revision before making another edit."
            }
            val controller = structuredReviewController
                ?.takeIf { it.state.value.envelope == envelope }
                ?: CanonicalReviewController(envelope, initialEdits = current.reviewEdits, initialFieldErrors = current.reviewFieldErrors, now = now)
            structuredReviewController = controller
            if (!mutation(controller)) {
                _state.value = current.copy(
                    reviewFieldErrors = controller.state.value.fieldErrors,
                    error = controller.state.value.error ?: "구조화 편집을 저장하지 못했습니다.",
                    notice = null,
                )
                return false
            }
            val edited = controller.state.value.envelope
            val editedJson = YeonsikOcrEnvelopeCodec.encodePersisted(edited)
            val newEdits = controller.state.value.edits.drop(current.reviewEdits.size)
            val editedState = current.copy(reviewFieldErrors = controller.state.value.fieldErrors, error = controller.state.value.error)
           if (newEdits.isEmpty()) {
                _state.value = editedState.copy(notice = "변경된 canonical 필드가 없습니다.")
               return true
           }
            val bundleMetadata = current.bundleMetadata
            if (bundleMetadata != null) {
                if (bundleMetadata.archiveStatus != DesktopEvidenceArchiveStatus.ARCHIVED) {
                    structuredReviewController = null
                    _state.value = current.copy(
                        error = "Evidence archive가 완료된 뒤에만 정본 revision을 저장할 수 있습니다.",
                        notice = "Archive / Retry를 먼저 완료하세요.",
                    )
                    return false
                }
                val artifactId = bundleMetadata.archiveCheckpoint.canonicalArtifactId
                    if (artifactId == null) {
                    structuredReviewController = null
                    _state.value = current.copy(error = "Evidence canonical artifact id가 없습니다.", notice = null)
                    return false
                }
                val revisionSeq = bundleMetadata.archiveCheckpoint.latestRevisionSeq + 1L
                val request = CanonicalRevisionArchiveRequest(
                    canonicalArtifactId = artifactId,
                    revisionSeq = revisionSeq,
                    parentRevisionId = bundleMetadata.archiveCheckpoint.latestRevisionId,
                    canonicalSha256 = sha256(editedJson),
                    canonicalJson = editedJson,
                    schemaVersion = edited.schemaVersion,
                    mode = edited.mode.wireValue,
                    validationStatus = "valid",
                    validationIssues = emptyList(),
                    edits = newEdits,
                )
                archiveAndMaterializeRevision(editedState, request, edited, controller.state.value.edits)
                return _state.value.canonicalJson == editedJson && _state.value.bundleMetadata?.pendingRevision == null
            }
            when (val result = useCase.reviseCanonicalDraft(session.ingestionId, edited)) {
                is IngestionStartResult.Failure -> {
                    _state.value = current.copy(error = result.issues.joinToString(", "), notice = null)
                }
                is IngestionStartResult.Success -> publishStructuredRevision(editedState, result.session, edited, null, controller.state.value.edits)
                is IngestionStartResult.Duplicate -> publishStructuredRevision(editedState, result.session, edited, null, controller.state.value.edits)
            }
            return _state.value.canonicalJson == editedJson
        } catch (error: Exception) {
            _state.value = _state.value.copy(error = error.message ?: error.javaClass.simpleName, notice = null)
            return false
        } finally {
            endBusy()
        }
    }

    /** Retries the exact failed revision snapshot; it never asks the user to retype the edit. */
    suspend fun retryCanonicalRevision() {
        beginBusy()
        try {
            val current = _state.value
            val metadata = requireNotNull(current.bundleMetadata) {
                "Canonical revisions are only archived for bundles."
            }
            val request = requireNotNull(metadata.pendingRevision) {
                "There is no pending canonical revision to retry."
            }
            val artifactId = requireNotNull(metadata.archiveCheckpoint.canonicalArtifactId) {
                "Evidence canonical artifact id is missing."
            }
            require(request.canonicalArtifactId == artifactId) { "Pending revision belongs to a different artifact." }
            require(request.canonicalSha256 == sha256(request.canonicalJson)) {
                "Pending revision hash does not match its canonical JSON."
            }
            val localDocumentId = requireNotNull(current.localDocumentId) { "Local document id is missing." }
            val edited = YeonsikOcrEnvelopeCodec.decode(
                value = request.canonicalJson,
                localDocumentId = localDocumentId,
                preservePersistedVerification = true,
            )
            require(edited.schemaVersion == request.schemaVersion) { "Pending revision schema does not match." }
            require(edited.mode.wireValue == request.mode) { "Pending revision mode does not match." }
            archiveAndMaterializeRevision(
                previous = current,
                request = request,
                edited = edited,
                allEdits = current.reviewEdits + request.edits,
            )
        } catch (error: Exception) {
            _state.value = _state.value.copy(error = error.message ?: error.javaClass.simpleName, notice = null)
        } finally {
            endBusy()
        }
    }

    private suspend fun archiveAndMaterializeRevision(
        previous: DesktopUiState,
        request: CanonicalRevisionArchiveRequest,
        edited: YeonsikOcrEnvelope,
        allEdits: List<CanonicalReviewEdit>,
    ) {
        val session = requireNotNull(previous.session) { "Ingestion session is missing." }
        val metadata = requireNotNull(previous.bundleMetadata)
        val archiving = metadata.copy(
            revisionArchiveStatus = DesktopCanonicalRevisionArchiveStatus.ARCHIVING,
            revisionArchiveError = null,
            pendingRevision = request,
        )
        _state.value = previous.copy(
            bundleMetadata = archiving,
            error = null,
            notice = "정본 revision을 Evidence에 보관하는 중입니다.",
        )
        persistRecord(session, previous.rawJson, previous.canonicalJson, previous.evidence, archiving, previous.reviewEdits)
        val archive = runCatching {
            bundle.evidenceArchivePort.archiveCanonicalRevision(request)
        }.getOrElse { error ->
            CanonicalRevisionArchiveResult.Failure(error.message ?: error.javaClass.simpleName, revisionSeq = request.revisionSeq)
        }
        if (archive is CanonicalRevisionArchiveResult.Failure) {
            structuredReviewController = null
            val failed = previous.copy(
                bundleMetadata = archiving.copy(
                    revisionArchiveStatus = DesktopCanonicalRevisionArchiveStatus.FAILED,
                    revisionArchiveError = archive.issue,
                    pendingRevision = request,
                ),
                error = "Canonical revision archive 실패: ${archive.issue}",
                notice = "수정 snapshot은 보존되었습니다. Revision / Retry로 다시 시도하세요.",
            )
            _state.value = failed
            persistRecord(session, previous.rawJson, previous.canonicalJson, previous.evidence, failed.bundleMetadata, previous.reviewEdits)
            return
        }
        val success = archive as? CanonicalRevisionArchiveResult.Success
            ?: error("Evidence returned an unknown canonical revision result.")
        require(success.revisionSeq == request.revisionSeq) { "Evidence returned a different canonical revision sequence." }
        val archived = metadata.copy(
            revisionArchiveStatus = DesktopCanonicalRevisionArchiveStatus.ARCHIVED,
            revisionArchiveError = null,
            pendingRevision = null,
            archiveCheckpoint = metadata.archiveCheckpoint.copy(
                latestRevisionId = success.revisionId,
                latestRevisionSeq = success.revisionSeq,
            ),
        )
        try {
            when (val result = useCase.reviseCanonicalDraft(session.ingestionId, edited)) {
                is IngestionStartResult.Failure -> {
                    val failed = previous.copy(
                        bundleMetadata = archived.copy(
                            revisionArchiveStatus = DesktopCanonicalRevisionArchiveStatus.FAILED,
                            revisionArchiveError = result.issues.joinToString(", "),
                            pendingRevision = request,
                        ),
                        error = result.issues.joinToString(", "),
                        notice = "Revision은 보관되었지만 local materialization이 실패했습니다. Retry로 재개하세요.",
                    )
                    _state.value = failed
                    persistRecord(session, previous.rawJson, previous.canonicalJson, previous.evidence, failed.bundleMetadata, previous.reviewEdits)
                }
                is IngestionStartResult.Success -> publishStructuredRevision(previous, result.session, edited, archived, allEdits)
                is IngestionStartResult.Duplicate -> publishStructuredRevision(previous, result.session, edited, archived, allEdits)
            }
        } catch (error: Exception) {
            val failed = previous.copy(
                bundleMetadata = archived.copy(
                    revisionArchiveStatus = DesktopCanonicalRevisionArchiveStatus.FAILED,
                    revisionArchiveError = error.message ?: error.javaClass.simpleName,
                    pendingRevision = request,
                ),
                error = error.message ?: error.javaClass.simpleName,
                notice = "Revision은 보관되었지만 local materialization이 실패했습니다. Retry로 재개하세요.",
            )
            _state.value = failed
            persistRecord(session, previous.rawJson, previous.canonicalJson, previous.evidence, failed.bundleMetadata, previous.reviewEdits)
        }
    }

    private fun publishStructuredRevision(
        previous: DesktopUiState,
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
        bundleMetadata: DesktopBundleMetadata?,
        reviewEdits: List<CanonicalReviewEdit>,
    ) {
        val canonicalJson = YeonsikOcrEnvelopeCodec.encodePersisted(envelope)
        val rawJson = if (previous.bundleMetadata == null) canonicalJson else previous.rawJson
       persistRecord(session, rawJson, canonicalJson, previous.evidence, bundleMetadata, reviewEdits)
       publish(
            session = session,
            envelope = envelope,
            rawJson = rawJson,
            canonicalJson = canonicalJson,
            evidence = previous.evidence,
            notice = "구조화 편집을 저장했습니다. 이전 검증 상태는 무효화되어 다시 확정해야 합니다.",
            error = previous.reviewFieldErrors.values.distinct().joinToString(", ").takeIf { it.isNotEmpty() },
            bundleMetadata = bundleMetadata,
            reviewEdits = reviewEdits,
            reviewFieldErrors = previous.reviewFieldErrors,
        )
    }

    private suspend fun importJsonInternal(value: String, startNewIngestion: Boolean) {
        beginBusy()
        try {
            val current = _state.value
            val bundleActive = current.bundleMetadata != null || current.bundleValidationStatus != null
            if (!startNewIngestion && bundleActive) {
                _state.value = current.copy(
                    error = "번들의 정본 JSON은 읽기 전용입니다. 별도 수집을 시작하려면 JSON을 여세요.",
                    notice = null,
                )
                return
            }
            if (startNewIngestion) {
                structuredReviewController = null
                _state.value = current.copy(
                    rawJson = value,
                    canonicalJson = "",
                    schema = null,
                    ingestionId = null,
                    localDocumentId = null,
                    session = null,
                    evidence = emptyList(),
                    artifacts = emptyList(),
                    bundleMetadata = null,
                    bundleValidationStatus = null,
                    reviewEdits = emptyList(),
                    reviewFieldErrors = emptyMap(),
                    error = null,
                    notice = null,
                )
            }
            val state = _state.value
            val localDocumentId = if (startNewIngestion) newLocalDocumentId()
            else state.localDocumentId ?: newLocalDocumentId()
            val ingestionId = if (startNewIngestion) newIngestionId()
            else state.ingestionId ?: newIngestionId()
            val result = useCase.importJson(
                value = value,
                localDocumentId = localDocumentId,
                ingestionId = ingestionId,
                evidence = if (startNewIngestion) emptyList() else localEvidence(state.evidence),
                inputOrigin = InputOrigin.EXTERNAL_JSON,
            )
            when (result) {
                is CanonicalImportResult.Failure -> {
                    _state.value = _state.value.copy(
                        rawJson = value,
                        schema = null,
                        error = result.error?.let { "${it.code}: ${it.detail.orEmpty()}" }
                            ?: result.issues.joinToString(", "),
                        notice = null,
                    )
                }
                is CanonicalImportResult.Success -> importCanonical(value, result)
            }
        } catch (error: Exception) {
            _state.value = _state.value.copy(rawJson = value, error = error.message ?: error.javaClass.simpleName, notice = null)
        } finally {
            endBusy()
        }
    }

    suspend fun attachEvidence(
        paths: List<Path>,
        type: SourceAttachmentType,
        pageId: String? = null,
    ) {
        beginBusy()
        try {
            val current = _state.value
            val session = current.session ?: error("증거를 추가하려면 JSON을 먼저 가져오세요.")
            val envelope = currentEnvelope()
            val isV4Purchase = envelope.schemaVersion in setOf(com.pricetrace.receiptscanner.ingestion.YEONSIK_OCR_V4_SCHEMA, com.pricetrace.receiptscanner.ingestion.YEONSIK_OCR_V5_SCHEMA)
            val v4SourceIds = if (isV4Purchase) {
                envelope.source.sourceFiles.filter { it.type == type }.map { it.id }
            } else {
                emptyList()
            }
            val usedIds = current.evidence.map { it.attachmentId }.toMutableSet()
            if (isV4Purchase) {
                require(v4SourceIds.isNotEmpty()) {
                    "구매 원본 파일이 ${DesktopUiLabels.sourceAttachmentType(type)} 유형으로 선언되지 않았습니다."
                }
                require(paths.size <= v4SourceIds.count { it !in usedIds }) {
                    "구매 원본 유형 ${DesktopUiLabels.sourceAttachmentType(type)}에 증거 파일이 너무 많습니다."
                }
            }
            val added = paths.map { path ->
                val logicalId = if (isV4Purchase) {
                    v4SourceIds.firstOrNull { it !in usedIds }
                        ?: error("${DesktopUiLabels.sourceAttachmentType(type)} 유형에 사용할 수 있는 구매 원본 파일이 없습니다.")
                } else {
                    null
                }
                val copied = store.copyEvidence(session.ingestionId, path, type, pageId, logicalId)
                usedIds += copied.attachmentId
                copied
            }
            val evidence = current.evidence + added
            val localEvidence = evidence.map(::toLocalEvidence)
            val savedSession = session.copy(
                attachments = localEvidence,
                updatedAt = now(),
            )
            store.save(savedSession)
            persistRecord(savedSession, current.rawJson, current.canonicalJson, evidence)
            publish(
                session = savedSession,
                envelope = currentEnvelope(),
                rawJson = current.rawJson,
                canonicalJson = current.canonicalJson,
                evidence = evidence,
                notice = "증거가 추가되었습니다. 검수를 완료해야 합니다.",
                error = null,
            )
        } catch (error: Exception) {
            _state.value = _state.value.copy(error = error.message ?: error.javaClass.simpleName, notice = null)
        } finally {
            endBusy()
        }
    }

    suspend fun verify(
        verificationBasis: VerificationBasis = VerificationBasis.SOURCE_EVIDENCE,
    ) {
        beginBusy()
        try {
            val currentState = _state.value
            require(currentState.draftSaveError == null) { currentState.draftSaveError.orEmpty() }
            require(currentState.reviewDrafts.isEmpty()) { "미적용 수정값을 적용하거나 입력을 취소한 뒤 검수를 확정하세요." }
            require(currentState.reviewFieldErrors.isEmpty()) { "옵션·필드 편집 오류를 해결한 뒤 검수를 확정하세요." }
            val currentSession = currentState.session ?: error("검수하려면 JSON을 먼저 가져오세요.")
            if (currentSession.projections.any {
                com.pricetrace.receiptscanner.ingestion.PriceTraceIdentityJson.hasPendingOcrResolution(it.metadataJson)
            }) {
                val authenticationErrors = bundle.ensureAuthenticated(
                    setOf(IngestionProjection.PRICETRACE_RECEIPT, IngestionProjection.PRICETRACE_PRICE_OBSERVATION, IngestionProjection.FITNESS_NUTRITION),
                    currentEnvelope(),
                )
                require(authenticationErrors.isEmpty()) { authenticationErrors.joinToString(" ") }
            }
            currentState.bundleMetadata?.let { metadata ->
                require(metadata.pendingRevision == null &&
                    (currentState.reviewEdits.isEmpty() ||
                        metadata.revisionArchiveStatus == DesktopCanonicalRevisionArchiveStatus.ARCHIVED)
                ) {
                    "Canonical revision archive를 완료해야 검수할 수 있습니다."
                }
            }
            val confirmation = useCase.confirm(
                ingestionId = currentSession.ingestionId,
                envelope = currentEnvelope(),
                evidence = localEvidence(currentState.evidence),
                inputOrigin = InputOrigin.EXTERNAL_JSON,
                verificationBasis = verificationBasis,
                requireArchivedEvidence = currentState.bundleMetadata != null,
                evidenceArchiveComplete = currentState.bundleMetadata?.archiveStatus == DesktopEvidenceArchiveStatus.ARCHIVED,
            )
            val latest = when (val result = confirmation.result) {
                is IngestionStartResult.Success -> result.session
                is IngestionStartResult.Duplicate -> result.session
                is IngestionStartResult.Failure -> {
                    val saved = store.get(currentSession.ingestionId) ?: currentSession
                    val canonicalJson = YeonsikOcrEnvelopeCodec.encodePersisted(confirmation.envelope)
                    persistRecord(saved, currentState.rawJson, canonicalJson, currentState.evidence)
                    publish(
                        session = saved,
                        envelope = confirmation.envelope,
                        rawJson = currentState.rawJson,
                        canonicalJson = canonicalJson,
                        evidence = currentState.evidence,
                        notice = null,
                        error = "검수가 차단되었습니다: ${result.issues.joinToString(", ")}",
                    )
                    return
                }
            }
            val canonicalJson = YeonsikOcrEnvelopeCodec.encodePersisted(confirmation.envelope)
            var bundleMetadata = currentState.bundleMetadata
            if (bundleMetadata != null) {
                val artifactId = bundleMetadata.archiveCheckpoint.canonicalArtifactId
                    ?: error("증거 보관에 정본 자료 ID가 없습니다.")
                when (val event = bundle.evidenceArchivePort.recordVerification(
                    artifactId,
                    verificationBasis,
                    "verified",
                    emptyList(),
                )) {
                    EvidenceVerificationEventResult.Success -> {
                        bundleMetadata = bundleMetadata.copy(verificationEventRecorded = true)
                    }
                    is EvidenceVerificationEventResult.Failure -> {
                        bundleMetadata = bundleMetadata.copy(
                            verificationEventRecorded = false,
                            archiveError = event.issue,
                        )
                    }
                }
            }
            persistRecord(latest, currentState.rawJson, canonicalJson, currentState.evidence, bundleMetadata)
            publish(
                session = latest,
                envelope = confirmation.envelope,
                rawJson = currentState.rawJson,
                canonicalJson = canonicalJson,
                evidence = currentState.evidence,
                notice = if (latest.verifiedCanonicalFingerprint != null &&
                    (bundleMetadata == null || bundleMetadata.verificationEventRecorded)
                ) {
                    "검수가 완료되었습니다. 전송할 수 있습니다."
                } else {
                    "검수 이벤트가 보관되지 않아 전송이 차단되었습니다."
                },
                error = bundleMetadata?.archiveError,
                bundleMetadata = bundleMetadata,
            )
        } catch (error: Exception) {
            _state.value = _state.value.copy(error = error.message ?: error.javaClass.simpleName, notice = null)
        } finally {
            endBusy()
        }
    }

    suspend fun submit(
        selectedProjections: Set<IngestionProjection> = emptySet(),
        publication: ManufacturerProductPublicationDraft? = null,
    ) {
        beginBusy()
        var publicationNotice: String? = null
        var publicationError: String? = null
        try {
            val currentState = _state.value
            require(currentState.draftSaveError == null) { currentState.draftSaveError.orEmpty() }
            require(currentState.reviewFieldErrors.isEmpty()) { "옵션·필드 편집 오류를 해결한 뒤 전송하세요." }
            require(currentState.reviewDrafts.isEmpty()) { "미적용 수정값을 적용하거나 입력을 취소한 뒤 전송하세요." }
            require(currentState.bundleValidationStatus != DesktopBundleValidationStatus.INVALID) { "번들이 유효하지 않습니다." }
            val session = currentState.session ?: error("전송하려면 JSON을 먼저 가져오세요.")
            val envelope = currentEnvelope()
            require(!com.pricetrace.receiptscanner.review.LinkedProductReview.hasConflicts(envelope)) {
                "상품 정보의 서로 다른 값을 먼저 확인하세요."
            }
            currentState.bundleMetadata?.let { metadata ->
                require(metadata.validationStatus == DesktopBundleValidationStatus.VALID) { "번들이 유효하지 않습니다." }
                require(metadata.archiveStatus == DesktopEvidenceArchiveStatus.ARCHIVED) {
                    "보관 / 재시도를 완료해야 전송할 수 있습니다."
                }
                require(metadata.verificationEventRecorded) { "전송 전에 검수 이벤트를 보관해야 합니다." }
                if (currentState.reviewEdits.isNotEmpty() || metadata.pendingRevision != null) {
                    require(metadata.revisionArchiveStatus == DesktopCanonicalRevisionArchiveStatus.ARCHIVED) {
                        "Canonical revision archive를 완료해야 전송할 수 있습니다."
                    }
                    require(metadata.pendingRevision == null) {
                        "실패한 canonical revision archive를 먼저 재시도해야 전송할 수 있습니다."
                    }
                }
            }
            if (session.verifiedCanonicalFingerprint != session.canonicalFingerprint) {
                error("전송하려면 검수한 자료를 먼저 검수 완료 처리하세요.")
            }
            val plan = useCase.plan(envelope)
            val selected = if (selectedProjections.isEmpty() && publication == null) {
                CanonicalProjectionPlanner.deliveryProjections(envelope)
            } else {
                selectedProjections.intersect(plan.eligible)
            }
            if (publication != null) {
                require(envelope.productCandidates.any {
                    it.clientKey == publication.productClientKey && it.candidateType == "retail_product"
                }) { "공개할 검수 상품을 다시 선택하세요." }
                publication.validationMessage()?.let { error(it) }
                publicationError = bundle.ensureAuthenticated(setOf(IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE))
                    .firstOrNull()
                if (publicationError == null) {
                    when (val result = bundle.priceTraceCanonicalGateway.publishManufacturerProduct(publication)) {
                        is PriceTraceCanonicalOutcome.Success -> publicationNotice = "PriceTrace 공용 상품 등록을 확인했습니다."
                        is PriceTraceCanonicalOutcome.Failure -> publicationError = when (result.kind) {
                            PriceObservationFailureKind.AUTHENTICATION, PriceObservationFailureKind.NOT_CONFIGURED ->
                                "공용 상품 등록에는 PriceTrace 관리자 계정이 필요합니다."
                            PriceObservationFailureKind.IDEMPOTENCY_MISMATCH ->
                                "같은 제조사 SKU에 다른 규격이 등록되어 있습니다. 공식 상품 정보를 다시 확인하세요."
                            PriceObservationFailureKind.CONTRACT ->
                                "공개 등록에 실패했습니다. 제조사 URL과 SKU·규격을 확인하세요."
                            else -> "공개 등록 결과를 확인하지 못했습니다. 같은 정보로 다시 시도하세요."
                        }
                    }
                }
            }
            if (selected.isEmpty() && publication == null) error("전송할 수 있는 대상이 선택되지 않았습니다.")
            if (selected.isEmpty() || selected.all { projection ->
                    session.projections.any { it.projection == projection && it.status == ProjectionStatus.UPLOADED }
                }
            ) {
                _state.value = currentState.copy(
                    notice = publicationNotice ?: "선택한 대상은 모두 전송 완료되었습니다.".takeIf { selected.isNotEmpty() },
                    error = publicationError,
                )
                return
            }
            val authenticationTargets = selected + selected.flatMap { plan.dependencies[it].orEmpty() }
            val authenticationErrors = bundle.ensureAuthenticated(authenticationTargets, envelope)
            if (authenticationErrors.isNotEmpty()) {
                _state.value = currentState.copy(
                    error = (listOfNotNull(publicationError) + authenticationErrors).distinct().joinToString(" "),
                    notice = publicationNotice,
                )
                return
            }
            val projections = useCase.submitSelected(session.ingestionId, envelope, selected)
            val latest = requireNotNull(store.get(session.ingestionId))
            persistRecord(latest, currentState.rawJson, currentState.canonicalJson, currentState.evidence)
            publish(
                session = latest,
                envelope = envelope,
                rawJson = currentState.rawJson,
                canonicalJson = currentState.canonicalJson,
                evidence = currentState.evidence,
                notice = listOfNotNull(publicationNotice, "전송 작업이 끝났습니다: ${projectionSummary(projections)}").joinToString(" "),
                error = publicationError,
            )
        } catch (error: Exception) {
            _state.value = _state.value.copy(
                error = listOfNotNull(publicationError, error.message ?: error.javaClass.simpleName).joinToString(" "),
                notice = publicationNotice,
            )
        } finally {
            endBusy()
        }
    }

    suspend fun retry(selectedProjections: Set<IngestionProjection> = emptySet()) = submit(selectedProjections)

    suspend fun selectOwnerRestaurant(selection: com.pricetrace.receiptscanner.ingestion.PurchaseNutritionIdentity.OwnerRestaurantSelection) {
        beginBusy()
        try {
            val current = _state.value
            require(current.reviewFieldErrors.isEmpty()) { "필드 수정을 완료한 후 식당을 선택하세요." }
            val session = requireNotNull(current.session)
            val result = useCase.selectOwnerPurchaseRestaurant(session.ingestionId, currentEnvelope(), selection)
            val latest = store.get(session.ingestionId) ?: session
            persistRecord(latest, current.rawJson, current.canonicalJson, current.evidence)
            _state.value = current.copy(session = latest,
                notice = if (result is com.pricetrace.receiptscanner.ingestion.ProjectionSubmission.Success) "선택한 내 식당에 구매 기록을 연결했습니다." else null,
                error = (result as? com.pricetrace.receiptscanner.ingestion.ProjectionSubmission.Failure)?.message)
        } catch (error: Exception) {
            _state.value = _state.value.copy(error = error.message ?: error.javaClass.simpleName, notice = null)
        } finally { endBusy() }
    }

    suspend fun reviewSavedIdentity(command: com.pricetrace.receiptscanner.ingestion.SavedIdentityCommand) {
        beginBusy()
        try {
            val current = _state.value
            require(current.reviewFieldErrors.isEmpty()) { "필드 수정을 완료한 후 연결하세요." }
            val session = requireNotNull(current.session)
            val result = useCase.reviewSavedIdentity(session.ingestionId,currentEnvelope(),command)
            val latest = store.get(session.ingestionId) ?: session
            persistRecord(latest,current.rawJson,current.canonicalJson,current.evidence)
            _state.value = current.copy(session = latest,notice = if (result is com.pricetrace.receiptscanner.ingestion.ProjectionSubmission.Success) "연결 정보를 갱신했습니다." else null,
                error = (result as? com.pricetrace.receiptscanner.ingestion.ProjectionSubmission.Failure)?.message)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) { _state.value = _state.value.copy(error = error.message ?: error.javaClass.simpleName,notice = null) }
        finally { endBusy() }
    }

    suspend fun reviewPurchaseIdentity(command: com.pricetrace.receiptscanner.ingestion.PurchaseIdentityCommand) {
        beginBusy()
        try {
            val current = _state.value
            require(current.reviewFieldErrors.isEmpty()) { "필드 수정을 완료한 후 연결하세요." }
            val session = requireNotNull(current.session)
            val result = useCase.reviewPurchaseIdentity(session.ingestionId,currentEnvelope(),command)
            val latest = store.get(session.ingestionId) ?: session
            persistRecord(latest,current.rawJson,current.canonicalJson,current.evidence)
            _state.value = current.copy(session = latest,notice = if (result is com.pricetrace.receiptscanner.ingestion.ProjectionSubmission.Success) "${command.entity.label} 연결 상태를 저장했습니다." else null,
                error = (result as? com.pricetrace.receiptscanner.ingestion.ProjectionSubmission.Failure)?.message)
        } catch (error: Exception) { _state.value = _state.value.copy(error = error.message ?: error.javaClass.simpleName,notice = null) }
        finally { endBusy() }
    }

    suspend fun loadLatest() {
        beginBusy()
        try {
            val record = store.latestRecord() ?: error("저장된 데스크톱 수집 세션이 없습니다.")
            loadRecord(record, "최신 로컬 세션을 불러왔습니다. 재시도할 수 있습니다.")
        } catch (error: Exception) {
            _state.value = _state.value.copy(error = error.message ?: error.javaClass.simpleName, notice = null)
        } finally {
            endBusy()
        }
    }

    suspend fun load(ingestionId: String) {
        beginBusy()
        try {
            val record = store.loadRecord(ingestionId) ?: error("저장된 수집을 찾을 수 없습니다: $ingestionId")
            loadRecord(record, "로컬 수집 세션을 불러왔습니다.")
        } catch (error: Exception) {
            _state.value = _state.value.copy(error = error.message ?: error.javaClass.simpleName, notice = null)
        } finally {
            endBusy()
        }
    }

    private suspend fun importCanonical(
        rawJson: String,
        result: CanonicalImportResult.Success,
    ) {
        val currentState = _state.value
        val envelope = result.envelope
        val evidence = currentState.evidence

        if (result.startResult is IngestionStartResult.Duplicate) {
            val existing = store.loadRecord(result.session.ingestionId)
            if (existing != null && existing.canonicalJson.isNotBlank()) {
                loadRecord(existing, "중복 지문을 확인해 기존 로컬 세션을 불러왔습니다.")
            } else {
                val canonicalJson = YeonsikOcrEnvelopeCodec.encode(envelope)
                val session = useCase.prepareExistingSession(result.session.ingestionId, envelope)
                    ?: error("중복 수집 세션을 복구하지 못했습니다.")
                persistRecord(session, rawJson, canonicalJson, evidence)
                publish(session, envelope, rawJson, canonicalJson, evidence, "중복 지문을 확인했습니다.", null)
            }
            return
        }

        val session = result.session
        val canonicalJson = YeonsikOcrEnvelopeCodec.encode(envelope)
        val startResult = result.startResult
        val notice = when (startResult) {
            is IngestionStartResult.Failure ->
                "파싱 후 저장했지만 검수가 차단되었습니다: ${startResult.issues.joinToString(", ")}."
            is IngestionStartResult.Success ->
                "파싱 및 검증이 완료되었습니다. JSON을 검토하고 증거를 추가한 뒤 검수 완료 처리하세요."
            else -> "파싱 및 검증이 완료되었습니다."
        }
        persistRecord(session, rawJson, canonicalJson, evidence)
        publish(session, envelope, rawJson, canonicalJson, evidence, notice, null)
    }

    private fun currentEnvelope(): YeonsikOcrEnvelope = _state.value.schema?.let {
        _state.value.canonicalJson.takeIf(String::isNotBlank)?.let { canonical ->
            YeonsikOcrEnvelopeCodec.decode(
                value = canonical,
                localDocumentId = _state.value.localDocumentId ?: error("로컬 문서 ID가 없습니다."),
                preservePersistedVerification = true,
            )
        }
    } ?: error("파싱된 정본 자료가 없습니다.")

    private suspend fun loadRecord(savedRecord: DesktopSessionRecord, notice: String) {
        val record = removeInheritedBundleEdits(savedRecord)
        structuredReviewController = null
        require(record.canonicalJson.isNotBlank()) { "저장된 세션에 정본 JSON이 없습니다." }
        val envelope = YeonsikOcrEnvelopeCodec.decode(
            value = record.canonicalJson,
            localDocumentId = record.session.localDocumentId,
            preservePersistedVerification = true,
        )
        val recoveryNeeded = record.session.projections.any {
            (it.projection == IngestionProjection.FITNESS_NUTRITION && it.completionContractVersion == 0 &&
                it.metadataJson != null && envelope.nutrition.any { item ->
                    item is com.pricetrace.receiptscanner.ingestion.IngestionNutrition.RestaurantEstimate ||
                        item is com.pricetrace.receiptscanner.ingestion.IngestionNutrition.RestaurantMenuEstimate
                }) || com.pricetrace.receiptscanner.ingestion.PriceTraceIdentityJson.hasPendingOcrResolution(it.metadataJson)
        }
        if (recoveryNeeded) {
            bundle.ensureAuthenticated(setOf(if (envelope.receipt != null) {
                IngestionProjection.PRICETRACE_RECEIPT
            } else IngestionProjection.PRICETRACE_PRICE_OBSERVATION), envelope)
        }
        val session = useCase.prepareExistingSession(record.session.ingestionId, envelope, restoredSnapshot = true)
            ?: error("저장된 수집 세션을 복구하지 못했습니다.")
        if (session != record.session || record != savedRecord) {
            store.saveRecord(record.copy(session = session))
        }
        publish(
            session = session,
            envelope = envelope,
            rawJson = record.rawJson.ifBlank { record.canonicalJson },
            canonicalJson = record.canonicalJson,
            evidence = record.evidence,
            notice = notice,
            error = null,
            bundleMetadata = record.bundle,
            reviewEdits = record.reviewEdits,
        )
    }

    private fun persistRecord(
        session: IngestionSession,
        rawJson: String,
        canonicalJson: String,
        evidence: List<DesktopEvidenceAttachment>,
        bundleMetadata: DesktopBundleMetadata? = _state.value.bundleMetadata,
        reviewEdits: List<CanonicalReviewEdit> = _state.value.takeIf { it.ingestionId == session.ingestionId }?.reviewEdits.orEmpty(),
    ) {
        store.saveRecord(
            DesktopSessionRecord(
                session = session.copy(attachments = evidence.map(::toLocalEvidence)),
                rawJson = rawJson,
                canonicalJson = canonicalJson,
                evidence = evidence,
                bundle = bundleMetadata,
                reviewEdits = reviewEdits,
            ),
        )
    }

    private fun publish(
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
        rawJson: String,
        canonicalJson: String,
        evidence: List<DesktopEvidenceAttachment>,
        notice: String?,
        error: String?,
        bundleMetadata: DesktopBundleMetadata? = _state.value.bundleMetadata,
        reviewEdits: List<CanonicalReviewEdit> = _state.value.takeIf { it.ingestionId == session.ingestionId }?.reviewEdits.orEmpty(),
        reviewFieldErrors: Map<String, String> = emptyMap(),
    ) {
        var draftRestoreNotice = _state.value.takeIf { it.ingestionId == session.ingestionId }?.draftRestoreNotice
        var draftReadError: String? = null
        if (!reviewDraftsBySession.containsKey(session.ingestionId)) {
            try {
                val saved = draftStore.load(session.ingestionId)
                draftReadErrors.remove(session.ingestionId)
                reviewDraftsBySession[session.ingestionId] = saved?.values.orEmpty()
                draftFingerprints[session.ingestionId] = saved?.fingerprint ?: session.canonicalFingerprint
                if (!saved?.values.isNullOrEmpty()) draftRestoreNotice =
                    if (saved.fingerprint == session.canonicalFingerprint) "저장된 초안 ${saved.values.size}개를 복원했습니다. 확인 후 모두 적용하세요."
                    else "저장된 자료가 변경되었습니다. 복원한 초안을 원본과 대조한 뒤 적용하거나 취소하세요."
            } catch (_: Exception) {
                draftReadError = "저장된 초안을 읽지 못했습니다. 초안 파일을 보존했습니다. 복구 후 다시 여세요."
                draftReadErrors[session.ingestionId] = draftReadError
            }
        }
        _state.value = DesktopUiState(
            rawJson = rawJson,
            canonicalJson = canonicalJson,
            envelope = envelope,
            schema = envelope.schemaVersion,
            ingestionId = session.ingestionId,
            localDocumentId = session.localDocumentId,
            session = session,
            evidence = evidence,
            artifacts = artifactStates(envelope, session, localEvidence(evidence)),
            bundleMetadata = bundleMetadata,
            bundleValidationStatus = bundleMetadata?.validationStatus,
            reviewEdits = reviewEdits,
            reviewFieldErrors = reviewFieldErrors,
            reviewDrafts = reviewDraftsBySession[session.ingestionId].orEmpty(),
            draftSaveError = draftReadError ?: draftSaveErrors[session.ingestionId],
            draftRestoreNotice = draftRestoreNotice,
            error = error,
            notice = notice,
            busy = true,
        )
    }

    private fun artifactStates(
        envelope: YeonsikOcrEnvelope,
        session: IngestionSession,
        evidence: List<LocalEvidence>,
    ): List<DesktopArtifactState> = buildList {
        fun addArtifact(key: String, label: String) {
            val basis = envelope.review.verificationBasis
            val gate = IngestionEvidenceGate.evaluate(
                envelope = envelope,
                evidence = evidence,
                inputOrigin = InputOrigin.EXTERNAL_JSON,
                artifactKeys = setOf(key),
                verificationBasis = basis,
                explicitUserConfirmation = basis == VerificationBasis.MANUAL_CANONICAL_REVIEW,
            )
            add(
                DesktopArtifactState(
                    key = key,
                    label = label,
                    verified = session.verifiedArtifactFingerprints.containsKey(key),
                    evidenceReady = gate.isAllowed,
                    evidenceIssues = gate.blockingIssues,
                ),
            )
        }
        if (envelope.receipt != null) addArtifact(IngestionArtifactKeys.RECEIPT, "영수증")
        if (envelope.merchantCandidate != null && envelope.receipt == null) {
            addArtifact(IngestionArtifactKeys.MERCHANT_CANDIDATE, "상점 후보")
        }
        envelope.priceObservations.forEach {
            addArtifact(IngestionArtifactKeys.priceObservation(it.clientKey), "가격 관측: ${it.clientKey}")
        }
        envelope.nutrition.forEach { addArtifact(IngestionArtifactKeys.nutrition(it.clientKey), "영양 정보: ${it.clientKey}") }
        envelope.consumption.forEach { addArtifact(IngestionArtifactKeys.consumption(it.clientKey), "섭취 기록: ${it.clientKey}") }
        envelope.productCandidates.forEach {
            addArtifact(IngestionArtifactKeys.productCandidate(it.clientKey), "상품: ${it.clientKey}")
        }
        envelope.purchaseRecords.forEach {
            addArtifact(IngestionArtifactKeys.purchaseRecord(it.clientKey), "구매: ${it.platform}")
        }
    }

    private fun localEvidence(evidence: List<DesktopEvidenceAttachment>): List<LocalEvidence> = evidence.map(::toLocalEvidence)

    private fun toLocalEvidence(evidence: DesktopEvidenceAttachment): LocalEvidence = LocalEvidence(
        attachmentId = evidence.attachmentId,
        type = evidence.type,
        fileReadable = Files.isRegularFile(evidence.path) && Files.isReadable(evidence.path),
        pageId = evidence.pageId,
    )

    private fun projectionSummary(projections: List<ProjectionState>): String = projections
        .filterNot { it.status == ProjectionStatus.DISABLED }
        .joinToString(", ") { state ->
            val base = "${DesktopUiLabels.projection(state.projection)}=${DesktopUiLabels.projectionStatus(state.status)}"
            if (state.projection != IngestionProjection.PRICETRACE_PRICE_OBSERVATION) {
                base
            } else {
                val metadata = state.metadataJson?.let {
                    runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull()
                }
                val sourceSaved = (metadata?.get("sourceSaved") as? JsonPrimitive)
                    ?.contentOrNull ?: "unknown"
                val observationCreated = (metadata?.get("observationCreated") as? JsonPrimitive)
                    ?.contentOrNull ?: "unknown"
                val sourceSavedLabel = booleanMetadataLabel(sourceSaved)
                val observationCreatedLabel = booleanMetadataLabel(observationCreated)
                "$base (원본 저장: $sourceSavedLabel, 관측 생성: $observationCreatedLabel)"
            }
        }

    private fun booleanMetadataLabel(value: String): String = when (value.lowercase()) {
        "true" -> "예"
        "false" -> "아니오"
        else -> "알 수 없음"
    }

    private fun sha256(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun failWithSession(message: String) {
        _state.value = _state.value.copy(error = message, notice = null)
    }

    private fun beginBusy() {
        _state.value = _state.value.copy(busy = true, error = null)
    }

    private fun endBusy() {
        _state.value = _state.value.copy(busy = false)
    }

    private fun newIngestionId(): String = "desktop-${UUID.randomUUID()}"
    private fun newLocalDocumentId(): String = "desktop-document-${UUID.randomUUID()}"
}
