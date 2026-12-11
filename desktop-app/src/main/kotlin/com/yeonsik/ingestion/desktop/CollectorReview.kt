package com.yeonsik.ingestion.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pricetrace.receiptocr.pricetrace.ManufacturerProductPublicationDraft
import com.pricetrace.receiptscanner.ingestion.CanonicalProjectionPlanner
import com.pricetrace.receiptscanner.ingestion.IngestionNutrition
import com.pricetrace.receiptscanner.ingestion.IngestionProjection
import com.pricetrace.receiptscanner.ingestion.ProjectionStatus
import com.pricetrace.receiptscanner.ingestion.VerificationBasis
import com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelope
import com.pricetrace.receiptscanner.review.CanonicalEditableField
import com.pricetrace.receiptscanner.review.CanonicalFieldRegistry
import com.pricetrace.receiptscanner.review.CanonicalFieldType
import com.pricetrace.receiptscanner.review.LinkedProductReview
import com.pricetrace.receiptscanner.review.ProductFactReview
import com.pricetrace.receiptscanner.review.ProductFactStatus
import com.pricetrace.receiptscanner.review.ProductFactField
import com.pricetrace.receiptscanner.review.CanonicalReviewController
import com.pricetrace.receiptscanner.review.PurchaseOptionListMutation
import com.pricetrace.receiptscanner.review.ReviewDestinationBadge
import com.pricetrace.receiptscanner.review.ReviewDestinationStatus
import com.pricetrace.receiptscanner.ingestion.destination
import com.pricetrace.receiptscanner.ingestion.contentLabel
import com.pricetrace.receiptscanner.review.ReviewRow
import com.pricetrace.receiptscanner.review.ReviewViewModel
import com.pricetrace.receiptscanner.ingestion.LocalEvidence
import java.nio.file.Files

@Composable
fun ReviewWorkspace(
    state: DesktopUiState,
    selectedProjections: Set<IngestionProjection>,
    busy: Boolean,
    verificationBasis: VerificationBasis,
    revisionReady: Boolean,
    developerInfoVisible: Boolean,
    submitConfirmationOpen: Boolean,
    onChooseBundles: () -> Unit,
    onDropBundles: (List<java.nio.file.Path>) -> Unit,
    onVerificationBasisSelected: (VerificationBasis) -> Unit,
    onProjectionSelected: (IngestionProjection) -> Unit,
    onEdit: ((CanonicalReviewController) -> Boolean) -> Unit,
    onVerify: () -> Unit,
    onOpenSubmitConfirmation: () -> Unit,
    onDismissSubmitConfirmation: () -> Unit,
    onConfirmSubmit: (ManufacturerProductPublicationDraft?) -> Unit,
    onRetryArchive: () -> Unit,
    onRetryRevision: () -> Unit,
    onDeveloperInfoVisibleChanged: (Boolean) -> Unit,
    onImportJson: () -> Unit,
    onOwnerRestaurantSelected: (com.pricetrace.receiptscanner.ingestion.PurchaseNutritionIdentity.OwnerRestaurantSelection) -> Unit = {},
    onPurchaseIdentityCommand: (com.pricetrace.receiptscanner.ingestion.PurchaseIdentityCommand) -> Unit = {},
    onSavedIdentityCommand: (com.pricetrace.receiptscanner.ingestion.SavedIdentityCommand) -> Unit = {},
    brandSearchConfigured: Boolean = false,
    searchProductBrands: suspend (String) -> List<com.pricetrace.receiptscanner.ingestion.PriceTraceBrandMatch> = { emptyList() },
    onProductBrandChanged: (com.pricetrace.receiptscanner.ingestion.ProductBrandResolutionDraft) -> Unit = {},
) {
    Surface(
        modifier = Modifier.fillMaxSize().onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                when {
                    submitConfirmationOpen -> {
                        onDismissSubmitConfirmation()
                        true
                    }
                    developerInfoVisible -> {
                        onDeveloperInfoVisibleChanged(false)
                        true
                    }
                    else -> false
                }
            } else {
                false
            }
        },
        shape = CollectorTokens.panelShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        val envelope = state.envelope
        if (envelope == null) {
            EmptyReview(
                busy = busy,
                error = state.error,
                onChooseBundles = onChooseBundles,
                onDropBundles = onDropBundles,
            )
            return@Surface
        }
        val model = remember(envelope, state.session, state.evidence, selectedProjections) {
            ReviewViewModel.fromCanonical(
                envelope = envelope,
                session = state.session,
                evidence = state.evidence.map {
                    LocalEvidence(
                        attachmentId = it.attachmentId,
                        type = it.type,
                        fileReadable = Files.isReadable(it.path),
                        pageId = it.pageId,
                    )
                },
                selectedProjections = selectedProjections,
            )
        }
        val navigation = remember(state.ingestionId) { ReviewNavigation() }
        val groups = canonicalReviewFieldGroups(envelope)
        val hiddenPurchaseNames = purchaseItemReviewLayout(groups.visibleFields, envelope,
            state.reviewFieldErrors.keys + state.reviewDrafts.keys).hiddenPaths
        val paths = LinkedProductReview.facts(envelope).filter { it.status == ProductFactStatus.CONFLICT }
            .map { "conflict:${it.productClientKey}:${it.field}" } +
            state.reviewDrafts.keys.filter { it.endsWith(".new_option") } +
            (groups.visibleFields + groups.emptyOptionalFields.filter { it.path in state.reviewFieldErrors || it.path in state.reviewDrafts })
                .filterNot { it.path in hiddenPurchaseNames }
                .sortedBy { reviewFieldPriority(it, state.reviewFieldErrors.keys, state.reviewDrafts.keys) }
                .map { it.path }
        val confirmationBlocker = reviewConfirmationBlocker(state, busy, revisionReady)
        val canVerify = confirmationBlocker == null
        val verifiedSourceReady = confirmationBlocker == null && state.session != null &&
            state.session.verifiedCanonicalFingerprint == state.session.canonicalFingerprint &&
            (state.bundleMetadata == null ||
                state.bundleMetadata.archiveStatus == DesktopEvidenceArchiveStatus.ARCHIVED &&
                state.bundleMetadata.verificationEventRecorded) &&
            revisionReady && state.reviewFieldErrors.isEmpty()
        val canUseVerifiedSource = verifiedSourceReady && selectedProjections.isNotEmpty()
        val canSubmit = canUseVerifiedSource && pendingDeliveryProjections(state, selectedProjections).isNotEmpty()
        val canPublishManufacturer = verifiedSourceReady && envelope.productCandidates.any { it.candidateType == "retail_product" }

        CompositionLocalProvider(LocalReviewNavigation provides navigation, LocalReviewEnvelope provides envelope) {
          BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxHeight < 620.dp
            Column(Modifier.fillMaxSize().padding(if (compact) 8.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
                ReviewHeader(
                    state = state,
                    title = reviewTitle(state, model.rows),
                    onDeveloperInfoVisibleChanged = onDeveloperInfoVisibleChanged,
                    developerInfoVisible = developerInfoVisible,
                    onNextReviewItem = { navigation.next(paths) }, hasReviewItems = paths.isNotEmpty(),
                    compact = compact,
                )
                if (!compact) SourceSummary(state, model.rows)
                ReviewDraftToolbar(busy, compact, if (paths.isNotEmpty()) ({ navigation.next(paths) }) else null, state.draftSaveError)
                Column(Modifier.weight(1f).fillMaxWidth().testTag("review-scroll").verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (compact) {
                        Text("입력 오류 ${state.reviewFieldErrors.size} · 미적용 ${state.reviewDrafts.size}", style = MaterialTheme.typography.bodySmall)
                    }
                    state.draftRestoreNotice?.takeIf { state.reviewDrafts.isNotEmpty() }?.let { Text(it, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall) }
                    state.draftSaveError?.let { ValidationMessage(it, CollectorStatusKind.ERROR, compact = true, recoveryHint = null) }
                    state.error?.let { ValidationMessage(it, CollectorStatusKind.ERROR) }

                    if (state.bundleMetadata?.archiveStatus == DesktopEvidenceArchiveStatus.FAILED) {
                        InlineRecoveryAction(
                            title = "증거 보관을 완료해야 합니다",
                            message = state.bundleMetadata.archiveError ?: "증거 보관에 실패했습니다.",
                            buttonLabel = "보관 다시 시도",
                            busy = busy,
                            onAction = onRetryArchive,
                        )
                    }
                    if (state.bundleMetadata?.pendingRevision != null ||
                        state.bundleMetadata?.revisionArchiveStatus == DesktopCanonicalRevisionArchiveStatus.FAILED
                    ) {
                        InlineRecoveryAction(
                            title = "수정본 보관을 완료해야 합니다",
                            message = state.bundleMetadata.revisionArchiveError
                                ?: "수정한 검수본이 아직 보관되지 않았습니다.",
                            buttonLabel = "수정본 보관 다시 시도",
                            busy = busy,
                            onAction = onRetryRevision,
                        )
                    }

                    if (state.bundleMetadata != null && !state.bundleMetadata.verificationEventRecorded && state.session != null &&
                        state.session.verifiedCanonicalFingerprint == state.session.canonicalFingerprint) {
                        InlineRecoveryAction("검수 기록 저장 미완료", "검수 내용은 확정됐지만 기록 저장이 완료되지 않았습니다.",
                            "검수 기록 다시 저장", busy, onVerify)
                    }
                    EditableCanonicalSection(
                        envelope = envelope,
                        edits = state.reviewEdits,
                        fieldErrors = state.reviewFieldErrors,
                        busy = busy,
                        onEdit = onEdit,
                    )
                    SavedIdentityConnectionsPanel(state.session, canUseVerifiedSource && revisionReady, onSavedIdentityCommand)
                    envelope.productCandidates.forEach { product -> ProductBrandResolutionEditor(product,
                        state.session?.brandResolutionDrafts.orEmpty(),brandSearchConfigured,busy,searchProductBrands,onProductBrandChanged,state.session?.projections?.singleOrNull { it.projection==com.pricetrace.receiptscanner.ingestion.IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE }?.metadataJson) }
                    val ownerMetadata = state.session?.projections?.singleOrNull { it.projection == IngestionProjection.PRICETRACE_PRICE_OBSERVATION }?.metadataJson
                    com.pricetrace.receiptscanner.ingestion.PurchaseIdentityReview.cards(envelope,ownerMetadata).forEach { card ->
                        PurchaseIdentityCard(card,canUseVerifiedSource && card.sourceSaved,onPurchaseIdentityCommand)
                    }
                    if (state.reviewFieldErrors.isNotEmpty()) ValidationMessage(
                        "수정 필요 ${state.reviewFieldErrors.size}개 · 다음 확인 항목에서 오류를 해결하세요", CollectorStatusKind.ERROR)
                    var showAllValues by rememberSaveable { mutableStateOf(false) }
                    CollectorButton(if (showAllValues) "추출 결과 접기" else "추출 결과 자세히 보기", { showAllValues = !showAllValues }, emphasized = false)
                    if (showAllValues) {
                        ReceiptSection(model.rows)
                        NutritionSection(model.rows)
                        PurchaseAndGenericSections(model.rows)
                    }

                    DestinationSection(
                        state = state,
                        destinations = model.destinations,
                        selectedProjections = selectedProjections,
                        busy = busy,
                        onProjectionSelected = onProjectionSelected,
                    )
                    state.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (developerInfoVisible) {
                        androidx.compose.ui.window.Dialog(onDismissRequest = { onDeveloperInfoVisibleChanged(false) }) {
                            Surface {
                                Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                                    DeveloperInfoPanel(state, onImportJson, { onDeveloperInfoVisibleChanged(false) })
                                }
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().heightIn(max = 176.dp).verticalScroll(rememberScrollState())) {
                    ConfirmAndSubmitSection(
                        state = state,
                        busy = busy,
                        canVerify = canVerify,
                        canSubmit = canSubmit,
                        canPublishManufacturer = canPublishManufacturer,
                        confirmationBlocker = confirmationBlocker,
                        verificationBasis = verificationBasis,
                        selectedProjections = selectedProjections,
                        submitConfirmationOpen = submitConfirmationOpen,
                        onVerificationBasisSelected = onVerificationBasisSelected,
                        onVerify = onVerify,
                        onOpenSubmitConfirmation = onOpenSubmitConfirmation,
                        onDismissSubmitConfirmation = onDismissSubmitConfirmation,
                        onConfirmSubmit = onConfirmSubmit,
                        onRetryArchive = onRetryArchive,
                        onRetryRevision = onRetryRevision,
                        compact = compact,
                    )
                }
            }
          }
        }
    }
}

@Composable
private fun EmptyReview(
    busy: Boolean,
    error: String?,
    onChooseBundles: () -> Unit,
    onDropBundles: (List<java.nio.file.Path>) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(CollectorTokens.space5),
        verticalArrangement = Arrangement.spacedBy(CollectorTokens.space4, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("검토할 항목이 없습니다", style = MaterialTheme.typography.displaySmall)
        Text(
            "파일을 선택하거나 .yeonsik 파일을 놓으면 자동으로 파싱하고 검증합니다.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyLarge,
        )
        ImportDropZone(
            enabled = !busy,
            label = ".yeonsik 파일을 여기에 놓으세요",
            description = "파일을 놓으면 자동 검증을 시작합니다.",
            modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp),
            onFiles = onDropBundles,
        )
        CollectorButton(
            label = "파일 선택",
            onClick = onChooseBundles,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            contentDescription = ".yeonsik 파일 선택. 선택 즉시 가져오기와 검증을 시작합니다.",
        )
        error?.let { ValidationMessage(it, CollectorStatusKind.ERROR) }
    }
}

@Composable
fun ReviewHeader(
    state: DesktopUiState,
    title: String,
    developerInfoVisible: Boolean,
    onDeveloperInfoVisibleChanged: (Boolean) -> Unit,
    onNextReviewItem: () -> Unit = {},
    hasReviewItems: Boolean = false,
    compact: Boolean = false,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            StatusBadge(overallStatusKind(state), overallStatusLabel(state, overallStatusKind(state)))
            androidx.compose.foundation.layout.Box {
                androidx.compose.material3.TextButton({ menuOpen = true }) { Text("더보기") }
                androidx.compose.material3.DropdownMenu(menuOpen, { menuOpen = false }) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text(if (developerInfoVisible) "개발자 정보 닫기" else "개발자 정보") },
                        onClick = { menuOpen = false; onDeveloperInfoVisibleChanged(!developerInfoVisible) })
                }
            }
        }
        if (!compact) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val conflicts = state.envelope?.let { LinkedProductReview.facts(it).count { fact -> fact.status == ProductFactStatus.CONFLICT } } ?: 0
            Text("충돌 $conflicts · 입력 오류 ${state.reviewFieldErrors.size} · 미적용 ${state.reviewDrafts.size}",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            CollectorButton("다음 확인 항목", onNextReviewItem, enabled = hasReviewItems && !state.busy, emphasized = false)
        }
    }
}

internal fun reviewSummaryFacts(envelope: YeonsikOcrEnvelope, rows: List<ReviewRow>): List<Pair<String, String>> = buildList {
    if (envelope.productCandidates.isNotEmpty() || envelope.nutrition.isNotEmpty()) {
        envelope.productCandidates.firstOrNull()?.let {
            add("상품" to (it.productName + if (envelope.productCandidates.size > 1) " 외 ${envelope.productCandidates.size - 1}개" else ""))
            add("브랜드" to (it.brand ?: "미확인"))
        }
        envelope.nutrition.filterIsInstance<IngestionNutrition.ProductLabel>().firstOrNull()?.let {
            add("영양 기준" to "${it.draft.basisAmount ?: "미확인"} ${it.draft.basisUnit}")
        }
    }
    if (envelope.receipt != null || envelope.purchaseRecords.isNotEmpty() || envelope.priceObservations.isNotEmpty()) {
        add("판매처" to (envelope.receipt?.merchant?.name ?: envelope.purchaseRecords.firstOrNull()?.seller ?: envelope.merchantCandidate?.name ?: "미확인"))
        rows.firstOrNull { it.item in setOf("구매일", "주문일·시각", "결제일·시각") }?.let { add("날짜" to reviewTimestampText(it.value)) }
        rows.firstOrNull { it.item in setOf("최종 결제금액", "총 주문금액", "실제 결제금액") }?.let { add("금액" to it.value) }
    }
    if (isEmpty()) envelope.merchantCandidate?.let { add("상점" to it.name) }
}

@Composable
fun SourceSummary(state: DesktopUiState, rows: List<ReviewRow>) {
    val envelope = state.envelope ?: return
    Text(reviewSummaryFacts(envelope, rows).joinToString(" · ") { "${it.first}: ${it.second}" },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SummaryFact(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(0.38f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Text(value, Modifier.weight(0.62f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun ReceiptSection(rows: List<ReviewRow>) {
    val merchantRows = rows.filter { it.section == "판매처" || it.section == "판매처 후보" }
    val documentRows = rows.filter { it.section == "문서" || it.section == "금액" }
    val lineSections = setOf("상품", "서비스", "할인", "수수료", "세금", "팁", "환불", "반올림", "기타")
    val lineRows = rows.filter { it.section in lineSections }
    if (merchantRows.isEmpty() && documentRows.isEmpty() && lineRows.isEmpty()) return
    CollectorSection("영수증", "판매처·문서·항목·금액을 원본과 대조합니다.") {
        if (merchantRows.isNotEmpty()) ReviewRowGroup("판매처", merchantRows)
        if (documentRows.isNotEmpty()) ReviewRowGroup("문서 및 금액", documentRows)
        if (lineRows.isNotEmpty()) ReviewRowGroup("라인 항목", lineRows)
    }
}

@Composable
fun NutritionSection(rows: List<ReviewRow>) {
    val nutritionRows = rows.filter { it.section == "영양" || it.section == "섭취" }
    if (nutritionRows.isEmpty()) return
    CollectorSection("영양", "제품·메뉴의 영양 값과 섭취 정보를 검토합니다.") {
        ReviewRowGroup("영양 정보", nutritionRows)
    }
}

@Composable
private fun PurchaseAndGenericSections(rows: List<ReviewRow>) {
    val purchaseRows = rows.filter { it.section.startsWith("구매") }
    val productRows = rows.filter { it.section == "상품 후보" || it.section == "가격 관측" }
    if (purchaseRows.isNotEmpty()) {
        CollectorSection("구매", "플랫폼·판매자·주문·결제·상품을 확인합니다.") {
            ReviewRowGroup("구매 정보", purchaseRows)
        }
    }
    if (productRows.isNotEmpty()) {
        CollectorSection("상품 및 가격 관측", "상품 후보와 관측 가격을 확인합니다.") {
            ReviewRowGroup("상품 정보", productRows)
        }
    }
}

@Composable
private fun ReviewRowGroup(title: String, rows: List<ReviewRow>) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CollectorTokens.panelShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(CollectorTokens.space3), verticalArrangement = Arrangement.spacedBy(CollectorTokens.space2)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            rows.forEach { row -> HumanReviewRow(row) }
        }
    }
}

@Composable
private fun HumanReviewRow(row: ReviewRow) {
    val selectSource = LocalDesktopSourceSelection.current
    var detailsVisible by rememberSaveable(row.id) { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CollectorTokens.space1),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space3), verticalAlignment = Alignment.Top) {
            Text(row.item, modifier = Modifier.weight(0.34f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Column(Modifier.weight(0.66f), verticalArrangement = Arrangement.spacedBy(CollectorTokens.space1)) {
                Text(reviewTimestampText(row.value), style = MaterialTheme.typography.bodyMedium)
                row.confidence?.let { Text("인식 신뢰도: $it", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                if (row.evidence.isNotEmpty()) {
                    Text(
                        "근거: ${row.evidence.joinToString { it.kind.label }}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (row.destinations.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space1),
                    ) {
                        row.destinations.forEach { DestinationStatus(it) }
                    }
                }
            }
        }
        CollectorButton("원본 대조", { selectSource(row.evidence.flatMap { it.sourceIds }, "${row.item} · 현재 값: ${row.value}") }, emphasized = false)
        if (row.details.isNotEmpty()) {
            CollectorButton(
                label = if (detailsVisible) "상세 접기" else "상세 보기",
                onClick = { detailsVisible = !detailsVisible },
                emphasized = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (detailsVisible) {
            row.details.forEach { detail ->
                SummaryFact(detail.item, detail.value)
            }
        }
    }
}

@Composable
fun DestinationStatus(badge: ReviewDestinationBadge) {
    val destination = badge.destination.fullLabel
    val accent = destinationAccent(destination, MaterialTheme.colorScheme)
    val icon = when (destination) {
        "PriceTrace" -> "PT"
        "CashOS" -> "CO"
        else -> "FT"
    }
    val status = reviewDestinationLabel(badge)
    Surface(
        modifier = Modifier.semantics {
            contentDescription = "$destination, $status${badge.reason?.let { ", 이유: $it" }.orEmpty()}"
        },
        shape = CollectorTokens.controlShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, accent),
    ) {
        Row(Modifier.padding(horizontal = CollectorTokens.space2, vertical = CollectorTokens.space1), horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space1)) {
            Text(icon, modifier = Modifier.clearAndSetSemantics { }, fontWeight = FontWeight.Bold, color = accent)
            Text("$destination · $status", style = MaterialTheme.typography.labelMedium)
        }
    }
}

internal data class CanonicalReviewFieldGroups(
    val visibleFields: List<CanonicalEditableField>,
    val emptyOptionalFields: List<CanonicalEditableField>,
)

internal fun canonicalReviewFieldGroups(envelope: YeonsikOcrEnvelope): CanonicalReviewFieldGroups {
    val displayFields = LinkedProductReview.displayFields(envelope).map { field ->
        val productIndex = envelope.productCandidates.indexOfFirst {
            field.path == "product_candidates[${it.clientKey}].product_name"
        }
        val labels = envelope.nutrition.filterIsInstance<IngestionNutrition.ProductLabel>()
        val labelIndex = labels.indexOfFirst { field.path == "nutrition[${it.clientKey}].product_name" }
        when {
            productIndex >= 0 -> field.copy(label = if (envelope.productCandidates.size == 1) "상품명" else "상품 ${productIndex + 1} · 상품명")
            labelIndex >= 0 -> field.copy(label = if (labels.size == 1) "라벨 상품명" else "영양 라벨 ${labelIndex + 1} · 상품명")
            else -> reviewerField(field, envelope)
        }
    }
    return CanonicalReviewFieldGroups(
        visibleFields = displayFields.filter { !it.nullable || !it.value.isNullOrBlank() },
        emptyOptionalFields = displayFields.filter { it.nullable && it.value.isNullOrBlank() },
    )
}

@Composable
private fun ProductFactConflict(
    fact: ProductFactReview,
    busy: Boolean,
    onEdit: ((CanonicalReviewController) -> Boolean) -> Unit,
) {
    var selection by rememberSaveable(fact.productClientKey, fact.field, fact.sources) { mutableStateOf<String?>(null) }
    var value by rememberSaveable(fact.productClientKey, fact.field, fact.sources) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CollectorTokens.space2)) {
        Text("${fact.field.label} 확인 필요 · 서로 다른 값이 있습니다", color = MaterialTheme.colorScheme.error)
        Column(Modifier.selectableGroup()) {
            fact.sources.forEach { source ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selection == source.path, enabled = !busy, role = Role.RadioButton,
                        onClick = { selection = source.path; value = source.value.orEmpty() }),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selection == source.path, onClick = null, enabled = !busy)
                    Text("${source.label} · ${source.value ?: "미확인"}")
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .selectable(selection == "manual", enabled = !busy, role = Role.RadioButton, onClick = { selection = "manual" }),
                verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selection == "manual", onClick = null, enabled = !busy)
                Text("직접 수정")
            }
        }
        if (selection == "manual") OutlinedTextField(value, { value = it }, label = { Text(fact.field.label) }, enabled = !busy)
        CollectorButton("${fact.field.label} 확정", { onEdit { it.resolveLinkedProductFact(fact.productClientKey, fact.field, value.takeIf(String::isNotBlank)) } },
            enabled = !busy && selection != null && (fact.field != ProductFactField.NAME || value.isNotBlank()))
    }
}

@Composable
private fun EditableCanonicalSection(
    envelope: YeonsikOcrEnvelope,
    edits: List<com.pricetrace.receiptscanner.review.CanonicalReviewEdit>,
    fieldErrors: Map<String, String>,
    busy: Boolean,
    onEdit: ((CanonicalReviewController) -> Boolean) -> Unit,
) {
    val groups = remember(envelope) { canonicalReviewFieldGroups(envelope) }
    val drafts = LocalReviewDraftActions.current?.values.orEmpty()
    var showEmptyOptionalFields by rememberSaveable { mutableStateOf(false) }
    val urgentOptional = if (showEmptyOptionalFields) emptyList() else
        groups.emptyOptionalFields.filter { it.path in fieldErrors || it.path in drafts }
    val fields = (groups.visibleFields + urgentOptional).sortedBy { reviewFieldPriority(it, emptySet(), emptySet()) }
    val emptyOptional = groups.emptyOptionalFields - urgentOptional.toSet()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LinkedProductReview.facts(envelope).filter { it.status == ProductFactStatus.CONFLICT }.forEach { fact ->
            key(fact.productClientKey, fact.field) {
                ReviewTarget("conflict:${fact.productClientKey}:${fact.field}") { ProductFactConflict(fact, busy, onEdit) }
            }
        }
        CategorizedReviewFields(fields.filterNot { ".option_items[" in it.path }, fieldErrors.keys,
            itemOptions = { linePath -> PurchaseOptionEditor(envelope, edits, fieldErrors, busy,
                embeddedLinePath = linePath, onEdit = onEdit) }) { field ->
                AccessibleField(field, CanonicalFieldRegistry.isModified(field, edits),
                    edits.firstOrNull { it.fieldPath == field.path }?.previousValue, fieldErrors[field.path], busy,
                    onApply = { value -> onEdit { it.updateField(field.path, value) } })
        }
        if (emptyOptional.isNotEmpty()) {
            CollectorButton(if (showEmptyOptionalFields) "빈 선택 항목 접기" else "비어 있는 선택 항목 ${emptyOptional.size}개 보기",
                { showEmptyOptionalFields = !showEmptyOptionalFields }, enabled = !busy, emphasized = false)
            if (showEmptyOptionalFields) CategorizedReviewFields(emptyOptional.filterNot { ".option_items[" in it.path }, fieldErrors.keys) { field ->
                    AccessibleField(field, CanonicalFieldRegistry.isModified(field, edits),
                        edits.firstOrNull { it.fieldPath == field.path }?.previousValue, fieldErrors[field.path], busy,
                        onApply = { value -> onEdit { it.updateField(field.path, value) } })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CollectorButton("실행 취소", { onEdit { it.undo() } }, enabled = !busy && edits.isNotEmpty() && drafts.isEmpty(), emphasized = false)
            CollectorButton("다시 실행", { onEdit { it.redo() } }, enabled = !busy && drafts.isEmpty(), emphasized = false)
        }
    }
}

@Composable
internal fun PurchaseOptionEditor(
    envelope: YeonsikOcrEnvelope,
    edits: List<com.pricetrace.receiptscanner.review.CanonicalReviewEdit>,
    fieldErrors: Map<String, String>,
    busy: Boolean,
    embeddedLinePath: String? = null,
    onEdit: ((CanonicalReviewController) -> Boolean) -> Unit,
) {
    val fields = CanonicalFieldRegistry.fields(envelope)
    envelope.purchaseRecords.forEach { record ->
        record.lineItems.forEachIndexed { lineIndex, line ->
            val lineKey = line.lineKey ?: lineIndex.toString()
            val linePath = "purchase_records[${record.clientKey}].line_items[$lineKey]"
            if (embeddedLinePath != null && embeddedLinePath != linePath) return@forEachIndexed
            val path = "$linePath.option_items"
            val actions = LocalReviewDraftActions.current
            val draftPath = "$path.new_option"
            var localDescription by rememberSaveable(path) { mutableStateOf("") }
            val description = if (actions != null) actions.values[draftPath].orEmpty() else localDescription
            var optionsExpanded by rememberSaveable(path) { mutableStateOf(false) }
            val needsAttention = actions?.values.orEmpty().keys.any { it.startsWith(path) } ||
                fieldErrors.keys.any { it.startsWith(path) } ||
                LocalReviewNavigation.current?.requestedPath?.startsWith(path) == true
            val showOptions = embeddedLinePath == null || optionsExpanded || line.optionItems.isNotEmpty() || needsAttention
            val optionContent: @Composable ColumnScope.() -> Unit = {
                if (edits.any { it.fieldPath == path }) Text("검수자가 옵션 목록을 수정했습니다.", style = MaterialTheme.typography.bodySmall)
                ReviewTarget(draftPath) {
                    OutlinedTextField(
                        value = description,
                        onValueChange = { if (actions != null) actions.change(draftPath, it) else localDescription = it },
                        label = { Text("새 옵션 설명") },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    CollectorButton("옵션 추가", onClick = {
                        val mutation: (CanonicalReviewController) -> Boolean = { it.mutatePurchaseOptions(record.clientKey, lineKey, PurchaseOptionListMutation.Add(description)) }
                        if (actions != null) actions.apply(draftPath, mutation) else { onEdit(mutation); localDescription = "" }
                    }, enabled = !busy && description.isNotBlank() && line.optionText == null, emphasized = false)
                    if (description.isNotEmpty()) CollectorButton("옵션 입력 취소", {
                        localDescription = ""; actions?.discard?.invoke(draftPath)
                    }, enabled = !busy, emphasized = false)
                }
                if (line.optionText != null) Text("기존 옵션 텍스트를 지운 뒤 구조화 옵션을 추가할 수 있습니다.")
                fieldErrors[path]?.let { ValidationMessage(it, CollectorStatusKind.ERROR) }
                line.optionItems.forEachIndexed { index, option ->
                    val prefix = "$path[${option.optionKey}]"
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("옵션 ${index + 1}", fontWeight = FontWeight.SemiBold)
                        ReviewFieldGrid(fields.filter { it.path.startsWith("$prefix.") }) { field ->
                            AccessibleField(field, CanonicalFieldRegistry.isModified(field, edits),
                                edits.firstOrNull { it.fieldPath == field.path }?.previousValue, fieldErrors[field.path], busy,
                                onApply = { value -> onEdit { it.updateField(field.path, value) } })
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            fun reorder(target: Int) {
                                val keys = line.optionItems.map { it.optionKey }.toMutableList()
                                keys.add(target, keys.removeAt(index))
                                onEdit { it.mutatePurchaseOptions(record.clientKey, lineKey, PurchaseOptionListMutation.Reorder(keys)) }
                            }
                            CollectorButton("위로", onClick = { reorder(index - 1) }, enabled = !busy && index > 0, emphasized = false)
                            CollectorButton("아래로", onClick = { reorder(index + 1) }, enabled = !busy && index < line.optionItems.lastIndex, emphasized = false)
                            CollectorButton("옵션 삭제", onClick = {
                                onEdit { it.mutatePurchaseOptions(record.clientKey, lineKey, PurchaseOptionListMutation.Delete(option.optionKey)) }
                            }, enabled = !busy && actions?.values.orEmpty().keys.none { it.startsWith("$prefix.") }, emphasized = false)
                        }
                    }
                }
            }
            if (embeddedLinePath == null) CollectorSection("${line.description} · 구매 옵션",
                "수량·금액이 원본에 없으면 비워 두세요. 실제 0원은 0을 입력하세요.", content = optionContent)
            else {
                if (line.optionItems.isNotEmpty() || needsAttention) Text("구매 옵션", style = MaterialTheme.typography.labelLarge)
                else TextButton({ optionsExpanded = !optionsExpanded }, enabled = !busy) {
                    Text(if (optionsExpanded) "구매 옵션 접기" else "구매 옵션 추가")
                }
                if (showOptions) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("수량·금액이 원본에 없으면 비워 두세요. 실제 0원은 0을 입력하세요.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    optionContent()
                }
            }
        }
    }
}

internal fun canonicalFieldContentDescription(
    field: CanonicalEditableField,
    modified: Boolean,
    error: String?,
): String = buildString {
    append(field.label)
    append(if (field.nullable) ", 선택 항목" else ", 필수 항목")
    if (modified) append(", 수정됨")
    error?.let { append(", 오류: $it") }
}

/** Common field semantics: permanent label, requirement, error text, and change status. */
@Composable
fun AccessibleField(
    field: CanonicalEditableField,
    modified: Boolean,
    initialValue: String?,
    error: String?,
    busy: Boolean,
    onApply: (String?) -> Unit,
) {
    val sourceValue = LocalDesktopSourceValue.current
    val actions = LocalReviewDraftActions.current
    if (actions != null) {
        CompactDraftField(field, modified, initialValue, error, busy, actions)
        return
    }
    var localDraft by rememberSaveable(field.path, field.value) { mutableStateOf(field.value.orEmpty()) }
    val draft = localDraft
    val pending = draft != field.value.orEmpty()
    fun applyValue(value: String?) {
        onApply(value)
    }
    ReviewTarget(field.path) {
        Column(Modifier.fillMaxWidth().semantics {
            contentDescription = canonicalFieldContentDescription(field, modified, error)
        }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(field.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Text(if (pending) "미적용" else if (modified) "수정됨" else if (field.nullable) "선택" else "필수",
                    color = if (pending) OcrSemanticTokens.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium)
            }
            if (modified) Text("최초 값: ${initialValue ?: "없음"}", style = MaterialTheme.typography.bodySmall)
            if (field.type == CanonicalFieldType.ENUM) {
                EnumAccessibleField(field, error, busy, ::applyValue)
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = {
                            localDraft = it
                            sourceValue("${field.label} · 미적용 값: $it")
                        },
                        modifier = Modifier.weight(1f).collectorFocusOutline().onFocusChanged {
                            if (it.isFocused) sourceValue("${field.label} · 현재 편집값: $draft")
                        },
                        enabled = !busy, label = { Text(field.label) }, singleLine = true,
                        isError = error != null,
                    )
                    CollectorButton("적용", { applyValue(draft.takeIf(String::isNotBlank)) },
                        enabled = !busy && (pending || error != null) && (field.nullable || draft.isNotBlank()),
                        emphasized = pending, contentDescription = "${field.label} 값 적용")
                    if (pending) CollectorButton("입력 취소", {
                        localDraft = field.value.orEmpty()
                        if (error != null) applyValue(field.value)
                    }, enabled = !busy, emphasized = false, contentDescription = "${field.label} 입력 취소")
                }
                if (field.nullable && !pending && !field.value.isNullOrEmpty()) {
                    CollectorButton("값 지우기", { localDraft = ""; applyValue(null) },
                        enabled = !busy, emphasized = false, contentDescription = "${field.label} 값 지우기")
                }
            }
            error?.let { Text("수정 방법: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun EnumAccessibleField(
    field: CanonicalEditableField,
    error: String?,
    busy: Boolean,
    onApply: (String?) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).semantics {
            contentDescription = "${field.label} 선택"
        },
        horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space2),
    ) {
        if (field.nullable) {
            EnumOption(field.label, "없음", selected = field.value == null, enabled = !busy) { onApply(null) }
        }
        field.enumValues.forEach { option ->
            EnumOption(field.label, option, selected = field.value == option, enabled = !busy) { onApply(option) }
        }
    }
    error?.let { Text("수정 방법: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun EnumOption(
    fieldLabel: String,
    value: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = CollectorTokens.compactControlHeight)
            .collectorFocusOutline()
            .semantics {
                role = Role.RadioButton
                this.selected = selected
                contentDescription = "$fieldLabel: $value${if (selected) ", 선택됨" else ""}"
            },
        shape = CollectorTokens.controlShape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
    ) {
        Text(value, Modifier.padding(horizontal = CollectorTokens.space3, vertical = CollectorTokens.space2), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun DestinationSection(
    state: DesktopUiState,
    destinations: List<ReviewDestinationBadge>,
    selectedProjections: Set<IngestionProjection>,
    busy: Boolean,
    onProjectionSelected: (IngestionProjection) -> Unit,
) {
    CollectorSection("보낼 곳 · 보낼 내용", "대상 이름과 상태를 확인하고 전송할 항목을 선택합니다.") {
        if (destinations.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space2)) {
                destinations.forEach { DestinationStatus(it) }
            }
        }
        val projections = deliveryStates(state)
        val groups = projections.groupBy { it.projection.destination() }
        val completed = groups.values.count { group -> group.all { it.status == ProjectionStatus.UPLOADED } }
        Text("전송 완료 $completed/${groups.size}곳", style = MaterialTheme.typography.bodyMedium)
        if (projections.isEmpty()) {
            Text("활성 전송 대상이 없습니다.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        } else {
            groups.forEach { (destination, group) ->
                val keys = group.map { it.projection }.toSet()
                val pendingKeys = group.filter { it.status != ProjectionStatus.UPLOADED }.map { it.projection }.toSet()
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = CollectorTokens.panelShape,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = CollectorTokens.compactControlHeight).padding(horizontal = CollectorTokens.space2),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space2),
                    ) {
                        Checkbox(
                            checked = pendingKeys.isEmpty() || pendingKeys.all { it in selectedProjections },
                            onCheckedChange = { checked -> pendingKeys.filter { (it in selectedProjections) != checked }.forEach(onProjectionSelected) },
                            enabled = !busy && pendingKeys.isNotEmpty(),
                            modifier = Modifier.collectorFocusOutline(),
                        )
                        Column(Modifier.weight(1f)) {
                            Text("${destination.label} · ${destination.contentLabel(keys)}", style = MaterialTheme.typography.labelLarge)
                            Text(
                                deliveryProgressLabel(group.map { it.status }),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            group.mapNotNull { it.lastError }.distinct().forEach { ValidationMessage(it, CollectorStatusKind.ERROR, compact = true) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ConfirmAndSubmitSection(
    state: DesktopUiState,
    busy: Boolean,
    canVerify: Boolean,
    canSubmit: Boolean,
    confirmationBlocker: String?,
    verificationBasis: VerificationBasis,
    selectedProjections: Set<IngestionProjection>,
    submitConfirmationOpen: Boolean,
    onVerificationBasisSelected: (VerificationBasis) -> Unit,
    onVerify: () -> Unit,
    onOpenSubmitConfirmation: () -> Unit,
    onDismissSubmitConfirmation: () -> Unit,
    onConfirmSubmit: (ManufacturerProductPublicationDraft?) -> Unit,
    onRetryArchive: () -> Unit,
    onRetryRevision: () -> Unit,
    compact: Boolean = false,
    canPublishManufacturer: Boolean = false,
) {
    val verified = state.session?.let { it.verifiedCanonicalFingerprint == it.canonicalFingerprint } == true
    val verificationRecorded = state.bundleMetadata?.verificationEventRecorded != false
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        confirmationBlocker?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (!busy && state.bundleMetadata != null && state.bundleMetadata.archiveStatus != DesktopEvidenceArchiveStatus.ARCHIVED) {
            CollectorButton("원본 보관 다시 시도", onRetryArchive, modifier = Modifier.fillMaxWidth())
        } else if (!busy && (state.bundleMetadata?.pendingRevision != null ||
                state.bundleMetadata?.revisionArchiveStatus == DesktopCanonicalRevisionArchiveStatus.FAILED)) {
            CollectorButton("수정본 보관 다시 시도", onRetryRevision, modifier = Modifier.fillMaxWidth())
        }
        if (state.bundleMetadata == null && compact) {
            var basisMenu by remember { mutableStateOf(false) }
            androidx.compose.foundation.layout.Box {
                androidx.compose.material3.TextButton({ basisMenu = true }, enabled = !busy && !verified) {
                    Text("검수 기준: ${DesktopUiLabels.verificationBasis(verificationBasis)}${if (verified) "" else " · 변경"}", style = MaterialTheme.typography.labelSmall)
                }
                androidx.compose.material3.DropdownMenu(basisMenu, { basisMenu = false }) {
                    VerificationBasis.entries.forEach { basis ->
                        androidx.compose.material3.DropdownMenuItem(text = { Text(DesktopUiLabels.verificationBasis(basis)) },
                            onClick = { onVerificationBasisSelected(basis); basisMenu = false })
                    }
                }
            }
        } else if (state.bundleMetadata == null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space2)) {
                VerificationBasis.entries.forEach { basis ->
                    CollectorButton(
                        label = DesktopUiLabels.verificationBasis(basis),
                        onClick = { onVerificationBasisSelected(basis) },
                        enabled = !busy,
                        emphasized = basis == verificationBasis,
                        modifier = Modifier.weight(1f).semantics { selected = basis == verificationBasis },
                    )
                }
            }
        } else {
            Text("검수 기준: 원본 자료와 대조", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CollectorButton(
                label = when {
                    verified && !verificationRecorded -> "검수 기록 다시 저장"
                    verified -> "검수 확정 완료"
                    else -> "검수 완료 · 확정하기"
                },
                onClick = onVerify,
                enabled = canVerify && (!verified || !verificationRecorded),
                modifier = Modifier.weight(1f),
                emphasized = !verified || !verificationRecorded,
                contentDescription = if (verified && verificationRecorded) "검수 확정 완료" else "검수 완료 · 확정하기. 원본과 값을 확인했음을 기록합니다. 아직 전송하지 않습니다.",
            )
            CollectorButton(
                label = when {
                    !canSubmit && canPublishManufacturer -> "상품 공개 설정"
                    deliveryStates(state).let { it.isNotEmpty() && it.all { p -> p.status == ProjectionStatus.UPLOADED } } -> "전송 완료"
                    state.session?.projections?.any { it.projection in selectedProjections && it.status == ProjectionStatus.FAILED } == true -> "선택한 실패 항목 다시 보내기"
                    else -> "선택한 곳에 보내기"
                },
                onClick = onOpenSubmitConfirmation,
                enabled = canSubmit || canPublishManufacturer,
                emphasized = verified && verificationRecorded,
                modifier = Modifier.weight(1f),
                contentDescription = "미전송 대상 ${pendingDeliveryProjections(state, selectedProjections).map { it.destination() }.distinct().size}곳. 전송 확인을 엽니다.",
            )
        }
        if (submitConfirmationOpen) {
            androidx.compose.ui.window.Dialog(onDismissRequest = onDismissSubmitConfirmation) {
                val products = state.envelope?.productCandidates.orEmpty().filter { it.candidateType == "retail_product" }
                var publicMode by remember { mutableStateOf(false) }
                var productKey by remember { mutableStateOf(products.firstOrNull()?.clientKey) }
                var selectingProduct by remember { mutableStateOf(false) }
                val product = products.firstOrNull { it.clientKey == productKey }
                var draft by remember(product) { mutableStateOf(product?.let { ManufacturerProductPublicationDraft.from(it) }) }
                var reviewed by remember(product) { mutableStateOf(false) }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = CollectorTokens.panelShape,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                ) {
                    Column(Modifier.heightIn(max = 610.dp).padding(CollectorTokens.space3), verticalArrangement = Arrangement.spacedBy(CollectorTokens.space2)) {
                        Text("전송 확인", style = MaterialTheme.typography.titleMedium)
                        Column(
                            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(CollectorTokens.space2),
                        ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space2)) {
                            CollectorButton("개인 공개", { publicMode = false; reviewed = false }, emphasized = !publicMode,
                                modifier = Modifier.weight(1f).semantics { selected = !publicMode })
                            CollectorButton("바로 공개", { publicMode = true }, enabled = canPublishManufacturer,
                                emphasized = publicMode, modifier = Modifier.weight(1f).semantics { selected = publicMode })
                        }
                        Text(
                            if (publicMode) "선택한 상품 한 개의 제조사 정보가 PriceTrace 공용 검색에 표시됩니다. 구매 기록은 선택한 개인 계정으로 보냅니다."
                            else "선택한 곳에 검수된 자료를 보냅니다. 필요한 선행 작업은 기존 처리 순서를 따르며, 이미 성공한 대상은 다시 보내지 않습니다.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (publicMode && canPublishManufacturer) {
                            if (products.size > 1) {
                                androidx.compose.foundation.layout.Box {
                                    TextButton({ selectingProduct = true }) { Text(product?.productName ?: "공개할 상품 선택") }
                                    androidx.compose.material3.DropdownMenu(selectingProduct, { selectingProduct = false }) {
                                        products.forEach { candidate ->
                                            androidx.compose.material3.DropdownMenuItem(
                                                text = { Text(candidate.productName) },
                                                onClick = { productKey = candidate.clientKey; selectingProduct = false },
                                            )
                                        }
                                    }
                                }
                            }
                            draft?.let {
                                ManufacturerPublicationFields(it, { value -> draft = value; reviewed = false }, reviewed, { reviewed = it })
                            }
                        }
                        pendingDeliveryProjections(state, selectedProjections).groupBy { it.destination() }.forEach { (destination, projections) ->
                            Text("${destination.label} · ${destination.contentLabel(projections.toSet())}", style = MaterialTheme.typography.labelLarge)
                        }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space2)) {
                            CollectorButton("전송 취소", onDismissSubmitConfirmation, emphasized = false, modifier = Modifier.weight(1f))
                            val canConfirm = if (publicMode) canPublishManufacturer && reviewed && draft != null && draft?.validationMessage() == null
                                else canSubmit
                            CollectorButton("전송 확인", { onConfirmSubmit(draft.takeIf { publicMode }) },
                                enabled = canConfirm, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineRecoveryAction(
    title: String,
    message: String,
    buttonLabel: String,
    busy: Boolean,
    onAction: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CollectorTokens.panelShape,
        color = MaterialTheme.colorScheme.errorContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
    ) {
        Column(Modifier.padding(CollectorTokens.space3), verticalArrangement = Arrangement.spacedBy(CollectorTokens.space2)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(message, style = MaterialTheme.typography.bodyMedium)
            Text("수정 방법: 연결 상태를 확인한 뒤 다시 시도하세요.", style = MaterialTheme.typography.bodySmall)
            CollectorButton(buttonLabel, onAction, enabled = !busy, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun ValidationMessage(
    message: String,
    kind: CollectorStatusKind,
    compact: Boolean = false,
    recoveryHint: String? = suggestedRecovery(message),
) {
    val colors = MaterialTheme.colorScheme
    val displayMessage = DesktopUiLabels.ingestionError(message)
    val (container, content, border) = when (kind) {
        CollectorStatusKind.ERROR -> Triple(colors.errorContainer, colors.onErrorContainer, colors.error)
        CollectorStatusKind.REVIEW -> Triple(colors.tertiaryContainer, colors.onTertiaryContainer, colors.tertiary)
        CollectorStatusKind.PROCESSING -> Triple(colors.primaryContainer, colors.onPrimaryContainer, colors.primary)
        CollectorStatusKind.COMPLETE -> Triple(colors.secondaryContainer, colors.onSecondaryContainer, colors.secondary)
        CollectorStatusKind.NEUTRAL -> Triple(colors.surfaceVariant, colors.onSurfaceVariant, colors.outline)
    }
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "${kind.label}: $displayMessage${recoveryHint?.let { ". 수정 방법: $it" }.orEmpty()}" },
        shape = CollectorTokens.panelShape,
        color = container,
        contentColor = content,
        border = BorderStroke(1.dp, border),
    ) {
        Row(Modifier.padding(CollectorTokens.space2), horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space2), verticalAlignment = Alignment.Top) {
            Text(kind.icon, fontWeight = FontWeight.Bold)
            Column(verticalArrangement = Arrangement.spacedBy(CollectorTokens.space1)) {
                Text(kind.label, style = MaterialTheme.typography.labelLarge)
                Text(displayMessage, style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium)
                recoveryHint?.let { Text("수정 방법: $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun DeveloperInfoPanel(
    state: DesktopUiState,
    onImportJson: () -> Unit,
    onClose: () -> Unit,
) {
    CollectorSection(
        "개발자 정보",
        "이 영역은 기본 검토 UI에서 숨겨집니다. canonical·manifest·validation·projection 상태를 읽기 전용으로 보여줍니다.",
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CollectorTokens.space2)) {
            CollectorButton("외부 JSON 열기", onImportJson, emphasized = false, modifier = Modifier.weight(1f))
            CollectorButton("개발자 정보 닫기", onClose, emphasized = false, modifier = Modifier.weight(1f))
        }
        DeveloperValue("Canonical JSON", state.canonicalJson.ifBlank { "없음" })
        DeveloperValue("Manifest JSON", state.bundleMetadata?.manifestJson ?: "번들 manifest 없음")
        DeveloperValue(
            "Validation",
            listOfNotNull(
                state.schema?.let { "schema=$it" },
                state.session?.reviewStatus?.let { "review=${DesktopUiLabels.ingestionReviewStatus(it)}" },
                state.bundleValidationStatus?.let { "bundle=${DesktopUiLabels.bundleValidationStatus(it)}" },
                state.bundleMetadata?.archiveStatus?.let { "archive=${DesktopUiLabels.evidenceArchiveStatus(it)}" },
            ).joinToString("\n").ifBlank { "없음" },
        )
        DeveloperValue(
            "Projection",
            state.session?.projections?.joinToString("\n") {
                "${it.projection.wireValue}: ${it.status.wireValue}, attempts=${it.attemptCount}, remoteId=${it.remoteId ?: "—"}${it.lastError?.let { error -> ", error=$error" }.orEmpty()}"
            } ?: "없음",
        )
    }
}

@Composable
private fun DeveloperValue(label: String, value: String) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CollectorTokens.controlShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        SelectionContainer {
            Text(
                value,
                modifier = Modifier.padding(CollectorTokens.space2).horizontalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun reviewTitle(state: DesktopUiState, rows: List<ReviewRow>): String =
    state.envelope?.receipt?.merchant?.name
        ?: state.envelope?.merchantCandidate?.name
        ?: state.envelope?.purchaseRecords?.firstOrNull()?.seller
        ?: state.envelope?.productCandidates?.firstOrNull()?.productName
        ?: rows.firstOrNull()?.value
        ?: "검토 항목"

private fun deliveryStates(state: DesktopUiState) = state.session?.projections.orEmpty().filter {
    it.projection in state.envelope?.let(CanonicalProjectionPlanner::deliveryProjections).orEmpty()
}

private fun overallStatusKind(state: DesktopUiState): CollectorStatusKind = when {
    state.error != null || state.draftSaveError != null -> CollectorStatusKind.ERROR
    state.busy -> CollectorStatusKind.PROCESSING
    state.reviewDrafts.isNotEmpty() -> CollectorStatusKind.REVIEW
    deliveryStates(state).isNotEmpty() && deliveryStates(state).all { it.status == ProjectionStatus.UPLOADED } -> CollectorStatusKind.COMPLETE
    else -> CollectorStatusKind.REVIEW
}

private fun overallStatusLabel(state: DesktopUiState, kind: CollectorStatusKind): String = when (kind) {
    CollectorStatusKind.COMPLETE -> "모든 활성 대상 전송 완료"
    CollectorStatusKind.ERROR -> "오류"
    CollectorStatusKind.PROCESSING -> "처리 중"
    CollectorStatusKind.REVIEW -> if (state.reviewDrafts.isNotEmpty()) "변경사항 검수 필요" else if (state.session != null && state.session.verifiedCanonicalFingerprint == state.session.canonicalFingerprint) "검수 확정 · 전송 조건 확인" else "검수 필요"
    CollectorStatusKind.NEUTRAL -> "대기"
}

private fun suggestedRecovery(message: String): String = when {
    message == "pricetrace_product_identity_missing" ->
        "PriceTrace 상품 검수 결과를 확인하세요. 영양 기록은 저장된 상태이며, 상품 ID가 확정된 뒤 연결을 진행할 수 있습니다."
    message == "restaurant_source_identity_missing" || message == "restaurant_source_identity_insufficient" ->
        "매장 링크에서 확인한 매장 출처 namespace·코드를 구매 검수에 보완하고 수정본을 보관한 뒤 검수를 확정하세요. 주문번호는 매장 코드로 사용할 수 없습니다."
    message.startsWith("pricetrace_purchase_line_identity_metadata_missing") ->
        "PriceTrace의 매장 식별 정보를 확인한 뒤 검수를 확정하세요. 연결이 완료되면 기존 영양 기록으로 전송을 이어갑니다."
    message == "accepted_purchase_source_revision_conflict" ->
        "매장 출처 namespace·코드만 보완하세요. 구매 원본 사실을 수정해야 한다면 새 검수 작업으로 가져오세요."
    message.contains("required", ignoreCase = true) || message.contains("증거", ignoreCase = true) ->
        "원본 패널에서 필요한 원본을 첨부하고 다시 검수하세요."
    message.contains("revision", ignoreCase = true) ->
        "수정본 보관을 다시 시도한 뒤 검수하세요."
    message.contains("unsupported", ignoreCase = true) || message.contains("유효하지", ignoreCase = true) ->
        "지원되는 .yeonsik 파일인지 확인하고 해당 항목만 다시 가져오세요."
    message.contains("인증", ignoreCase = true) || message.contains("auth", ignoreCase = true) ->
        "연결 설정과 로그인 상태를 확인한 뒤 다시 시도하세요."
    else -> "메시지의 원인을 확인하고 필요한 값을 수정한 뒤 다시 시도하세요."
}
