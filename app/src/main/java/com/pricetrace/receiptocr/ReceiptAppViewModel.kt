package com.pricetrace.receiptocr

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.content.Intent
import android.content.IntentSender
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.pricetrace.receiptocr.fitness.NutritionAuthOutcome
import com.pricetrace.receiptocr.fitness.NutritionGatewayFailure
import com.pricetrace.receiptocr.fitness.CanonicalNutritionPayloadFactory
import com.pricetrace.receiptocr.fitness.NutritionCanonicalImportOutcome
import com.pricetrace.receiptocr.gemini.ReceiptCorrectionEvidenceCropper
import com.pricetrace.receiptocr.gemini.NutritionCorrectionEvidenceCropper
import com.pricetrace.receiptocr.pricetrace.CashOsAuthOutcome
import com.pricetrace.receiptocr.pricetrace.CashOsLedgerCandidate
import com.pricetrace.receiptscanner.publisher.CashOsReceiptSubmitItem
import com.pricetrace.receiptscanner.publisher.CashOsReceiptSubmitPayload
import com.pricetrace.receiptscanner.publisher.CashOsReceiptSubmitResult
import com.pricetrace.receiptocr.pricetrace.PriceObservationReadOutcome
import com.pricetrace.receiptocr.pricetrace.PriceTraceAuthOutcome
import com.pricetrace.receiptscanner.capture.CaptureOutcome
import com.pricetrace.receiptscanner.capture.ScannerLaunchPreparation
import com.pricetrace.receiptscanner.correction.ReceiptCorrectionCandidate
import com.pricetrace.receiptscanner.correction.ReceiptCorrectionFailureReason
import com.pricetrace.receiptscanner.correction.ReceiptCorrectionOutcome
import com.pricetrace.receiptscanner.correction.ReceiptCorrectionPolicy
import com.pricetrace.receiptscanner.correction.ReceiptCorrectionProvider
import com.pricetrace.receiptscanner.correction.ReceiptCorrectionRequestFactory
import com.pricetrace.receiptscanner.correction.ReceiptEvidenceAssessment
import com.pricetrace.receiptscanner.domain.BusinessKind
import com.pricetrace.receiptscanner.domain.FoodServiceRole
import com.pricetrace.receiptscanner.domain.ReceiptLineType
import com.pricetrace.receiptscanner.domain.ReceiptPage
import com.pricetrace.receiptscanner.domain.ReceiptReviewProgress
import com.pricetrace.receiptscanner.domain.ReceiptValidationResult
import com.pricetrace.receiptscanner.domain.ReceiptValidator
import com.pricetrace.receiptscanner.domain.ReconciliationDiagnosis
import com.pricetrace.receiptscanner.domain.ReconciliationDiagnostics
import com.pricetrace.receiptscanner.domain.ReconciliationSuggestion
import com.pricetrace.receiptscanner.domain.ReviewAccuracyCalculator
import com.pricetrace.receiptscanner.domain.ReviewAccuracySummary
import com.pricetrace.receiptscanner.domain.ReviewedReceiptSample
import com.pricetrace.receiptscanner.domain.ReceiptV2
import com.pricetrace.receiptscanner.domain.requireLocalDocumentId
import com.pricetrace.receiptscanner.importer.CanonicalDraft
import com.pricetrace.receiptscanner.importer.ExternalJsonImportErrorCode
import com.pricetrace.receiptscanner.importer.ExternalJsonImportOutcome
import com.pricetrace.receiptscanner.importer.ExternalJsonImporter
import com.pricetrace.receiptscanner.ingestion.IngestionNutrition
import com.pricetrace.receiptscanner.ingestion.IngestionConsumption
import com.pricetrace.receiptscanner.ingestion.ConsumptionVerificationStatus
import com.pricetrace.receiptscanner.ingestion.CONSUMPTION_AMOUNT_STATUSES
import com.pricetrace.receiptscanner.ingestion.IngestionProjection
import com.pricetrace.receiptscanner.ingestion.VerificationBasis
import com.pricetrace.receiptscanner.ingestion.ProductCandidate
import com.pricetrace.receiptscanner.ingestion.PurchaseKind
import com.pricetrace.receiptscanner.ingestion.IngestionOrchestrator
import com.pricetrace.receiptscanner.ingestion.IngestionReviewStatus
import com.pricetrace.receiptscanner.ingestion.IngestionArtifactKeys
import com.pricetrace.receiptscanner.ingestion.IngestionEvidenceGate
import com.pricetrace.receiptscanner.ingestion.IngestionSession
import com.pricetrace.receiptscanner.ingestion.IngestionStartResult
import com.pricetrace.receiptscanner.ingestion.MerchantCandidate
import com.pricetrace.receiptscanner.ingestion.ProjectionState
import com.pricetrace.receiptscanner.ingestion.ProjectionStatus
import com.pricetrace.receiptscanner.ingestion.LocalEvidence
import com.pricetrace.receiptscanner.ingestion.SourceAttachment
import com.pricetrace.receiptscanner.ingestion.SourceAttachmentType
import com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelope
import com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelopeCodec
import com.pricetrace.receiptscanner.ingestion.YEONSIK_OCR_V2_SCHEMA
import com.pricetrace.receiptscanner.ingestion.YEONSIK_OCR_V4_SCHEMA
import com.pricetrace.receiptscanner.input.InputOrigin
import com.pricetrace.receiptscanner.domain.StableIds
import com.pricetrace.receiptscanner.domain.TranscriptionStatus
import com.pricetrace.receiptscanner.domain.purchaseLocalTime
import com.pricetrace.receiptscanner.domain.parserVersion
import com.pricetrace.receiptscanner.domain.toReceiptV2
import com.pricetrace.receiptscanner.domain.withParserVersion
import com.pricetrace.receiptscanner.export.OcrDebugJson
import com.pricetrace.receiptscanner.export.ReceiptV2Json
import com.pricetrace.receiptscanner.export.ReviewAccuracyReportJson
import com.pricetrace.receiptscanner.ocr.MlKitDocumentOcrEngine
import com.pricetrace.receiptscanner.ocr.OcrDocument
import com.pricetrace.receiptscanner.ocr.OcrInputPage
import com.pricetrace.receiptscanner.ocr.OcrOutcome
import com.pricetrace.receiptscanner.nutrition.NutritionDraftStatus
import com.pricetrace.receiptscanner.nutrition.NutritionCorrectionCandidate
import com.pricetrace.receiptscanner.nutrition.NutritionCorrectionFailureReason
import com.pricetrace.receiptscanner.nutrition.NutritionCorrectionOutcome
import com.pricetrace.receiptscanner.nutrition.NutritionCorrectionPolicy
import com.pricetrace.receiptscanner.nutrition.NutritionCorrectionRequestFactory
import com.pricetrace.receiptscanner.nutrition.NutritionEvidenceAssessment
import com.pricetrace.receiptscanner.nutrition.NutritionField
import com.pricetrace.receiptscanner.nutrition.NutritionLabelDraft
import com.pricetrace.receiptscanner.nutrition.NutritionLabelJson
import com.pricetrace.receiptscanner.nutrition.NutritionLabelValidator
import com.pricetrace.receiptscanner.nutrition.NutritionUnit
import com.pricetrace.receiptscanner.publisher.PriceObservationAppliedAction
import com.pricetrace.receiptscanner.publisher.PriceObservationFailureKind
import com.pricetrace.receiptscanner.publisher.PriceObservationProduct
import com.pricetrace.receiptscanner.publisher.PriceObservationSource
import com.pricetrace.receiptscanner.publisher.RestaurantReceiptSubmitItem
import com.pricetrace.receiptscanner.publisher.RestaurantReceiptSubmitPayload
import com.pricetrace.receiptscanner.publisher.RestaurantReceiptSubmitResult
import com.pricetrace.receiptscanner.preflight.ReceiptAiReviewStatus
import com.pricetrace.receiptscanner.preflight.ReceiptPreflightDecision
import com.pricetrace.receiptscanner.preflight.ReceiptPreflightEvaluator
import com.pricetrace.receiptscanner.preflight.ReceiptPreflightRoute
import com.pricetrace.receiptscanner.review.ReceiptReviewController
import com.pricetrace.receiptscanner.review.LinkedProductReview
import com.pricetrace.receiptscanner.review.ProductFactField
import com.pricetrace.receiptscanner.review.CanonicalReviewController
import com.pricetrace.receiptscanner.review.toFieldCorrection
import com.pricetrace.receiptscanner.storage.PriceObservationQueueEntry
import com.pricetrace.receiptscanner.storage.PriceObservationQueueStatus
import com.pricetrace.receiptscanner.storage.ReceiptSession
import com.pricetrace.receiptscanner.storage.SessionInputMetadata
import com.pricetrace.receiptscanner.workflow.OcrWorkflowType
import com.pricetrace.receiptscanner.verification.VerifiedDraftGate
import com.pricetrace.receiptscanner.verification.VerifiedDraftGateFailure
import com.pricetrace.receiptscanner.verification.VerifiedDraftGateResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

private class VerifiedDraftGateBlockedException(message: String) : IllegalStateException(message)

private fun Long.toIntExact(label: String): Int = Math.toIntExact(this).also {
    require(it >= 0) { "$label must be non-negative" }
}

enum class AppScreen {
    SESSION_LIST,
    API_SETTINGS,
    IMAGE_CONFIRM,
    IMPORT_PREVIEW,
    CANONICAL_JSON_VALIDATOR,
    MERCHANT_REVIEW,
    PRODUCT_CANDIDATE_REVIEW,
    OCR_PROGRESS,
    FIELD_REVIEW,
    ITEM_REVIEW,
    AI_CORRECTION,
    RECONCILIATION,
    JSON_PREVIEW,
    PRICE_OBSERVATION_SUBMIT,
    RESTAURANT_RECEIPT_SUBMIT,
    NUTRITION_REVIEW,
    CONSUMPTION_REVIEW,
    EVALUATION,
}

data class ReceiptAppUiState(
    val screen: AppScreen = AppScreen.SESSION_LIST,
    val selectedWorkflow: OcrWorkflowType = OcrWorkflowType.PRICE_TRACE_RECEIPT,
    val inputOrigin: InputOrigin = InputOrigin.ANDROID_OCR,
    val isCanonicalIngestion: Boolean = false,
    val canonicalNutritionCount: Int = 0,
    val canonicalNutritionArtifacts: List<IngestionNutrition> = emptyList(),
    val canonicalNutritionVerifiedCount: Int = 0,
    val canonicalNutritionVerifiedKeys: Set<String> = emptySet(),
    val canonicalNutritionReviewKey: String? = null,
    val canonicalConsumptionArtifacts: List<IngestionConsumption> = emptyList(),
    val canonicalConsumptionVerifiedCount: Int = 0,
    val isConsumptionVerifying: Boolean = false,
    val merchantCandidate: MerchantCandidate? = null,
    val merchantCandidateVerified: Boolean = false,
    val isSubmittingMerchantCandidate: Boolean = false,
    val merchantCandidateId: String? = null,
    val merchantCandidateLastError: String? = null,
    val productCandidates: List<ProductCandidate> = emptyList(),
    val productBrandResolutionDrafts: List<com.pricetrace.receiptscanner.ingestion.ProductBrandResolutionDraft> = emptyList(),
    val productBrandResolutionMetadata: String? = null,
    val productCandidateVerifiedKeys: Set<String> = emptySet(),
    val isSubmittingProductCandidates: Boolean = false,
    val productCandidateId: String? = null,
    val productCandidateLastError: String? = null,
    val isProductReviewEditing: Boolean = false,
    val productReviewFieldErrors: Map<String, String> = emptyMap(),
    val productReviewCanUndo: Boolean = false,
    val productReviewCanRedo: Boolean = false,
    val isPreparingScanner: Boolean = false,
    val isImportingPages: Boolean = false,
    val isProcessingOcr: Boolean = false,
    val isRequestingAiCorrections: Boolean = false,
    val isExporting: Boolean = false,
    val isNutritionSigningIn: Boolean = false,
    val isNutritionPublishing: Boolean = false,
    val isPriceTraceSigningIn: Boolean = false,
    val isCashOsSigningIn: Boolean = false,
    val isEvidenceSigningIn: Boolean = false,
    val message: String? = null,
    val possibleDuplicatePageIds: List<String> = emptyList(),
    val currentDocumentId: String? = null,
    val receipt: ReceiptV2? = null,
    val ocrDocument: OcrDocument? = null,
    val validation: ReceiptValidationResult? = null,
    val progress: ReceiptReviewProgress? = null,
    val diagnosis: ReconciliationDiagnosis? = null,
    val correctionProvider: ReceiptCorrectionProvider? = null,
    val aiCorrectionCandidates: List<ReceiptCorrectionCandidate> = emptyList(),
    val rejectedAiCorrectionCount: Int = 0,
    val isAiPreflight: Boolean = false,
    val aiReviewStatus: ReceiptAiReviewStatus = ReceiptAiReviewStatus.NOT_REQUESTED,
    val aiEvidenceAssessment: ReceiptEvidenceAssessment? = null,
    val aiImageEvidenceCoverageComplete: Boolean = false,
    val preflightDecision: ReceiptPreflightDecision? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val showOnlyAttentionItems: Boolean = false,
    /**
     * Rows the filter was opened with. Correcting a row clears its attention flag immediately, so a live
     * set would make the row disappear under the reviewer's cursor mid-edit.
     */
    val attentionFilterIds: List<String> = emptyList(),
    val reconciliationReason: String? = null,
    val includeRawTextInShare: Boolean = false,
    val jsonPreview: String? = null,
    val importPreview: com.pricetrace.receiptscanner.importer.ExternalJsonImportResult? = null,
    val reviewedAt: String? = null,
    val accuracySummary: ReviewAccuracySummary? = null,
    val isBuildingAccuracyReport: Boolean = false,
    val nutritionDraft: NutritionLabelDraft? = null,
    val nutritionAiProvider: ReceiptCorrectionProvider? = null,
    val nutritionAiCandidates: List<NutritionCorrectionCandidate> = emptyList(),
    val nutritionAiRejectedCount: Int = 0,
    val isRequestingNutritionAiCorrections: Boolean = false,
    val nutritionAiAssessment: NutritionEvidenceAssessment? = null,
    val nutritionValidationErrors: List<String> = emptyList(),
    val nutritionSupabaseUrl: String = "",
    val isNutritionPublishableKeyConfigured: Boolean = false,
    val nutritionSignedInEmail: String? = null,
    val priceTraceSupabaseUrl: String = "",
    val isPriceTracePublishableKeyConfigured: Boolean = false,
    val priceTraceSignedInEmail: String? = null,
    val cashOsSupabaseUrl: String = "",
    val isCashOsPublishableKeyConfigured: Boolean = false,
    val cashOsSignedInEmail: String? = null,
    val evidenceSupabaseUrl: String = "",
    val isEvidencePublishableKeyConfigured: Boolean = false,
    val evidenceSignedInEmail: String? = null,
    val priceObservationSources: List<PriceObservationSource> = emptyList(),
    val priceObservationProducts: List<PriceObservationProduct> = emptyList(),
    val priceObservationQuery: String = "",
    val priceObservationSelectedStoreId: String? = null,
    val priceObservationSelectedCatalogProductId: String? = null,
    val priceObservationSelectedLineItemId: String? = null,
    val priceObservationObservedOn: String = "",
    val priceObservationUnitPriceKrw: String = "",
    val priceObservationQueueId: String? = null,
    val priceObservationQueueStatus: PriceObservationQueueStatus? = null,
    val priceObservationAppliedAction: PriceObservationAppliedAction? = null,
    val priceObservationLastError: String? = null,
    val isLoadingPriceObservationSources: Boolean = false,
    val isLoadingPriceObservationProducts: Boolean = false,
    val isSubmittingPriceObservation: Boolean = false,
    val isSubmittingRestaurantReceipt: Boolean = false,
    val isSubmittingCanonicalPriceTrace: Boolean = false,
    val isSubmittingCanonicalAllReady: Boolean = false,
    val canonicalPriceTraceReceiptId: String? = null,
    val canonicalPriceTraceLastError: String? = null,
    val restaurantReceiptId: String? = null,
    val restaurantReceiptReplayed: Boolean? = null,
    val restaurantReceiptItemCount: Int? = null,
    val restaurantReceiptLastError: String? = null,
    val isSubmittingCashOsReceipt: Boolean = false,
    val cashOsLedgerEntryId: String? = null,
    val cashOsLedgerCandidates: List<CashOsLedgerCandidate> = emptyList(),
    val isLoadingCashOsLedgerCandidates: Boolean = false,
    val cashOsReceiptId: String? = null,
    val cashOsReceiptReplayed: Boolean? = null,
    val cashOsReceiptItemCount: Int? = null,
    val cashOsAccountResolution: String? = null,
    val cashOsAccountCandidateIds: List<String> = emptyList(),
    val cashOsReceiptLastError: String? = null,
)

sealed interface ReceiptUiEvent {
    data class ShareJson(val storageKey: String) : ReceiptUiEvent
    data class ShareAccuracyReport(val storageKey: String) : ReceiptUiEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReceiptAppViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application) {
    private val container = (application as ReceiptOcrApplication).container
    private val repository = container.sessionRepository
    private val captureProvider = container.captureProvider
    private val fileStore = container.fileStore
    private val ocrEngine = container.createOcrEngine()
    private val parser = container.parser
    private val nutritionParser = container.nutritionParser
    private val exportService = container.exportService
    private val publisher = container.publisher
    private val priceObservationQueue = container.priceObservationQueue
    private val priceObservationGateway = container.priceObservationGateway
    private val priceObservationProcessor = container.priceObservationProcessor
    private val geminiApiKeyStore = container.geminiApiKeyStore
    private val correctionSuggester = container.correctionSuggester
    private val nutritionCorrectionSuggester = container.nutritionCorrectionSuggester
    private val nutritionSupabaseStore = container.nutritionSupabaseStore
    private val nutritionGateway = container.nutritionGateway
    private val externalJsonImporter = ExternalJsonImporter()
    private val ingestionOrchestrator = container.ingestionOrchestrator
    private val ingestionSessionStore = container.ingestionSessionStore
    private val canonicalJsonValidator = AndroidCanonicalJsonValidator(
        container.canonicalIngestionUseCase,
        container.evidenceArchivePort,
        container.bundleDirectory,
        bundleStateStore = container.bundleStateStore,
    )
    private val canonicalBundleBatchCoordinator = AndroidBundleBatchCoordinator(
        validator = canonicalJsonValidator,
        openInput = { input ->
            Uri.parse(input.sourceUri).let { uri ->
                getApplication<Application>().contentResolver.openInputStream(uri)
                    ?: error("Bundle 파일을 열 수 없습니다: ${input.sourceName}")
            }
        },
    )

    private val mutableUiState = MutableStateFlow(ReceiptAppUiState())
    val uiState: StateFlow<ReceiptAppUiState> = mutableUiState.asStateFlow()
    private val mutableCanonicalJsonValidatorState = MutableStateFlow(AndroidCanonicalJsonValidatorState())
    val canonicalJsonValidatorState: StateFlow<AndroidCanonicalJsonValidatorState> =
        mutableCanonicalJsonValidatorState.asStateFlow()
    private val mutableCanonicalBundleBatchState = MutableStateFlow(AndroidBundleBatchState())
    val canonicalBundleBatchState: StateFlow<AndroidBundleBatchState> = mutableCanonicalBundleBatchState.asStateFlow()
    private val mutableEvents = MutableSharedFlow<ReceiptUiEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<ReceiptUiEvent> = mutableEvents.asSharedFlow()

    val sessions: StateFlow<List<ReceiptSession>> = repository.observeSessions().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    private val selectedDocumentId = MutableStateFlow<String?>(null)
    val selectedPages: StateFlow<List<ReceiptPage>> = selectedDocumentId
        .flatMapLatest { documentId ->
            if (documentId == null) flowOf(emptyList()) else repository.observePages(documentId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val persistenceMutex = Mutex()
    private val canonicalRevisionMutex = Mutex()
    private val persistedEditIds = mutableSetOf<String>()
    private var productReviewState: AndroidCanonicalJsonValidatorState? = null
    private var reviewController: ReceiptReviewController? = null
    private var preflightPages: List<ReceiptPage> = emptyList()
    private var nutritionPersistenceJob: Job? = null
    private var consumptionPersistenceJob: Job? = null
    private var pendingDocumentId: String?
        get() = savedStateHandle[PENDING_DOCUMENT_ID]
        set(value) { savedStateHandle[PENDING_DOCUMENT_ID] = value }
    private var pendingSessionWasNew: Boolean
        get() = savedStateHandle[PENDING_SESSION_WAS_NEW] ?: false
        set(value) { savedStateHandle[PENDING_SESSION_WAS_NEW] = value }

    init {
        refreshNutritionConnectionState()
        refreshPriceTraceConnectionState()
        refreshCashOsConnectionState()
        refreshEvidenceConnectionState()
        autoSignInFromBuildEnvironment()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val restored = canonicalJsonValidator.restoreBundleState()
                if (restored != null) {
                    mutableCanonicalJsonValidatorState.value = restored
                    mutableUiState.value = mutableUiState.value.copy(
                        screen = AppScreen.CANONICAL_JSON_VALIDATOR,
                        message = null,
                    )
                }
                restoreCanonicalBundleBatchItems()
            } catch (error: Exception) {
                mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(
                    error = "저장된 bundle을 복구하지 못했습니다: ${error.message ?: error.javaClass.simpleName}",
                    notice = null,
                )
            }
        }
    }

    private fun autoSignInFromBuildEnvironment() {
        val config = nutritionSupabaseStore.read()
        if (
            config.isSignedIn ||
            BuildConfig.DEFAULT_NUTRITION_EMAIL.isBlank() ||
            BuildConfig.DEFAULT_NUTRITION_PASSWORD.isBlank()
        ) return
        signInNutrition(
            email = BuildConfig.DEFAULT_NUTRITION_EMAIL,
            password = BuildConfig.DEFAULT_NUTRITION_PASSWORD,
        )
    }

    fun prepareScanner(
        activity: Activity,
        onReady: (IntentSender) -> Unit,
        appendToCurrent: Boolean = false,
    ) {
        val state = mutableUiState.value
        if (state.isPreparingScanner || state.isImportingPages || state.isProcessingOcr) return
        viewModelScope.launch {
            mutableUiState.value = state.copy(isPreparingScanner = true, message = null)
            val existingDocumentId = state.currentDocumentId.takeIf { appendToCurrent }
            val documentId = existingDocumentId ?: StableIds.newOcrDocumentId().also {
                repository.createSession(it, state.selectedWorkflow)
            }
            pendingDocumentId = documentId
            pendingSessionWasNew = existingDocumentId == null
            selectedDocumentId.value = documentId

            when (val preparation = captureProvider.prepareLaunch(activity)) {
                is ScannerLaunchPreparation.Ready -> {
                    mutableUiState.value = mutableUiState.value.copy(
                        isPreparingScanner = false,
                        currentDocumentId = documentId,
                    )
                    onReady(preparation.intentSender)
                }
                is ScannerLaunchPreparation.Failure -> {
                    cleanEmptyPendingSessionIfNeeded()
                    mutableUiState.value = if (existingDocumentId != null) {
                        state.copy(
                            screen = AppScreen.IMAGE_CONFIRM,
                            isPreparingScanner = false,
                            message = captureFailureMessage(preparation.reason.wireValue),
                        )
                    } else {
                        homeState(
                            workflow = state.selectedWorkflow,
                            message = captureFailureMessage(preparation.reason.wireValue),
                        )
                    }
                    clearPendingCapture()
                }
            }
        }
    }

    fun consumeScannerResult(resultCode: Int, data: Intent?) {
        val documentId = pendingDocumentId ?: return
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(
                isImportingPages = true,
                message = null,
            )
            when (val outcome = captureProvider.handleActivityResult(documentId, resultCode, data)) {
                is CaptureOutcome.Success -> {
                    val session = repository.getSession(documentId)
                    syncIngestionEvidence(documentId)
                    val workflow = session?.workflowType ?: mutableUiState.value.selectedWorkflow
                    selectedDocumentId.value = documentId
                    mutableUiState.value = homeState(
                        workflow = workflow,
                        inputOrigin = session?.inputOrigin ?: mutableUiState.value.inputOrigin,
                        screen = AppScreen.IMAGE_CONFIRM,
                        currentDocumentId = documentId,
                        message = "${outcome.pages.size}개 페이지를 앱 전용 저장소에 보존했습니다.",
                        possibleDuplicatePageIds = outcome.possibleDuplicatePageIds,
                    )
                }
                is CaptureOutcome.Failure -> {
                    cleanEmptyPendingSessionIfNeeded()
                    mutableUiState.value = if (pendingSessionWasNew) {
                        homeState(
                            workflow = mutableUiState.value.selectedWorkflow,
                            message = captureFailureMessage(outcome.reason.wireValue),
                        )
                    } else {
                        mutableUiState.value.copy(
                            screen = AppScreen.IMAGE_CONFIRM,
                            isImportingPages = false,
                            message = captureFailureMessage(outcome.reason.wireValue),
                        )
                    }
                }
            }
            clearPendingCapture()
        }
    }

    fun consumeSelectedImages(
        uris: List<Uri>,
        appendToCurrent: Boolean = false,
    ) {
        if (uris.isEmpty()) return
        val state = mutableUiState.value
        if (state.isPreparingScanner || state.isImportingPages || state.isProcessingOcr) return
        viewModelScope.launch {
            mutableUiState.value = state.copy(
                isImportingPages = true,
                message = null,
            )
            val existingDocumentId = state.currentDocumentId.takeIf { appendToCurrent }
            var documentId: String? = existingDocumentId
            try {
                val resolvedDocumentId = existingDocumentId ?: StableIds.newOcrDocumentId().also { newId ->
                    repository.createSession(newId, state.selectedWorkflow)
                }
                documentId = resolvedDocumentId
                when (val outcome = captureProvider.importImageUris(resolvedDocumentId, uris)) {
                    is CaptureOutcome.Success -> {
                        val session = repository.getSession(resolvedDocumentId)
                        syncIngestionEvidence(resolvedDocumentId)
                        val workflow = session?.workflowType ?: state.selectedWorkflow
                        selectedDocumentId.value = resolvedDocumentId
                        mutableUiState.value = homeState(
                            workflow = workflow,
                            inputOrigin = session?.inputOrigin ?: state.inputOrigin,
                            screen = AppScreen.IMAGE_CONFIRM,
                            currentDocumentId = resolvedDocumentId,
                            message = "${outcome.pages.size}개 기존 이미지를 앱 전용 저장소에 보존했습니다.",
                            possibleDuplicatePageIds = outcome.possibleDuplicatePageIds,
                        )
                    }
                    is CaptureOutcome.Failure -> {
                        if (existingDocumentId == null) {
                            repository.deleteSession(resolvedDocumentId)
                            selectedDocumentId.value = null
                            mutableUiState.value = homeState(
                                workflow = state.selectedWorkflow,
                                message = captureFailureMessage(outcome.reason.wireValue, outcome.detail),
                            )
                        } else {
                            mutableUiState.value = mutableUiState.value.copy(
                                screen = AppScreen.IMAGE_CONFIRM,
                                isImportingPages = false,
                                message = captureFailureMessage(outcome.reason.wireValue, outcome.detail),
                            )
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (existingDocumentId == null && documentId != null) {
                    runCatching { repository.deleteSession(documentId) }
                    selectedDocumentId.value = null
                }
                mutableUiState.value = if (existingDocumentId == null) {
                    homeState(
                        workflow = state.selectedWorkflow,
                        message = "선택한 이미지 저장에 실패했습니다. 다시 시도하세요.",
                    )
                } else {
                    mutableUiState.value.copy(
                        screen = AppScreen.IMAGE_CONFIRM,
                        isImportingPages = false,
                        message = "선택한 이미지 저장에 실패했습니다. 기존 세션은 보존했습니다.",
                    )
                }
            }
        }
    }
    fun importExternalJson(uri: Uri) {
        val state = mutableUiState.value
        if (state.isPreparingScanner || state.isImportingPages || state.isProcessingOcr) return
        viewModelScope.launch {
            mutableUiState.value = state.copy(message = null)
            val text = try {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                    input.readBytes().toString(Charsets.UTF_8)
                } ?: throw IllegalStateException("empty_stream")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.value = state.copy(message = "JSON 파일을 읽지 못했습니다. 다시 선택하세요.")
                return@launch
            }
            val localDocumentId = StableIds.newOcrDocumentId()
            when (val outcome = externalJsonImporter.import(text, localDocumentId)) {
                is ExternalJsonImportOutcome.Failure -> mutableUiState.value = state.copy(
                    message = externalImportFailureMessage(outcome.error.code),
                )
                is ExternalJsonImportOutcome.Success -> persistExternalImport(outcome.result, state)
            }
        }
    }

    fun showCanonicalJsonValidator() {
        mutableUiState.value = mutableUiState.value.copy(
            screen = AppScreen.CANONICAL_JSON_VALIDATOR,
            message = null,
        )
    }

    fun updateCanonicalJsonValidatorRawJson(value: String) {
        val current = mutableCanonicalJsonValidatorState.value
        if (current.bundle != null || current.bundleValidationStatus != null) {
            mutableCanonicalJsonValidatorState.value = current.copy(
                error = "Bundle canonical JSON은 읽기 전용입니다. JSON 가져오기는 별도 ingestion으로 시작합니다.",
                notice = null,
            )
        } else {
            mutableCanonicalJsonValidatorState.value = current.copy(rawJson = value, error = null)
        }
    }

    fun setCanonicalJsonValidatorBasis(value: VerificationBasis) {
        mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(
            verificationBasis = value,
            error = null,
        )
    }

    fun selectCanonicalJsonProjection(projection: IngestionProjection, selected: Boolean) {
        val current = mutableCanonicalJsonValidatorState.value
        if (projection !in current.plan?.eligible.orEmpty()) return
        val selections = current.selectedProjections.toMutableSet().apply {
            if (selected) add(projection) else remove(projection)
        }
        mutableCanonicalJsonValidatorState.value = current.copy(
            selectedProjections = selections,
            error = null,
        )
    }

    fun importCanonicalJsonValidator(uri: Uri) {
        val current = mutableCanonicalJsonValidatorState.value
        if (current.busy) return
        viewModelScope.launch {
            val text = try {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                    input.readBytes().toString(Charsets.UTF_8)
                } ?: throw IllegalStateException("empty_stream")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableCanonicalJsonValidatorState.value = current.copy(
                    error = "JSON 파일을 읽지 못했습니다: ${error.message ?: "empty_stream"}",
                    notice = null,
                )
                return@launch
            }
            runCanonicalJsonValidator { state ->
                canonicalJsonValidator.importJson(text, state, startNewIngestion = true)
            }
        }
    }

    fun importCanonicalBundle(uri: Uri) = importCanonicalBundles(listOf(uri))

    fun importCanonicalBundles(uris: List<Uri>) {
        val current = mutableCanonicalJsonValidatorState.value
        if (current.busy || uris.isEmpty()) return
        val inputs = uris.mapIndexed { index, uri ->
            val sourceName = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.takeIf(String::isNotBlank)
                ?: "bundle-${index + 1}.yeonsik"
            AndroidBundleBatchInput(
                itemId = "android-batch-${UUID.randomUUID()}",
                sourceName = sourceName,
                sourceUri = uri.toString(),
            )
        }
        mutableCanonicalJsonValidatorState.value = current.copy(busy = true, error = null, notice = null)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = canonicalBundleBatchCoordinator.importBundles(
                    inputs = inputs,
                    previous = current,
                    existing = mutableCanonicalBundleBatchState.value.items,
                    onUpdate = { batch -> mutableCanonicalBundleBatchState.value = batch },
                )
                mutableCanonicalBundleBatchState.value = result.batchState
                mutableCanonicalJsonValidatorState.value = result.state.copy(busy = false)
            } catch (cancelled: CancellationException) {
                mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(busy = false)
                throw cancelled
            } catch (error: Exception) {
                mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(
                    busy = false,
                    error = error.message ?: error.javaClass.simpleName,
                    notice = null,
                )
                mutableCanonicalBundleBatchState.value = mutableCanonicalBundleBatchState.value.copy(busy = false)
            }
        }
    }

    fun openCanonicalBundleItem(itemId: String) {
        val item = mutableCanonicalBundleBatchState.value.items.firstOrNull { it.itemId == itemId } ?: return
        val ingestionId = item.ingestionId ?: return
        loadCanonicalBundleItem(ingestionId)
    }

    fun retryCanonicalBundleItem(itemId: String) {
        val batch = mutableCanonicalBundleBatchState.value
        val item = batch.items.firstOrNull { it.itemId == itemId } ?: return
        if (item.status == AndroidBundleBatchItemStatus.DUPLICATE) return
        val current = mutableCanonicalJsonValidatorState.value
        if (current.busy || batch.busy) return
        if (item.ingestionId == null) {
            val sourceUri = item.sourceUri ?: return
            val source = AndroidBundleBatchInput(item.itemId, item.sourceName, sourceUri)
            mutableCanonicalJsonValidatorState.value = current.copy(busy = true, error = null, notice = null)
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val result = canonicalBundleBatchCoordinator.importBundles(
                        inputs = listOf(source),
                        previous = current,
                        existing = mutableCanonicalBundleBatchState.value.items,
                        onUpdate = { next -> mutableCanonicalBundleBatchState.value = next },
                    )
                    mutableCanonicalBundleBatchState.value = result.batchState
                    mutableCanonicalJsonValidatorState.value = result.state.copy(busy = false)
                } catch (cancelled: CancellationException) {
                    mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(busy = false)
                    throw cancelled
                } catch (error: Exception) {
                    mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(
                        busy = false,
                        error = error.message ?: error.javaClass.simpleName,
                    )
                    mutableCanonicalBundleBatchState.value = mutableCanonicalBundleBatchState.value.copy(busy = false)
                }
            }
            return
        }
        mutableCanonicalJsonValidatorState.value = current.copy(busy = true, error = null, notice = null)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val restored = canonicalJsonValidator.restoreBundleState(item.ingestionId)
                    ?: error("저장된 bundle을 찾을 수 없습니다: ${item.ingestionId}")
                val next = when {
                    restored.bundle?.archiveStatus == AndroidEvidenceArchiveStatus.FAILED -> {
                        mutableCanonicalBundleBatchState.value = batch.withItemStatus(
                            itemId,
                            AndroidBundleBatchItemStatus.ARCHIVING,
                        )
                        canonicalJsonValidator.archiveBundle(restored)
                    }
                    restored.bundle?.pendingRevision != null -> {
                        mutableCanonicalBundleBatchState.value = batch.withItemStatus(
                            itemId,
                            AndroidBundleBatchItemStatus.REVIEW_REQUIRED,
                        )
                        canonicalJsonValidator.retryCanonicalRevision(restored)
                    }
                    restored.session?.let { it.verifiedCanonicalFingerprint == it.canonicalFingerprint } == true -> {
                        mutableCanonicalBundleBatchState.value = batch.withItemStatus(
                            itemId,
                            AndroidBundleBatchItemStatus.SUBMITTING,
                        )
                        canonicalJsonValidator.retry(restored)
                    }
                    else -> restored.copy(error = "검수 완료 또는 보관 실패 상태의 항목만 재시도할 수 있습니다.")
                }
                mutableCanonicalJsonValidatorState.value = next.copy(busy = false)
                updateCanonicalBatchItem(next)
            } catch (cancelled: CancellationException) {
                mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(busy = false)
                throw cancelled
            } catch (error: Exception) {
                mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(
                    busy = false,
                    error = error.message ?: error.javaClass.simpleName,
                    notice = null,
                )
                mutableCanonicalBundleBatchState.value = mutableCanonicalBundleBatchState.value.copy(busy = false)
            }
        }
    }

    fun retryCanonicalBundleArchive() = runCanonicalJsonValidator(canonicalJsonValidator::archiveBundle)

    fun retryCanonicalBundleRevision() = runCanonicalJsonValidator(canonicalJsonValidator::retryCanonicalRevision)

    private fun loadCanonicalBundleItem(ingestionId: String) {
        val current = mutableCanonicalJsonValidatorState.value
        if (current.busy) return
        mutableCanonicalJsonValidatorState.value = current.copy(busy = true, error = null, notice = null)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val restored = canonicalJsonValidator.restoreBundleState(ingestionId)
                    ?: error("저장된 bundle을 찾을 수 없습니다: $ingestionId")
                mutableCanonicalJsonValidatorState.value = restored.copy(busy = false)
                mutableUiState.value = mutableUiState.value.copy(
                    screen = AppScreen.CANONICAL_JSON_VALIDATOR,
                    message = null,
                )
                updateCanonicalBatchItem(restored)
            } catch (cancelled: CancellationException) {
                mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(busy = false)
                throw cancelled
            } catch (error: Exception) {
                mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(
                    busy = false,
                    error = error.message ?: error.javaClass.simpleName,
                    notice = null,
                )
            }
        }
    }

    fun parseCanonicalJsonValidator() =
        runCanonicalJsonValidator { state -> canonicalJsonValidator.importJson(state.rawJson, state) }

    fun confirmCanonicalJsonValidator() =
        runCanonicalJsonValidator(canonicalJsonValidator::confirm)

    fun selectOwnerPurchaseRestaurant(selection: com.pricetrace.receiptscanner.ingestion.PurchaseNutritionIdentity.OwnerRestaurantSelection) =
        runCanonicalJsonValidator { state -> canonicalJsonValidator.selectOwnerRestaurant(state, selection) }

    fun reviewPurchaseIdentity(command: com.pricetrace.receiptscanner.ingestion.PurchaseIdentityCommand) =
        runCanonicalJsonValidator { state -> canonicalJsonValidator.reviewPurchaseIdentity(state,command) }

    fun reviewSavedIdentity(command: com.pricetrace.receiptscanner.ingestion.SavedIdentityCommand) =
        runCanonicalJsonValidator { state -> canonicalJsonValidator.reviewSavedIdentity(state,command) }

    fun submitCanonicalJsonValidator() =
        runCanonicalJsonValidator(canonicalJsonValidator::submit)

    fun retryCanonicalJsonValidator() =
        runCanonicalJsonValidator(canonicalJsonValidator::retry)

    fun updateCanonicalMerchantName(value: String) =
        runCanonicalStructuredEdit { it.updateMerchantName(value) }

    fun resolveCanonicalProductFact(key: String, field: ProductFactField, value: String?) =
        runCanonicalStructuredEdit { it.resolveLinkedProductFact(key, field, value) }

    fun updateProductReviewField(path: String, value: String?) =
        runProductFactEdit { it.updateField(path, value) }

    fun isProductBrandSearchConfigured() = container.priceTraceCanonicalGateway.isBrandSearchConfigured()
    suspend fun searchProductBrands(query: String) = container.priceTraceCanonicalGateway.searchBrands(query)
    fun selectProductBrand(draft: com.pricetrace.receiptscanner.ingestion.ProductBrandResolutionDraft) {
        val canonicalMode=mutableUiState.value.screen==AppScreen.CANONICAL_JSON_VALIDATOR
        val canonicalBefore=mutableCanonicalJsonValidatorState.value
        val documentId=if(canonicalMode) canonicalBefore.localDocumentId else mutableUiState.value.currentDocumentId
        if(documentId==null || mutableUiState.value.isProductReviewEditing || mutableUiState.value.isSubmittingProductCandidates || canonicalBefore.busy) return
        mutableUiState.value=mutableUiState.value.copy(isProductReviewEditing=true)
        viewModelScope.launch {
            try { canonicalRevisionMutex.withLock {
                val envelope=if(canonicalMode) requireNotNull(canonicalBefore.envelope) else requireNotNull(loadIngestionEnvelope(documentId))
                val id=if(canonicalMode) requireNotNull(canonicalBefore.session).ingestionId else ingestionIdFor(documentId)
                val saved=ingestionOrchestrator.setProductBrandResolution(id,envelope,draft)
                if(canonicalMode && mutableCanonicalJsonValidatorState.value.session?.ingestionId==id)
                    mutableCanonicalJsonValidatorState.value=mutableCanonicalJsonValidatorState.value.copy(session=saved,notice="브랜드 연결 선택을 저장했습니다. 제출 시 PriceTrace에 반영됩니다.")
                if(!canonicalMode && mutableUiState.value.currentDocumentId==documentId)
                    mutableUiState.value=mutableUiState.value.copy(productBrandResolutionDrafts=saved.brandResolutionDrafts,productCandidateId=null,productCandidateLastError=null)
            } } catch(cancelled: CancellationException) { throw cancelled }
            catch(error: Exception) { mutableUiState.value=mutableUiState.value.copy(message=error.message ?: "브랜드 연결 저장 실패") }
            finally { mutableUiState.value=mutableUiState.value.copy(isProductReviewEditing=false) }
        }
    }

    fun resolveProductFact(key: String, field: ProductFactField, value: String?) =
        runProductFactEdit { it.resolveLinkedProductFact(key, field, value) }

    fun undoProductReview() = runProductFactEdit { it.undo() }
    fun redoProductReview() = runProductFactEdit { it.redo() }

    private fun runProductFactEdit(mutation: (CanonicalReviewController) -> Boolean) {
        val current = mutableUiState.value
        val documentId = current.currentDocumentId ?: return
        if (!current.isCanonicalIngestion || current.isProductReviewEditing) return
        mutableUiState.value = current.copy(isProductReviewEditing = true)
        viewModelScope.launch {
            try {
                nutritionPersistenceJob?.join()
                canonicalRevisionMutex.withLock {
                    val envelope = loadIngestionEnvelope(documentId) ?: error("검수할 상품 정보를 찾지 못했습니다.")
                    val session = container.ingestionSessionStore.get(ingestionIdFor(documentId))
                    val previous = productReviewState?.takeIf { it.localDocumentId == documentId }
                    val before = if (previous?.envelope == envelope) previous else AndroidCanonicalJsonValidatorState(
                        localDocumentId = documentId, ingestionId = ingestionIdFor(documentId), envelope = envelope,
                        session = session, reviewEdits = previous?.reviewEdits.orEmpty(),
                        canonicalJson = YeonsikOcrEnvelopeCodec.encodePersisted(envelope),
                    )
                    var canUndo = false
                    var canRedo = false
                    val updated = canonicalJsonValidator.reviseStructuredReview(before) { controller ->
                        val applied = mutation(controller)
                        canUndo = controller.state.value.canUndo
                        canRedo = controller.state.value.canRedo
                        applied
                    }
                    if (updated.error == null) {
                        fileStore.writeText(requireNotNull(session).envelopeStorageKey, updated.canonicalJson)
                    }
                    productReviewState = updated
                    val edited = updated.envelope ?: envelope
                    val latestSession = container.ingestionSessionStore.get(ingestionIdFor(documentId))
                    if (mutableUiState.value.currentDocumentId != documentId) return@withLock
                    val selectedKey = mutableUiState.value.canonicalNutritionReviewKey
                    val selectedDraftId = mutableUiState.value.nutritionDraft?.documentId
                    val selectedDraft = edited.nutrition.filterIsInstance<IngestionNutrition.ProductLabel>()
                        .singleOrNull { if (selectedKey != null) it.clientKey == selectedKey else it.draft.documentId == selectedDraftId }?.draft
                    mutableUiState.value = mutableUiState.value.copy(
                        productCandidates = edited.productCandidates,
                        productBrandResolutionDrafts = latestSession?.brandResolutionDrafts.orEmpty(),
                        productCandidateId = null,
                        canonicalNutritionArtifacts = edited.nutrition,
                        nutritionDraft = selectedDraft ?: mutableUiState.value.nutritionDraft,
                        nutritionValidationErrors = selectedDraft?.let { NutritionLabelValidator.validate(it).errors }
                            ?: mutableUiState.value.nutritionValidationErrors,
                        productCandidateVerifiedKeys = edited.productCandidates.filter {
                            IngestionArtifactKeys.productCandidate(it.clientKey) in latestSession?.verifiedArtifactFingerprints.orEmpty()
                        }.map { it.clientKey }.toSet(),
                        canonicalNutritionVerifiedKeys = latestSession?.let { verifiedNutritionKeys(it, edited) }.orEmpty(),
                        canonicalNutritionVerifiedCount = latestSession?.let { verifiedNutritionCount(it, edited) } ?: 0,
                        productReviewFieldErrors = updated.reviewFieldErrors,
                        productReviewCanUndo = canUndo,
                        productReviewCanRedo = canRedo,
                        message = updated.error,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(message = error.message ?: "상품 정보 저장에 실패했습니다.")
            } finally {
                if (mutableUiState.value.currentDocumentId == documentId) {
                    mutableUiState.value = mutableUiState.value.copy(isProductReviewEditing = false)
                }
            }
        }
    }

    fun updateCanonicalField(fieldPath: String, value: String?) =
        runCanonicalStructuredEdit { it.updateField(fieldPath, value) }

    fun mutateCanonicalPurchaseOptions(
        purchaseRecordKey: String,
        purchaseLineKey: String,
        mutation: com.pricetrace.receiptscanner.review.PurchaseOptionListMutation,
    ) = runCanonicalStructuredEdit { it.mutatePurchaseOptions(purchaseRecordKey, purchaseLineKey, mutation) }

    fun updateCanonicalLineDescription(lineId: String, value: String) =
        runCanonicalStructuredEdit { it.updateLineDescription(lineId, value) }

    fun updateCanonicalLineType(lineId: String, value: ReceiptLineType) =
        runCanonicalStructuredEdit { it.updateLineType(lineId, value) }

    fun updateCanonicalFoodServiceRole(lineId: String, value: FoodServiceRole) =
        runCanonicalStructuredEdit { it.updateFoodServiceRole(lineId, value) }

    fun updateCanonicalFoodServiceOptionParent(lineId: String, parentLineId: String?) =
        runCanonicalStructuredEdit { it.updateFoodServiceOptionParent(lineId, parentLineId) }

    fun setCanonicalReviewEvent(lineId: String, checked: Boolean) =
        runCanonicalStructuredEdit { it.setRestaurantReviewEvent(lineId, checked) }

    fun undoCanonicalStructuredEdit() =
        runCanonicalStructuredEdit { it.undo() }

    fun redoCanonicalStructuredEdit() =
        runCanonicalStructuredEdit { it.redo() }

    private fun runCanonicalStructuredEdit(mutation: (CanonicalReviewController) -> Boolean) =
        runCanonicalJsonValidator { state ->
            canonicalJsonValidator.reviseStructuredReview(state, mutation)
        }

    private fun runCanonicalJsonValidator(
        operation: suspend (AndroidCanonicalJsonValidatorState) -> AndroidCanonicalJsonValidatorState,
    ) {
        val before = mutableCanonicalJsonValidatorState.value
        if (before.busy) return
        mutableCanonicalJsonValidatorState.value = before.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val updated = operation(before).copy(busy = false)
                mutableCanonicalJsonValidatorState.value = updated
                updateCanonicalBatchItem(updated)
            } catch (cancelled: CancellationException) {
                mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(busy = false)
                throw cancelled
            } catch (error: Exception) {
                mutableCanonicalJsonValidatorState.value = mutableCanonicalJsonValidatorState.value.copy(
                    busy = false,
                    error = error.message ?: error.javaClass.simpleName,
                    notice = null,
                )
            }
        }
    }

    private fun updateCanonicalBatchItem(updated: AndroidCanonicalJsonValidatorState) {
        val ingestionId = updated.ingestionId ?: return
        if (updated.duplicateOfIngestionId != null) return
        val current = mutableCanonicalBundleBatchState.value
        val index = current.items.indexOfFirst {
            it.ingestionId == ingestionId && it.duplicateOfIngestionId == null
        }
        if (index < 0) return
        val item = canonicalBundleBatchCoordinator.itemFromState(current.items[index], updated)
        mutableCanonicalBundleBatchState.value = current.copy(
            items = current.items.toMutableList().also { it[index] = item },
        )
    }

    private suspend fun restoreCanonicalBundleBatchItems() {
        val restored = container.bundleStateStore.list().mapNotNull { recovery ->
            val session = container.canonicalIngestionUseCase.session(recovery.ingestionId) ?: return@mapNotNull null
            val envelope = runCatching {
                container.canonicalIngestionUseCase.strictDecode(
                    recovery.canonicalJson,
                    recovery.localDocumentId,
                    preservePersistedVerification = true,
                )
            }.getOrNull() ?: return@mapNotNull null
            AndroidBundleBatchItem(
                itemId = recovery.ingestionId,
                sourceName = recovery.bundle.sourceName,
                ingestionId = recovery.ingestionId,
            ).fromRecovery(recovery, envelope, session)
        }
        if (restored.isNotEmpty()) {
            mutableCanonicalBundleBatchState.value = AndroidBundleBatchState(items = restored)
        }
    }

    private suspend fun persistExternalImport(
        result: com.pricetrace.receiptscanner.importer.ExternalJsonImportResult,
        previousState: ReceiptAppUiState,
    ) {
        val sameFingerprint = repository.findSessionsByImportFingerprint(result.importFingerprint).firstOrNull()
        if (sameFingerprint != null) {
            selectedDocumentId.value = null
            mutableUiState.value = homeState(
                workflow = sameFingerprint.workflowType,
                message = "동일한 JSON 데이터가 이미 있습니다. 기존 세션을 열어 확인하세요.",
            )
            return
        }
        val upstreamConflict = result.upstreamDocumentId?.let { upstreamDocumentId ->
            repository.findSessionsByUpstreamDocumentId(upstreamDocumentId)
                .any { it.importFingerprint != null && it.importFingerprint != result.importFingerprint }
        } ?: false
        val draftKey = "${result.localDocumentId}/draft/" + when (result.draft) {
            is CanonicalDraft.Receipt -> "receipt.json"
            is CanonicalDraft.Nutrition -> "fitness-nutrition.json"
            is CanonicalDraft.Envelope -> "yeonsik-ocr.json"
        }
        var created = false
        try {
            repository.createSession(
                documentId = result.localDocumentId,
                workflowType = result.workflowType,
                inputMetadata = SessionInputMetadata(
                    inputOrigin = InputOrigin.EXTERNAL_JSON,
                    upstreamDocumentId = result.upstreamDocumentId,
                    importFingerprint = result.importFingerprint,
                ),
            )
            created = true
            val encoded = when (val draft = result.draft) {
                is CanonicalDraft.Receipt -> ReceiptV2Json.encodeCanonical(draft.value)
                is CanonicalDraft.Nutrition -> NutritionLabelJson.encode(draft.value)
                is CanonicalDraft.Envelope -> YeonsikOcrEnvelopeCodec.encode(draft.value)
            }
            fileStore.writeText(draftKey, encoded)
            val envelopeKey = "${result.localDocumentId}/ingestion/yeonsik-ocr.json"
            val canonicalEnvelopeJson = YeonsikOcrEnvelopeCodec.encode(result.canonicalEnvelope)
            if (envelopeKey != draftKey || canonicalEnvelopeJson != encoded) {
                fileStore.writeText(envelopeKey, canonicalEnvelopeJson)
            }
            // Empty evidence is intentional here: external JSON cannot self-authorize verification.
            ingestionOrchestrator.start(
                ingestionId = ingestionIdFor(result.localDocumentId),
                localDocumentId = result.localDocumentId,
                envelope = result.canonicalEnvelope,
                evidence = emptyList(),
            )
            val session = requireNotNull(repository.getSession(result.localDocumentId))
            val updated = when (val draft = result.draft) {
                is CanonicalDraft.Receipt -> session.copy(
                    updatedAt = OffsetDateTime.now().toString(),
                    ocrStatus = "parsed",
                    reviewStatus = "draft",
                    jsonRevision = StableIds.sha256(encoded),
                    merchantName = draft.value.merchant.name,
                    displayTitle = draft.value.merchant.name,
                    issuedOn = draft.value.document.issuedOn,
                    grandTotalAmountMinor = draft.value.totals.grandTotalAmountMinor,
                    receiptStorageKey = draftKey,
                    uploadStatus = "local_only",
                )
                is CanonicalDraft.Nutrition -> session.copy(
                    updatedAt = OffsetDateTime.now().toString(),
                    ocrStatus = "parsed",
                    reviewStatus = draft.value.status.wireValue,
                    jsonRevision = StableIds.sha256(encoded),
                    displayTitle = draft.value.productName.takeIf(String::isNotBlank),
                    workflowDraftStorageKey = draftKey,
                    uploadStatus = "local_only",
                )
                is CanonicalDraft.Envelope -> session.copy(
                    updatedAt = OffsetDateTime.now().toString(),
                    ocrStatus = "parsed",
                    reviewStatus = draft.value.review.status.wireValue,
                    jsonRevision = StableIds.sha256(encoded),
                    merchantName = draft.value.merchantCandidate?.name,
                    displayTitle = draft.value.merchantCandidate?.name ?: draft.value.nutrition.filterIsInstance<com.pricetrace.receiptscanner.ingestion.IngestionNutrition.ProductLabel>().firstOrNull()?.draft?.productName,
                    issuedOn = draft.value.receipt?.document?.issuedOn,
                    grandTotalAmountMinor = draft.value.receipt?.totals?.grandTotalAmountMinor,
                    receiptStorageKey = null,
                    workflowDraftStorageKey = draftKey,
                    uploadStatus = "local_only",
                )
            }
            repository.updateSession(updated)
            selectedDocumentId.value = result.localDocumentId
            mutableUiState.value = previousState.copy(
                screen = AppScreen.IMPORT_PREVIEW,
                selectedWorkflow = result.workflowType,
                inputOrigin = InputOrigin.EXTERNAL_JSON,
                currentDocumentId = result.localDocumentId,
                importPreview = result,
                message = if (upstreamConflict) {
                    "같은 upstream document ID의 다른 데이터입니다. 새 버전으로 저장했으며 기존 세션은 변경하지 않았습니다."
                } else null,
                isPreparingScanner = false,
                isImportingPages = false,
                isProcessingOcr = false,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val cleanupComplete = if (created) {
                val repositoryDeleted = runCatching { repository.deleteSession(result.localDocumentId).isComplete }.getOrDefault(false)
                val ingestionDeleted = runCatching {
                    ingestionSessionStore.delete(ingestionIdFor(result.localDocumentId))
                    true
                }.getOrDefault(false)
                repositoryDeleted && ingestionDeleted
            } else true
            mutableUiState.value = previousState.copy(
                message = if (cleanupComplete) {
                    "가져온 데이터를 앱 전용 저장소에 저장하지 못했습니다. 새 세션은 남기지 않았습니다."
                } else {
                    "가져온 데이터 저장에 실패했으며 임시 세션 정리도 완료되지 않았습니다. 세션 목록에서 확인하세요."
                },
            )
        }
    }

    fun startImportReview() {
        mutableUiState.value.currentDocumentId?.let(::selectSession)
    }

    fun cancelImportPreview() {
        val documentId = mutableUiState.value.currentDocumentId ?: return
        viewModelScope.launch {
            if (repository.getSession(documentId)?.inputOrigin == InputOrigin.EXTERNAL_JSON) {
                deleteSession(documentId)
            }
        }
    }

    private fun externalImportFailureMessage(code: ExternalJsonImportErrorCode): String = when (code) {
        ExternalJsonImportErrorCode.EMPTY_INPUT,
        ExternalJsonImportErrorCode.INVALID_JSON -> "JSON 형식이 올바르지 않습니다. 지원되는 JSON 파일을 선택하세요."
        ExternalJsonImportErrorCode.MISSING_SCHEMA,
        ExternalJsonImportErrorCode.UNSUPPORTED_SCHEMA -> "지원하지 않는 JSON schema입니다. receipt.v2, fitness-nutrition-draft.v1, yeonsik-ocr.v1, yeonsik-ocr.v2만 가져올 수 있습니다."
        ExternalJsonImportErrorCode.WORKFLOW_MISMATCH -> "현재 선택한 workflow와 JSON schema가 맞지 않습니다. workflow를 바꿔 다시 시도하세요."
        ExternalJsonImportErrorCode.INVALID_CANONICAL_JSON -> "JSON 필수 데이터가 canonical 형식과 맞지 않습니다."
        ExternalJsonImportErrorCode.INVALID_LOCAL_DOCUMENT_ID -> "JSON 세션 ID를 만들지 못했습니다. 다시 시도하세요."
    }
    private suspend fun restoreIntegratedEnvelopeSession(
        session: ReceiptSession,
        documentId: String,
        restoredOcr: OcrDocument?,
    ): Boolean {
        if (session.workflowDraftStorageKey == null) return false
        val ingestionSession = container.ingestionSessionStore.get(ingestionIdFor(documentId)) ?: return false
        val envelope = loadIngestionEnvelope(documentId) ?: return false
        val consumptionVerifiedCount = verifiedConsumptionCount(ingestionSession, envelope)
        val merchantCandidate = envelope.merchantCandidate
        if (merchantCandidate != null && envelope.receipt == null && envelope.nutrition.isEmpty()) {
            val canonicalVerified = ingestionSession.reviewStatus == IngestionReviewStatus.READY &&
                ingestionSession.verifiedCanonicalFingerprint == ingestionSession.canonicalFingerprint
            val projection = ingestionSession.projections.firstOrNull {
                it.projection == IngestionProjection.PRICETRACE_MERCHANT_CANDIDATE
            }
            mutableUiState.value = mutableUiState.value.copy(
                screen = AppScreen.MERCHANT_REVIEW,
                currentDocumentId = documentId,
                merchantCandidate = merchantCandidate,
                merchantCandidateVerified = canonicalVerified,
                isSubmittingMerchantCandidate = false,
                merchantCandidateId = projection?.remoteId,
                merchantCandidateLastError = projection?.lastError,
                canonicalNutritionCount = 0,
                canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(envelope),
                canonicalConsumptionVerifiedCount = consumptionVerifiedCount,
                isConsumptionVerifying = false,
                isCanonicalIngestion = true,
            )
            return true
        }
        if (envelope.productCandidates.isNotEmpty() &&
            envelope.receipt == null &&
            merchantCandidate == null
        ) {
            val verifiedKeys = envelope.productCandidates
                .filter { IngestionArtifactKeys.productCandidate(it.clientKey) in ingestionSession.verifiedArtifactFingerprints }
                .map { it.clientKey }
                .toSet()
            val projection = ingestionSession.projections.firstOrNull {
                it.projection == IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE
            }
            mutableUiState.value = mutableUiState.value.copy(
                screen = AppScreen.PRODUCT_CANDIDATE_REVIEW,
                currentDocumentId = documentId,
                productCandidates = envelope.productCandidates,
                productBrandResolutionDrafts = ingestionSession?.brandResolutionDrafts.orEmpty(),
                productCandidateVerifiedKeys = verifiedKeys,
                isSubmittingProductCandidates = false,
                productCandidateId = projection?.takeIf { it.status == ProjectionStatus.UPLOADED }?.remoteId,
                productCandidateLastError = projection?.lastError,
                productBrandResolutionMetadata = projection?.metadataJson,
                canonicalNutritionCount = envelope.nutrition.size,
                canonicalNutritionArtifacts = envelope.nutrition,
                canonicalNutritionVerifiedCount = verifiedNutritionCount(ingestionSession, envelope),
                canonicalNutritionVerifiedKeys = verifiedNutritionKeys(ingestionSession, envelope),
                canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(envelope),
                canonicalConsumptionVerifiedCount = consumptionVerifiedCount,
                isConsumptionVerifying = false,
                isCanonicalIngestion = true,
            )
            return true
        }
        envelope.receipt?.let { receipt ->
            val edits = repository.getEdits(documentId)
            persistedEditIds.clear()
            persistedEditIds += edits.map { it.id }
            reviewController = ReceiptReviewController(receipt, edits)
            val priceTraceProjection = ingestionSession.projections.firstOrNull { it.projection == IngestionProjection.PRICETRACE_RECEIPT }
            val cashOsProjection = ingestionSession.projections.firstOrNull { it.projection == IngestionProjection.CASHOS_RECEIPT }
            mutableUiState.value = stateFromReview(
                screen = AppScreen.FIELD_REVIEW,
                ocrDocument = restoredOcr,
                message = "통합 receipt 초안을 복원했습니다. 원본 증거와 모든 관련 nutrition 링크를 확인하세요.",
                reviewedAt = session.reviewedAt.takeIf { receipt.document.source.transcriptionStatus == TranscriptionStatus.USER_VERIFIED },
            ).copy(
                isCanonicalIngestion = true,
                canonicalNutritionCount = envelope.nutrition.size,
                canonicalNutritionArtifacts = envelope.nutrition,
                canonicalNutritionVerifiedCount = verifiedNutritionCount(ingestionSession, envelope),
                canonicalNutritionVerifiedKeys = verifiedNutritionKeys(ingestionSession, envelope),
                canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(envelope),
                canonicalConsumptionVerifiedCount = consumptionVerifiedCount,
                isConsumptionVerifying = false,
                isSubmittingCanonicalPriceTrace = false,
                canonicalPriceTraceReceiptId = priceTraceProjection?.remoteId,
                canonicalPriceTraceLastError = priceTraceProjection?.lastError,
                cashOsReceiptId = cashOsProjection?.remoteId,
                cashOsReceiptLastError = cashOsProjection?.lastError,
            )
            return true
        }
        val productLabel = envelope.nutrition.filterIsInstance<IngestionNutrition.ProductLabel>().firstOrNull()?.draft
        if (productLabel != null) {
            reviewController = null
            persistedEditIds.clear()
            mutableUiState.value = nutritionState(
                draft = productLabel,
                ocrDocument = restoredOcr,
                message = "통합 nutrition 초안을 복원했습니다. 원본 라벨을 대조하세요.",
            ).copy(
                screen = AppScreen.NUTRITION_REVIEW,
                isCanonicalIngestion = true,
                canonicalNutritionCount = envelope.nutrition.size,
                canonicalNutritionArtifacts = envelope.nutrition,
                canonicalNutritionVerifiedCount = verifiedNutritionCount(ingestionSession, envelope),
                canonicalNutritionVerifiedKeys = verifiedNutritionKeys(ingestionSession, envelope),
                canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(envelope),
                canonicalConsumptionVerifiedCount = consumptionVerifiedCount,
                isConsumptionVerifying = false,
            )
            return true
        }
        return false
    }


    fun selectSession(documentId: String) {
        nutritionPersistenceJob?.cancel()
        consumptionPersistenceJob?.cancel()
        viewModelScope.launch {
            selectedDocumentId.value = documentId
            val session = repository.getSession(documentId)
            val pages = repository.getPages(documentId)
            preflightPages = pages
            if (session == null || !session.canRestore(pages)) {
                mutableUiState.value = homeState(
                    workflow = session?.workflowType ?: mutableUiState.value.selectedWorkflow,
                    message = "세션 메타데이터 또는 원본 페이지가 없어 복원할 수 없습니다.",
                )
                return@launch
            }
            mutableUiState.value = homeState(
                workflow = session.workflowType,
                inputOrigin = session.inputOrigin,
                screen = AppScreen.IMAGE_CONFIRM,
                currentDocumentId = documentId,
                message = "저장된 검수 세션을 불러오는 중입니다.",
            )

            val restoredOcr = restoreOcrDocument(documentId)
            if (restoreIntegratedEnvelopeSession(session, documentId, restoredOcr)) return@launch
            if (session.workflowType == OcrWorkflowType.FITNESS_NUTRITION) {
                reviewController = null
                persistedEditIds.clear()
                val draft = session.workflowDraftStorageKey?.let { storageKey ->
                    try {
                        NutritionLabelJson.decode(fileStore.readBytes(storageKey).toString(Charsets.UTF_8))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
                mutableUiState.value = if (draft == null) {
                    mutableUiState.value.copy(
                        screen = AppScreen.IMAGE_CONFIRM,
                        message = "저장된 상품 이미지를 복원했습니다. OCR을 시작할 수 있습니다.",
                    )
                } else {
                    nutritionState(
                        draft = draft,
                        ocrDocument = restoredOcr,
                        message = "Fitness 영양성분 검수 초안을 복원했습니다.",
                    )
                }
                return@launch
            }

            if (session.workflowType == OcrWorkflowType.PRICE_TRACE_MERCHANT ||
                (session.inputOrigin == InputOrigin.EXTERNAL_JSON && session.receiptStorageKey == null && session.workflowDraftStorageKey != null && session.upstreamDocumentId?.startsWith("envelope-") == true)
            ) {
                val envelopeReadable = try {
                    YeonsikOcrEnvelopeCodec.decode(
                        fileStore.readBytes(requireNotNull(session.workflowDraftStorageKey)).toString(Charsets.UTF_8),
                        documentId,
                    )
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                mutableUiState.value = mutableUiState.value.copy(
                    screen = AppScreen.IMAGE_CONFIRM,
                    inputOrigin = session.inputOrigin,
                    currentDocumentId = documentId,
                    message = if (envelopeReadable) "통합 ingestion 초안을 복원했습니다. 원본 증거를 대조하세요." else "통합 ingestion 초안을 읽지 못했습니다.",
                )
                return@launch
            }

            val receipt = session.receiptStorageKey?.let { storageKey ->
                try {
                    ReceiptV2Json.decode(fileStore.readBytes(storageKey).toString(Charsets.UTF_8))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            if (receipt == null) {
                reviewController = null
                persistedEditIds.clear()
                mutableUiState.value = mutableUiState.value.copy(
                    message = "저장된 원본 이미지를 복원했습니다. OCR을 시작할 수 있습니다.",
                )
                return@launch
            }

            val edits = repository.getEdits(documentId)
            persistedEditIds.clear()
            persistedEditIds += edits.map { it.id }
            reviewController = ReceiptReviewController(receipt, edits)
            val storedParserVersion = receipt.document.source.parserVersion()
            val restoreMessage = if (storedParserVersion == parser.version) {
                "검수 세션과 수정 이력을 복원했습니다."
            } else {
                "이 세션은 ${storedParserVersion ?: "기록되지 않은 이전 파서"} 결과입니다. " +
                    "기존 검수값은 보존했습니다. 새 규칙을 적용하려면 이미지 확인에서 OCR을 다시 시작하세요."
            }
            val shouldRunPreflight = restoredOcr != null &&
                edits.isEmpty() &&
                receipt.document.source.transcriptionStatus != TranscriptionStatus.USER_VERIFIED
            val aiStatus = if (correctionSuggester.provider.isAvailable) {
                ReceiptAiReviewStatus.NOT_REQUESTED
            } else {
                ReceiptAiReviewStatus.UNAVAILABLE
            }
            val restoredState = stateFromReview(
                screen = if (shouldRunPreflight) AppScreen.AI_CORRECTION else AppScreen.FIELD_REVIEW,
                ocrDocument = restoredOcr,
                message = restoreMessage,
                reviewedAt = session.reviewedAt.takeIf {
                    receipt.document.source.transcriptionStatus == TranscriptionStatus.USER_VERIFIED
                },
            )
            mutableUiState.value = if (shouldRunPreflight) {
                restoredState.copy(
                    isAiPreflight = true,
                    aiReviewStatus = aiStatus,
                    aiEvidenceAssessment = null,
                    aiImageEvidenceCoverageComplete = false,
                    preflightDecision = evaluatePreflight(receipt, requireNotNull(restoredOcr), aiStatus),
                    message = "$restoreMessage 필드 검수 전에 AI 사전검토를 진행할 수 있습니다.",
                )
            } else {
                restoredState.copy(isAiPreflight = false)
            }
        }
    }

    fun deleteSession(documentId: String) {
        nutritionPersistenceJob?.cancel()
        consumptionPersistenceJob?.cancel()
        viewModelScope.launch {
            val workflow = repository.getSession(documentId)?.workflowType
                ?: mutableUiState.value.selectedWorkflow
            val result = repository.deleteSession(documentId)
            val ingestionDeleted = if (result.isComplete) runCatching {
                ingestionSessionStore.delete(ingestionIdFor(documentId))
                true
            }.getOrDefault(false) else false
            if (selectedDocumentId.value == documentId) {
                selectedDocumentId.value = null
                preflightPages = emptyList()
            }
            mutableUiState.value = homeState(
                workflow = workflow,
                message = if (result.isComplete && ingestionDeleted) {
                    "세션 metadata와 앱 전용 파일을 삭제했습니다."
                } else {
                    "세션 삭제가 완전하지 않습니다: ${result.detail ?: "unknown"}"
                },
            )
        }
    }

    fun startOcr() {
        val documentId = mutableUiState.value.currentDocumentId ?: return
        if (mutableUiState.value.isProcessingOcr) return
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(
                screen = AppScreen.OCR_PROGRESS,
                isProcessingOcr = true,
                message = null,
            )
            val pages = repository.getPages(documentId)
            preflightPages = pages
            val inputs = try {
                pages.map { page -> OcrInputPage(page, fileStore.readBytes(page.storageKey)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                recordOcrFailure(documentId, "image_read_failed")
                return@launch
            }
            val outcome = try {
                ocrEngine.recognize(documentId, inputs)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                recordOcrFailure(documentId, "ocr_engine_failed")
                return@launch
            }
            when (outcome) {
                is OcrOutcome.Success -> {
                    try {
                        val session = requireNotNull(repository.getSession(documentId))
                        if (session.workflowType == OcrWorkflowType.FITNESS_NUTRITION) {
                            processNutritionOcrSuccess(session, outcome.document)
                        } else {
                            processReceiptOcrSuccess(session, outcome.document)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        recordOcrFailure(documentId, "parse_or_persist_failed")
                    }
                }
                is OcrOutcome.Failure -> recordOcrFailure(documentId, outcome.reason.wireValue)
            }
        }
    }

    fun selectWorkflow(workflow: OcrWorkflowType) {
        val state = mutableUiState.value
        if (state.isPreparingScanner || state.isImportingPages || state.isProcessingOcr) return
        selectedDocumentId.value = null
        preflightPages = emptyList()
        nutritionPersistenceJob?.cancel()
        reviewController = null
        persistedEditIds.clear()
        mutableUiState.value = homeState(workflow = workflow)
    }

    fun updateNutritionProductName(value: String) = updateNutritionDraft {
        copy(productName = value, status = NutritionDraftStatus.PARSED, confirmedAt = null)
    }

    fun updateNutritionBrand(value: String) = updateNutritionDraft {
        copy(brand = value.takeIf(String::isNotBlank), status = NutritionDraftStatus.PARSED, confirmedAt = null)
    }

    fun updateNutritionCategory(value: String) = updateNutritionDraft {
        copy(category = value.trim().lowercase(), status = NutritionDraftStatus.PARSED, confirmedAt = null)
    }

    fun updateNutritionBasisAmount(value: String) {
        val amount = value.trim().replace(',', '.').takeIf(String::isNotEmpty)?.toDoubleOrNull()
        if (value.isNotBlank() && (amount == null || !amount.isFinite())) {
            updateNutritionDraft {
                copy(basisAmount = null, status = NutritionDraftStatus.PARSED, confirmedAt = null)
            }
            mutableUiState.value = mutableUiState.value.copy(message = "기준량은 0 이상의 숫자로 입력하세요.")
            return
        }
        updateNutritionDraft {
            copy(basisAmount = amount, status = NutritionDraftStatus.PARSED, confirmedAt = null)
        }
    }

    fun updateNutritionBasisUnit(value: String) = updateNutritionDraft {
        copy(
            basisUnit = NutritionUnit.normalize(value),
            status = NutritionDraftStatus.PARSED,
            confirmedAt = null,
        )
    }

    fun updateNutritionValue(field: NutritionField, value: String) {
        val amount = value.trim().replace(',', '.').takeIf(String::isNotEmpty)?.toDoubleOrNull()
        if (value.isNotBlank() && (amount == null || !amount.isFinite())) {
            updateNutritionDraft { withNutrient(field, null) }
            mutableUiState.value = mutableUiState.value.copy(
                message = "${field.koreanLabel}은 0 이상의 숫자로 입력하거나 비워 두세요.",
            )
            return
        }
        updateNutritionDraft { withNutrient(field, amount) }
    }

    fun requestNutritionAiCorrections() {
        val state = mutableUiState.value
        val draft = state.nutritionDraft ?: return
        val ocrDocument = state.ocrDocument ?: run {
            mutableUiState.value = state.copy(message = "보존된 성분표 OCR 근거가 있어야 AI 검토를 요청할 수 있습니다.")
            return
        }
        if (state.isRequestingNutritionAiCorrections) return
        val provider = nutritionCorrectionSuggester.provider
        if (!provider.isAvailable) {
            mutableUiState.value = state.copy(
                nutritionAiProvider = provider,
                message = provider.unavailableReason ?: "Gemini API 키를 먼저 저장하세요.",
            )
            return
        }
        val request = NutritionCorrectionRequestFactory.create(draft, ocrDocument)
        if (request.targets.isEmpty() || request.evidenceLines.isEmpty()) {
            mutableUiState.value = state.copy(
                nutritionAiProvider = provider,
                message = "AI에 보낼 수 있는 성분표 OCR 근거가 없습니다. 원본을 다시 촬영하세요.",
            )
            return
        }
        val requestedDocumentId = draft.documentId
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(
                isRequestingNutritionAiCorrections = true,
                nutritionAiProvider = provider,
                nutritionAiCandidates = emptyList(),
                nutritionAiRejectedCount = 0,
                nutritionAiAssessment = null,
                message = null,
            )
            val outcome = try {
                val pages = repository.getPages(requestedDocumentId)
                val requestWithImages = try {
                    NutritionCorrectionEvidenceCropper.attachEvidenceImages(
                        request = request,
                        pages = pages,
                        ocrDocument = ocrDocument,
                        fileStore = fileStore,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    request
                }
                nutritionCorrectionSuggester.suggest(requestWithImages)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                NutritionCorrectionOutcome.Failure(NutritionCorrectionFailureReason.PROVIDER)
            }
            val latestState = mutableUiState.value
            if (latestState.nutritionDraft?.documentId != requestedDocumentId ||
                latestState.ocrDocument !== ocrDocument
            ) {
                return@launch
            }
            when (outcome) {
                is NutritionCorrectionOutcome.Success -> {
                    val currentDraft = requireNotNull(mutableUiState.value.nutritionDraft)
                    val validated = NutritionCorrectionPolicy.validateBatch(
                        draft = currentDraft,
                        request = request,
                        candidates = outcome.batch.candidates,
                    )
                    mutableUiState.value = mutableUiState.value.copy(
                        isRequestingNutritionAiCorrections = false,
                        nutritionAiProvider = provider,
                        nutritionAiCandidates = validated.accepted,
                        nutritionAiRejectedCount = validated.rejected.size,
                        nutritionAiAssessment = outcome.batch.assessment,
                        message = if (validated.accepted.isEmpty()) {
                            "성분표 AI 대조가 끝났습니다. 판정과 원본 근거를 확인하세요."
                        } else {
                            "성분표 AI 제안 ${validated.accepted.size}건을 받았습니다. 원본과 대조한 뒤 개별 적용하세요."
                        },
                    )
                }
                is NutritionCorrectionOutcome.Failure -> {
                    mutableUiState.value = mutableUiState.value.copy(
                        isRequestingNutritionAiCorrections = false,
                        nutritionAiProvider = provider,
                        message = nutritionAiCorrectionFailureMessage(outcome.reason),
                    )
                }
            }
        }
    }

    fun applyNutritionAiCorrection(candidateId: String) {
        val state = mutableUiState.value
        val draft = state.nutritionDraft ?: return
        val ocrDocument = state.ocrDocument ?: return
        val candidate = state.nutritionAiCandidates.firstOrNull { it.id == candidateId } ?: return
        val request = NutritionCorrectionRequestFactory.create(draft, ocrDocument)
        val rejection = NutritionCorrectionPolicy.rejectionReason(draft, request, candidate)
        if (rejection != null) {
            mutableUiState.value = state.copy(
                nutritionAiCandidates = state.nutritionAiCandidates.filterNot { it.id == candidateId },
                message = "초안이 바뀌어 이 성분표 AI 제안은 더 이상 적용할 수 없습니다.",
            )
            return
        }
        val updated = NutritionCorrectionPolicy.apply(draft, candidate)
        if (updated == null) {
            mutableUiState.value = state.copy(message = "성분표 AI 제안을 적용하지 못했습니다.")
            return
        }
        mutableUiState.value = nutritionState(
            draft = updated,
            ocrDocument = ocrDocument,
            message = "성분표 AI 제안을 초안에 적용했습니다. 원본 라벨을 직접 확인하세요.",
        ).copy(
            nutritionAiProvider = state.nutritionAiProvider,
            nutritionAiCandidates = state.nutritionAiCandidates.filterNot { it.id == candidateId },
            nutritionAiRejectedCount = state.nutritionAiRejectedCount,
            nutritionAiAssessment = state.nutritionAiAssessment,
        )
        persistNutritionDraft(updated)
    }

    fun dismissNutritionAiCorrection(candidateId: String) {
        val state = mutableUiState.value
        mutableUiState.value = state.copy(
            nutritionAiCandidates = state.nutritionAiCandidates.filterNot { it.id == candidateId },
        )
    }

    fun saveNutritionConnection(url: String, publishableKey: String) {
        val existing = nutritionSupabaseStore.read()
        val effectiveKey = publishableKey.trim().ifEmpty { existing.publishableKey }
        nutritionSupabaseStore.saveConnection(url, effectiveKey)
            .onSuccess {
                refreshNutritionConnectionState(
                    message = "Nutrition Supabase 연결 정보를 저장했습니다. 로그인 후에만 private 식품을 전송합니다.",
                )
            }
            .onFailure { error ->
                mutableUiState.value = mutableUiState.value.copy(
                    message = error.message ?: "Nutrition Supabase 연결 정보를 저장하지 못했습니다.",
                )
            }
    }

    fun signInNutrition(email: String, password: String) {
        val state = mutableUiState.value
        if (state.isNutritionSigningIn || state.isNutritionPublishing) return
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(isNutritionSigningIn = true, message = null)
            when (val outcome = nutritionGateway.signIn(email, password)) {
                is NutritionAuthOutcome.Success -> refreshNutritionConnectionState(
                    message = "${outcome.email} 계정으로 Nutrition DB에 로그인했습니다.",
                )
                is NutritionAuthOutcome.Failure -> mutableUiState.value = mutableUiState.value.copy(
                    isNutritionSigningIn = false,
                    message = nutritionFailureMessage(outcome.reason),
                )
            }
        }
    }

    fun savePriceTraceConnection(url: String, publishableKey: String) {
        val existing = container.priceTraceSupabaseStore.read()
        val effectiveKey = publishableKey.trim().ifEmpty { existing.publishableKey }
        container.priceTraceSupabaseStore.saveConnection(url, effectiveKey)
            .onSuccess {
                refreshPriceTraceConnectionState(
                    message = "PriceTrace connection saved. Nutrition Supabase settings and session remain separate.",
                )
            }
            .onFailure { error ->
                mutableUiState.value = mutableUiState.value.copy(
                    message = error.message ?: "PriceTrace connection could not be saved.",
                )
            }
    }

    fun signInPriceTrace(email: String, password: String) {
        val state = mutableUiState.value
        if (state.isPriceTraceSigningIn || state.isSubmittingPriceObservation) return
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(isPriceTraceSigningIn = true, message = null)
            when (val outcome = priceObservationGateway.signIn(email, password)) {
                is PriceTraceAuthOutcome.Success -> refreshPriceTraceConnectionState(
                    message = "${outcome.email} is signed in to PriceTrace.",
                )
                is PriceTraceAuthOutcome.Failure -> mutableUiState.value = mutableUiState.value.copy(
                    isPriceTraceSigningIn = false,
                    message = priceObservationFailureMessage(outcome.kind),
                )
            }
        }
    }

    fun saveCashOsConnection(url: String, publishableKey: String) {
        val existing = container.cashOsSupabaseStore.read()
        val effectiveKey = publishableKey.trim().ifEmpty { existing.publishableKey }
        container.cashOsSupabaseStore.saveConnection(url, effectiveKey)
            .onSuccess {
                refreshCashOsConnectionState(
                    message = "CashOS 연결 정보를 저장했습니다. PriceTrace와 별도로 로그인합니다.",
                )
            }
            .onFailure { error ->
                mutableUiState.value = mutableUiState.value.copy(
                    message = error.message ?: "CashOS 연결 정보를 저장하지 못했습니다.",
                )
            }
    }

    fun signInCashOs(email: String, password: String) {
        val state = mutableUiState.value
        if (state.isCashOsSigningIn || state.isSubmittingCashOsReceipt) return
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(isCashOsSigningIn = true, message = null)
            when (val outcome = container.cashOsReceiptGateway.signIn(email, password)) {
                is CashOsAuthOutcome.Success -> refreshCashOsConnectionState(
                    message = "${outcome.email} 계정으로 CashOS에 로그인했습니다.",
                )
                is CashOsAuthOutcome.Failure -> mutableUiState.value = mutableUiState.value.copy(
                    isCashOsSigningIn = false,
                    message = priceObservationFailureMessage(outcome.kind),
                )
            }
        }
    }

    fun saveEvidenceConnection(url: String, publishableKey: String) {
        val existing = container.evidenceSupabaseStore.read()
        val effectiveKey = publishableKey.trim().ifEmpty { existing.publishableKey }
        container.evidenceSupabaseStore.saveConnection(url, effectiveKey)
            .onSuccess { refreshEvidenceConnectionState("Evidence Supabase 연결 정보를 저장했습니다.") }
            .onFailure { error ->
                mutableUiState.value = mutableUiState.value.copy(
                    message = error.message ?: "Evidence Supabase 연결 정보를 저장하지 못했습니다.",
                )
            }
    }

    fun signInEvidence(email: String, password: String) {
        val state = mutableUiState.value
        if (state.isEvidenceSigningIn) return
        viewModelScope.launch {
            mutableUiState.value = state.copy(isEvidenceSigningIn = true, message = null)
            container.evidenceArchivePort.signIn(email, password)
                .onSuccess { refreshEvidenceConnectionState("$email 계정으로 Evidence 저장소에 로그인했습니다.") }
                .onFailure { error ->
                    mutableUiState.value = mutableUiState.value.copy(
                        isEvidenceSigningIn = false,
                        message = error.message ?: "Evidence 로그인에 실패했습니다.",
                    )
                }
        }
    }

    fun loadCashOsLedgerCandidates() {
        val state = mutableUiState.value
        val receipt = state.receipt ?: return
        val date = receipt.document.issuedOn ?: receipt.document.issuedAt?.take(10) ?: run {
            mutableUiState.value = state.copy(message = "원장 후보 조회 전 구매일을 확인하세요.")
            return
        }
        val total = receipt.totals.grandTotalAmountMinor ?: run {
            mutableUiState.value = state.copy(message = "원장 후보 조회 전 최종 금액을 확인하세요.")
            return
        }
        if (state.cashOsSignedInEmail == null) {
            mutableUiState.value = state.copy(message = "CashOS에 먼저 로그인하세요.")
            return
        }
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(isLoadingCashOsLedgerCandidates = true, message = null)
            when (val result = container.cashOsReceiptGateway.fetchLedgerCandidates(date, total)) {
                is PriceObservationReadOutcome.Success -> {
                    val selected = result.value.firstOrNull { candidate ->
                        candidate.id == mutableUiState.value.cashOsLedgerEntryId
                    }?.id
                    mutableUiState.value = mutableUiState.value.copy(
                        isLoadingCashOsLedgerCandidates = false,
                        cashOsLedgerCandidates = result.value,
                        cashOsLedgerEntryId = selected,
                        message = if (result.value.isEmpty()) "일치하는 CashOS 원장 후보가 없습니다." else "원장 후보를 선택한 뒤 연결하세요.",
                    )
                }
                is PriceObservationReadOutcome.Failure -> mutableUiState.value = mutableUiState.value.copy(
                    isLoadingCashOsLedgerCandidates = false,
                    cashOsLedgerCandidates = emptyList(),
                    message = "CashOS 원장 후보 조회 실패: ${result.message ?: priceObservationFailureMessage(result.kind)}",
                )
            }
        }
    }

    fun selectCashOsLedgerEntry(ledgerEntryId: String) {
        val state = mutableUiState.value
        val candidate = state.cashOsLedgerCandidates.firstOrNull { it.id == ledgerEntryId } ?: run {
            mutableUiState.value = state.copy(message = "조회된 후보만 선택할 수 있습니다.")
            return
        }
        val documentId = state.receipt?.document?.localDocumentId
            ?: state.receipt?.document?.id
            ?: return
        container.cashOsLedgerSelectionStore.saveSelectedLedgerEntry(documentId, candidate.id)
        mutableUiState.value = state.copy(cashOsLedgerEntryId = candidate.id, message = "CashOS 원장 후보를 선택했습니다.")
    }
    private fun submitLegacyCashOsReceipt() {
        val state = mutableUiState.value
        val receipt = state.receipt
        if (state.isSubmittingCashOsReceipt) return
        if (receipt?.document?.source?.transcriptionStatus != TranscriptionStatus.USER_VERIFIED) {
            mutableUiState.value = state.copy(message = "user_verified 영수증만 CashOS에 기록할 수 있습니다.")
            return
        }
        if (state.cashOsSignedInEmail == null) {
            mutableUiState.value = state.copy(message = "연결 설정에서 CashOS에 먼저 로그인하세요.")
            return
        }
        val payload = runCatching { cashOsPayload(receipt) }.getOrElse { error ->
            mutableUiState.value = state.copy(
                cashOsReceiptLastError = error.message,
                message = error.message ?: "CashOS financial projection을 만들 수 없습니다.",
            )
            return
        }
        viewModelScope.launch {
            val documentId = receipt.document.requireLocalDocumentId()
            val gate = currentVerificationGate(documentId)
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(message = verifiedDraftGateMessage(gate))
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(
                isSubmittingCashOsReceipt = true,
                cashOsReceiptLastError = null,
                message = null,
            )
            val finalGate = currentVerificationGate(documentId)
            if (!finalGate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingCashOsReceipt = false,
                    message = verifiedDraftGateMessage(finalGate),
                )
                return@launch
            }
            when (val result = container.cashOsReceiptGateway.submit(payload)) {
                is CashOsReceiptSubmitResult.Success -> {
                    val response = result.response
                    mutableUiState.value = mutableUiState.value.copy(
                        isSubmittingCashOsReceipt = false,
                        cashOsReceiptId = response.receiptId,
                        cashOsReceiptReplayed = response.replayed,
                        cashOsReceiptItemCount = response.itemCount,
                        message = if (response.replayed) {
                            "이미 CashOS에 연결된 영수증입니다."
                        } else {
                            "CashOS 원장에 검증 영수증 ${response.itemCount}개 품목을 연결했습니다."
                        },
                    )
                    recordProjectionUploaded(documentId, IngestionProjection.CASHOS_RECEIPT, response.receiptId, payload.idempotencyKey)
                }
                is CashOsReceiptSubmitResult.Failure -> {
                    mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingCashOsReceipt = false,
                    cashOsReceiptLastError = result.message ?: result.kind.name,
                    message = "CashOS 제출 실패: ${result.message ?: priceObservationFailureMessage(result.kind)}",
                    )
                    recordProjectionFailure(documentId, IngestionProjection.CASHOS_RECEIPT, result.message ?: result.kind.name, payload.idempotencyKey)
                }
            }
        }
    }
    fun confirmMerchantCandidate() {
        val state = mutableUiState.value
        val candidate = state.merchantCandidate ?: return
        if (state.merchantCandidateVerified) return
        val documentId = state.currentDocumentId ?: return
        if (candidate.name.isBlank()) {
            mutableUiState.value = state.copy(message = "판매처 이름을 먼저 확인하세요.")
            return
        }
        viewModelScope.launch {
            val gate = currentVerificationGate(documentId)
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(message = verifiedDraftGateMessage(gate))
                return@launch
            }
            val verification = markIngestionVerified(documentId)
            when {
                verification == null -> mutableUiState.value = mutableUiState.value.copy(
                    message = "merchant candidate canonical session을 찾지 못했습니다.",
                )
                verification is IngestionStartResult.Failure -> mutableUiState.value = mutableUiState.value.copy(
                    message = "merchant candidate 검증을 완료하지 못했습니다: " + verification.issues.joinToString(),
                )
                else -> mutableUiState.value = mutableUiState.value.copy(
                    merchantCandidateVerified = true,
                    message = "merchant candidate 검수를 완료했습니다. PriceTrace 제출을 별도로 실행할 수 있습니다.",
                )
            }
        }
    }

    fun submitMerchantCandidate() {
        val state = mutableUiState.value
        val candidate = state.merchantCandidate ?: return
        if (state.isSubmittingMerchantCandidate) return
        if (!state.merchantCandidateVerified) {
            mutableUiState.value = state.copy(message = "merchant candidate를 먼저 검수 완료하세요.")
            return
        }
        if (state.priceTraceSignedInEmail == null) {
            mutableUiState.value = state.copy(message = "연결 설정에서 먼저 PriceTrace에 로그인하세요.")
            return
        }
        val documentId = state.currentDocumentId ?: return
        viewModelScope.launch {
            val gate = currentVerificationGate(documentId)
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(message = verifiedDraftGateMessage(gate))
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(
                isSubmittingMerchantCandidate = true,
                merchantCandidateLastError = null,
                message = null,
            )
            try {
                val projection = submitCanonicalProjectionToUi(
                    documentId = documentId,
                    projection = IngestionProjection.PRICETRACE_MERCHANT_CANDIDATE,
                )
                if (projection == null) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isSubmittingMerchantCandidate = false,
                        merchantCandidateLastError = "canonical_envelope_missing",
                        message = "PriceTrace merchant candidate canonical envelope를 찾지 못했습니다.",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingMerchantCandidate = false,
                    merchantCandidateLastError = error.message ?: error::class.java.simpleName,
                    message = "PriceTrace merchant candidate projection을 완료하지 못했습니다.",
                )
            }
        }
    }

    fun confirmProductCandidates() {
        val state = mutableUiState.value
        if (!state.isCanonicalIngestion || state.isProductReviewEditing || state.isSubmittingProductCandidates || state.productCandidates.isEmpty()) return
        val documentId = state.currentDocumentId ?: return
        val candidateKeys = state.productCandidates.map { it.clientKey }.toSet()
        if (state.productCandidateVerifiedKeys.containsAll(candidateKeys)) return
        viewModelScope.launch {
            val envelope = loadIngestionEnvelope(documentId)
            if (envelope == null || envelope.productCandidates.isEmpty()) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "확정할 product candidate artifact를 찾지 못했습니다.",
                )
                return@launch
            }
            if (LinkedProductReview.hasConflicts(envelope)) {
                mutableUiState.value = mutableUiState.value.copy(message = "상품 정보의 서로 다른 값을 먼저 확인하세요.")
                return@launch
            }
            val gate = canonicalProjectionEvidenceGate(
                documentId = documentId,
                envelope = envelope,
                projection = IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE,
            )
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(message = verifiedDraftGateMessage(gate))
                return@launch
            }
            when (val verification = markIngestionProductCandidatesVerified(documentId, candidateKeys)) {
                null -> mutableUiState.value = mutableUiState.value.copy(
                    message = "product candidate canonical session을 찾지 못했습니다.",
                )
                is IngestionStartResult.Failure -> mutableUiState.value = mutableUiState.value.copy(
                    message = "product candidate 검수를 완료하지 못했습니다: ${verification.issues.joinToString()}",
                )
                is IngestionStartResult.Success,
                is IngestionStartResult.Duplicate -> mutableUiState.value = mutableUiState.value.copy(
                    productCandidateVerifiedKeys = candidateKeys,
                    message = "product candidate 검수를 완료했습니다. PriceTrace 제출을 별도로 실행할 수 있습니다.",
                )
            }
        }
    }

    fun submitProductCandidates() {
        val state = mutableUiState.value
        if (!state.isCanonicalIngestion || state.isSubmittingProductCandidates) return
        if (state.productCandidates.isEmpty()) return
        val candidateKeys = state.productCandidates.map { it.clientKey }.toSet()
        if (!state.productCandidateVerifiedKeys.containsAll(candidateKeys)) {
            mutableUiState.value = state.copy(message = "product candidate를 먼저 검수 완료하세요.")
            return
        }
        if (state.priceTraceSignedInEmail == null) {
            mutableUiState.value = state.copy(message = "연결 설정에서 먼저 PriceTrace에 로그인하세요.")
            return
        }
        val documentId = state.currentDocumentId ?: return
        viewModelScope.launch {
            val envelope = loadIngestionEnvelope(documentId)
            if (envelope == null) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "PriceTrace product candidate canonical envelope를 찾지 못했습니다.",
                )
                return@launch
            }
            val gate = canonicalProjectionEvidenceGate(
                documentId = documentId,
                envelope = envelope,
                projection = IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE,
            )
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(message = verifiedDraftGateMessage(gate))
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(
                isSubmittingProductCandidates = true,
                productCandidateLastError = null,
                message = null,
            )
            try {
                val projection = submitCanonicalProjectionToUi(
                    documentId = documentId,
                    projection = IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE,
                )
                if (projection == null) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isSubmittingProductCandidates = false,
                        productCandidateLastError = "canonical_envelope_missing",
                        message = "PriceTrace product candidate canonical envelope를 찾지 못했습니다.",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingProductCandidates = false,
                    productCandidateLastError = error.message ?: error::class.java.simpleName,
                    message = "PriceTrace product candidate projection을 완료하지 못했습니다.",
                )
            }
        }
    }

    fun submitCanonicalPriceTrace() {
        val state = mutableUiState.value
        val receipt = state.receipt ?: return
        if (!state.isCanonicalIngestion || state.isSubmittingCanonicalPriceTrace) return
        if (state.priceTraceSignedInEmail == null) {
            mutableUiState.value = state.copy(message = "연결 설정에서 먼저 PriceTrace에 로그인하세요.")
            return
        }
        if (receipt.document.source.transcriptionStatus != TranscriptionStatus.USER_VERIFIED) {
            mutableUiState.value = state.copy(message = "검수 완료 후 PriceTrace canonical receipt를 제출할 수 있습니다.")
            return
        }
        val documentId = state.currentDocumentId ?: receipt.document.requireLocalDocumentId()
        viewModelScope.launch {
            val envelope = loadIngestionEnvelope(documentId)
            if (envelope == null) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "PriceTrace canonical envelope를 찾지 못했습니다.",
                )
                return@launch
            }
            val gate = canonicalProjectionEvidenceGate(
                documentId = documentId,
                envelope = envelope,
                projection = IngestionProjection.PRICETRACE_RECEIPT,
            )
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(message = verifiedDraftGateMessage(gate))
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(
                isSubmittingCanonicalPriceTrace = true,
                canonicalPriceTraceLastError = null,
                message = null,
            )
            try {
                val projection = submitCanonicalProjectionToUi(
                    documentId = documentId,
                    projection = IngestionProjection.PRICETRACE_RECEIPT,
                )
                if (projection == null) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isSubmittingCanonicalPriceTrace = false,
                        canonicalPriceTraceLastError = "canonical_envelope_missing",
                        message = "PriceTrace canonical envelope를 찾지 못했습니다.",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingCanonicalPriceTrace = false,
                    canonicalPriceTraceLastError = error.message ?: error::class.java.simpleName,
                    message = "PriceTrace canonical projection을 완료하지 못했습니다.",
                )
            }
        }
    }

    fun submitAllReadyCanonicalProjections() {
        val state = mutableUiState.value
        if (!state.isCanonicalIngestion || state.isSubmittingCanonicalAllReady) return
        val receipt = state.receipt
        val documentId = state.currentDocumentId
            ?: receipt?.document?.requireLocalDocumentId()
            ?: return
        val receiptVerified = receipt?.document?.source?.transcriptionStatus == TranscriptionStatus.USER_VERIFIED
        val nutritionVerified = state.canonicalNutritionCount > 0 &&
            state.canonicalNutritionVerifiedCount == state.canonicalNutritionCount
        val productCandidatesVerified = state.productCandidates.isEmpty() ||
            state.productCandidateVerifiedKeys.containsAll(state.productCandidates.map { it.clientKey }.toSet())
        if (!productCandidatesVerified ||
            (!receiptVerified && (receipt != null || !nutritionVerified))
        ) {
            mutableUiState.value = state.copy(
                message = "Verify the canonical receipt or nutrition artifacts before submitting ready projections.",
            )
            return
        }
        viewModelScope.launch {
            val envelope = loadIngestionEnvelope(documentId)
            if (envelope == null) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "The canonical envelope for ready projections was not found.",
                )
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(
                isSubmittingCanonicalAllReady = true,
                isSubmittingCanonicalPriceTrace = envelope.receipt != null ||
                    envelope.purchaseRecords.any { it.priceTraceSubmissionEligible },
                isSubmittingCashOsReceipt = envelope.receipt != null ||
                    envelope.purchaseRecords.any { it.cashOsTransactionEligible },
                isNutritionPublishing = envelope.nutrition.isNotEmpty(),
                isSubmittingProductCandidates = envelope.productCandidates.isNotEmpty(),
                message = null,
            )
            try {
                val projections = ingestionOrchestrator.submitSelectedProjections(
                    ingestionId = ingestionIdFor(documentId),
                    envelope = envelope,
                    selectedProjections = com.pricetrace.receiptscanner.ingestion.CanonicalProjectionPlanner.deliveryProjections(envelope),
                )
                projections
                    .filter { it.status != ProjectionStatus.DISABLED }
                    .forEach { projection ->
                        applyCanonicalProjectionStateToUi(
                            projection = projection.projection,
                            state = projection,
                            message = canonicalProjectionMessage(projection.projection, projection),
                        )
                    }
                val uploaded = projections.count { it.status == ProjectionStatus.UPLOADED }
                val blocked = projections.count { it.status == ProjectionStatus.BLOCKED }
                val failed = projections.count { it.status == ProjectionStatus.FAILED }
                val priceTraceSummary = projections
                    .firstOrNull { it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION }
                    ?.metadataObject()
                    ?.takeIf { it.booleanValue("sourceSaved") == true }
                    ?.let { metadata ->
                        " PriceTrace source_saved=true, observation_created=" +
                            (metadata.booleanValue("observationCreated")?.toString() ?: "unknown") + "."
                    }
                mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingCanonicalAllReady = false,
                    isSubmittingCanonicalPriceTrace = false,
                    isSubmittingCashOsReceipt = false,
                    isNutritionPublishing = false,
                    isSubmittingProductCandidates = false,
                    message = "Ready canonical projections processed: $uploaded uploaded, $blocked blocked, $failed failed.$priceTraceSummary",
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingCanonicalAllReady = false,
                    isSubmittingCanonicalPriceTrace = false,
                    isSubmittingCashOsReceipt = false,
                    isNutritionPublishing = false,
                    isSubmittingProductCandidates = false,
                    message = error.message ?: "Ready canonical projections could not be completed.",
                )
            }
        }
    }

    /** Opens the nutrition artifact review without publishing anything to Fitness. */
    fun showCanonicalNutritionReview() = openCanonicalNutritionReview(null)

    fun selectCanonicalNutritionReview(key: String) = openCanonicalNutritionReview(key)

    private fun openCanonicalNutritionReview(selectedKey: String?) {
        val state = mutableUiState.value
        if (!state.isCanonicalIngestion || state.canonicalNutritionCount <= 0) return
        val documentId = state.currentDocumentId
            ?: state.receipt?.document?.requireLocalDocumentId()
            ?: return

        viewModelScope.launch {
            nutritionPersistenceJob?.join()
            val envelope = loadIngestionEnvelope(documentId)
            if (envelope == null || envelope.nutrition.isEmpty()) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "검수할 canonical nutrition artifact를 찾지 못했습니다.",
                )
                return@launch
            }
            val ingestionSession = container.ingestionSessionStore.get(ingestionIdFor(documentId))
            val verifiedCount = ingestionSession?.let { verifiedNutritionCount(it, envelope) } ?: 0
            val consumptionVerifiedCount = ingestionSession?.let {
                verifiedConsumptionCount(it, envelope)
            } ?: 0
            val labels = envelope.nutrition.filterIsInstance<IngestionNutrition.ProductLabel>()
            val productLabel = if (selectedKey == null) labels.firstOrNull() else labels.singleOrNull { it.clientKey == selectedKey }
            if (selectedKey != null && productLabel == null) {
                mutableUiState.value = mutableUiState.value.copy(message = "선택한 영양 라벨을 찾지 못했습니다.")
                return@launch
            }
            if (productLabel != null) {
                mutableUiState.value = nutritionState(
                    draft = productLabel.draft,
                    ocrDocument = state.ocrDocument,
                    message = "기준량과 영양성분을 원본과 대조하세요. 저장은 검수 확정 후 진행합니다.",
                    sessionDocumentId = documentId,
                ).copy(
                    isCanonicalIngestion = true,
                    canonicalNutritionReviewKey = productLabel.clientKey,
                    productCandidates = envelope.productCandidates,
                    productBrandResolutionDrafts = ingestionSession?.brandResolutionDrafts.orEmpty(),
                    canonicalNutritionCount = envelope.nutrition.size,
                    canonicalNutritionArtifacts = envelope.nutrition,
                    canonicalNutritionVerifiedCount = verifiedCount,
                    canonicalNutritionVerifiedKeys = ingestionSession?.let { verifiedNutritionKeys(it, envelope) }.orEmpty(),
                    canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(envelope),
                    canonicalConsumptionVerifiedCount = consumptionVerifiedCount,
                )
            } else {
                mutableUiState.value = state.copy(
                    screen = AppScreen.NUTRITION_REVIEW,
                    currentDocumentId = documentId,
                    nutritionDraft = null,
                    canonicalNutritionCount = envelope.nutrition.size,
                    canonicalNutritionArtifacts = envelope.nutrition,
                    canonicalNutritionVerifiedCount = verifiedCount,
                    canonicalNutritionVerifiedKeys = ingestionSession?.let { verifiedNutritionKeys(it, envelope) }.orEmpty(),
                    canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(envelope),
                    canonicalConsumptionVerifiedCount = consumptionVerifiedCount,
                    isNutritionPublishing = false,
                    message = "각 음식 추정치를 원본 음식 사진과 대조한 뒤 항목별로 확인하세요. 아직 Fitness에는 전송하지 않습니다.",
                )
            }
        }
    }

    /** Opens the product candidate review without publishing anything to PriceTrace. */
    fun showProductCandidateReview() {
        val state = mutableUiState.value
        if (!state.isCanonicalIngestion || state.isProductReviewEditing) return
        val documentId = state.currentDocumentId
            ?: state.receipt?.document?.requireLocalDocumentId()
            ?: return
        viewModelScope.launch {
            nutritionPersistenceJob?.join()
            val envelope = loadIngestionEnvelope(documentId)
            if (envelope == null || envelope.productCandidates.isEmpty()) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "검수할 product candidate artifact를 찾지 못했습니다.",
                )
                return@launch
            }
            val ingestionSession = container.ingestionSessionStore.get(ingestionIdFor(documentId))
            val projection = ingestionSession?.projections?.firstOrNull {
                it.projection == IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE
            }
            mutableUiState.value = mutableUiState.value.copy(
                screen = AppScreen.PRODUCT_CANDIDATE_REVIEW,
                currentDocumentId = documentId,
                productCandidates = envelope.productCandidates,
                productBrandResolutionDrafts = ingestionSession?.brandResolutionDrafts.orEmpty(),
                productCandidateVerifiedKeys = ingestionSession?.let { session ->
                    envelope.productCandidates
                        .filter {
                            IngestionArtifactKeys.productCandidate(it.clientKey) in session.verifiedArtifactFingerprints
                        }
                        .map { it.clientKey }
                        .toSet()
                }.orEmpty(),
                isSubmittingProductCandidates = false,
                productCandidateId = projection?.takeIf { it.status == ProjectionStatus.UPLOADED }?.remoteId,
                productCandidateLastError = projection?.lastError,
                productBrandResolutionMetadata = projection?.metadataJson,
                canonicalNutritionCount = envelope.nutrition.size,
                canonicalNutritionArtifacts = envelope.nutrition,
                canonicalNutritionVerifiedCount = ingestionSession?.let {
                    verifiedNutritionCount(it, envelope)
                } ?: 0,
                canonicalNutritionVerifiedKeys = ingestionSession?.let {
                    verifiedNutritionKeys(it, envelope)
                }.orEmpty(),
                canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(envelope),
                canonicalConsumptionVerifiedCount = ingestionSession?.let {
                    verifiedConsumptionCount(it, envelope)
                } ?: 0,
                isConsumptionVerifying = false,
                message = "상품명과 브랜드를 한 번 확인하세요. 다음 단계에서는 영양성분을 검수합니다.",
            )
        }
    }

    /** Opens the explicit consumption review required before a Fitness Meal projection. */
    fun showConsumptionReview() {
        val state = mutableUiState.value
        if (!state.isCanonicalIngestion) return
        val documentId = state.currentDocumentId
            ?: state.receipt?.document?.requireLocalDocumentId()
            ?: return
        viewModelScope.launch {
            val envelope = loadIngestionEnvelope(documentId)
            if (envelope != null && envelope.schemaVersion != YEONSIK_OCR_V2_SCHEMA) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "consumption 항목별 검수는 yeonsik-ocr.v2에서만 지원합니다.",
                )
                return@launch
            }
            if (envelope == null || envelope.consumption.isEmpty()) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "검수할 consumption artifact를 찾지 못했습니다.",
                )
                return@launch
            }
            val ingestionSession = container.ingestionSessionStore.get(ingestionIdFor(documentId))
            mutableUiState.value = mutableUiState.value.copy(
                screen = AppScreen.CONSUMPTION_REVIEW,
                currentDocumentId = documentId,
                canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(envelope),
                canonicalConsumptionVerifiedCount = ingestionSession?.let {
                    verifiedConsumptionCount(it, envelope)
                } ?: 0,
                isConsumptionVerifying = false,
                message = "consumed_at과 각 항목의 amount, unit, amount_status를 원본과 대조하세요.",
            )
        }
    }

    fun updateConsumptionConsumedAt(consumptionClientKey: String, value: String) {
        val consumedAt = value.trim().takeIf(String::isNotBlank)
        if (consumedAt != null && runCatching { OffsetDateTime.parse(consumedAt) }.isFailure) return
        updateConsumption(consumptionClientKey) { consumption ->
            consumption.copy(consumedAt = consumedAt, status = ConsumptionVerificationStatus.UNVERIFIED)
        }
    }

    fun updateConsumptionItemAmount(
        consumptionClientKey: String,
        nutritionClientKey: String,
        value: String,
    ) {
        val rawAmount = value.trim()
        val amount = if (rawAmount.isBlank()) {
            null
        } else {
            rawAmount.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return
        }
        updateConsumption(consumptionClientKey) { consumption ->
            consumption.copy(
                status = ConsumptionVerificationStatus.UNVERIFIED,
                items = consumption.items.map { item ->
                    if (item.nutritionClientKey == nutritionClientKey) item.copy(amount = amount) else item
                },
            )
        }
    }

    fun updateConsumptionItemUnit(
        consumptionClientKey: String,
        nutritionClientKey: String,
        value: String,
    ) {
        val unit = value.trim()
        updateConsumption(consumptionClientKey) { consumption ->
            consumption.copy(
                status = ConsumptionVerificationStatus.UNVERIFIED,
                items = consumption.items.map { item ->
                    if (item.nutritionClientKey == nutritionClientKey) {
                        item.copy(unit = unit.takeIf(String::isNotBlank))
                    } else item
                },
            )
        }
    }

    fun updateConsumptionItemAmountStatus(
        consumptionClientKey: String,
        nutritionClientKey: String,
        value: String,
    ) {
        val amountStatus = value.trim()
        val normalizedStatus = amountStatus.takeIf(String::isNotBlank) ?: "unknown"
        if (normalizedStatus !in CONSUMPTION_AMOUNT_STATUSES) return
        updateConsumption(consumptionClientKey) { consumption ->
            consumption.copy(
                status = ConsumptionVerificationStatus.UNVERIFIED,
                items = consumption.items.map { item ->
                    if (item.nutritionClientKey == nutritionClientKey) {
                        item.copy(amountStatus = normalizedStatus)
                    } else {
                        item
                    }
                },
            )
        }
    }

    private fun updateConsumption(
        consumptionClientKey: String,
        operation: (IngestionConsumption) -> IngestionConsumption,
    ) {
        val documentId = mutableUiState.value.currentDocumentId ?: return
        consumptionPersistenceJob?.cancel()
        consumptionPersistenceJob = viewModelScope.launch {
            try {
                val revision = canonicalRevisionMutex.withLock {
                    val envelope = loadIngestionEnvelope(documentId)
                        ?: return@withLock IngestionStartResult.Failure(listOf("canonical_envelope_missing"))
                    val replaced = envelope.consumption.map { consumption ->
                        if (consumption.clientKey == consumptionClientKey) operation(consumption) else consumption
                    }
                    if (replaced.none { it.clientKey == consumptionClientKey }) {
                        return@withLock IngestionStartResult.Failure(listOf("consumption_artifact_not_found"))
                    }
                    val updated = envelope.copy(consumption = replaced)
                    fileStore.writeText(
                        "${documentId}/ingestion/yeonsik-ocr.json",
                        YeonsikOcrEnvelopeCodec.encode(updated),
                    )
                    ingestionOrchestrator.reviseCanonicalDraft(ingestionIdFor(documentId), updated)
                }
                if (revision is IngestionStartResult.Failure) {
                    mutableUiState.value = mutableUiState.value.copy(
                        message = "수정된 consumption을 저장하지 못했습니다: ${revision.issues.joinToString()}",
                    )
                    return@launch
                }
                refreshConsumptionReviewState(documentId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "수정된 consumption을 저장하지 못했습니다. 다시 검수하세요.",
                )
            }
        }
    }

    /** Explicitly confirms all consumption artifacts; this is the only UI path to USER_VERIFIED. */
    fun confirmConsumptionReview() {
        val state = mutableUiState.value
        if (!state.isCanonicalIngestion || state.isConsumptionVerifying) return
        val documentId = state.currentDocumentId
            ?: state.receipt?.document?.requireLocalDocumentId()
            ?: return
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(isConsumptionVerifying = true, message = null)
            try {
                consumptionPersistenceJob?.join()
                val envelope = loadIngestionEnvelope(documentId)
                if (envelope == null || envelope.schemaVersion != YEONSIK_OCR_V2_SCHEMA || envelope.consumption.isEmpty()) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isConsumptionVerifying = false,
                        message = "확정할 consumption artifact를 찾지 못했습니다.",
                    )
                    return@launch
                }
                val invalid = envelope.consumption.firstOrNull { consumption ->
                    !consumption.isCompleteForFitnessMeal()
                }
                if (invalid != null) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isConsumptionVerifying = false,
                        message = "consumed_at과 각 항목의 amount, unit, amount_status를 모두 확인하세요.",
                    )
                    return@launch
                }
                val verifiedEnvelope = envelope.copy(
                    consumption = envelope.consumption.map {
                        it.copy(status = ConsumptionVerificationStatus.USER_VERIFIED)
                    },
                )
                val evidence = localIngestionEvidence(documentId, verifiedEnvelope)
                val inputOrigin = repository.getSession(documentId)?.inputOrigin ?: InputOrigin.EXTERNAL_JSON
                val artifactKeys = verifiedEnvelope.consumption
                    .map { IngestionArtifactKeys.consumption(it.clientKey) }
                    .toSet() + verifiedEnvelope.consumption
                    .flatMap { it.effectiveNutritionClientKeys }
                    .map(IngestionArtifactKeys::nutrition)
                    .toSet()
                val gate = IngestionEvidenceGate.evaluate(
                    envelope = verifiedEnvelope,
                    evidence = evidence,
                    inputOrigin = inputOrigin,
                    artifactKeys = artifactKeys,
                )
                if (!gate.isAllowed) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isConsumptionVerifying = false,
                        message = "섭취 정보 원본 증거를 먼저 첨부하세요: ${gate.blockingIssues.joinToString()}",
                    )
                    return@launch
                }
                when (val revision = syncCanonicalConsumptionRevision(documentId, verifiedEnvelope.consumption)) {
                    is IngestionStartResult.Failure -> {
                        mutableUiState.value = mutableUiState.value.copy(
                            isConsumptionVerifying = false,
                            message = "consumption 확정본을 저장하지 못했습니다: ${revision.issues.joinToString()}",
                        )
                        return@launch
                    }
                    else -> Unit
                }
                when (val verification = markIngestionConsumptionVerified(documentId)) {
                    is IngestionStartResult.Failure -> {
                        // Keep the explicit user action from becoming an unrecorded server-side
                        // verification if a later lifecycle/evidence check rejects it.
                        syncCanonicalConsumptionRevision(
                            documentId,
                            verifiedEnvelope.consumption.map {
                                it.copy(status = ConsumptionVerificationStatus.UNVERIFIED)
                            },
                        )
                        mutableUiState.value = mutableUiState.value.copy(
                            isConsumptionVerifying = false,
                            message = "consumption 검수를 완료하지 못했습니다: ${verification.issues.joinToString()}",
                        )
                    }
                    is IngestionStartResult.Success,
                    is IngestionStartResult.Duplicate -> {
                        val latestEnvelope = loadIngestionEnvelope(documentId) ?: verifiedEnvelope
                        val latestSession = container.ingestionSessionStore.get(ingestionIdFor(documentId))
                        val latestReceipt = latestEnvelope.receipt
                        val nextScreen = when {
                            latestReceipt != null &&
                                latestReceipt.document.source.transcriptionStatus != TranscriptionStatus.USER_VERIFIED ->
                                AppScreen.FIELD_REVIEW
                            latestReceipt != null -> AppScreen.JSON_PREVIEW
                            latestEnvelope.nutrition.any {
                                it is IngestionNutrition.ProductLabel &&
                                    it.draft.status != NutritionDraftStatus.USER_VERIFIED
                            } ->
                                AppScreen.NUTRITION_REVIEW
                            else -> AppScreen.JSON_PREVIEW
                        }
                        mutableUiState.value = mutableUiState.value.copy(
                            screen = nextScreen,
                            productCandidates = latestEnvelope.productCandidates,
                            canonicalNutritionCount = latestEnvelope.nutrition.size,
                            canonicalNutritionArtifacts = latestEnvelope.nutrition,
                            canonicalNutritionVerifiedCount = latestSession?.let {
                                verifiedNutritionCount(it, latestEnvelope)
                            } ?: 0,
                            canonicalNutritionVerifiedKeys = latestSession?.let {
                                verifiedNutritionKeys(it, latestEnvelope)
                            }.orEmpty(),
                            canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(latestEnvelope),
                            canonicalConsumptionVerifiedCount = latestSession?.let {
                                verifiedConsumptionCount(it, latestEnvelope)
                            } ?: 0,
                            isConsumptionVerifying = false,
                            message = "consumption 검수가 완료되었습니다. 이제 Fitness Meal을 포함한 projection을 실행할 수 있습니다.",
                        )
                    }
                    null -> mutableUiState.value = mutableUiState.value.copy(
                        isConsumptionVerifying = false,
                        message = "consumption 검수 결과를 저장하지 못했습니다. 다시 확인하세요.",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isConsumptionVerifying = false,
                    message = error.message ?: "consumption 검수 저장에 실패했습니다.",
                )
            }
        }
    }

    /** Confirms a ProductLabel artifact locally; this action never publishes to Fitness. */
    fun confirmCanonicalNutritionReview() {
        val state = mutableUiState.value
        val draft = state.nutritionDraft ?: return
        if (!state.isCanonicalIngestion || state.isNutritionPublishing) return
        val validation = NutritionLabelValidator.validate(draft)
        if (!validation.isReadyForUpload) {
            mutableUiState.value = state.copy(
                nutritionValidationErrors = validation.errors,
                message = "필수 상품·영양성분 값을 원본과 대조해 먼저 확정하세요.",
            )
            return
        }
        val documentId = state.currentDocumentId
            ?: state.receipt?.document?.requireLocalDocumentId()
            ?: draft.documentId
        nutritionPersistenceJob?.cancel()
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(isNutritionPublishing = true, message = null)
            try {
                val envelope = loadIngestionEnvelope(documentId)
                val artifact = envelope?.nutrition
                    ?.filterIsInstance<IngestionNutrition.ProductLabel>()
                    ?.singleOrNull { if (state.canonicalNutritionReviewKey != null) it.clientKey == state.canonicalNutritionReviewKey
                        else it.draft.documentId == draft.documentId || it.clientKey == draft.documentId }
                if (envelope == null || artifact == null) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isNutritionPublishing = false,
                        message = "확정할 ProductLabel artifact를 찾지 못했습니다.",
                    )
                    return@launch
                }
                if (LinkedProductReview.hasConflicts(envelope)) {
                    mutableUiState.value = mutableUiState.value.copy(isNutritionPublishing = false,
                        message = "상품 정보의 서로 다른 값을 먼저 확인하세요.")
                    return@launch
                }
                val verified = draft.asUserVerified(OffsetDateTime.now().toString())
                persistNutritionDraftNow(
                    draft = verified,
                    uploadStatus = "local_only",
                    sessionDocumentId = documentId,
                )
                when (val revision = syncCanonicalNutritionRevision(documentId, verified, artifact.clientKey)) {
                    is IngestionStartResult.Failure -> {
                        mutableUiState.value = mutableUiState.value.copy(
                            isNutritionPublishing = false,
                            message = "canonical nutrition revision을 저장하지 못했습니다. 다시 검수해야 합니다: ${revision.issues.joinToString()}",
                        )
                        return@launch
                    }
                    else -> Unit
                }
                when (val verification = markIngestionNutritionVerified(documentId, setOf(artifact.clientKey))) {
                    is IngestionStartResult.Failure -> {
                        mutableUiState.value = mutableUiState.value.copy(
                            isNutritionPublishing = false,
                            message = "ProductLabel 검수를 완료하지 못했습니다: ${verification.issues.joinToString()}",
                        )
                    }
                    is IngestionStartResult.Success,
                    is IngestionStartResult.Duplicate -> {
                        val productVerification = if (envelope.productCandidates.any {
                                it.clientKey == artifact.productClientKey
                            }) {
                            markIngestionProductCandidatesVerified(documentId, setOf(requireNotNull(artifact.productClientKey)))
                        } else {
                            null
                        }
                        if (productVerification is IngestionStartResult.Failure) {
                            mutableUiState.value = mutableUiState.value.copy(
                                isNutritionPublishing = false,
                                message = "ProductLabel은 확인했지만 상품 후보 검수를 완료하지 못했습니다: " +
                                    productVerification.issues.joinToString(),
                            )
                            return@launch
                        }
                        val latestEnvelope = loadIngestionEnvelope(documentId) ?: envelope
                        val latestSession = container.ingestionSessionStore.get(ingestionIdFor(documentId))
                        val latestConsumptionVerifiedCount = latestSession?.let {
                            verifiedConsumptionCount(it, latestEnvelope)
                        } ?: 0
                        val needsConsumptionReview = latestSession?.let {
                            consumptionNeedsReview(it, latestEnvelope)
                        } ?: canonicalConsumptionArtifacts(latestEnvelope).isNotEmpty()
                        mutableUiState.value = nutritionState(
                            draft = verified,
                            ocrDocument = mutableUiState.value.ocrDocument,
                            message = if (needsConsumptionReview) {
                                "ProductLabel과 상품 후보 검수가 완료되었습니다. Fitness Meal 전송 전에 섭취 정보를 검수하세요."
                            } else {
                                "ProductLabel과 연결된 상품 후보 검수가 완료되었습니다. 이제 JSON preview에서 projection을 별도로 실행하세요."
                            },
                            sessionDocumentId = documentId,
                        ).copy(
                            screen = if (needsConsumptionReview) AppScreen.CONSUMPTION_REVIEW else AppScreen.NUTRITION_REVIEW,
                            isCanonicalIngestion = true,
                            canonicalNutritionCount = latestEnvelope.nutrition.size,
                            canonicalNutritionArtifacts = latestEnvelope.nutrition,
                            canonicalNutritionVerifiedCount = latestSession?.let {
                                verifiedNutritionCount(it, latestEnvelope)
                            } ?: 0,
                            canonicalNutritionVerifiedKeys = latestSession?.let {
                                verifiedNutritionKeys(it, latestEnvelope)
                            }.orEmpty(),
                            canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(latestEnvelope),
                            canonicalConsumptionVerifiedCount = latestConsumptionVerifiedCount,
                            isNutritionPublishing = false,
                        )
                    }
                    null -> {
                        mutableUiState.value = mutableUiState.value.copy(
                            isNutritionPublishing = false,
                            message = "ProductLabel 검수 결과를 저장하지 못했습니다. 다시 검수하세요.",
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isNutritionPublishing = false,
                    message = error.message ?: "ProductLabel 검수 저장에 실패했습니다.",
                )
            }
        }
    }

    /** Confirms one restaurant estimate or free meal component locally; publication is separate. */
    fun confirmCanonicalNutritionArtifact(clientKey: String) {
        val state = mutableUiState.value
        if (!state.isCanonicalIngestion || state.isNutritionPublishing) return
        val documentId = state.currentDocumentId
            ?: state.receipt?.document?.requireLocalDocumentId()
            ?: return
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(isNutritionPublishing = true, message = null)
            try {
                val envelope = loadIngestionEnvelope(documentId)
                val artifact = envelope?.nutrition?.firstOrNull { it.clientKey == clientKey }
                if (envelope == null ||
                    (artifact !is IngestionNutrition.RestaurantEstimate &&
                        artifact !is IngestionNutrition.MealComponentEstimate)
                ) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isNutritionPublishing = false,
                        message = "확정할 meal nutrition artifact를 찾지 못했습니다.",
                    )
                    return@launch
                }
                when (val verification = markIngestionNutritionVerified(documentId, setOf(clientKey))) {
                    is IngestionStartResult.Failure -> {
                        mutableUiState.value = mutableUiState.value.copy(
                            isNutritionPublishing = false,
                            message = "meal nutrition 검수를 완료하지 못했습니다: ${verification.issues.joinToString()}",
                        )
                    }
                    is IngestionStartResult.Success,
                    is IngestionStartResult.Duplicate -> {
                        val latestEnvelope = loadIngestionEnvelope(documentId) ?: envelope
                        val latestSession = container.ingestionSessionStore.get(ingestionIdFor(documentId))
                        val verifiedCount = latestSession?.let {
                            verifiedNutritionCount(it, latestEnvelope)
                        } ?: 0
                        val consumptionVerifiedCount = latestSession?.let {
                            verifiedConsumptionCount(it, latestEnvelope)
                        } ?: 0
                        val needsConsumptionReview = latestSession?.let {
                            consumptionNeedsReview(it, latestEnvelope)
                        } ?: canonicalConsumptionArtifacts(latestEnvelope).isNotEmpty()
                        val artifactName = when (val item = artifact) {
                            is IngestionNutrition.RestaurantEstimate -> item.menuName
                            is IngestionNutrition.MealComponentEstimate -> item.menuName
                            else -> clientKey
                        }
                        mutableUiState.value = mutableUiState.value.copy(
                            screen = if (needsConsumptionReview) AppScreen.CONSUMPTION_REVIEW else AppScreen.NUTRITION_REVIEW,
                            nutritionDraft = null,
                            canonicalNutritionCount = latestEnvelope.nutrition.size,
                            canonicalNutritionArtifacts = latestEnvelope.nutrition,
                            canonicalNutritionVerifiedCount = verifiedCount,
                            canonicalNutritionVerifiedKeys = latestSession?.let {
                                verifiedNutritionKeys(it, latestEnvelope)
                            }.orEmpty(),
                            canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(latestEnvelope),
                            canonicalConsumptionVerifiedCount = consumptionVerifiedCount,
                            isNutritionPublishing = false,
                            message = if (verifiedCount == latestEnvelope.nutrition.size) {
                                if (needsConsumptionReview) {
                                    "모든 meal nutrition 검수가 완료되었습니다. Fitness Meal 전송 전에 섭취 정보를 검수하세요."
                                } else {
                                    "모든 meal nutrition 검수가 완료되었습니다. 이제 JSON preview에서 Fitness 저장을 별도로 실행하세요."
                                }
                            } else {
                                "${artifactName} nutrition 검수가 완료되었습니다. 남은 artifact도 확인하세요."
                            },
                        )
                    }
                    null -> {
                        mutableUiState.value = mutableUiState.value.copy(
                            isNutritionPublishing = false,
                            message = "meal nutrition 검수 결과를 저장하지 못했습니다. 다시 확인하세요.",
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isNutritionPublishing = false,
                    message = error.message ?: "meal nutrition 검수 저장에 실패했습니다.",
                )
            }
        }
    }

    fun submitCanonicalFitnessNutrition() {
        val state = mutableUiState.value
        if (!state.isCanonicalIngestion || state.canonicalNutritionCount <= 0) return
        if (state.isNutritionPublishing) return
        if (state.nutritionSignedInEmail == null) {
            mutableUiState.value = state.copy(message = "연결 설정에서 먼저 Fitness에 로그인하세요.")
            return
        }
        val receipt = state.receipt
        val documentId = state.currentDocumentId ?: receipt?.document?.requireLocalDocumentId() ?: return
        viewModelScope.launch {
            val envelope = loadIngestionEnvelope(documentId)
            if (envelope == null || envelope.nutrition.isEmpty()) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "Fitness canonical nutrition artifact를 찾지 못했습니다.",
                )
                return@launch
            }
            val ingestionSession = container.ingestionSessionStore.get(ingestionIdFor(documentId))
            val verifiedNutritionCount = ingestionSession?.let { verifiedNutritionCount(it, envelope) } ?: 0
            if (verifiedNutritionCount < envelope.nutrition.size) {
                mutableUiState.value = mutableUiState.value.copy(
                    canonicalNutritionVerifiedCount = verifiedNutritionCount,
                    message = "각 nutrition artifact를 원본과 대조해 별도로 확정한 뒤 Fitness에 저장하세요.",
                )
                return@launch
            }
            val gate = canonicalProjectionEvidenceGate(
                documentId = documentId,
                envelope = envelope,
                projection = IngestionProjection.FITNESS_NUTRITION,
            )
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(message = verifiedDraftGateMessage(gate))
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(
                isNutritionPublishing = true,
                message = null,
            )
            try {
                val projection = submitCanonicalProjectionToUi(
                    documentId = documentId,
                    projection = IngestionProjection.FITNESS_NUTRITION,
                )
                if (projection == null) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isNutritionPublishing = false,
                        message = "Fitness canonical envelope를 찾지 못했습니다.",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isNutritionPublishing = false,
                    message = error.message ?: "Fitness canonical nutrition projection을 완료하지 못했습니다.",
                )
            }
        }
    }
    fun submitCashOsReceipt() {
        val state = mutableUiState.value
        val receipt = state.receipt ?: return
        if (state.isSubmittingCashOsReceipt) return
        if (receipt.document.source.transcriptionStatus != TranscriptionStatus.USER_VERIFIED) {
            mutableUiState.value = state.copy(message = "user_verified 영수증만 CashOS에 기록할 수 있습니다.")
            return
        }
        if (state.cashOsSignedInEmail == null) {
            mutableUiState.value = state.copy(message = "연결 설정에서 CashOS에 먼저 로그인하세요.")
            return
        }
        val documentId = receipt.document.requireLocalDocumentId()
        viewModelScope.launch {
            val envelope = loadIngestionEnvelope(documentId)
            if (envelope == null) {
                submitLegacyCashOsReceipt()
                return@launch
            }
            val gate = canonicalProjectionEvidenceGate(
                documentId = documentId,
                envelope = envelope,
                projection = IngestionProjection.CASHOS_RECEIPT,
            )
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(message = verifiedDraftGateMessage(gate))
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(
                isSubmittingCashOsReceipt = true,
                cashOsReceiptLastError = null,
                message = null,
            )
            try {
                val projection = submitCanonicalProjectionToUi(
                    documentId = documentId,
                    projection = IngestionProjection.CASHOS_RECEIPT,
                )
                if (projection == null) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isSubmittingCashOsReceipt = false,
                        cashOsReceiptLastError = "canonical_envelope_missing",
                        message = "CashOS canonical envelope를 찾지 못했습니다.",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingCashOsReceipt = false,
                    cashOsReceiptLastError = error.message ?: error::class.java.simpleName,
                    message = "CashOS canonical projection을 완료하지 못했습니다.",
                )
            }
        }
    }
    private fun cashOsPayload(receipt: ReceiptV2): CashOsReceiptSubmitPayload {
        val documentId = receipt.document.requireLocalDocumentId()
        val ledgerEntryId = mutableUiState.value.cashOsLedgerEntryId?.trim()?.takeIf(String::isNotBlank)
            ?: error("CashOS 전송 전 연결할 원장 항목을 선택하세요.")
        val merchantName = requireNotNull(receipt.merchant.name?.trim()?.takeIf(String::isNotBlank)) {
            "CashOS 기록에는 판매처 이름이 필요합니다."
        }
        val purchaseDate = receipt.document.issuedOn ?: receipt.document.issuedAt?.take(10)
            ?: error("CashOS 기록에는 구매일이 필요합니다.")
        val grandTotal = requireNotNull(receipt.totals.grandTotalAmountMinor) {
            "CashOS 기록에는 최종 결제금액이 필요합니다."
        }.toIntExact("CashOS 기록에는 Int 범위의 KRW 금액이 필요합니다.")
        val lines = receipt.lineItems.map { item ->
            val net = requireNotNull(item.netAmountMinor) { "CashOS 기록 전에 모든 영수증 품목의 순금액을 확인하세요." }
                .toIntExact("CashOS 품목 금액이 지원 범위를 벗어났습니다.")
            require(net >= 0) { "CashOS v2 연결은 음수 품목을 별도 확인 후 처리해야 합니다." }
            fun identity(scheme: String): String? = item.identifiers.firstOrNull {
                it.scheme.equals(scheme, ignoreCase = true)
            }?.value?.trim()?.takeIf(String::isNotBlank)
            CashOsReceiptSubmitItem(
                receiptItemId = item.id,
                descriptionSnapshot = requireNotNull(item.description?.trim()?.takeIf(String::isNotBlank)) {
                    "CashOS 기록 전에 모든 영수증 품목명을 확인하세요."
                },
                quantity = requireNotNull(item.quantity?.value) { "CashOS 기록 전에 모든 영수증 수량을 확인하세요." },
                unit = item.quantity?.unit?.wireValue ?: "each",
                unitPriceKrw = (item.unitPriceAmountMinor ?: net.toLong()).toIntExact("CashOS 단가가 지원 범위를 벗어났습니다."),
                totalPriceKrw = net,
                lineType = item.type.wireValue,
                restaurantMenuId = identity("restaurant_menu_id"),
                catalogProductId = identity("catalog_product_id"),
                priceTraceCatalogProductId = identity("pricetrace_catalog_product_id"),
                nutritionFoodId = identity("nutrition_food_id"),
            )
        }
        require(lines.sumOf { it.totalPriceKrw } == grandTotal) { "CashOS 연결 전 품목 합계와 결제 총액을 일치시켜야 합니다." }
        val revision = ReceiptV2Json.revisionHash(receipt)
        val selectedPlace = receipt.placeResolution.selectedCandidate
        return CashOsReceiptSubmitPayload(
            idempotencyKey = StableIds.sha256("cashos:v2:retry|$ledgerEntryId|$documentId|$revision"),
            ledgerEntryId = ledgerEntryId,
            documentId = documentId,
            receiptRevision = revision,
            receiptFingerprint = StableIds.sha256("cashos:v2:payload|$documentId|$revision"),
            merchantName = merchantName,
            branchName = receipt.merchant.branchName?.trim()?.takeIf(String::isNotBlank),
            purchaseLocalDate = purchaseDate,
            purchaseLocalTime = receipt.document.source.purchaseLocalTime(),
            totalAmountKrw = grandTotal,
            items = lines,
            restaurantId = selectedPlace?.restaurantId,
            restaurantLocationId = selectedPlace?.restaurantLocationId,
        )
    }

    private fun Long.toIntExact(message: String): Int {
        require(this in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { message }
        return toInt()
    }
    private fun ingestionIdFor(documentId: String): String = "ingestion:$documentId"

    private suspend fun loadIngestionEnvelope(documentId: String): YeonsikOcrEnvelope? {
        val session = container.ingestionSessionStore.get(ingestionIdFor(documentId)) ?: return null
        return try {
            YeonsikOcrEnvelopeCodec.decode(
                fileStore.readBytes(session.envelopeStorageKey).toString(Charsets.UTF_8),
                documentId,
                preservePersistedVerification = true,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun verifiedNutritionCount(
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
    ): Int = envelope.nutrition.count { item ->
        IngestionArtifactKeys.nutrition(item.clientKey) in session.verifiedArtifactFingerprints
    }

    private fun verifiedNutritionKeys(
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
    ): Set<String> = envelope.nutrition
        .filter { item -> IngestionArtifactKeys.nutrition(item.clientKey) in session.verifiedArtifactFingerprints }
        .map { it.clientKey }
        .toSet()

    private fun verifiedConsumptionCount(
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
    ): Int = canonicalConsumptionArtifacts(envelope).count { item ->
        item.status == ConsumptionVerificationStatus.USER_VERIFIED &&
            IngestionArtifactKeys.consumption(item.clientKey) in session.verifiedArtifactFingerprints
    }

    private fun consumptionNeedsReview(
        session: IngestionSession,
        envelope: YeonsikOcrEnvelope,
    ): Boolean = canonicalConsumptionArtifacts(envelope).isNotEmpty() &&
        verifiedConsumptionCount(session, envelope) < canonicalConsumptionArtifacts(envelope).size

    private fun canonicalConsumptionArtifacts(envelope: YeonsikOcrEnvelope): List<IngestionConsumption> =
        envelope.consumption.takeIf { envelope.schemaVersion == YEONSIK_OCR_V2_SCHEMA }.orEmpty()

    private suspend fun syncCanonicalReceiptRevision(documentId: String, receipt: ReceiptV2): IngestionStartResult? =
        canonicalRevisionMutex.withLock {
            val envelope = loadIngestionEnvelope(documentId) ?: return@withLock null
            val updated = envelope.copy(receipt = receipt)
            val key = "${documentId}/ingestion/yeonsik-ocr.json"
            fileStore.writeText(key, YeonsikOcrEnvelopeCodec.encode(updated))
            ingestionOrchestrator.reviseCanonicalDraft(ingestionIdFor(documentId), updated)
        }

    private suspend fun syncCanonicalNutritionRevision(
        documentId: String,
        draft: NutritionLabelDraft,
        nutritionClientKey: String? = null,
    ): IngestionStartResult? = canonicalRevisionMutex.withLock {
        val envelope = loadIngestionEnvelope(documentId) ?: return@withLock null
        val label = envelope.nutrition.filterIsInstance<IngestionNutrition.ProductLabel>().singleOrNull {
            if (nutritionClientKey != null) it.clientKey == nutritionClientKey
            else it.draft.documentId == draft.documentId || it.clientKey == draft.documentId
        } ?: return@withLock IngestionStartResult.Failure(listOf("nutrition_artifact_not_found_or_ambiguous"))
        val updated = envelope.copy(nutrition = envelope.nutrition.map { item ->
            if (item.clientKey == label.clientKey) label.copy(draft = draft) else item
        })
        val key = "${documentId}/ingestion/yeonsik-ocr.json"
        fileStore.writeText(key, YeonsikOcrEnvelopeCodec.encode(updated))
        ingestionOrchestrator.reviseCanonicalDraft(ingestionIdFor(documentId), updated)
    }

    private suspend fun syncCanonicalConsumptionRevision(
        documentId: String,
        consumption: List<IngestionConsumption>,
    ): IngestionStartResult? = canonicalRevisionMutex.withLock {
        val envelope = loadIngestionEnvelope(documentId) ?: return@withLock null
        require(envelope.schemaVersion == YEONSIK_OCR_V2_SCHEMA) {
            "consumption review requires yeonsik-ocr.v2"
        }
        val updated = envelope.copy(consumption = consumption)
        val key = "${documentId}/ingestion/yeonsik-ocr.json"
        fileStore.writeText(key, YeonsikOcrEnvelopeCodec.encode(updated))
        ingestionOrchestrator.reviseCanonicalDraft(ingestionIdFor(documentId), updated)
    }

    private suspend fun refreshConsumptionReviewState(documentId: String) {
        val envelope = loadIngestionEnvelope(documentId) ?: return
        val session = container.ingestionSessionStore.get(ingestionIdFor(documentId)) ?: return
        if (mutableUiState.value.currentDocumentId != documentId) return
        mutableUiState.value = mutableUiState.value.copy(
            canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(envelope),
            canonicalConsumptionVerifiedCount = verifiedConsumptionCount(session, envelope),
            isConsumptionVerifying = false,
        )
    }

    private suspend fun submitCanonicalProjectionToUi(
        documentId: String,
        projection: IngestionProjection,
    ): ProjectionState? {
        val envelope = loadIngestionEnvelope(documentId) ?: return null
        val state = ingestionOrchestrator.submitProjection(ingestionIdFor(documentId), projection, envelope)
        val metadata = state.metadataObject()
        val current = mutableUiState.value
        val message = when (state.status) {
            ProjectionStatus.UPLOADED,
            ProjectionStatus.BLOCKED -> canonicalProjectionMessage(projection, state)
            ProjectionStatus.FAILED -> "${projection.wireValue} projection에 실패했습니다. 같은 idempotency key로 재시도할 수 있습니다."
            else -> state.lastError
        }
        mutableUiState.value = when (projection) {
            IngestionProjection.CASHOS_RECEIPT -> current.copy(
                isSubmittingCashOsReceipt = false,
                cashOsLedgerEntryId = metadata?.stringValue("ledger_entry_id") ?: current.cashOsLedgerEntryId,
                cashOsReceiptId = state.remoteId ?: current.cashOsReceiptId,
                cashOsAccountResolution = metadata?.stringValue("account_resolution") ?: current.cashOsAccountResolution,
                cashOsAccountCandidateIds = metadata?.stringValues("account_candidate_ids") ?: current.cashOsAccountCandidateIds,
                cashOsReceiptLastError = state.lastError,
                message = message,
            )
            IngestionProjection.PRICETRACE_RECEIPT -> current.copy(
                isSubmittingRestaurantReceipt = false,
                isSubmittingCanonicalPriceTrace = false,
                canonicalPriceTraceReceiptId = state.remoteId ?: current.canonicalPriceTraceReceiptId,
                canonicalPriceTraceLastError = state.lastError,
                restaurantReceiptId = state.remoteId ?: current.restaurantReceiptId,
                restaurantReceiptLastError = state.lastError,
                message = message,
            )
            IngestionProjection.PRICETRACE_MERCHANT_CANDIDATE -> current.copy(
                isSubmittingMerchantCandidate = false,
                merchantCandidateId = state.remoteId ?: current.merchantCandidateId,
                merchantCandidateLastError = state.lastError,
                message = message,
            )
            IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE -> current.copy(
                isSubmittingProductCandidates = false,
                productCandidateId = state.takeIf { it.status == ProjectionStatus.UPLOADED }?.remoteId,
                productCandidateLastError = state.lastError,
                productBrandResolutionMetadata = state.metadataJson,
                message = message,
            )
            IngestionProjection.FITNESS_NUTRITION -> current.copy(
                isNutritionPublishing = false,
                message = message,
            )
            else -> current.copy(message = message)
        }
        return state
    }

    private fun applyCanonicalProjectionStateToUi(
        projection: IngestionProjection,
        state: ProjectionState,
        message: String?,
    ) {
        val metadata = state.metadataObject()
        val current = mutableUiState.value
        mutableUiState.value = when (projection) {
            IngestionProjection.CASHOS_RECEIPT -> current.copy(
                isSubmittingCashOsReceipt = false,
                cashOsLedgerEntryId = metadata?.stringValue("ledger_entry_id") ?: current.cashOsLedgerEntryId,
                cashOsReceiptId = state.remoteId ?: current.cashOsReceiptId,
                cashOsAccountResolution = metadata?.stringValue("account_resolution") ?: current.cashOsAccountResolution,
                cashOsAccountCandidateIds = metadata?.stringValues("account_candidate_ids") ?: current.cashOsAccountCandidateIds,
                cashOsReceiptLastError = state.lastError,
                message = message,
            )
            IngestionProjection.PRICETRACE_RECEIPT -> current.copy(
                isSubmittingRestaurantReceipt = false,
                isSubmittingCanonicalPriceTrace = false,
                canonicalPriceTraceReceiptId = state.remoteId ?: current.canonicalPriceTraceReceiptId,
                canonicalPriceTraceLastError = state.lastError,
                restaurantReceiptId = state.remoteId ?: current.restaurantReceiptId,
                restaurantReceiptLastError = state.lastError,
                message = message,
            )
            IngestionProjection.PRICETRACE_MERCHANT_CANDIDATE -> current.copy(
                isSubmittingMerchantCandidate = false,
                merchantCandidateId = state.remoteId ?: current.merchantCandidateId,
                merchantCandidateLastError = state.lastError,
                message = message,
            )
            IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE -> current.copy(
                isSubmittingProductCandidates = false,
                productCandidateId = state.takeIf { it.status == ProjectionStatus.UPLOADED }?.remoteId,
                productCandidateLastError = state.lastError,
                productBrandResolutionMetadata = state.metadataJson,
                message = message,
            )
            IngestionProjection.FITNESS_NUTRITION -> current.copy(
                isNutritionPublishing = false,
                message = message,
            )
            else -> current.copy(message = message)
        }
    }

    private fun canonicalProjectionMessage(
        projection: IngestionProjection,
        state: ProjectionState,
    ): String? = when (state.status) {
        ProjectionStatus.UPLOADED -> if (projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION &&
            state.metadataObject()?.booleanValue("sourceSaved") == true
        ) {
            if (state.metadataObject()?.booleanValue("observationCreated") == true) {
                "PriceTrace purchase source와 price observation 생성을 완료했습니다.${state.remoteId?.let { " ($it)" }.orEmpty()}"
            } else {
                "PriceTrace purchase source는 저장했지만 price observation은 생성되지 않았습니다. seller/date/status/price evidence를 확인하세요."
            }
        } else {
            "${projection.wireValue} canonical projection completed.${state.remoteId?.let { " ($it)" }.orEmpty()}"
        }
        ProjectionStatus.BLOCKED -> if (
            projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION &&
            state.metadataObject()?.booleanValue("sourceSaved") == true &&
            state.metadataObject()?.booleanValue("observationCreated") != true
        ) {
            "PriceTrace purchase source는 저장했지만 price observation은 생성되지 않았습니다. seller/date/status/price evidence를 확인하세요."
        } else {
            "${projection.wireValue} projection is blocked: ${state.lastError.orEmpty()}"
        }
        ProjectionStatus.FAILED -> "${projection.wireValue} projection failed. Retry with the same idempotency key."
        else -> state.lastError
    }

    private fun ProjectionState.metadataObject(): kotlinx.serialization.json.JsonObject? = metadataJson?.let { value ->
        runCatching { Json.parseToJsonElement(value).jsonObject }.getOrNull()
    }

    private fun kotlinx.serialization.json.JsonObject.stringValue(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)

    private fun kotlinx.serialization.json.JsonObject.booleanValue(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

    private fun kotlinx.serialization.json.JsonObject.stringValues(key: String): List<String> =
        this[key]?.let { element ->
            runCatching { element.jsonArray.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }.getOrDefault(emptyList())
        } ?: emptyList()
    private fun fallbackEvidenceType(envelope: YeonsikOcrEnvelope, pageIndex: Int): SourceAttachmentType {
        val artifactTypes = buildList {
            if (envelope.receipt != null) add(SourceAttachmentType.RECEIPT)
            if (envelope.nutrition.any { it is IngestionNutrition.ProductLabel }) {
                add(SourceAttachmentType.NUTRITION_LABEL)
            }
            if (envelope.nutrition.any { it is IngestionNutrition.RestaurantEstimate }) {
                add(SourceAttachmentType.FOOD_PHOTO)
            }
            if (envelope.nutrition.any { it is IngestionNutrition.MealComponentEstimate }) {
                add(SourceAttachmentType.FOOD_PHOTO)
            }
            if (envelope.productCandidates.isNotEmpty()) {
                add(SourceAttachmentType.PRODUCT_PHOTO)
            }
        }
        return artifactTypes.getOrElse(pageIndex) { artifactTypes.lastOrNull() ?: SourceAttachmentType.RECEIPT }
    }
    private suspend fun localIngestionEvidence(documentId: String, envelope: YeonsikOcrEnvelope): List<LocalEvidence> =
        repository.getPages(documentId).mapIndexed { index, page ->
            val sourceAttachment = envelope.source.sourceFiles.getOrNull(index)
            val type = sourceAttachment?.type ?: fallbackEvidenceType(envelope, index)
            val logicalAttachmentId = sourceAttachment?.id.takeIf {
                envelope.schemaVersion in setOf(YEONSIK_OCR_V4_SCHEMA, com.pricetrace.receiptscanner.ingestion.YEONSIK_OCR_V5_SCHEMA)
            }
            val readable = try {
                fileStore.readBytes(page.storageKey).isNotEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            LocalEvidence(
                attachmentId = logicalAttachmentId ?: page.id,
                type = type,
                fileReadable = readable,
                pageId = page.id,
            )
        }

    private suspend fun syncIngestionEvidence(documentId: String): List<LocalEvidence>? {
        val current = container.ingestionSessionStore.get(ingestionIdFor(documentId)) ?: return null
        val envelope = loadIngestionEnvelope(documentId) ?: return null
        val evidence = localIngestionEvidence(documentId, envelope)
        container.ingestionSessionStore.save(current.copy(attachments = evidence, updatedAt = OffsetDateTime.now().toString()))
        return evidence
    }

    private suspend fun markIngestionVerified(documentId: String): IngestionStartResult? {
        val current = container.ingestionSessionStore.get(ingestionIdFor(documentId)) ?: return null
        val envelope = loadIngestionEnvelope(documentId) ?: return null
        val evidence = localIngestionEvidence(documentId, envelope)
        container.ingestionSessionStore.save(current.copy(attachments = evidence, updatedAt = OffsetDateTime.now().toString()))
        val inputOrigin = repository.getSession(documentId)?.inputOrigin ?: InputOrigin.EXTERNAL_JSON
        return when {
            envelope.receipt != null -> ingestionOrchestrator.markReceiptVerified(
                ingestionIdFor(documentId), envelope, evidence, inputOrigin,
            )
            envelope.nutrition.isNotEmpty() -> ingestionOrchestrator.markNutritionVerified(
                ingestionIdFor(documentId), envelope, evidence, inputOrigin = inputOrigin,
            )
            else -> ingestionOrchestrator.markUserVerified(
                ingestionIdFor(documentId), envelope, evidence, inputOrigin,
            )
        }
    }

    private suspend fun markIngestionNutritionVerified(
        documentId: String,
        nutritionClientKeys: Set<String>? = null,
    ): IngestionStartResult? {
        val current = container.ingestionSessionStore.get(ingestionIdFor(documentId)) ?: return null
        val envelope = loadIngestionEnvelope(documentId) ?: return null
        if (envelope.nutrition.isEmpty()) return IngestionStartResult.Failure(listOf("nutrition_artifact_missing"))
        val requestedKeys = nutritionClientKeys ?: envelope.nutrition.map { it.clientKey }.toSet()
        val evidence = localIngestionEvidence(documentId, envelope)
        container.ingestionSessionStore.save(current.copy(attachments = evidence, updatedAt = OffsetDateTime.now().toString()))
        val inputOrigin = repository.getSession(documentId)?.inputOrigin ?: InputOrigin.EXTERNAL_JSON
        return ingestionOrchestrator.markNutritionVerified(
            ingestionId = ingestionIdFor(documentId),
            envelope = envelope,
            evidence = evidence,
            nutritionClientKeys = requestedKeys,
            inputOrigin = inputOrigin,
        )
    }

    private suspend fun markIngestionConsumptionVerified(documentId: String): IngestionStartResult? {
        val current = container.ingestionSessionStore.get(ingestionIdFor(documentId)) ?: return null
        val envelope = loadIngestionEnvelope(documentId) ?: return null
        if (envelope.schemaVersion != YEONSIK_OCR_V2_SCHEMA) {
            return IngestionStartResult.Failure(listOf("fitness_meal_requires_yeonsik_ocr_v2"))
        }
        if (envelope.consumption.isEmpty()) {
            return IngestionStartResult.Failure(listOf("consumption_artifact_missing"))
        }
        val evidence = localIngestionEvidence(documentId, envelope)
        container.ingestionSessionStore.save(
            current.copy(attachments = evidence, updatedAt = OffsetDateTime.now().toString()),
        )
        val inputOrigin = repository.getSession(documentId)?.inputOrigin ?: InputOrigin.EXTERNAL_JSON
        return ingestionOrchestrator.markConsumptionVerified(
            ingestionId = ingestionIdFor(documentId),
            envelope = envelope,
            evidence = evidence,
            inputOrigin = inputOrigin,
        )
    }

    private suspend fun markIngestionProductCandidatesVerified(
        documentId: String,
        productClientKeys: Set<String>? = null,
    ): IngestionStartResult? {
        val current = container.ingestionSessionStore.get(ingestionIdFor(documentId)) ?: return null
        val envelope = loadIngestionEnvelope(documentId) ?: return null
        if (envelope.productCandidates.isEmpty()) return IngestionStartResult.Success(current)
        val requestedKeys = productClientKeys ?: envelope.productCandidates.map { it.clientKey }.toSet()
        if (requestedKeys.isEmpty()) return IngestionStartResult.Success(current)
        val evidence = localIngestionEvidence(documentId, envelope)
        container.ingestionSessionStore.save(current.copy(attachments = evidence, updatedAt = OffsetDateTime.now().toString()))
        val inputOrigin = repository.getSession(documentId)?.inputOrigin ?: InputOrigin.EXTERNAL_JSON
        return ingestionOrchestrator.markProductCandidatesVerified(
            ingestionId = ingestionIdFor(documentId),
            envelope = envelope,
            evidence = evidence,
            productClientKeys = requestedKeys,
            inputOrigin = inputOrigin,
        )
    }
    private suspend fun recordProjectionUploaded(
        documentId: String,
        projection: IngestionProjection,
        remoteId: String,
        idempotencyKey: String? = null,
    ) {
        if (container.ingestionSessionStore.get(ingestionIdFor(documentId)) == null) return
        try {
            ingestionOrchestrator.recordProjectionUploaded(ingestionIdFor(documentId), projection, remoteId, idempotencyKey)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The canonical result is already persisted by the owning publisher.
        }
    }

    private suspend fun recordProjectionFailure(
        documentId: String,
        projection: IngestionProjection,
        message: String,
        idempotencyKey: String? = null,
    ) {
        if (container.ingestionSessionStore.get(ingestionIdFor(documentId)) == null) return
        try {
            ingestionOrchestrator.recordProjectionFailure(ingestionIdFor(documentId), projection, message, idempotencyKey)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the publisher-owned retry state even if lifecycle metadata cannot be updated.
        }
    }


    private suspend fun currentVerificationGate(documentId: String): VerifiedDraftGateResult {
        val session = repository.getSession(documentId)
            ?: return VerifiedDraftGateResult(false, VerifiedDraftGateFailure.SOURCE_IMAGE_REQUIRED)
        val pages = repository.getPages(documentId)
        val allFilesReadable = pages.isNotEmpty() && pages.all { page ->
            runCatching { fileStore.readBytes(page.storageKey).isNotEmpty() }.getOrDefault(false)
        }
        return VerifiedDraftGate.evaluate(
            inputOrigin = session.inputOrigin,
            localPageCount = pages.size,
            allLocalPageFilesReadable = allFilesReadable,
        )
    }

    private suspend fun canonicalProjectionEvidenceGate(
        documentId: String,
        envelope: YeonsikOcrEnvelope,
        projection: IngestionProjection,
    ): VerifiedDraftGateResult {
        val session = repository.getSession(documentId)
            ?: return VerifiedDraftGateResult(false, VerifiedDraftGateFailure.SOURCE_IMAGE_REQUIRED)
        val artifactKeys = when (projection) {
            IngestionProjection.PRICETRACE_RECEIPT -> setOf(IngestionArtifactKeys.RECEIPT)
            IngestionProjection.PRICETRACE_PRICE_OBSERVATION -> if (envelope.schemaVersion in setOf(YEONSIK_OCR_V4_SCHEMA, com.pricetrace.receiptscanner.ingestion.YEONSIK_OCR_V5_SCHEMA)) {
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
            } else {
                setOf(IngestionArtifactKeys.RECEIPT)
            }
            IngestionProjection.CASHOS_RECEIPT -> setOf(IngestionArtifactKeys.RECEIPT, IngestionArtifactKeys.CASHOS_HINTS)
            IngestionProjection.CASHOS_TRANSACTION -> envelope.purchaseRecords
                .map { IngestionArtifactKeys.purchaseRecord(it.clientKey) }
                .toSet()
            IngestionProjection.FITNESS_NUTRITION -> envelope.nutrition
                .map { IngestionArtifactKeys.nutrition(it.clientKey) }
                .toSet()
            IngestionProjection.FITNESS_MEAL -> buildSet {
                addAll(envelope.nutrition.map { IngestionArtifactKeys.nutrition(it.clientKey) })
                addAll(envelope.consumption.map { IngestionArtifactKeys.consumption(it.clientKey) })
            }
            IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE -> envelope.productCandidates
                .map { IngestionArtifactKeys.productCandidate(it.clientKey) }
                .toSet()
            IngestionProjection.FITNESS_PRODUCT_NUTRITION_LINK -> buildSet {
                addAll(envelope.productCandidates.map { IngestionArtifactKeys.productCandidate(it.clientKey) })
                addAll(envelope.nutrition.map { IngestionArtifactKeys.nutrition(it.clientKey) })
            }
            IngestionProjection.PRICETRACE_MERCHANT_CANDIDATE -> setOf(IngestionArtifactKeys.MERCHANT_CANDIDATE)
        }
        val result = IngestionEvidenceGate.evaluate(
            envelope = envelope,
            evidence = localIngestionEvidence(documentId, envelope),
            inputOrigin = session.inputOrigin,
            artifactKeys = artifactKeys,
        )
        if (result.isAllowed) return VerifiedDraftGateResult.ALLOWED
        val failure = if (result.blockingIssues.any { it == "source_image_unreadable" }) {
            VerifiedDraftGateFailure.SOURCE_IMAGE_UNREADABLE
        } else {
            VerifiedDraftGateFailure.SOURCE_IMAGE_REQUIRED
        }
        return VerifiedDraftGateResult(false, failure)
    }

    private fun verifiedDraftGateMessage(result: VerifiedDraftGateResult): String = when (result.failure) {
        VerifiedDraftGateFailure.SOURCE_IMAGE_REQUIRED -> "원본 이미지를 첨부한 뒤 확정하세요."
        VerifiedDraftGateFailure.SOURCE_IMAGE_UNREADABLE -> "원본 이미지를 읽을 수 없습니다. 다시 첨부한 뒤 확정하세요."
        null -> ""
    }
    fun confirmAndPublishNutrition() {
        val state = mutableUiState.value
        val currentDraft = state.nutritionDraft ?: return
        if (state.isNutritionPublishing || state.isNutritionSigningIn) return
        val validation = NutritionLabelValidator.validate(currentDraft)
        if (!validation.isReadyForUpload) {
            mutableUiState.value = state.copy(
                nutritionValidationErrors = validation.errors,
                message = "필수 상품·영양성분 값을 원본과 대조해 먼저 확정하세요.",
            )
            return
        }
        nutritionPersistenceJob?.cancel()
        viewModelScope.launch {
            val sessionDocumentId = mutableUiState.value.currentDocumentId ?: currentDraft.documentId
            val gate = currentVerificationGate(sessionDocumentId)
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(
                    nutritionValidationErrors = validation.errors,
                    message = verifiedDraftGateMessage(gate),
                )
                return@launch
            }
            val latestDraft = mutableUiState.value.nutritionDraft ?: currentDraft
            val latestValidation = NutritionLabelValidator.validate(latestDraft)
            if (!latestValidation.isReadyForUpload) {
                mutableUiState.value = mutableUiState.value.copy(
                    nutritionValidationErrors = latestValidation.errors,
                    message = "필수 상품·영양성분 값을 원본과 대조해 먼저 확정하세요.",
                )
                return@launch
            }
            val verifiedAt = latestDraft.confirmedAt ?: OffsetDateTime.now().toString()
            val verified = latestDraft.asUserVerified(verifiedAt)
            mutableUiState.value = nutritionState(
                draft = verified,
                ocrDocument = state.ocrDocument,
                message = null,
            ).copy(isNutritionPublishing = true)
            try {
                persistNutritionDraftNow(verified, uploadStatus = "pending")
                val integratedEnvelope = loadIngestionEnvelope(sessionDocumentId)
                if (integratedEnvelope != null) {
                    val canonicalRevision = syncCanonicalNutritionRevision(sessionDocumentId, verified)
                    if (canonicalRevision is IngestionStartResult.Failure) {
                        persistNutritionDraftNow(latestDraft, uploadStatus = "local_only")
                        mutableUiState.value = nutritionState(
                            draft = latestDraft,
                            ocrDocument = state.ocrDocument,
                            message = "canonical nutrition envelope 갱신에 실패했습니다: ${canonicalRevision.issues.joinToString()}",
                        )
                        return@launch
                    }
                    val ingestionVerification = markIngestionNutritionVerified(sessionDocumentId)
                    if (ingestionVerification is IngestionStartResult.Failure) {
                        persistNutritionDraftNow(latestDraft, uploadStatus = "local_only")
                        mutableUiState.value = nutritionState(
                            draft = latestDraft,
                            ocrDocument = state.ocrDocument,
                            message = "통합 입력 검증을 완료하지 못했습니다: ${ingestionVerification.issues.joinToString()}",
                        )
                        return@launch
                    }
                    val finalGate = currentVerificationGate(sessionDocumentId)
                    if (!finalGate.isAllowed) {
                        persistNutritionDraftNow(latestDraft, uploadStatus = "local_only")
                        mutableUiState.value = nutritionState(
                            draft = latestDraft,
                            ocrDocument = state.ocrDocument,
                            message = verifiedDraftGateMessage(finalGate),
                        )
                        return@launch
                    }
                    val projection = submitCanonicalProjectionToUi(
                        documentId = sessionDocumentId,
                        projection = IngestionProjection.FITNESS_NUTRITION,
                    )
                    if (projection?.status == ProjectionStatus.UPLOADED) {
                        updateNutritionSessionPublication(verified, "uploaded", null)
                        mutableUiState.value = nutritionState(
                            draft = verified,
                            ocrDocument = state.ocrDocument,
                            message = "Fitness에 ${projection.remoteId.orEmpty()} canonical nutrition을 저장했습니다.",
                        )
                    } else {
                        val error = projection?.lastError ?: "fitness_projection_unavailable"
                        updateNutritionSessionPublication(verified, "failed", error)
                        mutableUiState.value = nutritionState(
                            draft = verified,
                            ocrDocument = state.ocrDocument,
                            message = "Fitness canonical projection 실패: $error. 같은 입력으로 재시도할 수 있습니다.",
                        )
                    }
                    return@launch
                }
                val ingestionVerification = markIngestionVerified(sessionDocumentId)
                if (ingestionVerification is IngestionStartResult.Failure) {
                    runCatching { persistNutritionDraftNow(latestDraft, uploadStatus = "local_only") }
                    mutableUiState.value = nutritionState(
                        draft = latestDraft,
                        ocrDocument = state.ocrDocument,
                        message = "통합 입력 검증을 완료하지 못했습니다: ${ingestionVerification.issues.joinToString()}",
                    )
                    return@launch
                }
                val finalGate = currentVerificationGate(sessionDocumentId)
                if (!finalGate.isAllowed) {
                    runCatching { persistNutritionDraftNow(latestDraft, uploadStatus = "local_only") }
                    mutableUiState.value = nutritionState(
                        draft = latestDraft,
                        ocrDocument = state.ocrDocument,
                        message = verifiedDraftGateMessage(finalGate),
                    )
                    return@launch
                }
                val idempotencyKey = StableIds.sha256(
                    "fitness-nutrition:v2|$sessionDocumentId|${verified.documentId}|1",
                )
                val payload = CanonicalNutritionPayloadFactory.fromProductLabel(
                    localDocumentId = sessionDocumentId,
                    revisionSeq = 1L,
                    idempotencyKey = idempotencyKey,
                    draft = verified,
                )
                when (val outcome = nutritionGateway.importCanonical(payload)) {
                    is NutritionCanonicalImportOutcome.Success -> {
                        updateNutritionSessionPublication(verified, "uploaded", null)
                        recordProjectionUploaded(
                            sessionDocumentId,
                            IngestionProjection.FITNESS_NUTRITION,
                            outcome.response.nutritionFoodId,
                            payload.idempotencyKey,
                        )
                        mutableUiState.value = nutritionState(
                            draft = verified,
                            ocrDocument = state.ocrDocument,
                            message = "Fitness canonical nutrition import를 완료했습니다: ${outcome.response.nutritionFoodId}",
                        )
                    }
                    is NutritionCanonicalImportOutcome.Failure -> {
                        val errorCode = "nutrition_${outcome.reason.name.lowercase()}"
                        updateNutritionSessionPublication(verified, "failed", errorCode)
                        recordProjectionFailure(
                            sessionDocumentId,
                            IngestionProjection.FITNESS_NUTRITION,
                            errorCode,
                            payload.idempotencyKey,
                        )
                        val failureMessage = nutritionFailureMessage(outcome.reason) + " 확정 초안은 로컬에 보존했으므로 다시 전송할 수 있습니다."
                        mutableUiState.value = nutritionState(
                            draft = verified,
                            ocrDocument = state.ocrDocument,
                            message = failureMessage,
                        )
                        if (outcome.reason == NutritionGatewayFailure.AUTHENTICATION) {
                            nutritionSupabaseStore.clearSession()
                            refreshNutritionConnectionState(failureMessage)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = nutritionState(
                    draft = verified,
                    ocrDocument = state.ocrDocument,
                    message = error.message ?: "확정 초안을 저장하거나 전송하지 못했습니다. 현재 화면의 값은 유지됩니다.",
                )
            }
        }
    }
    fun updateMerchantName(value: String) = applyEdit { updateMerchantName(value) }
    fun updateBranchName(value: String) = applyEdit { updateBranchName(value) }
    fun updateBusinessRegistrationNumber(value: String) = applyEdit { updateBusinessRegistrationNumber(value) }
    fun updateAddress(value: String) = applyEdit { updateAddress(value) }
    fun updatePhone(value: String) = applyEdit { updatePhone(value) }
    fun updateOriginalDocumentId(value: String) = applyEdit { updateOriginalDocumentId(value) }
    fun updateIssuedOn(value: String) = applyEdit { updateIssuedOn(value) }
    fun updateIssuedLocalTime(value: String) = applyEdit("시간은 HH:mm 또는 HH:mm:ss로 입력하세요.") {
        updateIssuedLocalTime(value)
    }
    fun updateIssuedAt(value: String) = applyEdit { updateIssuedAt(value) }
    fun updateCurrency(value: String) = applyEdit { updateCurrency(value) }
    fun updateGrandTotal(value: String) = applyEdit("금액은 쉼표를 포함한 정수로 입력하세요.") {
        updateGrandTotal(value)
    }
    fun updateSubtotal(value: String) = applyEdit("금액은 쉼표를 포함한 정수로 입력하세요.") {
        updateSubtotal(value)
    }
    fun updateDiscountTotal(value: String) = applyEdit("할인은 부호를 포함한 정수로 입력하세요.") {
        updateDiscountTotal(value)
    }
    fun updateTaxTotal(value: String) = applyEdit("세금은 정수로 입력하세요.") { updateTaxTotal(value) }
    fun updateFeeTotal(value: String) = applyEdit("수수료는 정수로 입력하세요.") { updateFeeTotal(value) }

    fun updatePaymentMethod(index: Int, value: String) = applyEdit { updatePaymentMethod(index, value) }
    fun updatePaymentAmount(index: Int, value: String) = applyEdit("결제 금액은 정수로 입력하세요.") {
        updatePaymentAmount(index, value)
    }

    fun updateLineDescription(lineId: String, value: String) = applyEdit {
        updateLineDescription(lineId, value)
    }

    fun updateLineType(lineId: String, value: ReceiptLineType) = applyEdit {
        updateLineType(lineId, value)
    }

    fun updateMerchantSku(lineId: String, value: String) = applyEdit {
        updateMerchantSku(lineId, value)
    }

    fun updateLineQuantity(lineId: String, value: String) = applyEdit("수량은 정확한 숫자로 입력하세요.") {
        updateLineQuantity(lineId, value)
    }

    fun updateLineUnitPrice(lineId: String, value: String) = applyEdit("단가는 정수 금액으로 입력하세요.") {
        updateLineUnitPrice(lineId, value)
    }

    fun updateLineNetAmount(lineId: String, value: String) = applyEdit("행 금액은 정수로 입력하세요.") {
        updateLineNetAmount(lineId, value)
    }

    fun updateReconciliationReason(value: String) {
        val controller = reviewController ?: return
        controller.setReconciliationReason(value)
        refreshAfterEdit(null)
    }

    fun showAiCorrection() {
        val state = mutableUiState.value
        if (state.receipt == null || state.ocrDocument == null) {
            mutableUiState.value = state.copy(message = "보존된 OCR 근거가 있어야 Gemini 제안을 요청할 수 있습니다.")
            return
        }
        mutableUiState.value = state.copy(
            screen = AppScreen.AI_CORRECTION,
            correctionProvider = correctionSuggester.provider,
            isAiPreflight = false,
            message = null,
        )
    }

    fun continueFromAiPreflight() {
        val state = mutableUiState.value
        if (!state.isAiPreflight || state.receipt == null) return
        mutableUiState.value = state.copy(
            screen = AppScreen.FIELD_REVIEW,
            isAiPreflight = false,
            message = when (state.preflightDecision?.route) {
                ReceiptPreflightRoute.READY_FOR_USER_VERIFICATION ->
                    "AI 사전검토와 계산 검사를 통과했습니다. 원본과 대조해 최종 검증하세요."
                ReceiptPreflightRoute.RECAPTURE_RECOMMENDED ->
                    "재촬영 권장 상태를 건너뛰었습니다. OCR 근거가 약하므로 모든 필드를 직접 확인하세요."
                else -> "AI 사전검토 결과를 반영했습니다. 원본과 대조해 수동 검수를 계속하세요."
            },
        )
    }

    fun saveGeminiApiKey(rawApiKey: String) {
        val saved = geminiApiKeyStore.save(rawApiKey) && geminiApiKeyStore.isConfigured()
        val state = mutableUiState.value
        val provider = correctionSuggester.provider
        val aiStatus = if (provider.isAvailable) {
            ReceiptAiReviewStatus.NOT_REQUESTED
        } else {
            ReceiptAiReviewStatus.UNAVAILABLE
        }
        mutableUiState.value = state.copy(
            correctionProvider = provider,
            nutritionAiProvider = nutritionCorrectionSuggester.provider,
            aiReviewStatus = if (state.isAiPreflight) aiStatus else state.aiReviewStatus,
            aiEvidenceAssessment = if (state.isAiPreflight) null else state.aiEvidenceAssessment,
            aiImageEvidenceCoverageComplete = if (state.isAiPreflight) {
                false
            } else {
                state.aiImageEvidenceCoverageComplete
            },
            preflightDecision = if (state.receipt != null && state.ocrDocument != null) {
                state.preflightDecisionIfNeeded(state.receipt, state.ocrDocument, aiStatus)
            } else {
                state.preflightDecision
            },
            message = if (saved) {
                "Gemini API 키를 이 기기에 암호화 저장했습니다."
            } else {
                "API 키를 저장하지 못했습니다. 공백 없는 20~512자 키인지 확인하세요."
            },
        )
    }

    fun clearGeminiApiKey() {
        val cleared = geminiApiKeyStore.clear()
        val state = mutableUiState.value
        val provider = correctionSuggester.provider
        mutableUiState.value = state.copy(
            correctionProvider = provider,
            nutritionAiProvider = nutritionCorrectionSuggester.provider,
            aiCorrectionCandidates = emptyList(),
            nutritionAiCandidates = emptyList(),
            nutritionAiRejectedCount = 0,
            nutritionAiAssessment = null,
            rejectedAiCorrectionCount = 0,
            aiReviewStatus = if (state.isAiPreflight) {
                ReceiptAiReviewStatus.UNAVAILABLE
            } else {
                state.aiReviewStatus
            },
            aiEvidenceAssessment = if (state.isAiPreflight) null else state.aiEvidenceAssessment,
            aiImageEvidenceCoverageComplete = if (state.isAiPreflight) {
                false
            } else {
                state.aiImageEvidenceCoverageComplete
            },
            preflightDecision = if (state.receipt != null && state.ocrDocument != null) {
                state.preflightDecisionIfNeeded(
                    state.receipt,
                    state.ocrDocument,
                    ReceiptAiReviewStatus.UNAVAILABLE,
                )
            } else {
                state.preflightDecision
            },
            message = if (cleared) {
                "암호화 저장된 Gemini API 키를 삭제했습니다. 빌드 기본 키가 있으면 계속 사용합니다."
            } else {
                "API 키 삭제를 완전히 확인하지 못했습니다. 앱을 다시 열어 구성 상태를 확인하세요."
            },
        )
    }

    fun requestAiCorrections() {
        val state = mutableUiState.value
        val receipt = state.receipt ?: return
        val ocrDocument = state.ocrDocument ?: return
        if (state.isRequestingAiCorrections) return
        if (!correctionSuggester.provider.isAvailable) {
            mutableUiState.value = state.copy(
                aiReviewStatus = ReceiptAiReviewStatus.UNAVAILABLE,
                preflightDecision = state.preflightDecisionIfNeeded(
                    receipt = receipt,
                    ocrDocument = ocrDocument,
                    aiStatus = ReceiptAiReviewStatus.UNAVAILABLE,
                ),
                message = correctionSuggester.provider.unavailableReason
                    ?: "Gemini 교정 제안기가 구성되지 않았습니다.",
            )
            return
        }
        val requestedDocumentId = receipt.document.requireLocalDocumentId()
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(
                screen = AppScreen.AI_CORRECTION,
                isRequestingAiCorrections = true,
                aiCorrectionCandidates = emptyList(),
                rejectedAiCorrectionCount = 0,
                aiReviewStatus = ReceiptAiReviewStatus.RUNNING,
                aiEvidenceAssessment = null,
                aiImageEvidenceCoverageComplete = false,
                preflightDecision = state.preflightDecisionIfNeeded(
                    receipt = receipt,
                    ocrDocument = ocrDocument,
                    aiStatus = ReceiptAiReviewStatus.RUNNING,
                ),
                message = null,
            )
            val baseRequest = ReceiptCorrectionRequestFactory.create(receipt, ocrDocument)
            if (baseRequest.targets.isEmpty()) {
                val current = mutableUiState.value
                mutableUiState.value = current.copy(
                    isRequestingAiCorrections = false,
                    aiReviewStatus = ReceiptAiReviewStatus.FAILED,
                    preflightDecision = current.preflightDecisionIfNeeded(
                        receipt = receipt,
                        ocrDocument = ocrDocument,
                        aiStatus = ReceiptAiReviewStatus.FAILED,
                    ),
                    message = "Gemini에 보낼 수 있는 OCR 상품행 또는 판매처 근거가 없습니다.",
                )
                return@launch
            }
            var imageEvidenceCoverageComplete = false
            val outcome = try {
                val pages = repository.getPages(requestedDocumentId)
                val request = try {
                    ReceiptCorrectionEvidenceCropper.attachEvidenceImages(
                        request = baseRequest,
                        pages = pages,
                        ocrDocument = ocrDocument,
                        fileStore = fileStore,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    baseRequest
                }
                val expectedSourceLineIds = request.targets
                    .flatMap { target -> target.sourceLineIds }
                    .toSet()
                val attachedSourceLineIds = request.evidenceImages
                    .flatMap { image -> image.sourceLineIds }
                    .toSet()
                imageEvidenceCoverageComplete = expectedSourceLineIds.isNotEmpty() &&
                    attachedSourceLineIds.containsAll(expectedSourceLineIds)
                correctionSuggester.suggest(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ReceiptCorrectionOutcome.Failure(ReceiptCorrectionFailureReason.PROVIDER)
            }
            val latestState = mutableUiState.value
            if (
                latestState.receipt?.document?.id != requestedDocumentId ||
                latestState.ocrDocument !== ocrDocument
            ) {
                return@launch
            }
            when (outcome) {
                is ReceiptCorrectionOutcome.Success -> {
                    val currentReceipt = reviewController?.state?.value?.receipt ?: receipt
                    val validated = ReceiptCorrectionPolicy.validateBatch(
                        currentReceipt,
                        ocrDocument,
                        outcome.batch.candidates,
                    )
                    val current = mutableUiState.value
                    mutableUiState.value = current.copy(
                        isRequestingAiCorrections = false,
                        aiCorrectionCandidates = validated.accepted,
                        rejectedAiCorrectionCount = validated.rejected.size,
                        aiReviewStatus = ReceiptAiReviewStatus.COMPLETED,
                        aiEvidenceAssessment = outcome.batch.assessment,
                        aiImageEvidenceCoverageComplete = imageEvidenceCoverageComplete,
                        preflightDecision = current.preflightDecisionIfNeeded(
                            receipt = currentReceipt,
                            ocrDocument = ocrDocument,
                            aiStatus = ReceiptAiReviewStatus.COMPLETED,
                            assessment = outcome.batch.assessment,
                            aiImageEvidenceCoverageComplete = imageEvidenceCoverageComplete,
                            acceptedCandidateCount = validated.accepted.size,
                            rejectedCandidateCount = validated.rejected.size,
                        ),
                        message = if (validated.accepted.isEmpty()) {
                            "AI 사전검토가 끝났습니다. 아래 판정과 원본 근거를 확인하세요."
                        } else {
                            "Gemini 제안 ${validated.accepted.size}건을 받았습니다. 원본과 대조한 뒤 개별 적용하세요."
                        },
                    )
                }
                is ReceiptCorrectionOutcome.Failure -> {
                    val current = mutableUiState.value
                    val aiStatus = if (outcome.reason == ReceiptCorrectionFailureReason.NOT_CONFIGURED) {
                        ReceiptAiReviewStatus.UNAVAILABLE
                    } else {
                        ReceiptAiReviewStatus.FAILED
                    }
                    mutableUiState.value = current.copy(
                        isRequestingAiCorrections = false,
                        aiReviewStatus = aiStatus,
                        preflightDecision = current.preflightDecisionIfNeeded(
                            receipt = reviewController?.state?.value?.receipt ?: receipt,
                            ocrDocument = ocrDocument,
                            aiStatus = aiStatus,
                        ),
                        message = aiCorrectionFailureMessage(outcome.reason),
                    )
                }
            }
        }
    }

    fun applyAiCorrection(candidateId: String) {
        val state = mutableUiState.value
        val candidate = state.aiCorrectionCandidates.firstOrNull { it.id == candidateId } ?: return
        val receipt = reviewController?.state?.value?.receipt ?: return
        val ocrDocument = state.ocrDocument ?: return
        val rejection = ReceiptCorrectionPolicy.rejectionReason(receipt, ocrDocument, candidate)
        if (rejection != null) {
            mutableUiState.value = state.copy(
                aiCorrectionCandidates = state.aiCorrectionCandidates.filterNot { it.id == candidateId },
                message = "초안이 바뀌어 이 Gemini 제안은 더 이상 적용할 수 없습니다.",
            )
            return
        }
        if (reviewController?.applyCorrectionSuggestion(candidate) != true) {
            mutableUiState.value = state.copy(message = "Gemini 제안을 적용하지 못했습니다.")
            return
        }
        mutableUiState.value = state.copy(
            aiCorrectionCandidates = state.aiCorrectionCandidates.filterNot { it.id == candidateId },
        )
        refreshAfterEdit("Gemini 제안을 초안에 적용했습니다. 원본 이미지를 직접 확인하세요.")
        refreshPreflightDecision()
    }

    fun dismissAiCorrection(candidateId: String) {
        mutableUiState.value = mutableUiState.value.copy(
            aiCorrectionCandidates = mutableUiState.value.aiCorrectionCandidates.filterNot { it.id == candidateId },
        )
        refreshPreflightDecision()
    }

    /** Adds a row the reviewer read on the paper receipt but OCR never produced. */
    fun addLineItem(afterLineItemId: String? = null) {
        val controller = reviewController ?: return
        controller.addLineItem(afterLineItemId)
        refreshAfterEdit("직접 입력 행을 추가했습니다. 원본을 보고 상품명·수량·금액을 채우세요.")
    }

    fun removeLineItem(lineItemId: String) {
        val controller = reviewController ?: return
        if (!controller.removeLineItem(lineItemId)) return
        refreshAfterEdit("행을 삭제했습니다. 되돌리기로 복구할 수 있습니다.")
    }

    fun undo() {
        val controller = reviewController ?: return
        if (!controller.undo()) return
        refreshAfterEdit("마지막 수정을 되돌렸습니다. 되돌린 내역도 수정 이력에 남습니다.")
    }

    fun redo() {
        val controller = reviewController ?: return
        if (!controller.redo()) return
        refreshAfterEdit("되돌린 수정을 다시 적용했습니다.")
    }

    fun setShowOnlyAttentionItems(value: Boolean) {
        val state = mutableUiState.value
        mutableUiState.value = state.copy(
            showOnlyAttentionItems = value,
            attentionFilterIds = if (value) state.progress?.attentionLineItemIds.orEmpty() else emptyList(),
        )
    }

    /**
     * Applies a reconciliation candidate as the reviewer's own edit. The suggestion is never applied on
     * its own, and the resulting value is recorded exactly like a manual correction.
     */
    fun applyReconciliationSuggestion(suggestion: ReconciliationSuggestion) {
        val controller = reviewController ?: return
        when (suggestion) {
            is ReconciliationSuggestion.SetLineNetAmount -> {
                if (!controller.updateLineNetAmount(suggestion.lineItemId, suggestion.amountMinor.toString())) return
                refreshAfterEdit("행 금액을 ${suggestion.amountMinor}으로 바꿨습니다. 원본과 다시 대조하세요.")
            }
            is ReconciliationSuggestion.SetGrandTotal -> {
                if (!controller.updateGrandTotal(suggestion.amountMinor.toString())) return
                refreshAfterEdit("최종 합계를 ${suggestion.amountMinor}으로 바꿨습니다. 원본과 다시 대조하세요.")
            }
            is ReconciliationSuggestion.RemoveLineItem -> removeLineItem(suggestion.lineItemId)
            is ReconciliationSuggestion.AddLineItem -> {
                controller.addLineItem(type = suggestion.type, netAmountMinor = suggestion.amountMinor)
                refreshAfterEdit(
                    "금액 ${suggestion.amountMinor}의 직접 입력 행을 추가했습니다. 원본에서 내용을 확인해 채우세요.",
                )
            }
        }
    }

    fun showImageConfirmation() = navigate(AppScreen.IMAGE_CONFIRM)
    fun showFieldReview() = navigate(AppScreen.FIELD_REVIEW)
    fun showItemReview() = navigate(AppScreen.ITEM_REVIEW)
    fun showAiCorrectionReview() = showAiCorrection()
    fun showReconciliation() = navigate(AppScreen.RECONCILIATION)
    fun showJsonPreview() = navigate(AppScreen.JSON_PREVIEW)
    fun showPriceObservationSubmit() {
        val state = mutableUiState.value
        if (state.isCanonicalIngestion) {
            submitCanonicalPriceTrace()
            return
        }
        val receipt = state.receipt
        if (receipt?.document?.source?.transcriptionStatus != TranscriptionStatus.USER_VERIFIED) {
            mutableUiState.value = state.copy(
                message = "Confirm the receipt as user_verified before submitting a PriceTrace observation.",
            )
            return
        }
        mutableUiState.value = state.copy(
            screen = if (receipt?.merchant?.businessKind == BusinessKind.FOOD_SERVICE) {
                AppScreen.RESTAURANT_RECEIPT_SUBMIT
            } else {
                AppScreen.PRICE_OBSERVATION_SUBMIT
            },
            priceObservationSources = emptyList(),
            priceObservationProducts = emptyList(),
            priceObservationQuery = "",
            priceObservationSelectedStoreId = null,
            priceObservationSelectedCatalogProductId = null,
            priceObservationSelectedLineItemId = null,
            priceObservationObservedOn = receipt.document.issuedOn.orEmpty(),
            priceObservationUnitPriceKrw = "",
            priceObservationQueueId = null,
            priceObservationQueueStatus = null,
            priceObservationAppliedAction = null,
            priceObservationLastError = null,
            isSubmittingRestaurantReceipt = false,
            restaurantReceiptId = null,
            restaurantReceiptReplayed = null,
            restaurantReceiptItemCount = null,
            restaurantReceiptLastError = null,
            message = null,
        )
        if (receipt?.merchant?.businessKind != BusinessKind.FOOD_SERVICE) {
            viewModelScope.launch { loadPriceObservationSources() }
        }
    }

    fun updatePriceObservationQuery(value: String) {
        mutableUiState.value = mutableUiState.value.copy(priceObservationQuery = value)
    }

    fun selectPriceObservationStore(storeId: String) {
        if (mutableUiState.value.priceObservationSources.none { it.storeId == storeId }) return
        mutableUiState.value = mutableUiState.value.copy(
            priceObservationSelectedStoreId = storeId,
            priceObservationQueueId = null,
            priceObservationQueueStatus = null,
            priceObservationLastError = null,
        )
    }

    fun selectPriceObservationProduct(catalogProductId: String) {
        if (mutableUiState.value.priceObservationProducts.none { it.catalogProductId == catalogProductId }) return
        mutableUiState.value = mutableUiState.value.copy(
            priceObservationSelectedCatalogProductId = catalogProductId,
            priceObservationQueueId = null,
            priceObservationQueueStatus = null,
            priceObservationLastError = null,
        )
    }

    fun selectPriceObservationLineItem(lineItemId: String) {
        val item = mutableUiState.value.receipt?.lineItems?.firstOrNull { it.id == lineItemId } ?: return
        mutableUiState.value = mutableUiState.value.copy(
            priceObservationSelectedLineItemId = lineItemId,
            priceObservationUnitPriceKrw = (item.unitPriceAmountMinor ?: item.netAmountMinor)?.toString().orEmpty(),
            priceObservationQueueId = null,
            priceObservationQueueStatus = null,
            priceObservationLastError = null,
        )
    }

    fun updatePriceObservationObservedOn(value: String) {
        mutableUiState.value = mutableUiState.value.copy(
            priceObservationObservedOn = value,
            priceObservationQueueId = null,
            priceObservationQueueStatus = null,
        )
    }

    fun updatePriceObservationUnitPrice(value: String) {
        mutableUiState.value = mutableUiState.value.copy(
            priceObservationUnitPriceKrw = value,
            priceObservationQueueId = null,
            priceObservationQueueStatus = null,
        )
    }

    fun searchPriceObservationProducts() {
        if (mutableUiState.value.isLoadingPriceObservationProducts) return
        viewModelScope.launch { loadPriceObservationProducts() }
    }

    private suspend fun loadPriceObservationSources() {
        mutableUiState.value = mutableUiState.value.copy(isLoadingPriceObservationSources = true, message = null)
        when (val outcome = priceObservationGateway.fetchSources()) {
            is PriceObservationReadOutcome.Success -> mutableUiState.value = mutableUiState.value.copy(
                isLoadingPriceObservationSources = false,
                priceObservationSources = outcome.value,
            )
            is PriceObservationReadOutcome.Failure -> mutableUiState.value = mutableUiState.value.copy(
                isLoadingPriceObservationSources = false,
                message = priceObservationFailureMessage(outcome.kind),
            )
        }
    }

    private suspend fun loadPriceObservationProducts() {
        val query = mutableUiState.value.priceObservationQuery.trim()
        if (query.isBlank()) {
            mutableUiState.value = mutableUiState.value.copy(
                priceObservationProducts = emptyList(),
                message = "Search for a product, then select one exact catalog product.",
            )
            return
        }
        mutableUiState.value = mutableUiState.value.copy(
            isLoadingPriceObservationProducts = true,
            priceObservationProducts = emptyList(),
            message = null,
        )
        when (val outcome = priceObservationGateway.searchProducts(query)) {
            is PriceObservationReadOutcome.Success -> mutableUiState.value = mutableUiState.value.copy(
                isLoadingPriceObservationProducts = false,
                priceObservationProducts = outcome.value,
            )
            is PriceObservationReadOutcome.Failure -> mutableUiState.value = mutableUiState.value.copy(
                isLoadingPriceObservationProducts = false,
                message = priceObservationFailureMessage(outcome.kind),
            )
        }
    }

    fun submitPriceObservation() {
        val state = mutableUiState.value
        val receipt = state.receipt
        if (state.isSubmittingPriceObservation) return
        if (receipt?.document?.source?.transcriptionStatus != TranscriptionStatus.USER_VERIFIED) {
            mutableUiState.value = state.copy(message = "Only a user_verified receipt can submit an observation.")
            return
        }
        if (state.priceTraceSignedInEmail == null) {
            mutableUiState.value = state.copy(message = "Sign in to the separate PriceTrace Supabase session first.")
            return
        }
        val storeId = state.priceObservationSelectedStoreId
        val catalogProductId = state.priceObservationSelectedCatalogProductId
        val lineItemId = state.priceObservationSelectedLineItemId
        val observedOn = runCatching { LocalDate.parse(state.priceObservationObservedOn.trim()).toString() }.getOrNull()
        val unitPrice = state.priceObservationUnitPriceKrw.trim().replace(",", "").toIntOrNull()
        val hasApprovedStore = storeId != null && state.priceObservationSources.any { it.storeId == storeId }
        val hasExactCatalogProduct = catalogProductId != null &&
            state.priceObservationProducts.any { it.catalogProductId == catalogProductId }
        val hasReceiptLine = lineItemId != null && receipt.lineItems.any { it.id == lineItemId }
        if (!hasApprovedStore || !hasExactCatalogProduct || !hasReceiptLine || observedOn == null ||
            unitPrice == null || unitPrice < 0
        ) {
            mutableUiState.value = state.copy(
                message = "Select an approved store, an exact catalog product, a receipt line, a valid date, and a non-negative KRW price.",
            )
            return
        }
        val localDocumentId = receipt.document.requireLocalDocumentId()
        viewModelScope.launch {
            val gate = currentVerificationGate(localDocumentId)
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = verifiedDraftGateMessage(gate),
                )
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(isSubmittingPriceObservation = true, message = null)
            try {
                val currentEntry = mutableUiState.value.priceObservationQueueId
                    ?.let { queueId -> priceObservationQueue.get(queueId) }
                val persistedEntry = priceObservationQueue.latestForLine(localDocumentId, lineItemId)
                val matchingEntry = listOfNotNull(currentEntry, persistedEntry)
                    .distinctBy { it.queueId }
                    .firstOrNull { entry ->
                        entry.payload.storeId == storeId &&
                            entry.payload.observedOn == observedOn &&
                            entry.payload.catalogProductId == catalogProductId &&
                            entry.payload.unitPriceKrw == unitPrice
                    }
                if (matchingEntry?.status == PriceObservationQueueStatus.SUCCEEDED) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isSubmittingPriceObservation = false,
                        priceObservationQueueId = matchingEntry.queueId,
                        priceObservationQueueStatus = matchingEntry.status,
                        priceObservationAppliedAction = matchingEntry.appliedAction,
                        priceObservationLastError = matchingEntry.lastError,
                        message = priceObservationQueueMessage(matchingEntry),
                    )
                } else {
                    val entry = matchingEntry?.takeIf { candidate ->
                        candidate.status == PriceObservationQueueStatus.PENDING ||
                            candidate.status == PriceObservationQueueStatus.RETRYABLE_FAILURE
                    } ?: priceObservationQueue.enqueue(
                        storeId = storeId,
                        observedOn = observedOn,
                        catalogProductId = catalogProductId,
                        unitPriceKrw = unitPrice,
                        localDocumentId = localDocumentId,
                        localLineItemId = lineItemId,
                    )
                    val finalGate = currentVerificationGate(localDocumentId)
                    if (!finalGate.isAllowed) {
                        mutableUiState.value = mutableUiState.value.copy(
                            isSubmittingPriceObservation = false,
                            message = verifiedDraftGateMessage(finalGate),
                        )
                        return@launch
                    }
                    val result = priceObservationProcessor.submit(entry.queueId)
                    mutableUiState.value = mutableUiState.value.copy(
                        isSubmittingPriceObservation = false,
                        priceObservationQueueId = result.queueId,
                        priceObservationQueueStatus = result.status,
                        priceObservationAppliedAction = result.appliedAction,
                        priceObservationLastError = result.lastError,
                        message = priceObservationQueueMessage(result),
                    )
                    when {
                        result.status == PriceObservationQueueStatus.SUCCEEDED -> recordProjectionUploaded(
                            documentId = localDocumentId,
                            projection = IngestionProjection.PRICETRACE_PRICE_OBSERVATION,
                            remoteId = result.observationId ?: result.queueId,
                            idempotencyKey = entry.payload.idempotencyKey,
                        )
                        result.status == PriceObservationQueueStatus.RETRYABLE_FAILURE ||
                            result.status == PriceObservationQueueStatus.NEEDS_REVIEW -> recordProjectionFailure(
                            documentId = localDocumentId,
                            projection = IngestionProjection.PRICETRACE_PRICE_OBSERVATION,
                            message = result.lastError ?: result.status.wireValue,
                            idempotencyKey = entry.payload.idempotencyKey,
                        )
                        else -> Unit
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingPriceObservation = false,
                    message = "PriceTrace observation stayed local and needs review: ${error::class.java.simpleName}.",
                )
            }
        }
    }

    private fun submitLegacyRestaurantReceipt() {
        val state = mutableUiState.value
        val receipt = state.receipt
        if (state.isSubmittingRestaurantReceipt) return
        if (receipt?.merchant?.businessKind != BusinessKind.FOOD_SERVICE) {
            mutableUiState.value = state.copy(message = "식당 영수증 워크플로에서만 식당 영수증을 제출할 수 있습니다.")
            return
        }
        if (receipt?.document?.source?.transcriptionStatus != TranscriptionStatus.USER_VERIFIED) {
            mutableUiState.value = state.copy(message = "사용자 검수 완료 후 식당 영수증을 제출할 수 있습니다.")
            return
        }
        if (state.priceTraceSignedInEmail == null) {
            mutableUiState.value = state.copy(message = "PriceTrace 연결 설정에서 먼저 로그인하세요.")
            return
        }
        val payload = runCatching { restaurantPayload(receipt) }.getOrElse { error ->
            mutableUiState.value = state.copy(
                restaurantReceiptLastError = error.message,
                message = error.message ?: "식당 영수증의 메뉴별 가격을 만들 수 없습니다.",
            )
            return
        }
        viewModelScope.launch {
            val gate = currentVerificationGate(receipt.document.requireLocalDocumentId())
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = verifiedDraftGateMessage(gate),
                )
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(
                isSubmittingRestaurantReceipt = true,
                restaurantReceiptLastError = null,
                message = null,
            )
            val finalGate = currentVerificationGate(receipt.document.requireLocalDocumentId())
            if (!finalGate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingRestaurantReceipt = false,
                    message = verifiedDraftGateMessage(finalGate),
                )
                return@launch
            }
            when (val result = priceObservationGateway.submit(payload)) {
                is RestaurantReceiptSubmitResult.Success -> {
                    mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingRestaurantReceipt = false,
                    restaurantReceiptId = result.response.receiptId,
                    restaurantReceiptReplayed = result.response.replayed,
                    restaurantReceiptItemCount = result.response.itemCount,
                    message = if (result.response.replayed) {
                        "이미 제출된 식당 영수증을 확인했습니다. 메뉴 ${result.response.itemCount}건입니다."
                    } else {
                        "식당 영수증을 PriceTrace에 저장했습니다. 메뉴 ${result.response.itemCount}건입니다."
                    },
                    )
                    recordProjectionUploaded(payload.documentId, IngestionProjection.PRICETRACE_RECEIPT, result.response.receiptId, payload.idempotencyKey)
                }
                is RestaurantReceiptSubmitResult.Failure -> {
                    mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingRestaurantReceipt = false,
                    restaurantReceiptLastError = result.message ?: result.kind.name,
                    message = "식당 영수증 서버 제출 실패: ${result.message ?: result.kind.name}",
                    )
                    recordProjectionFailure(payload.documentId, IngestionProjection.PRICETRACE_RECEIPT, result.message ?: result.kind.name, payload.idempotencyKey)
                }
            }
        }
    }

    fun submitRestaurantReceipt() {
        val state = mutableUiState.value
        val receipt = state.receipt ?: return
        if (state.isSubmittingRestaurantReceipt) return
        if (receipt.merchant.businessKind != BusinessKind.FOOD_SERVICE) {
            mutableUiState.value = state.copy(message = "식당 영수증 워크플로에서만 식당 영수증을 제출할 수 있습니다.")
            return
        }
        if (receipt.document.source.transcriptionStatus != TranscriptionStatus.USER_VERIFIED) {
            mutableUiState.value = state.copy(message = "사용자 검수 완료 후 식당 영수증을 제출할 수 있습니다.")
            return
        }
        if (state.priceTraceSignedInEmail == null) {
            mutableUiState.value = state.copy(message = "PriceTrace 연결 설정에서 먼저 로그인하세요.")
            return
        }
        val documentId = receipt.document.requireLocalDocumentId()
        viewModelScope.launch {
            val envelope = loadIngestionEnvelope(documentId)
            if (envelope == null) {
                submitLegacyRestaurantReceipt()
                return@launch
            }
            val gate = currentVerificationGate(documentId)
            if (!gate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(message = verifiedDraftGateMessage(gate))
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(
                isSubmittingRestaurantReceipt = true,
                restaurantReceiptLastError = null,
                message = null,
            )
            try {
                val projection = submitCanonicalProjectionToUi(
                    documentId = documentId,
                    projection = IngestionProjection.PRICETRACE_RECEIPT,
                )
                if (projection == null) {
                    mutableUiState.value = mutableUiState.value.copy(
                        isSubmittingRestaurantReceipt = false,
                        restaurantReceiptLastError = "canonical_envelope_missing",
                        message = "PriceTrace canonical envelope를 찾지 못했습니다.",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isSubmittingRestaurantReceipt = false,
                    restaurantReceiptLastError = error.message ?: error::class.java.simpleName,
                    message = "PriceTrace canonical receipt projection을 완료하지 못했습니다.",
                )
            }
        }
    }
    private fun restaurantPayload(receipt: ReceiptV2): RestaurantReceiptSubmitPayload {
        val items = receipt.lineItems.mapNotNull { item ->
            if (item.type in setOf(
                    ReceiptLineType.DISCOUNT,
                    ReceiptLineType.FEE,
                    ReceiptLineType.TAX,
                    ReceiptLineType.TIP,
                    ReceiptLineType.REFUND,
                    ReceiptLineType.ROUNDING,
                )
            ) return@mapNotNull null
            val description = item.description?.trim().orEmpty()
            val quantity = item.quantity?.value?.let { raw ->
                raw.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }?.setScale(0, RoundingMode.UNNECESSARY)
                    ?.intValueExact()
            }
            val total = item.netAmountMinor ?: item.grossAmountMinor
            val unit = item.unitPriceAmountMinor ?: if (quantity != null && total != null) {
                BigDecimal.valueOf(total).divide(BigDecimal.valueOf(quantity.toLong())).setScale(0, RoundingMode.UNNECESSARY)
                    .longValueExact()
            } else {
                null
            }
            if (description.isBlank() || quantity == null || unit == null || total == null) return@mapNotNull null
            RestaurantReceiptSubmitItem(
                lineId = item.id,
                description = description,
                quantity = quantity,
                unitPriceKrw = unit.toIntExact("unit price"),
                totalPriceKrw = total.toIntExact("total price"),
                lineType = item.type.wireValue,
            )
        }
        require(items.isNotEmpty()) { "식당 영수증에서 메뉴명과 가격이 확인된 행이 없습니다." }
        val observedOn = requireNotNull(receipt.document.issuedOn) { "방문 날짜를 확인하세요." }
        val total = requireNotNull(receipt.totals.grandTotalAmountMinor) { "최종 결제 금액을 확인하세요." }
        return RestaurantReceiptSubmitPayload(
            idempotencyKey = StableIds.sha256("restaurant|${receipt.document.requireLocalDocumentId()}|${ReceiptV2Json.revisionHash(receipt)}"),
            documentId = receipt.document.requireLocalDocumentId(),
            restaurantName = requireNotNull(receipt.merchant.name?.trim()?.takeIf(String::isNotBlank)) {
                "식당 이름을 확인하세요."
            },
            branchName = receipt.merchant.branchName?.trim()?.takeIf(String::isNotBlank),
            observedOn = observedOn,
            totalPriceKrw = total.toIntExact("receipt total"),
            items = items,
        )
    }

    fun showEvaluation() {
        mutableUiState.value = mutableUiState.value.copy(screen = AppScreen.EVALUATION, message = null)
        buildAccuracyReport()
    }

    /**
     * Builds the field-level error report from receipts the user already confirmed. No separate ground
     * truth is entered: every review correction is itself a label of what the recognizer got wrong.
     */
    fun buildAccuracyReport() {
        if (mutableUiState.value.isBuildingAccuracyReport) return
        viewModelScope.launch {
            mutableUiState.value = mutableUiState.value.copy(isBuildingAccuracyReport = true)
            val samples = try {
                collectReviewedSamples()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    isBuildingAccuracyReport = false,
                    message = "검수 이력을 읽지 못했습니다.",
                )
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(
                isBuildingAccuracyReport = false,
                accuracySummary = samples.takeIf { it.isNotEmpty() }?.let(ReviewAccuracyCalculator::summarize),
                message = if (samples.isEmpty()) {
                    "확정한 영수증이 아직 없습니다. 검수를 마친 영수증이 쌓이면 필드별 오류율이 계산됩니다."
                } else {
                    null
                },
            )
        }
    }

    fun shareAccuracyReport() {
        val summary = mutableUiState.value.accuracySummary ?: return
        viewModelScope.launch {
            try {
                val key = "evaluation/review-accuracy.json"
                fileStore.writeText(
                    key,
                    ReviewAccuracyReportJson.encode(
                        summary = summary,
                        generatedAt = OffsetDateTime.now().toString(),
                        engineName = MlKitDocumentOcrEngine.ENGINE_NAME,
                        engineVersion = MlKitDocumentOcrEngine.ENGINE_VERSION,
                    ),
                )
                mutableEvents.emit(ReceiptUiEvent.ShareAccuracyReport(key))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.value = mutableUiState.value.copy(message = "보고서를 저장하지 못했습니다.")
            }
        }
    }

    private suspend fun collectReviewedSamples(): List<ReviewedReceiptSample> = repository.observeSessions()
        .first()
        .filter { it.reviewedAt != null && it.receiptStorageKey != null }
        .mapNotNull { session ->
            val receipt = try {
                ReceiptV2Json.decode(
                    fileStore.readBytes(requireNotNull(session.receiptStorageKey)).toString(Charsets.UTF_8),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@mapNotNull null
            }
            if (receipt.document.source.transcriptionStatus != TranscriptionStatus.USER_VERIFIED) {
                return@mapNotNull null
            }
            ReviewedReceiptSample(
                documentId = session.documentId,
                parserVersion = receipt.document.source.parserVersion(),
                receipt = receipt,
                corrections = repository.getEdits(session.documentId).map { it.toFieldCorrection() },
                ocrCompletedAt = session.ocrCompletedAt,
                reviewedAt = session.reviewedAt,
            )
        }

    fun confirmUserVerified() {
        val controller = reviewController ?: return
        val currentState = mutableUiState.value
        val currentReceipt = controller.state.value.receipt
        viewModelScope.launch {
            val validation = ReceiptValidator.validateForUserVerification(
                currentReceipt,
                controller.state.value.reconciliationReason,
            )
            if (!validation.canMarkUserVerified) {
                mutableUiState.value = stateFromReview(
                    screen = AppScreen.RECONCILIATION,
                    ocrDocument = currentState.ocrDocument,
                    message = "필수 검증 항목을 먼저 해결하세요.",
                    reviewedAt = currentState.reviewedAt,
                )
                return@launch
            }
            val documentId = currentReceipt.document.requireLocalDocumentId()
            val gate = currentVerificationGate(documentId)
            if (!gate.isAllowed) {
                mutableUiState.value = stateFromReview(
                    screen = currentState.screen,
                    ocrDocument = currentState.ocrDocument,
                    message = verifiedDraftGateMessage(gate),
                    reviewedAt = currentState.reviewedAt,
                )
                return@launch
            }
            val verification = controller.markUserVerified()
            if (verification.isFailure) {
                mutableUiState.value = stateFromReview(
                    screen = AppScreen.RECONCILIATION,
                    ocrDocument = currentState.ocrDocument,
                    message = "필수 검증 항목을 먼저 해결하세요.",
                    reviewedAt = mutableUiState.value.reviewedAt,
                )
                return@launch
            }
            val verifiedReceipt = verification.getOrThrow()
            val canonicalRevision = syncCanonicalReceiptRevision(documentId, verifiedReceipt)
            if (canonicalRevision is IngestionStartResult.Failure) {
                mutableUiState.value = stateFromReview(
                    screen = AppScreen.RECONCILIATION,
                    ocrDocument = mutableUiState.value.ocrDocument,
                    message = "canonical envelope 저장을 완료하지 못했습니다: ${canonicalRevision.issues.joinToString()}",
                    reviewedAt = mutableUiState.value.reviewedAt,
                )
                return@launch
            }
            val ingestionVerification = markIngestionVerified(documentId)
            if (ingestionVerification is IngestionStartResult.Failure) {
                mutableUiState.value = stateFromReview(
                    screen = AppScreen.RECONCILIATION,
                    ocrDocument = mutableUiState.value.ocrDocument,
                    message = "통합 입력 검증을 완료하지 못했습니다: ${ingestionVerification.issues.joinToString()}",
                    reviewedAt = mutableUiState.value.reviewedAt,
                )
                return@launch
            }
            val verifiedAt = OffsetDateTime.now().toString()
            val latestEnvelope = loadIngestionEnvelope(documentId)
            val latestSession = container.ingestionSessionStore.get(ingestionIdFor(documentId))
            val needsConsumptionReview = latestEnvelope?.let { envelope ->
                latestSession?.let { session -> consumptionNeedsReview(session, envelope) }
                    ?: canonicalConsumptionArtifacts(envelope).isNotEmpty()
            } ?: false
            val reviewedState = stateFromReview(
                screen = if (needsConsumptionReview) AppScreen.CONSUMPTION_REVIEW else AppScreen.JSON_PREVIEW,
                ocrDocument = mutableUiState.value.ocrDocument,
                message = if (needsConsumptionReview) {
                    "영수증 검수가 완료되었습니다. Fitness Meal 전송 전에 섭취 정보를 검수하세요."
                } else {
                    "필수 검증을 통과했습니다. user_verified JSON을 내보낼 수 있습니다."
                },
                reviewedAt = verifiedAt,
            )
            mutableUiState.value = if (latestEnvelope != null && latestSession != null) {
                reviewedState.copy(
                    canonicalConsumptionArtifacts = canonicalConsumptionArtifacts(latestEnvelope),
                    canonicalConsumptionVerifiedCount = verifiedConsumptionCount(latestSession, latestEnvelope),
                    isConsumptionVerifying = false,
                )
            } else {
                reviewedState
            }
            persistDraft()
        }
    }
    fun setIncludeRawTextInShare(include: Boolean) {
        val state = mutableUiState.value
        mutableUiState.value = state.copy(
            includeRawTextInShare = include,
            jsonPreview = state.receipt?.let { receipt ->
                ReceiptV2Json.encodePretty(receipt.forExternalShare(include))
            },
        )
    }

    fun saveVerifiedJson() = exportVerified(shareAfterExport = false)
    fun shareVerifiedJson() = exportVerified(shareAfterExport = true)

    fun goBack(): Boolean {
        val state = mutableUiState.value
        val destination = when (state.screen) {
            AppScreen.SESSION_LIST -> return false
            AppScreen.API_SETTINGS -> AppScreen.SESSION_LIST
            AppScreen.IMAGE_CONFIRM -> AppScreen.SESSION_LIST
            AppScreen.IMPORT_PREVIEW -> AppScreen.SESSION_LIST
            AppScreen.CANONICAL_JSON_VALIDATOR -> AppScreen.SESSION_LIST
            AppScreen.MERCHANT_REVIEW -> AppScreen.SESSION_LIST
            AppScreen.PRODUCT_CANDIDATE_REVIEW -> AppScreen.SESSION_LIST
            AppScreen.OCR_PROGRESS -> return true
            AppScreen.FIELD_REVIEW -> AppScreen.IMAGE_CONFIRM
            AppScreen.ITEM_REVIEW -> AppScreen.FIELD_REVIEW
            AppScreen.AI_CORRECTION -> if (state.isAiPreflight) AppScreen.IMAGE_CONFIRM else AppScreen.ITEM_REVIEW
            AppScreen.RECONCILIATION -> AppScreen.ITEM_REVIEW
            AppScreen.JSON_PREVIEW -> AppScreen.RECONCILIATION
            AppScreen.PRICE_OBSERVATION_SUBMIT -> AppScreen.JSON_PREVIEW
            AppScreen.RESTAURANT_RECEIPT_SUBMIT -> AppScreen.JSON_PREVIEW
            AppScreen.NUTRITION_REVIEW -> if (state.isCanonicalIngestion) {
                AppScreen.JSON_PREVIEW
            } else {
                AppScreen.IMAGE_CONFIRM
            }
            AppScreen.CONSUMPTION_REVIEW -> when {
                state.nutritionDraft != null && state.receipt == null -> AppScreen.NUTRITION_REVIEW
                state.receipt != null -> AppScreen.FIELD_REVIEW
                else -> AppScreen.SESSION_LIST
            }
            AppScreen.EVALUATION -> AppScreen.SESSION_LIST
        }
        if (destination == AppScreen.SESSION_LIST) {
            selectedDocumentId.value = null
            mutableUiState.value = homeState(workflow = state.selectedWorkflow, message = state.message)
        } else {
            mutableUiState.value = state.copy(screen = destination, message = null)
        }
        return true
    }

    fun resolvePageFile(storageKey: String): File = fileStore.resolveStorageKey(storageKey)

    fun clearMessage() {
        mutableUiState.value = mutableUiState.value.copy(message = null)
    }

    fun showApiSettings() {
        val state = mutableUiState.value
        if (state.isPreparingScanner || state.isImportingPages || state.isProcessingOcr) return
        refreshNutritionConnectionState(message = null)
        mutableUiState.value = mutableUiState.value.copy(
            screen = AppScreen.API_SETTINGS,
            correctionProvider = correctionSuggester.provider,
            message = null,
        )
    }

    override fun onCleared() {
        nutritionPersistenceJob?.cancel()
        consumptionPersistenceJob?.cancel()
        ocrEngine.close()
    }

    private suspend fun persistCanonicalReceiptEnvelope(session: ReceiptSession, receipt: ReceiptV2) {
        val pages = repository.getPages(session.documentId)
        val envelope = YeonsikOcrEnvelope(
            mode = if (receipt.merchant.businessKind == BusinessKind.FOOD_SERVICE) {
                com.pricetrace.receiptscanner.ingestion.IngestionMode.RESTAURANT
            } else {
                com.pricetrace.receiptscanner.ingestion.IngestionMode.MERCHANT
            },
            source = com.pricetrace.receiptscanner.ingestion.IngestionSource(
                producer = "ocr_app",
                sourceFiles = pages.mapIndexed { index, page ->
                    val type = if (receipt.merchant.businessKind == BusinessKind.FOOD_SERVICE) {
                        if (index == 0) SourceAttachmentType.RECEIPT else SourceAttachmentType.FOOD_PHOTO
                    } else {
                        SourceAttachmentType.RECEIPT
                    }
                    SourceAttachment(page.id, type)
                },
            ),
            merchantCandidate = receipt.merchant.name?.trim()?.takeIf(String::isNotEmpty)?.let { name ->
                com.pricetrace.receiptscanner.ingestion.MerchantCandidate(
                    name = name,
                    branchName = receipt.merchant.branchName,
                    address = receipt.merchant.address,
                    phone = receipt.merchant.phone,
                    businessRegistrationNumber = receipt.merchant.businessRegistrationNumber,
                    sourceAttachmentIds = pages.map { it.id },
                    businessKind = receipt.merchant.businessKind,
                )
            },
            receipt = receipt,
            review = com.pricetrace.receiptscanner.ingestion.IngestionReview(
                status = com.pricetrace.receiptscanner.ingestion.IngestionReviewStatus.NEEDS_REVIEW,
            ),
        )
        val key = "${session.documentId}/ingestion/yeonsik-ocr.json"
        fileStore.writeText(key, YeonsikOcrEnvelopeCodec.encode(envelope))
        ingestionOrchestrator.start(
            ingestionId = ingestionIdFor(session.documentId),
            localDocumentId = session.documentId,
            envelope = envelope,
            evidence = localIngestionEvidence(session.documentId, envelope),
            inputOrigin = InputOrigin.ANDROID_OCR,
        )
    }

    private suspend fun persistCanonicalNutritionEnvelope(session: ReceiptSession, draft: NutritionLabelDraft) {
        val pages = repository.getPages(session.documentId)
        val envelope = YeonsikOcrEnvelope(
            mode = com.pricetrace.receiptscanner.ingestion.IngestionMode.PACKAGED_PRODUCT,
            source = com.pricetrace.receiptscanner.ingestion.IngestionSource(
                producer = "ocr_app",
                sourceFiles = pages.map { page -> SourceAttachment(page.id, SourceAttachmentType.NUTRITION_LABEL) },
            ),
            nutrition = listOf(IngestionNutrition.ProductLabel(draft.documentId, draft)),
            review = com.pricetrace.receiptscanner.ingestion.IngestionReview(
                status = com.pricetrace.receiptscanner.ingestion.IngestionReviewStatus.NEEDS_REVIEW,
            ),
        )
        val key = "${session.documentId}/ingestion/yeonsik-ocr.json"
        fileStore.writeText(key, YeonsikOcrEnvelopeCodec.encode(envelope))
        ingestionOrchestrator.start(
            ingestionId = ingestionIdFor(session.documentId),
            localDocumentId = session.documentId,
            envelope = envelope,
            evidence = localIngestionEvidence(session.documentId, envelope),
            inputOrigin = InputOrigin.ANDROID_OCR,
        )
    }

    private suspend fun processReceiptOcrSuccess(session: ReceiptSession, document: OcrDocument) {
        val parsedReceipt = parser.parse(document)
        val parsedDraft = parsedReceipt.toReceiptV2(includePrivateRawText = true)
        val receipt = parsedDraft.copy(
            document = parsedDraft.document.copy(
                source = parsedDraft.document.source.withParserVersion(parser.version),
            ),
        )
        fileStore.writeText(
            "${session.documentId}/ocr/ocr-debug.json",
            OcrDebugJson.encode(document, parsedReceipt),
        )
        val draftKey = "${session.documentId}/draft/receipt.json"
        fileStore.writeText(draftKey, ReceiptV2Json.encodeCanonical(receipt))
        val draftReadyAt = OffsetDateTime.now().toString()
        repository.updateSession(
            session.copy(
                updatedAt = draftReadyAt,
                ocrStatus = "parsed",
                reviewStatus = "draft",
                uploadStatus = "local_only",
                lastError = null,
                merchantName = receipt.merchant.name,
                displayTitle = receipt.merchant.name,
                issuedOn = receipt.document.issuedOn,
                grandTotalAmountMinor = receipt.totals.grandTotalAmountMinor,
                receiptStorageKey = draftKey,
                workflowDraftStorageKey = draftKey,
                reviewedAt = null,
                ocrCompletedAt = draftReadyAt,
            ),
        )
        persistCanonicalReceiptEnvelope(session, receipt)
        reviewController = ReceiptReviewController(receipt)
        persistedEditIds.clear()
        mutableUiState.value = mutableUiState.value.copy(
            aiCorrectionCandidates = emptyList(),
            rejectedAiCorrectionCount = 0,
        )
        val aiStatus = if (correctionSuggester.provider.isAvailable) {
            ReceiptAiReviewStatus.NOT_REQUESTED
        } else {
            ReceiptAiReviewStatus.UNAVAILABLE
        }
        val preflightDecision = evaluatePreflight(
            receipt = receipt,
            ocrDocument = document,
            aiStatus = aiStatus,
        )
        val reviewState = stateFromReview(
            screen = AppScreen.AI_CORRECTION,
            ocrDocument = document,
            message = null,
        ).copy(isCanonicalIngestion = true)
        mutableUiState.value = reviewState.copy(
            isAiPreflight = true,
            aiReviewStatus = aiStatus,
            aiEvidenceAssessment = null,
            aiImageEvidenceCoverageComplete = false,
            preflightDecision = preflightDecision,
            message = when (preflightDecision.route) {
                ReceiptPreflightRoute.RECAPTURE_RECOMMENDED ->
                    "OCR 근거가 너무 약합니다. 기존 세션을 보존한 채 새로 촬영하는 것을 권장합니다."
                ReceiptPreflightRoute.REQUEST_AI_REVIEW ->
                    "OCR 초안을 만들었습니다. 필드 검수 전에 전송 범위를 확인하고 AI 사전검토를 실행하세요."
                else ->
                    "AI를 사용할 수 없어 수동 검수로 진행할 수 있습니다."
            },
        )
    }

    private suspend fun processNutritionOcrSuccess(session: ReceiptSession, document: OcrDocument) {
        val draft = nutritionParser.parse(document)
        val debugKey = "${session.documentId}/ocr/ocr-debug.json"
        val draftKey = "${session.documentId}/draft/fitness-nutrition.json"
        fileStore.writeText(debugKey, OcrDebugJson.encode(document))
        val encoded = NutritionLabelJson.encode(draft)
        fileStore.writeText(draftKey, encoded)
        val draftReadyAt = OffsetDateTime.now().toString()
        repository.updateSession(
            session.copy(
                updatedAt = draftReadyAt,
                ocrStatus = "parsed",
                reviewStatus = draft.status.wireValue,
                jsonRevision = StableIds.sha256(encoded),
                uploadStatus = "local_only",
                lastError = null,
                displayTitle = draft.productName.takeIf(String::isNotBlank),
                workflowDraftStorageKey = draftKey,
                reviewedAt = null,
                ocrCompletedAt = draftReadyAt,
            ),
        )
        persistCanonicalNutritionEnvelope(session, draft)
        reviewController = null
        persistedEditIds.clear()
        mutableUiState.value = nutritionState(
            draft = draft,
            ocrDocument = document,
            message = "영양성분 OCR 초안을 만들었습니다. 모르는 값은 0으로 채우지 말고 원본과 대조하세요.",
        ).copy(isCanonicalIngestion = true)
    }

    private suspend fun restoreOcrDocument(documentId: String): OcrDocument? = try {
        val key = "$documentId/ocr/ocr-debug.json"
        OcrDebugJson.decode(fileStore.readBytes(key).toString(Charsets.UTF_8))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun updateNutritionDraft(operation: NutritionLabelDraft.() -> NutritionLabelDraft) {
        val current = mutableUiState.value
        val draft = current.nutritionDraft ?: return
        val updated = draft.operation()
        val canonicalNutritionKey = if (current.isCanonicalIngestion && current.receipt != null) {
            current.canonicalNutritionArtifacts
                .filterIsInstance<IngestionNutrition.ProductLabel>()
                .firstOrNull { it.draft.documentId == draft.documentId || it.clientKey == draft.documentId }
                ?.clientKey
        } else {
            null
        }
        mutableUiState.value = nutritionState(
            draft = updated,
            ocrDocument = current.ocrDocument,
            message = null,
        ).copy(
            canonicalNutritionVerifiedCount = if (canonicalNutritionKey == null) {
                current.canonicalNutritionVerifiedCount
            } else {
                (current.canonicalNutritionVerifiedCount -
                    if (canonicalNutritionKey in current.canonicalNutritionVerifiedKeys) 1 else 0).coerceAtLeast(0)
            },
            canonicalNutritionVerifiedKeys = if (canonicalNutritionKey == null) {
                current.canonicalNutritionVerifiedKeys
            } else {
                current.canonicalNutritionVerifiedKeys - canonicalNutritionKey
            },
        )
        persistNutritionDraft(updated)
    }

    private fun persistNutritionDraft(draft: NutritionLabelDraft) {
        nutritionPersistenceJob?.cancel()
        val sessionDocumentId = mutableUiState.value.currentDocumentId ?: draft.documentId
        val nutritionClientKey = mutableUiState.value.canonicalNutritionReviewKey
        nutritionPersistenceJob = viewModelScope.launch {
            try {
                persistNutritionDraftNow(
                    draft,
                    uploadStatus = "local_only",
                    sessionDocumentId = sessionDocumentId,
                )
                if (loadIngestionEnvelope(sessionDocumentId) != null) {
                    when (val revision = syncCanonicalNutritionRevision(sessionDocumentId, draft, nutritionClientKey)) {
                        is IngestionStartResult.Failure -> {
                            mutableUiState.value = mutableUiState.value.copy(
                                message = "수정된 canonical nutrition을 저장하지 못했습니다. 다시 검수해야 합니다: ${revision.issues.joinToString()}",
                            )
                        }
                        else -> Unit
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "영양성분 변경 내용을 저장하지 못했습니다. 현재 화면 값은 유지됩니다.",
                )
            }
        }
    }

    private suspend fun persistNutritionDraftNow(
        draft: NutritionLabelDraft,
        uploadStatus: String,
        sessionDocumentId: String = mutableUiState.value.currentDocumentId ?: draft.documentId,
    ) {
        persistenceMutex.withLock {
            val key = if (sessionDocumentId == draft.documentId) {
                "${draft.documentId}/draft/fitness-nutrition.json"
            } else {
                "${sessionDocumentId}/draft/fitness-nutrition-${draft.documentId}.json"
            }
            val encoded = NutritionLabelJson.encode(draft)
            fileStore.writeText(key, encoded)
            val session = requireNotNull(repository.getSession(sessionDocumentId))
            repository.updateSession(
                session.copy(
                    updatedAt = OffsetDateTime.now().toString(),
                    reviewStatus = draft.status.wireValue,
                    jsonRevision = StableIds.sha256(encoded),
                    uploadStatus = uploadStatus,
                    lastError = null,
                    displayTitle = draft.productName.takeIf(String::isNotBlank),
                    workflowDraftStorageKey = key,
                    reviewedAt = draft.confirmedAt.takeIf {
                        draft.status == NutritionDraftStatus.USER_VERIFIED
                    },
                ),
            )
        }
    }

    private suspend fun updateNutritionSessionPublication(
        draft: NutritionLabelDraft,
        uploadStatus: String,
        lastError: String?,
        sessionDocumentId: String = mutableUiState.value.currentDocumentId ?: draft.documentId,
    ) {
        val session = repository.getSession(sessionDocumentId) ?: return
        repository.updateSession(
            session.copy(
                updatedAt = OffsetDateTime.now().toString(),
                reviewStatus = draft.status.wireValue,
                uploadStatus = uploadStatus,
                lastError = lastError,
                retryCount = if (lastError == null) session.retryCount else session.retryCount + 1,
                reviewedAt = draft.confirmedAt,
            ),
        )
    }

    private fun nutritionState(
        draft: NutritionLabelDraft,
        ocrDocument: OcrDocument?,
        message: String?,
        sessionDocumentId: String = mutableUiState.value.currentDocumentId ?: draft.documentId,
    ): ReceiptAppUiState {
        val current = mutableUiState.value
        val isCombinedReceiptNutrition = current.isCanonicalIngestion && current.receipt != null
        return current.copy(
            screen = AppScreen.NUTRITION_REVIEW,
            selectedWorkflow = if (isCombinedReceiptNutrition) current.selectedWorkflow else OcrWorkflowType.FITNESS_NUTRITION,
            isPreparingScanner = false,
            isImportingPages = false,
            isProcessingOcr = false,
            isNutritionSigningIn = false,
            isNutritionPublishing = false,
            currentDocumentId = sessionDocumentId,
            receipt = current.receipt.takeIf { isCombinedReceiptNutrition },
            validation = null,
            progress = null,
            diagnosis = null,
            nutritionDraft = draft,
            nutritionAiProvider = nutritionCorrectionSuggester.provider,
            nutritionAiCandidates = emptyList(),
            nutritionAiRejectedCount = 0,
            nutritionAiAssessment = null,
            isRequestingNutritionAiCorrections = false,
            nutritionValidationErrors = NutritionLabelValidator.validate(draft).errors,
            ocrDocument = ocrDocument,
            message = message,
        )
    }

    private fun homeState(
        workflow: OcrWorkflowType,
        screen: AppScreen = AppScreen.SESSION_LIST,
        currentDocumentId: String? = null,
        inputOrigin: InputOrigin = InputOrigin.ANDROID_OCR,
        message: String? = null,
        possibleDuplicatePageIds: List<String> = emptyList(),
    ): ReceiptAppUiState {
        val config = nutritionSupabaseStore.read()
        val priceTraceConfig = container.priceTraceSupabaseStore.read()
        val cashOsConfig = container.cashOsSupabaseStore.read()
        return ReceiptAppUiState(
            screen = screen,
            selectedWorkflow = workflow,
            inputOrigin = inputOrigin,
            correctionProvider = correctionSuggester.provider,
            currentDocumentId = currentDocumentId,
            message = message,
            possibleDuplicatePageIds = possibleDuplicatePageIds,
            nutritionSupabaseUrl = config.url,
            isNutritionPublishableKeyConfigured = config.publishableKey.isNotBlank(),
            nutritionSignedInEmail = config.email.takeIf { config.isSignedIn },
            priceTraceSupabaseUrl = priceTraceConfig.url,
            isPriceTracePublishableKeyConfigured = priceTraceConfig.publishableKey.isNotBlank(),
            priceTraceSignedInEmail = priceTraceConfig.email.takeIf { priceTraceConfig.isSignedIn },
            cashOsSupabaseUrl = cashOsConfig.url,
            isCashOsPublishableKeyConfigured = cashOsConfig.publishableKey.isNotBlank(),
            cashOsSignedInEmail = cashOsConfig.email.takeIf { cashOsConfig.isSignedIn },
        )
    }

    private fun refreshNutritionConnectionState(message: String? = mutableUiState.value.message) {
        val config = nutritionSupabaseStore.read()
        mutableUiState.value = mutableUiState.value.copy(
            isNutritionSigningIn = false,
            correctionProvider = correctionSuggester.provider,
            nutritionSupabaseUrl = config.url,
            isNutritionPublishableKeyConfigured = config.publishableKey.isNotBlank(),
            nutritionSignedInEmail = config.email.takeIf { config.isSignedIn },
            message = message,
        )
    }

    private fun refreshPriceTraceConnectionState(message: String? = mutableUiState.value.message) {
        val config = container.priceTraceSupabaseStore.read()
        mutableUiState.value = mutableUiState.value.copy(
            isPriceTraceSigningIn = false,
            priceTraceSupabaseUrl = config.url,
            isPriceTracePublishableKeyConfigured = config.publishableKey.isNotBlank(),
            priceTraceSignedInEmail = config.email.takeIf { config.isSignedIn },
            message = message,
        )
    }

    private fun refreshCashOsConnectionState(message: String? = mutableUiState.value.message) {
        val config = container.cashOsSupabaseStore.read()
        mutableUiState.value = mutableUiState.value.copy(
            isCashOsSigningIn = false,
            cashOsSupabaseUrl = config.url,
            isCashOsPublishableKeyConfigured = config.publishableKey.isNotBlank(),
            cashOsSignedInEmail = config.email.takeIf { config.isSignedIn },
            message = message,
        )
    }

    private fun refreshEvidenceConnectionState(message: String? = mutableUiState.value.message) {
        val config = container.evidenceSupabaseStore.read()
        mutableUiState.value = mutableUiState.value.copy(
            isEvidenceSigningIn = false,
            evidenceSupabaseUrl = config.url,
            isEvidencePublishableKeyConfigured = config.isConnectionConfigured,
            evidenceSignedInEmail = config.email.takeIf { config.isSignedIn },
            message = message,
        )
    }
    private fun navigate(screen: AppScreen) {
        val state = mutableUiState.value
        if (
            screen != AppScreen.IMAGE_CONFIRM &&
            screen != AppScreen.SESSION_LIST &&
            screen != AppScreen.CANONICAL_JSON_VALIDATOR &&
            state.receipt == null
        ) return
        mutableUiState.value = state.copy(
            screen = screen,
            message = null,
            jsonPreview = state.receipt?.let { ReceiptV2Json.encodePretty(it.forExternalShare(state.includeRawTextInShare)) },
        )
    }

    private fun applyEdit(
        invalidMessage: String = "값을 수정하지 못했습니다.",
        operation: ReceiptReviewController.() -> Boolean,
    ) {
        val controller = reviewController ?: return
        if (!controller.operation()) {
            mutableUiState.value = mutableUiState.value.copy(message = invalidMessage)
            return
        }
        refreshAfterEdit(null)
    }

    private fun refreshAfterEdit(message: String?) {
        mutableUiState.value = stateFromReview(
            screen = mutableUiState.value.screen,
            ocrDocument = mutableUiState.value.ocrDocument,
            message = message,
            reviewedAt = null,
        )
        persistDraft()
        val editedReceipt = reviewController?.state?.value?.receipt ?: return
        val documentId = editedReceipt.document.localDocumentId ?: editedReceipt.document.id ?: return
        viewModelScope.launch {
            try {
                when (val revision = syncCanonicalReceiptRevision(documentId, editedReceipt)) {
                    is IngestionStartResult.Failure -> {
                        mutableUiState.value = mutableUiState.value.copy(
                            message = "수정된 canonical envelope 저장에 실패했습니다. 다시 검수해야 합니다: ${revision.issues.joinToString()}"
                        )
                    }
                    else -> Unit
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.value = mutableUiState.value.copy(
                    message = "수정된 canonical envelope를 저장하지 못했습니다. 다시 검수해야 합니다."
                )
            }
        }
    }

    private fun evaluatePreflight(
        receipt: ReceiptV2,
        ocrDocument: OcrDocument,
        aiStatus: ReceiptAiReviewStatus,
        assessment: ReceiptEvidenceAssessment? = null,
        aiImageEvidenceCoverageComplete: Boolean = false,
        acceptedCandidateCount: Int = 0,
        rejectedCandidateCount: Int = 0,
    ): ReceiptPreflightDecision {
        val validation = ReceiptValidator.validateForUserVerification(
            receipt,
            reviewController?.state?.value?.reconciliationReason,
        )
        return ReceiptPreflightEvaluator.evaluate(
            pages = preflightPages,
            ocrDocument = ocrDocument,
            validation = validation,
            aiStatus = aiStatus,
            assessment = assessment,
            aiImageEvidenceCoverageComplete = aiImageEvidenceCoverageComplete,
            acceptedCandidateCount = acceptedCandidateCount,
            rejectedCandidateCount = rejectedCandidateCount,
        )
    }

    private fun ReceiptAppUiState.preflightDecisionIfNeeded(
        receipt: ReceiptV2,
        ocrDocument: OcrDocument,
        aiStatus: ReceiptAiReviewStatus,
        assessment: ReceiptEvidenceAssessment? = null,
        aiImageEvidenceCoverageComplete: Boolean = false,
        acceptedCandidateCount: Int = 0,
        rejectedCandidateCount: Int = 0,
    ): ReceiptPreflightDecision? = if (isAiPreflight) {
        evaluatePreflight(
            receipt = receipt,
            ocrDocument = ocrDocument,
            aiStatus = aiStatus,
            assessment = assessment,
            aiImageEvidenceCoverageComplete = aiImageEvidenceCoverageComplete,
            acceptedCandidateCount = acceptedCandidateCount,
            rejectedCandidateCount = rejectedCandidateCount,
        )
    } else {
        preflightDecision
    }

    private fun refreshPreflightDecision() {
        val state = mutableUiState.value
        if (!state.isAiPreflight) return
        val receipt = reviewController?.state?.value?.receipt ?: return
        val ocrDocument = state.ocrDocument ?: return
        mutableUiState.value = state.copy(
            preflightDecision = evaluatePreflight(
                receipt = receipt,
                ocrDocument = ocrDocument,
                aiStatus = state.aiReviewStatus,
                assessment = state.aiEvidenceAssessment,
                aiImageEvidenceCoverageComplete = state.aiImageEvidenceCoverageComplete,
                acceptedCandidateCount = state.aiCorrectionCandidates.size,
                rejectedCandidateCount = state.rejectedAiCorrectionCount,
            ),
        )
    }

    private fun stateFromReview(
        screen: AppScreen,
        ocrDocument: OcrDocument?,
        message: String?,
        reviewedAt: String? = null,
    ): ReceiptAppUiState {
        val review = requireNotNull(reviewController).state.value
        val current = mutableUiState.value
        val validation = ReceiptValidator.validateForUserVerification(
            review.receipt,
            review.reconciliationReason,
        )
        return current.copy(
            screen = screen,
            selectedWorkflow = current.selectedWorkflow,
            isPreparingScanner = false,
            isImportingPages = false,
            isProcessingOcr = false,
            isExporting = false,
            currentDocumentId = review.receipt.document.requireLocalDocumentId(),
            receipt = review.receipt,
            cashOsLedgerEntryId = container.cashOsLedgerSelectionStore.selectedLedgerEntryId(review.receipt.document.requireLocalDocumentId()),
            nutritionDraft = null,
            nutritionValidationErrors = emptyList(),
            ocrDocument = ocrDocument,
            validation = validation,
            progress = ReceiptReviewProgress.of(review.receipt, validation),
            diagnosis = ReconciliationDiagnostics.analyze(review.receipt),
            correctionProvider = correctionSuggester.provider,
            canUndo = review.canUndo,
            canRedo = review.canRedo,
            reconciliationReason = review.reconciliationReason,
            jsonPreview = ReceiptV2Json.encodePretty(
                review.receipt.forExternalShare(current.includeRawTextInShare),
            ),
            message = message,
            reviewedAt = reviewedAt,
        )
    }

    private fun persistDraft() {
        viewModelScope.launch {
            try {
                val newlyPersistedEditIds = persistenceMutex.withLock {
                    val review = reviewController?.state?.value ?: return@withLock emptyList<String>()
                    val receipt = review.receipt
                    val key = "${receipt.document.requireLocalDocumentId()}/draft/receipt.json"
                    val pendingEdits = review.edits.filterNot { it.id in persistedEditIds }
                    fileStore.writeText(key, ReceiptV2Json.encodeCanonical(receipt))
                    val session = repository.getSession(receipt.document.requireLocalDocumentId()) ?: return@withLock emptyList<String>()
                    repository.persistDraftSnapshot(
                        session.copy(
                            updatedAt = OffsetDateTime.now().toString(),
                            reviewStatus = receipt.document.source.transcriptionStatus.wireValue,
                            jsonRevision = ReceiptV2Json.revisionHash(receipt),
                            merchantName = receipt.merchant.name,
                            displayTitle = receipt.merchant.name,
                            issuedOn = receipt.document.issuedOn,
                            grandTotalAmountMinor = receipt.totals.grandTotalAmountMinor,
                            receiptStorageKey = key,
                            workflowDraftStorageKey = key,
                            reviewedAt = mutableUiState.value.reviewedAt.takeIf {
                                receipt.document.source.transcriptionStatus == TranscriptionStatus.USER_VERIFIED
                            },
                            lastError = null,
                        ),
                        pendingEdits,
                    )
                    pendingEdits.map { it.id }
                }
                persistedEditIds += newlyPersistedEditIds
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                recordDraftPersistenceFailure()
            }
        }
    }

    private fun exportVerified(shareAfterExport: Boolean) {
        val state = mutableUiState.value
        val receipt = state.receipt ?: return
        if (state.isExporting) return
        if (receipt.document.source.transcriptionStatus != TranscriptionStatus.USER_VERIFIED) {
            mutableUiState.value = state.copy(message = "user_verified 확정 후에만 외부로 내보낼 수 있습니다.")
            return
        }
        viewModelScope.launch {
            val exportGate = currentVerificationGate(receipt.document.requireLocalDocumentId())
            if (!exportGate.isAllowed) {
                mutableUiState.value = mutableUiState.value.copy(
                    isExporting = false,
                    message = verifiedDraftGateMessage(exportGate),
                )
                return@launch
            }
            mutableUiState.value = mutableUiState.value.copy(isExporting = true, message = null)
            try {
                val bundle = persistenceMutex.withLock {
                    val exportedReceipt = receipt.forExternalShare(state.includeRawTextInShare)
                    val pages = repository.getPages(receipt.document.requireLocalDocumentId())
                    val bundle = exportService.export(
                        receipt = exportedReceipt,
                        pages = pages,
                        ocrEngine = state.ocrDocument?.engine ?: com.pricetrace.receiptscanner.ocr.OcrEngineInfo(
                            MlKitDocumentOcrEngine.ENGINE_NAME,
                            MlKitDocumentOcrEngine.ENGINE_VERSION,
                        ),
                        parserVersion = receipt.document.source.parserVersion() ?: "unknown",
                        reviewedAt = state.reviewedAt,
                        ocrDocument = state.ocrDocument,
                    )
                    val finalExportGate = currentVerificationGate(receipt.document.requireLocalDocumentId())
                    if (!finalExportGate.isAllowed) {
                        throw VerifiedDraftGateBlockedException(verifiedDraftGateMessage(finalExportGate))
                    }
                    val publication = publisher.finalizeVerifiedReceipt(
                        receipt.document.requireLocalDocumentId(),
                        exportedReceipt,
                        bundle.idempotencyKey,
                    )
                    val session = requireNotNull(repository.getSession(receipt.document.requireLocalDocumentId()))
                    repository.updateSession(
                        session.copy(
                            updatedAt = OffsetDateTime.now().toString(),
                            jsonRevision = bundle.jsonRevision,
                            exportStatus = "exported",
                            uploadStatus = publication.state.wireValue,
                            receiptStorageKey = bundle.receipt.storageKey,
                            manifestStorageKey = bundle.manifest.storageKey,
                            reviewedAt = session.reviewedAt,
                            lastError = null,
                        ),
                    )
                    bundle
                }
                mutableUiState.value = mutableUiState.value.copy(
                    isExporting = false,
                    message = if (shareAfterExport) {
                        "공유할 JSON을 생성했습니다. 원본 이미지와 OCR debug는 포함되지 않습니다."
                    } else {
                        "검증본을 앱 전용 저장소에 저장했습니다. revision ${bundle.jsonRevision.take(12)}…"
                    },
                )
                if (shareAfterExport) mutableEvents.emit(ReceiptUiEvent.ShareJson(bundle.receipt.storageKey))
            } catch (cancelled: CancellationException) {
                mutableUiState.value = mutableUiState.value.copy(isExporting = false, message = null)
                throw cancelled
            } catch (error: VerifiedDraftGateBlockedException) {
                mutableUiState.value = mutableUiState.value.copy(
                    isExporting = false,
                    message = error.message,
                )
            } catch (error: Exception) {
                try {
                    val session = repository.getSession(receipt.document.requireLocalDocumentId())
                    if (session != null) {
                        repository.updateSession(
                            session.copy(
                                updatedAt = OffsetDateTime.now().toString(),
                                exportStatus = "failed",
                                lastError = error::class.java.simpleName,
                                retryCount = session.retryCount + 1,
                            ),
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The original export failure remains the actionable error; UI recovery must still complete.
                }
                mutableUiState.value = mutableUiState.value.copy(
                    isExporting = false,
                    message = "JSON 내보내기에 실패했습니다. 원본 세션은 유지됩니다.",
                )
            }
        }
    }

    private suspend fun recordDraftPersistenceFailure() {
        val documentId = reviewController?.state?.value?.receipt?.document?.id
        if (documentId != null) {
            val session = repository.getSession(documentId)
            if (session != null) {
                try {
                    repository.updateSession(
                        session.copy(
                            updatedAt = OffsetDateTime.now().toString(),
                            lastError = "draft_persist_failed",
                        ),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
            }
        }
        mutableUiState.value = mutableUiState.value.copy(
            message = "변경 내용을 저장하지 못했습니다. 현재 화면은 유지되므로 다시 시도하세요.",
        )
    }

    private suspend fun recordOcrFailure(documentId: String, reason: String) {
        try {
            val session = repository.getSession(documentId)
            if (session != null) {
                repository.updateSession(
                    session.copy(
                        updatedAt = OffsetDateTime.now().toString(),
                        ocrStatus = "failed",
                        lastError = reason,
                        retryCount = session.retryCount + 1,
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the UI recoverable even if recording the failure also fails.
        }
        mutableUiState.value = mutableUiState.value.copy(
            screen = AppScreen.IMAGE_CONFIRM,
            isProcessingOcr = false,
            message = ocrFailureMessage(reason),
        )
    }

    private suspend fun cleanEmptyPendingSessionIfNeeded() {
        val documentId = pendingDocumentId ?: return
        if (pendingSessionWasNew && repository.getPages(documentId).isEmpty()) {
            repository.deleteSession(documentId)
            selectedDocumentId.value = null
        }
    }

    private fun clearPendingCapture() {
        pendingDocumentId = null
        pendingSessionWasNew = false
    }

    private fun ReceiptV2.forExternalShare(includeRawText: Boolean): ReceiptV2 = copy(
        document = document.copy(
            source = document.source.copy(rawText = document.source.rawText.takeIf { includeRawText }),
        ),
    )

    private fun captureFailureMessage(reason: String, detail: String? = null): String = when {
        detail == "selected_image_unreadable" -> "선택한 이미지를 읽지 못했습니다. 다른 사진을 선택하세요."
        reason == "unsupported" -> "이 기기는 ML Kit 문서 스캐너를 지원하지 않습니다."
        reason == "model_download_required" -> "문서 스캐너 구성요소 다운로드가 필요합니다. 네트워크 연결 후 다시 시도하세요."
        reason == "user_cancelled" -> "스캔을 취소했습니다."
        else -> "스캔 결과를 가져오지 못했습니다. 다시 시도하세요."
    }

    private fun ocrFailureMessage(reason: String): String = when (reason) {
        "model_download_required" -> "한국어 OCR 모델을 사용할 수 없습니다. 네트워크 연결 후 다시 시도하세요."
        "image_decode_failed", "image_read_failed" -> "보존된 이미지를 읽지 못했습니다. 원본 페이지를 확인하세요."
        "parse_or_persist_failed" -> "OCR 결과를 초안으로 저장하지 못했습니다. 세션을 보존했으므로 다시 시도하세요."
        else -> "OCR 처리에 실패했습니다. 세션을 보존했으므로 다시 시도할 수 있습니다."
    }

    private fun priceObservationFailureMessage(kind: PriceObservationFailureKind): String = when (kind) {
        PriceObservationFailureKind.NOT_CONFIGURED ->
            "PriceTrace URL/key and an authenticated PriceTrace session are required."
        PriceObservationFailureKind.AUTHENTICATION ->
            "PriceTrace authentication failed or expired. Sign in again; this item was not retried automatically."
        PriceObservationFailureKind.INVALID_SELECTION ->
            "The selected store or catalog product is not an approved PriceTrace identity. Review the selection."
        PriceObservationFailureKind.IDEMPOTENCY_MISMATCH ->
            "The preserved idempotency key was rejected for a different request. This item needs review."
        PriceObservationFailureKind.CONTRACT ->
            "PriceTrace returned an unexpected contract response. This item needs review."
        PriceObservationFailureKind.NETWORK ->
            "The PriceTrace network request failed without a timeout. This item needs review; it was not retried automatically."
        PriceObservationFailureKind.NETWORK_TIMEOUT ->
            "PriceTrace timed out. The local queue is retryable and preserves the same opaque key."
        PriceObservationFailureKind.SERVER ->
            "PriceTrace returned a server error. The local queue is retryable."
    }

    private fun priceObservationQueueMessage(entry: PriceObservationQueueEntry): String {
        val appliedAction = entry.appliedAction
        return when {
            entry.status == PriceObservationQueueStatus.SUCCEEDED && appliedAction != null ->
                "PriceTrace observation succeeded: ${appliedAction.wireValue}."
            entry.status == PriceObservationQueueStatus.RETRYABLE_FAILURE ->
                "PriceTrace submission is retryable. The same local queue entry and idempotency key are preserved."
            entry.status == PriceObservationQueueStatus.NEEDS_REVIEW ->
                "PriceTrace submission needs review and was not retried automatically: ${entry.lastError.orEmpty()}"
            else -> "PriceTrace observation remains pending locally."
        }
    }

    private fun nutritionFailureMessage(reason: NutritionGatewayFailure): String = when (reason) {
        NutritionGatewayFailure.NOT_CONFIGURED ->
            "Nutrition Supabase 연결 정보를 저장하고 Fitness 계정으로 로그인하세요."
        NutritionGatewayFailure.AUTHENTICATION ->
            "Nutrition DB 인증이 만료되었거나 로그인 정보가 올바르지 않습니다. 다시 로그인하세요."
        NutritionGatewayFailure.RATE_LIMITED ->
            "Nutrition DB 요청 한도에 도달했습니다. 잠시 후 다시 시도하세요."
        NutritionGatewayFailure.NETWORK ->
            "네트워크 문제로 Nutrition DB에 연결하지 못했습니다."
        NutritionGatewayFailure.CONTRACT ->
            "Nutrition DB 계약 또는 마이그레이션 상태가 앱이 기대하는 최신 형식과 다릅니다."
        NutritionGatewayFailure.CONFLICT ->
            "Fitness App에서 같은 식품이 먼저 수정되어 덮어쓰지 않았습니다. 최신 값을 확인한 뒤 다시 시도하세요."
        NutritionGatewayFailure.SERVER ->
            "Nutrition DB 서버가 요청을 처리하지 못했습니다. 잠시 후 다시 시도하세요."
    }

    private fun nutritionAiCorrectionFailureMessage(reason: NutritionCorrectionFailureReason): String = when (reason) {
        NutritionCorrectionFailureReason.NOT_CONFIGURED -> "Gemini API 키를 먼저 저장하세요."
        NutritionCorrectionFailureReason.NO_ELIGIBLE_EVIDENCE ->
            "Gemini에 보낼 수 있는 성분표 OCR 근거가 없습니다."
        NutritionCorrectionFailureReason.AUTHENTICATION ->
            "Gemini 인증이 실패했습니다. API 키와 권한을 확인하세요."
        NutritionCorrectionFailureReason.RATE_LIMITED ->
            "Gemini 요청 한도에 도달했습니다. 잠시 후 다시 시도하세요."
        NutritionCorrectionFailureReason.NETWORK ->
            "네트워크 문제로 성분표 AI 검토를 받지 못했습니다."
        NutritionCorrectionFailureReason.PROVIDER ->
            "Gemini 성분표 검토 요청이 실패했습니다. 원본 초안은 보존됩니다."
        NutritionCorrectionFailureReason.INVALID_RESPONSE ->
            "Gemini 응답이 성분표 교정 계약과 맞지 않아 폐기했습니다."
    }
    private fun aiCorrectionFailureMessage(reason: ReceiptCorrectionFailureReason): String = when (reason) {
        ReceiptCorrectionFailureReason.NOT_CONFIGURED -> "Gemini API 키를 먼저 저장하세요."
        ReceiptCorrectionFailureReason.NO_ELIGIBLE_EVIDENCE -> "Gemini에 보낼 수 있는 OCR 상품 행 근거가 없습니다."
        ReceiptCorrectionFailureReason.AUTHENTICATION -> "Gemini API 키가 유효하지 않거나 이 API를 사용할 권한이 없습니다."
        ReceiptCorrectionFailureReason.RATE_LIMITED -> "Gemini API 요청 한도에 도달했습니다. 할당량을 확인한 뒤 다시 시도하세요."
        ReceiptCorrectionFailureReason.NETWORK -> "네트워크 문제로 Gemini 제안을 받지 못했습니다."
        ReceiptCorrectionFailureReason.PROVIDER -> "Gemini API 요청이 실패했습니다. 모델 가용성과 서비스 상태를 확인하세요."
        ReceiptCorrectionFailureReason.INVALID_RESPONSE -> "Gemini 응답이 교정 제안 형식과 맞지 않습니다."
    }

    companion object {
        private const val PENDING_DOCUMENT_ID = "pending_document_id"
        private const val PENDING_SESSION_WAS_NEW = "pending_session_was_new"
    }
}
