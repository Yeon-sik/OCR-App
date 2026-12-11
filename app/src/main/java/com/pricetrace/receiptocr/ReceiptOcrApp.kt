package com.pricetrace.receiptocr

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentSender
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider

@Composable
fun ReceiptOcrApp(
    viewModel: ReceiptAppViewModel,
    onLaunchScanner: (IntentSender) -> Unit,
    onLaunchImagePicker: (Boolean) -> Unit,
    onLaunchJsonPicker: () -> Unit,
    onLaunchCanonicalJsonPicker: () -> Unit,
    onLaunchCanonicalBundlePicker: () -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val uiState by viewModel.uiState.collectAsState()
    val canonicalJsonValidatorState by viewModel.canonicalJsonValidatorState.collectAsState()
    val canonicalBundleBatchState by viewModel.canonicalBundleBatchState.collectAsState()
    val sessions by viewModel.sessions.collectAsState()
    val pages by viewModel.selectedPages.collectAsState()

    BackHandler(enabled = uiState.screen != AppScreen.SESSION_LIST) {
        viewModel.goBack()
    }

    LaunchedEffect(viewModel, context) {
        viewModel.events.collect { event ->
            when (event) {
                is ReceiptUiEvent.ShareJson -> {
                    val file = viewModel.resolvePageFile(event.storageKey)
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.files",
                        file,
                    )
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "검증된 receipt.v2 공유"))
                }
                is ReceiptUiEvent.ShareAccuracyReport -> {
                    val file = viewModel.resolvePageFile(event.storageKey)
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "정확도 보고서 공유"))
                }
            }
        }
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalProductBrandReview provides ProductBrandReviewActions(
        drafts = if(uiState.screen==AppScreen.CANONICAL_JSON_VALIDATOR) canonicalJsonValidatorState.session?.brandResolutionDrafts.orEmpty() else uiState.productBrandResolutionDrafts,
        metadata = if(uiState.screen==AppScreen.CANONICAL_JSON_VALIDATOR) canonicalJsonValidatorState.session?.projections?.singleOrNull { it.projection==com.pricetrace.receiptscanner.ingestion.IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE }?.metadataJson else uiState.productBrandResolutionMetadata,
        configured = viewModel.isProductBrandSearchConfigured(),search=viewModel::searchProductBrands,change=viewModel::selectProductBrand)) {
    ReceiptOcrContent(
        uiState = uiState,
        sessions = sessions,
        pages = pages,
        resolvePageFile = viewModel::resolvePageFile,
        onScan = {
            activity?.let { viewModel.prepareScanner(it, onLaunchScanner) }
        },
        onPickImages = { onLaunchImagePicker(false) },
        onPickJson = onLaunchJsonPicker,
        onPickCanonicalJson = onLaunchCanonicalJsonPicker,
        onPickCanonicalBundle = onLaunchCanonicalBundlePicker,
        onWorkflowSelected = viewModel::selectWorkflow,
        onAppendScan = {
            activity?.let { viewModel.prepareScanner(it, onLaunchScanner, appendToCurrent = true) }
        },
        onAppendPickImages = { onLaunchImagePicker(true) },
        onStartImportReview = viewModel::startImportReview,
        onAttachImportImage = { onLaunchImagePicker(true) },
        onCancelImport = viewModel::cancelImportPreview,
        canonicalJsonValidatorState = canonicalJsonValidatorState,
        canonicalBundleBatchState = canonicalBundleBatchState,
        onCanonicalBatchItemSelected = viewModel::openCanonicalBundleItem,
        onCanonicalBatchItemRetry = viewModel::retryCanonicalBundleItem,
        onCanonicalJsonChanged = viewModel::updateCanonicalJsonValidatorRawJson,
        onCanonicalJsonBasisChanged = viewModel::setCanonicalJsonValidatorBasis,
        onCanonicalJsonParse = viewModel::parseCanonicalJsonValidator,
        onCanonicalJsonConfirm = viewModel::confirmCanonicalJsonValidator,
        onOwnerRestaurantSelected = viewModel::selectOwnerPurchaseRestaurant,
        onPurchaseIdentityCommand = viewModel::reviewPurchaseIdentity,
        onSavedIdentityCommand = viewModel::reviewSavedIdentity,
        onCanonicalJsonProjectionSelected = viewModel::selectCanonicalJsonProjection,
        onCanonicalJsonSubmit = viewModel::submitCanonicalJsonValidator,
        onCanonicalJsonRetry = viewModel::retryCanonicalJsonValidator,
        onCanonicalBundleArchiveRetry = viewModel::retryCanonicalBundleArchive,
        onCanonicalBundleRevisionRetry = viewModel::retryCanonicalBundleRevision,
        onCanonicalReviewMerchantNameChanged = viewModel::updateCanonicalMerchantName,
        onCanonicalReviewFieldChanged = viewModel::updateCanonicalField,
        onResolveCanonicalProductFact = viewModel::resolveCanonicalProductFact,
        onProductReviewFieldChanged = viewModel::updateProductReviewField,
        onResolveProductFact = viewModel::resolveProductFact,
        onProductReviewUndo = viewModel::undoProductReview,
        onProductReviewRedo = viewModel::redoProductReview,
        onCanonicalPurchaseOptionsChanged = viewModel::mutateCanonicalPurchaseOptions,
        onCanonicalReviewLineDescriptionChanged = viewModel::updateCanonicalLineDescription,
        onCanonicalReviewLineTypeChanged = viewModel::updateCanonicalLineType,
        onCanonicalReviewFoodServiceRoleChanged = viewModel::updateCanonicalFoodServiceRole,
        onCanonicalReviewOptionParentChanged = viewModel::updateCanonicalFoodServiceOptionParent,
        onCanonicalReviewEventChanged = viewModel::setCanonicalReviewEvent,
        onCanonicalReviewUndo = viewModel::undoCanonicalStructuredEdit,
        onCanonicalReviewRedo = viewModel::redoCanonicalStructuredEdit,
        onSelectSession = viewModel::selectSession,
        onDeleteSession = viewModel::deleteSession,
        onShowApiSettings = viewModel::showApiSettings,
        onOpenInformationArchive = { context.startActivity(Intent(context, InformationArchiveActivity::class.java)) },
        onOpenCarePlaces = {
            val merchant = uiState.receipt?.merchant
            context.startActivity(Intent(context, CarePlaceActivity::class.java).apply {
                putExtra("care_name", listOfNotNull(merchant?.name, merchant?.branchName).filter { it.isNotBlank() }.joinToString(" "))
                putExtra("care_address", merchant?.address)
                putExtra("care_phone", merchant?.phone)
            })
        },
        onStartOcr = viewModel::startOcr,
        onNutritionProductNameChanged = viewModel::updateNutritionProductName,
        onNutritionBrandChanged = viewModel::updateNutritionBrand,
        onNutritionCategoryChanged = viewModel::updateNutritionCategory,
        onNutritionBasisAmountChanged = viewModel::updateNutritionBasisAmount,
        onNutritionBasisUnitChanged = viewModel::updateNutritionBasisUnit,
        onNutritionValueChanged = viewModel::updateNutritionValue,
        onSaveNutritionConnection = viewModel::saveNutritionConnection,
        onSignInNutrition = viewModel::signInNutrition,
        onConfirmAndPublishNutrition = viewModel::confirmAndPublishNutrition,
        onRequestNutritionAiCorrections = viewModel::requestNutritionAiCorrections,
        onApplyNutritionAiCorrection = viewModel::applyNutritionAiCorrection,
        onDismissNutritionAiCorrection = viewModel::dismissNutritionAiCorrection,
        onSavePriceTraceConnection = viewModel::savePriceTraceConnection,
        onSignInPriceTrace = viewModel::signInPriceTrace,
        onSaveCashOsConnection = viewModel::saveCashOsConnection,
        onSignInCashOs = viewModel::signInCashOs,
        onSaveEvidenceConnection = viewModel::saveEvidenceConnection,
        onSignInEvidence = viewModel::signInEvidence,
        onLoadCashOsLedgerCandidates = viewModel::loadCashOsLedgerCandidates,
        onSelectCashOsLedgerEntry = viewModel::selectCashOsLedgerEntry,
        onSubmitCashOsReceipt = viewModel::submitCashOsReceipt,
        isCanonicalIngestion = uiState.isCanonicalIngestion,
        canonicalNutritionCount = uiState.canonicalNutritionCount,
        canonicalNutritionArtifacts = uiState.canonicalNutritionArtifacts,
        canonicalNutritionVerifiedCount = uiState.canonicalNutritionVerifiedCount,
        canonicalNutritionVerifiedKeys = uiState.canonicalNutritionVerifiedKeys,
        canonicalConsumptionArtifacts = uiState.canonicalConsumptionArtifacts,
        canonicalConsumptionVerifiedCount = uiState.canonicalConsumptionVerifiedCount,
        isSubmittingConsumption = uiState.isConsumptionVerifying,
        onShowConsumptionReview = viewModel::showConsumptionReview,
        onConsumptionConsumedAtChanged = viewModel::updateConsumptionConsumedAt,
        onConsumptionItemAmountChanged = viewModel::updateConsumptionItemAmount,
        onConsumptionItemUnitChanged = viewModel::updateConsumptionItemUnit,
        onConsumptionItemAmountStatusChanged = viewModel::updateConsumptionItemAmountStatus,
        onConfirmConsumption = viewModel::confirmConsumptionReview,
        nutritionSignedInEmail = uiState.nutritionSignedInEmail,
        isSubmittingCanonicalNutrition = uiState.isNutritionPublishing,
        onSubmitCanonicalNutrition = viewModel::submitCanonicalFitnessNutrition,
        onShowCanonicalNutritionReview = viewModel::showCanonicalNutritionReview,
        onSelectCanonicalNutritionReview = viewModel::selectCanonicalNutritionReview,
        onShowProductCandidateReview = viewModel::showProductCandidateReview,
        onConfirmCanonicalNutritionReview = viewModel::confirmCanonicalNutritionReview,
        onConfirmCanonicalNutritionArtifact = viewModel::confirmCanonicalNutritionArtifact,
        isSubmittingCanonicalPriceTrace = uiState.isSubmittingCanonicalPriceTrace,
        isSubmittingCanonicalAllReady = uiState.isSubmittingCanonicalAllReady,
        canonicalPriceTraceReceiptId = uiState.canonicalPriceTraceReceiptId,
        canonicalPriceTraceLastError = uiState.canonicalPriceTraceLastError,
        onSubmitCanonicalPriceTrace = viewModel::submitCanonicalPriceTrace,
        onSubmitAllReadyCanonicalProjections = viewModel::submitAllReadyCanonicalProjections,
        merchantCandidate = uiState.merchantCandidate,
        merchantCandidateVerified = uiState.merchantCandidateVerified,
        isSubmittingMerchantCandidate = uiState.isSubmittingMerchantCandidate,
        merchantCandidateId = uiState.merchantCandidateId,
        merchantCandidateLastError = uiState.merchantCandidateLastError,
        onConfirmMerchantCandidate = viewModel::confirmMerchantCandidate,
        onSubmitMerchantCandidate = viewModel::submitMerchantCandidate,
        productCandidates = uiState.productCandidates,
        productCandidateVerifiedKeys = uiState.productCandidateVerifiedKeys,
        isSubmittingProductCandidates = uiState.isSubmittingProductCandidates,
        productCandidateId = uiState.productCandidateId,
        productCandidateLastError = uiState.productCandidateLastError,
        onConfirmProductCandidates = viewModel::confirmProductCandidates,
        onSubmitProductCandidates = viewModel::submitProductCandidates,
        onMerchantNameChanged = viewModel::updateMerchantName,
        onBranchNameChanged = viewModel::updateBranchName,
        onBusinessRegistrationNumberChanged = viewModel::updateBusinessRegistrationNumber,
        onAddressChanged = viewModel::updateAddress,
        onPhoneChanged = viewModel::updatePhone,
        onOriginalDocumentIdChanged = viewModel::updateOriginalDocumentId,
        onIssuedOnChanged = viewModel::updateIssuedOn,
        onIssuedLocalTimeChanged = viewModel::updateIssuedLocalTime,
        onIssuedAtChanged = viewModel::updateIssuedAt,
        onCurrencyChanged = viewModel::updateCurrency,
        onGrandTotalChanged = viewModel::updateGrandTotal,
        onSubtotalChanged = viewModel::updateSubtotal,
        onDiscountTotalChanged = viewModel::updateDiscountTotal,
        onTaxTotalChanged = viewModel::updateTaxTotal,
        onFeeTotalChanged = viewModel::updateFeeTotal,
        onPaymentMethodChanged = viewModel::updatePaymentMethod,
        onPaymentAmountChanged = viewModel::updatePaymentAmount,
        onLineDescriptionChanged = viewModel::updateLineDescription,
        onLineTypeChanged = viewModel::updateLineType,
        onMerchantSkuChanged = viewModel::updateMerchantSku,
        onLineQuantityChanged = viewModel::updateLineQuantity,
        onLineUnitPriceChanged = viewModel::updateLineUnitPrice,
        onLineNetAmountChanged = viewModel::updateLineNetAmount,
        onAddLineItem = viewModel::addLineItem,
        onRemoveLineItem = viewModel::removeLineItem,
        onUndo = viewModel::undo,
        onRedo = viewModel::redo,
        onShowOnlyAttentionItemsChanged = viewModel::setShowOnlyAttentionItems,
        onShowAiCorrection = viewModel::showAiCorrectionReview,
        onSaveGeminiApiKey = viewModel::saveGeminiApiKey,
        onClearGeminiApiKey = viewModel::clearGeminiApiKey,
        onRequestAiCorrections = viewModel::requestAiCorrections,
        onContinueAiPreflight = viewModel::continueFromAiPreflight,
        onApplyAiCorrection = viewModel::applyAiCorrection,
        onDismissAiCorrection = viewModel::dismissAiCorrection,
        onApplySuggestion = viewModel::applyReconciliationSuggestion,
        onReconciliationReasonChanged = viewModel::updateReconciliationReason,
        onBack = { viewModel.goBack() },
        onShowFields = viewModel::showFieldReview,
        onShowItems = viewModel::showItemReview,
        onShowReconciliation = viewModel::showReconciliation,
        onShowJson = viewModel::showJsonPreview,
        onConfirmVerified = viewModel::confirmUserVerified,
        onShowPriceObservationSubmit = viewModel::showPriceObservationSubmit,
        onPriceObservationQueryChanged = viewModel::updatePriceObservationQuery,
        onSearchPriceObservationProducts = viewModel::searchPriceObservationProducts,
        onPriceObservationStoreSelected = viewModel::selectPriceObservationStore,
        onPriceObservationProductSelected = viewModel::selectPriceObservationProduct,
        onPriceObservationLineItemSelected = viewModel::selectPriceObservationLineItem,
        onPriceObservationObservedOnChanged = viewModel::updatePriceObservationObservedOn,
        onPriceObservationUnitPriceChanged = viewModel::updatePriceObservationUnitPrice,
         onSubmitPriceObservation = viewModel::submitPriceObservation,
         onSubmitRestaurantReceipt = viewModel::submitRestaurantReceipt,
        onIncludeRawTextChanged = viewModel::setIncludeRawTextInShare,
        onSave = viewModel::saveVerifiedJson,
        onShare = viewModel::shareVerifiedJson,
        onShowEvaluation = viewModel::showEvaluation,
        onRefreshAccuracy = viewModel::buildAccuracyReport,
        onShareAccuracy = viewModel::shareAccuracyReport,
        onDismissMessage = viewModel::clearMessage,
    )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
