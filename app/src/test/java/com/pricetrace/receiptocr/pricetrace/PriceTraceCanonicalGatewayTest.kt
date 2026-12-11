package com.pricetrace.receiptocr.pricetrace

import com.pricetrace.receiptscanner.domain.BusinessKind
import com.pricetrace.receiptscanner.domain.ConfidenceLevel
import com.pricetrace.receiptscanner.domain.FoodServiceRole
import com.pricetrace.receiptscanner.domain.ReceiptDocument
import com.pricetrace.receiptscanner.domain.ReceiptBenefitKind
import com.pricetrace.receiptscanner.domain.ReceiptFoodService
import com.pricetrace.receiptscanner.domain.ReceiptFulfillment
import com.pricetrace.receiptscanner.domain.ReceiptFulfillmentEvidence
import com.pricetrace.receiptscanner.domain.ReceiptFulfillmentType
import com.pricetrace.receiptscanner.domain.ReceiptIdentifier
import com.pricetrace.receiptscanner.domain.ReceiptLineType
import com.pricetrace.receiptscanner.domain.ReceiptMerchant
import com.pricetrace.receiptscanner.domain.ReceiptQuantity
import com.pricetrace.receiptscanner.domain.ReceiptSource
import com.pricetrace.receiptscanner.domain.ReceiptStatus
import com.pricetrace.receiptscanner.domain.ReceiptV2
import com.pricetrace.receiptscanner.domain.ReceiptV2LineItem
import com.pricetrace.receiptscanner.domain.ReceiptV2Payment
import com.pricetrace.receiptscanner.domain.ReceiptV2Totals
import com.pricetrace.receiptscanner.domain.RetailChannel
import com.pricetrace.receiptscanner.domain.TranscriptionStatus
import com.pricetrace.receiptscanner.ingestion.*
import com.pricetrace.receiptscanner.publisher.PriceObservationFailureKind
import com.pricetrace.receiptscanner.publisher.PriceTracePurchaseObservationV4Contract
import com.pricetrace.receiptscanner.publisher.PriceTracePurchaseObservationV4Json
import com.pricetrace.receiptscanner.publisher.PriceTracePurchaseObservationV4Payload
import com.pricetrace.receiptscanner.review.ReviewDestination
import com.pricetrace.receiptscanner.review.ReviewDestinationStatus
import com.pricetrace.receiptscanner.review.ReviewViewModel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceTraceCanonicalGatewayTest {
    @Test fun legacyAuthorityTranslationIsPtOnlyForStandaloneAndPurchase() = runTest {
        val standalone=textOnlyEnvelope()
        val candidate=standalone.productCandidates.single()
        val standaloneBefore=com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelopeCodec.encode(standalone)
        val standaloneTransport=QueueTransport(PriceObservationHttpResponse(200,"""{"observationId":"observation"}"""))
        val standaloneResult=PriceTraceCanonicalGateway(FakeStore(signedIn()),standaloneTransport).submitStandalonePriceObservations("legacy-standalone",standalone,mapOf(candidate.clientKey to "accepted-legacy-authority"))
        assertTrue(standaloneResult is PriceTraceCanonicalOutcome.Success)
        val observation=Json.parseToJsonElement(standaloneTransport.requests.single().body!!).jsonObject["p_observation"]!!.jsonObject
        assertEquals("accepted-legacy-authority",observation["product"]!!.jsonObject["product_client_key"]!!.jsonPrimitive.content)
        assertEquals(standaloneBefore,com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelopeCodec.encode(standalone))
        val purchase=com.pricetrace.receiptscanner.ingestion.YeonsikOcrV4Json.decode(java.io.File("../examples/yeonsik-ocr.v4.purchase.example.json").readText(),"revision-key")
        val purchaseBefore=com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelopeCodec.encode(purchase)
        val mapping=purchase.productCandidates.associate { it.clientKey to "accepted-${it.clientKey}" }
        assertTrue(mapping.isNotEmpty())
        val transport=QueueTransport(PriceObservationHttpResponse(200,"""{"purchaseSourceId":"source","observationCreated":false,"observationIds":[]}"""))
        PriceTraceCanonicalGateway(FakeStore(signedIn()),transport).submitPurchasePriceObservationsV4("legacy-purchase",purchase,productSubmissionKeys = mapping)
        val wire=Json.parseToJsonElement(transport.requests.single().body!!).jsonObject["p_purchase"]!!.jsonObject
        val keys=wire["items"]!!.jsonArray.mapNotNull { it.jsonObject["product"]?.jsonObject?.get("client_key")?.jsonPrimitive?.contentOrNull }
        assertTrue(keys.isNotEmpty()); assertTrue(keys.all { it in mapping.values })
        assertEquals(purchaseBefore,com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelopeCodec.encode(purchase))
    }
    @Test
    fun confirmedParsedReceiptSurvivesRestoreAndSendsVerifiedSanitizedRpcPayload() = runTest {
        val envelope = parsedReceiptEnvelope()
        val evidence = envelope.source.sourceFiles.map { LocalEvidence(it.id, it.type, true) }
        val store = InMemoryIngestionSessionStore()
        val transport = QueueTransport(PriceObservationHttpResponse(200, """{"receiptId":"receipt-1"}"""))
        val useCase = CanonicalIngestionUseCase(store, submitters = mapOf(
            IngestionProjection.PRICETRACE_RECEIPT to PriceTraceCanonicalProjectionSubmitter(
                PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
            ),
        ))
        val imported = useCase.importJson(YeonsikOcrEnvelopeCodec.encode(envelope), "reviewed-receipt", evidence = evidence)
            as CanonicalImportResult.Success
        val confirmation = useCase.confirm(imported.session.ingestionId, imported.envelope, evidence)
        assertTrue(confirmation.result.toString(), confirmation.result is IngestionStartResult.Success)
        assertEquals(TranscriptionStatus.PARSED, envelope.receipt!!.document.source.transcriptionStatus)
        assertEquals(TranscriptionStatus.USER_VERIFIED, confirmation.envelope.receipt!!.document.source.transcriptionStatus)
        val restored = useCase.strictDecode(YeonsikOcrEnvelopeCodec.encodePersisted(confirmation.envelope),
            "reviewed-receipt", preservePersistedVerification = true)
        val result = useCase.submitSelected(imported.session.ingestionId, restored, setOf(IngestionProjection.PRICETRACE_RECEIPT))
        assertEquals(ProjectionStatus.UPLOADED, result.single { it.projection == IngestionProjection.PRICETRACE_RECEIPT }.status)
        assertVerifiedSanitizedReceipt(transport.requests.single())
        useCase.retrySelected(imported.session.ingestionId, restored, setOf(IngestionProjection.PRICETRACE_RECEIPT))
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun legacyParsedReceiptRequiresDurableArtifactApprovalAndKeepsReplayKeyAndUploadedSibling() =
        assertRepairedReceiptRetry("""{"code":"22023","message":"only privacy-sanitized user_verified receipt.v2 is accepted"}""")

    @Test
    fun repairedSkuMappingFailureRequiresApprovalAndKeepsReplayKeyAndUploadedSibling() =
        assertRepairedReceiptRetry("""{"code":"23502","message":"null value in column \"product_id\" of relation \"store_products\" violates not-null constraint"}""")

    private fun assertRepairedReceiptRetry(rejection: String) = runTest {
        val envelope = parsedReceiptEnvelope().copy(review = IngestionReview(IngestionReviewStatus.READY))
        val evidence = envelope.source.sourceFiles.map { LocalEvidence(it.id, it.type, true) }
        val store = InMemoryIngestionSessionStore()
        val transport = QueueTransport(PriceObservationHttpResponse(200, """{"receiptId":"receipt-1"}"""))
        val orchestrator = IngestionOrchestrator(store, submitters = mapOf(
            IngestionProjection.PRICETRACE_RECEIPT to PriceTraceCanonicalProjectionSubmitter(
                PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
            ),
        ))
        orchestrator.start("legacy-review", "legacy-document", envelope, evidence)
        // Producer READY alone must never grant receipt approval.
        val blocked = orchestrator.submitProjection("legacy-review", IngestionProjection.PRICETRACE_RECEIPT, envelope)
        assertEquals("projection_not_reverified", blocked.lastError)
        assertTrue(transport.requests.isEmpty())
        val unapproved = requireNotNull(store.get("legacy-review"))
        store.save(unapproved.copy(projections = unapproved.projections.map {
            if (it.projection == IngestionProjection.PRICETRACE_RECEIPT) it.copy(
                lastError = rejection,
            ) else it
        }))
        orchestrator.retrySelectedProjections("legacy-review", envelope, setOf(IngestionProjection.PRICETRACE_RECEIPT))
        assertTrue(transport.requests.isEmpty())
        orchestrator.markReceiptVerified("legacy-review", envelope, evidence)
        val approved = requireNotNull(store.get("legacy-review"))
        val uploadedProduct = approved.projections.single { it.projection == IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE }
            .copy(status = ProjectionStatus.UPLOADED, remoteId = "existing-product", attemptCount = 1)
        store.save(approved.copy(projections = approved.projections.map {
            when (it.projection) {
                IngestionProjection.PRICETRACE_RECEIPT -> it.copy(status = ProjectionStatus.BLOCKED,
                    idempotencyKey = "original-receipt-key", attemptCount = 1,
                    lastError = rejection)
                IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE -> uploadedProduct
                else -> it
            }
        }))
        val result = orchestrator.retrySelectedProjections("legacy-review", envelope, setOf(IngestionProjection.PRICETRACE_RECEIPT))
            .single { it.projection == IngestionProjection.PRICETRACE_RECEIPT }
        assertEquals(ProjectionStatus.UPLOADED, result.status)
        assertEquals(2, result.attemptCount)
        assertEquals("original-receipt-key", result.idempotencyKey)
        assertEquals(uploadedProduct, store.get("legacy-review")!!.projections.single {
            it.projection == IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE
        })
        assertVerifiedSanitizedReceipt(transport.requests.single())
        assertEquals("original-receipt-key", Json.parseToJsonElement(transport.requests.single().body!!)
            .jsonObject["p_idempotency_key"]!!.jsonPrimitive.content)
        assertEquals(TranscriptionStatus.PARSED, envelope.receipt!!.document.source.transcriptionStatus)
    }

    @Test
    fun unrelatedStorageContractFailureRemainsBlocked() = runTest {
        val envelope = parsedReceiptEnvelope()
        val evidence = envelope.source.sourceFiles.map { LocalEvidence(it.id, it.type, true) }
        val store = InMemoryIngestionSessionStore()
        val transport = QueueTransport()
        val orchestrator = IngestionOrchestrator(store, submitters = mapOf(
            IngestionProjection.PRICETRACE_RECEIPT to PriceTraceCanonicalProjectionSubmitter(
                PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
            ),
        ))
        orchestrator.start("unrelated-contract", "unrelated-document", envelope, evidence)
        orchestrator.markReceiptVerified("unrelated-contract", envelope, evidence)
        val approved = requireNotNull(store.get("unrelated-contract"))
        store.save(approved.copy(projections = approved.projections.map {
            if (it.projection == IngestionProjection.PRICETRACE_RECEIPT) it.copy(
                status = ProjectionStatus.BLOCKED,
                lastError = """{"code":"23502","message":"null value in column \"store_id\" of relation \"store_products\" violates not-null constraint"}""",
            ) else it
        }))
        val result = orchestrator.retrySelectedProjections(
            "unrelated-contract", envelope, setOf(IngestionProjection.PRICETRACE_RECEIPT),
        ).single { it.projection == IngestionProjection.PRICETRACE_RECEIPT }
        assertEquals(ProjectionStatus.BLOCKED, result.status)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun gatewayRejectsParsedReceiptWithoutSendingRpc() = runTest {
        val transport = QueueTransport()
        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitVerifiedReceipt("unreviewed", parsedReceiptEnvelope().receipt!!)
        assertEquals("receipt_not_user_verified", (result as PriceTraceCanonicalOutcome.Failure).message)
        assertTrue(transport.requests.isEmpty())
    }

    private fun parsedReceiptEnvelope(): YeonsikOcrEnvelope {
        val base = YeonsikOcrEnvelopeCodec.decode(java.io.File("../examples/yeonsik-ocr.v2.packaged-product.example.json")
            .readText(), "parsed-receipt")
        val receipt = receipt()
        return base.copy(
            receipt = receipt.copy(document = receipt.document.copy(
                source = receipt.document.source.copy(transcriptionStatus = TranscriptionStatus.PARSED),
            )),
            source = base.source.copy(sourceFiles = base.source.sourceFiles + SourceAttachment("receipt-photo", SourceAttachmentType.RECEIPT)),
            consumption = emptyList(),
            targets = base.targets - IngestionProjection.FITNESS_MEAL + IngestionProjection.PRICETRACE_RECEIPT,
        )
    }

    private fun assertVerifiedSanitizedReceipt(request: PriceObservationHttpRequest) {
        val receipt = Json.parseToJsonElement(request.body!!).jsonObject["p_receipt"]!!.jsonObject
        val source = receipt["document"]!!.jsonObject["source"]!!.jsonObject
        assertEquals("user_verified", source["transcription_status"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, source["raw_text"])
        assertTrue(source["source_images"]!!.jsonArray.isEmpty())
        receipt["payments"]!!.jsonArray.forEach { assertEquals(JsonNull, it.jsonObject["reference"]) }
    }

    @Test
    fun v5PurchaseUsesV4RpcAndCorrelatesServerResultsByRecordAndLineKeys() = runTest {
        val envelope = YeonsikOcrV5Json.decode(java.io.File("../examples/yeonsik-ocr.v5.restaurant-purchase.example.json").readText(), "v5")
        val transport = QueueTransport(PriceObservationHttpResponse(200,
            v5AuthorityResponse()))
        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport).submitPurchasePriceObservationsV4("v5-key", envelope)
        assertTrue(result is PriceTraceCanonicalOutcome.Success)
        val body = Json.parseToJsonElement(transport.requests.single().body!!).jsonObject
        assertEquals("purchase-price-observation.v4", body.getValue("p_purchase").jsonObject.getValue("schema_version").jsonPrimitive.content)
        assertTrue(transport.requests.single().url.endsWith("/ingest_verified_purchase_price_observation_v1"))
        val source = (result as PriceTraceCanonicalOutcome.Success).response.getValue("sources").jsonArray.single().jsonObject
        assertEquals("purchase-1", source.getValue("purchaseRecordClientKey").jsonPrimitive.content)
        assertEquals("line-1", source.getValue("lineResults").jsonArray.single().jsonObject.getValue("lineKey").jsonPrimitive.content)
    }

    @Test
    fun v5DuplicateOrUnknownServerLineKeysAreRejected() = runTest {
        val envelope = YeonsikOcrV5Json.decode(java.io.File("../examples/yeonsik-ocr.v5.restaurant-purchase.example.json").readText(), "v5")
        listOf("", """{"lineKey":""}""", """{"lineKey":" "}""", """{"lineKey":null}""", """{"lineKey":1}""",
            """{"lineKey":"missing"}""", """{"lineKey":"line-1"},{"lineKey":"line-1"}""").forEach { lines ->
            val transport = QueueTransport(PriceObservationHttpResponse(200, """[{"purchaseSourceId":"source-v5","observationIds":[],"lineResults":[$lines]}]"""))
            assertTrue(PriceTraceCanonicalGateway(FakeStore(signedIn()), transport).submitPurchasePriceObservationsV4("v5-key", envelope) is PriceTraceCanonicalOutcome.Failure)
        }
    }

    private val v5SourceId = "55555555-5555-4555-8555-555555555555"
    private fun v5AuthorityResponse(sourceId: String = v5SourceId): String = """{
        "purchaseSourceId":"$sourceId","observationCreated":true,"observationCount":1,"observationIds":["66666666-6666-4666-8666-666666666666"],
        "sourceSaved":true,"sourceAcceptanceStatus":"accepted","lineAuthorityVersion":"purchase-line-authority.v1",
        "lineResults":[{"lineKey":"line-1","kind":"restaurant_purchase","sourceAcceptanceStatus":"accepted",
        "observationCreated":true,"observationStatus":"created","observationType":"restaurant_menu_manual_observation",
        "observationId":"66666666-6666-4666-8666-666666666666","authorityStatus":"exact",
        "merchantResolutionStatus":"exact","menuResolutionStatus":"exact","authoritativeIds":{
        "restaurantId":"11111111-1111-4111-8111-111111111111","restaurantLocationId":"22222222-2222-4222-8222-222222222222",
        "restaurantMenuId":"33333333-3333-4333-8333-333333333333","catalogProductId":"44444444-4444-4444-8444-444444444444"}}]}"""

    private fun v5Envelope() = YeonsikOcrV5Json.decode(java.io.File("../examples/yeonsik-ocr.v5.restaurant-purchase.example.json").readText(), "v5")
    private fun v5LegacyResponse() = """{"purchaseSourceId":"$v5SourceId","observationCreated":true,"observationIds":["66666666-6666-4666-8666-666666666666"],"lineResults":[{"lineKey":"line-1","observationCreated":true}]}"""
    private fun v5CachedResponse() = """{"schemaVersion":"purchase-price-observation.v4","observationCreated":true,"sources":[${v5LegacyResponse().dropLast(1)},"purchaseRecordClientKey":"purchase-1"}]}"""

    @Test
    fun v5PendingAuthorityRefetchUpdatesRootCompletionWithoutReingesting() = runTest {
        val pendingSource = """{"purchaseRecordClientKey":"purchase-1","purchaseSourceId":"$v5SourceId","sourceSaved":true,"sourceAcceptanceStatus":"accepted","lineAuthorityVersion":"purchase-line-authority.v1","lineResults":[{"lineKey":"line-1","kind":"restaurant_purchase","sourceAcceptanceStatus":"accepted","observationCreated":false,"observationStatus":"not_created","authorityStatus":"unresolved","merchantResolutionStatus":"unresolved","menuResolutionStatus":"unresolved","reasonCode":"restaurant_source_identity_missing","authoritativeIds":null}]}"""
        val cached = Json.parseToJsonElement("""{"observationCreated":false,"sources":[$pendingSource]}""").jsonObject
        val transport = QueueTransport(PriceObservationHttpResponse(200, v5AuthorityResponse()))
        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .readAcceptedPurchaseResponses(v5Envelope(), cached) as PriceTraceCanonicalOutcome.Success
        assertEquals(true, result.response["observationCreated"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(1, result.response["observationCount"]!!.jsonPrimitive.intOrNull)
        assertEquals(1, transport.requests.size)
        assertTrue(transport.requests.single().url.endsWith("/get_purchase_price_ingestion_response_v1"))
    }

    @Test
    fun v5PurchaseResolutionUsesReviewedSourceSelectorsAndRejectsWrongResponse() = runTest {
        val resolution = OcrPurchaseMenuResolutionRequest("purchase-1", v5SourceId, "line-1", "coupang_eats", "source-store")
        val transport = QueueTransport(PriceObservationHttpResponse(200, v5AuthorityResponse()))
        val result = PriceTraceCanonicalProjectionSubmitter(PriceTraceCanonicalGateway(FakeStore(signedIn()), transport))
            .resolvePurchaseMenuIdentity(resolution) as ProjectionSubmission.Success
        assertTrue(result.primaryUploaded)
        val sent = transport.requests.single()
        assertTrue(sent.url.endsWith("/resolve_ocr_purchase_restaurant_line_v1"))
        assertEquals("Bearer access-token", sent.headers["Authorization"])
        val body = Json.parseToJsonElement(sent.body!!).jsonObject
        assertEquals(v5SourceId, body["p_purchase_source_id"]!!.jsonPrimitive.content)
        assertEquals("line-1", body["p_line_key"]!!.jsonPrimitive.content)
        assertEquals("source-store", body["p_merchant"]!!.jsonObject["source_location_code"]!!.jsonPrimitive.content)
        assertFalse(body.toString().contains("restaurant_menu_id"))
        listOf(v5AuthorityResponse("77777777-7777-4777-8777-777777777777"),
            v5AuthorityResponse().replace("line-1", "wrong-line"), v5LegacyResponse()).forEach { response ->
            val gateway = PriceTraceCanonicalGateway(FakeStore(signedIn()), QueueTransport(PriceObservationHttpResponse(200, response)))
            assertTrue(gateway.resolveOcrPurchaseMenu(resolution) is PriceTraceCanonicalOutcome.Failure)
        }
    }

    @Test
    fun v5LegacyImmediateResponseRecoversOwnerAuthorityWithoutCanonicalUuid() = runTest {
        val envelope = v5Envelope()
        val transport = QueueTransport(PriceObservationHttpResponse(200, v5LegacyResponse()),
            PriceObservationHttpResponse(200, v5AuthorityResponse()))
        val outcome = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport).submitPurchasePriceObservationsV4("key", envelope) as PriceTraceCanonicalOutcome.Success
        assertEquals(2, transport.requests.size)
        assertTrue(transport.requests[1].url.endsWith("/get_purchase_price_ingestion_response_v1"))
        assertEquals("""{"p_purchase_source_id":"$v5SourceId"}""", transport.requests[1].body)
        assertEquals("33333333-3333-4333-8333-333333333333", PurchaseNutritionIdentity.exact(envelope, "food-1", outcome.response.toString())!!.restaurantMenuId)
        assertFalse(YeonsikOcrEnvelopeCodec.encode(envelope).contains(v5SourceId))
        assertFalse(transport.requests[0].body!!.contains(v5SourceId))
    }

    @Test
    fun v5PartialNullAuthorityMetadataIsRecoveredRatherThanTreatedAsComplete() = runTest {
        listOf(v5AuthorityResponse().replace("\"authorityStatus\":\"exact\"", "\"authorityStatus\":null"),
            v5AuthorityResponse().replace("\"authoritativeIds\":{", "\"missingIds\":{")).forEach { partial ->
            val transport = QueueTransport(PriceObservationHttpResponse(200, partial), PriceObservationHttpResponse(200, v5AuthorityResponse()))
            assertTrue(PriceTraceCanonicalGateway(FakeStore(signedIn()), transport).submitPurchasePriceObservationsV4("key", v5Envelope()) is PriceTraceCanonicalOutcome.Success)
            assertEquals(2, transport.requests.size)
        }
    }

    @Test
    fun v5CheckpointRecoveryUsesOnlyOwnerGetterAndKeepsRecordCorrelation() = runTest {
        val transport = QueueTransport(PriceObservationHttpResponse(200, v5AuthorityResponse()))
        val submitter = PriceTraceCanonicalProjectionSubmitter(PriceTraceCanonicalGateway(FakeStore(signedIn()), transport))
        val result = submitter.readAcceptedProjection(ProjectionRequest("v5", IngestionProjection.PRICETRACE_PRICE_OBSERVATION,
            "{}", "unchanged-key", envelope = v5Envelope(), previousMetadataJson = v5CachedResponse())) as ProjectionSubmission.Success
        assertEquals(1, transport.requests.size)
        assertTrue(transport.requests.single().url.endsWith("/get_purchase_price_ingestion_response_v1"))
        assertEquals("purchase-1", Json.parseToJsonElement(result.metadataJson!!).jsonObject["sources"]!!.jsonArray.single().jsonObject["purchaseRecordClientKey"]!!.jsonPrimitive.content)
    }

    @Test
    fun v5RecoveryRejectsWrongSelectorMissingLineOrLegacyGetterResponse() = runTest {
        listOf(v5AuthorityResponse("77777777-7777-4777-8777-777777777777"),
            v5AuthorityResponse().replace("\"line-1\"", "\"other-line\""), v5LegacyResponse()).forEach { response ->
            val gateway = PriceTraceCanonicalGateway(FakeStore(signedIn()), QueueTransport(PriceObservationHttpResponse(200, response)))
            assertTrue(gateway.readAcceptedPurchaseResponses(v5Envelope(), Json.parseToJsonElement(v5CachedResponse()).jsonObject) is PriceTraceCanonicalOutcome.Failure)
        }
    }

    @Test
    fun v5GetterFailureRetainsAcceptedMetadataForReadOnlyRetry() = runTest {
        val transport = QueueTransport(PriceObservationHttpResponse(200, v5LegacyResponse()),
            PriceObservationHttpResponse(503, "unavailable"), PriceObservationHttpResponse(200, v5AuthorityResponse()))
        val submitter = PriceTraceCanonicalProjectionSubmitter(PriceTraceCanonicalGateway(FakeStore(signedIn()), transport))
        val request = ProjectionRequest("v5", IngestionProjection.PRICETRACE_PRICE_OBSERVATION, "{}", "unchanged-key",
            envelope = v5Envelope().copy(review = v5Envelope().review.copy(status = IngestionReviewStatus.READY)))
        val first = submitter.submit(request) as ProjectionSubmission.Failure
        assertTrue(first.retryable)
        assertTrue(first.metadataJson!!.contains(v5SourceId))
        assertTrue(submitter.readAcceptedProjection(request.copy(previousMetadataJson = first.metadataJson)) is ProjectionSubmission.Success)
        assertEquals(1, transport.requests.count { it.url.endsWith("/ingest_verified_purchase_price_observation_v1") })
        assertEquals(2, transport.requests.count { it.url.endsWith("/get_purchase_price_ingestion_response_v1") })
    }

    @Test
    fun v5MissingReturnedLineFromTwoSubmittedLinesIsRejectedBeforeGetter() = runTest {
        val value = v5Envelope()
        val record = value.purchaseRecords.single()
        val envelope = value.copy(purchaseRecords = listOf(record.copy(lineItems = record.lineItems + record.lineItems.single().copy(lineKey = "line-2"))))
        val transport = QueueTransport(PriceObservationHttpResponse(200, v5AuthorityResponse()))
        assertTrue(PriceTraceCanonicalGateway(FakeStore(signedIn()), transport).submitPurchasePriceObservationsV4("key", envelope) is PriceTraceCanonicalOutcome.Failure)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun v5OwnerRecoveryKeepsRecordsDistinctEvenWithTheSameLineKeyAndReversedOrder() = runTest {
        val value = v5Envelope()
        val secondId = "77777777-7777-4777-8777-777777777777"
        val envelope = value.copy(purchaseRecords = value.purchaseRecords + value.purchaseRecords.single().copy(clientKey = "purchase-2"))
        val first = Json.parseToJsonElement(v5CachedResponse()).jsonObject["sources"]!!.jsonArray.single().jsonObject
        val second = kotlinx.serialization.json.JsonObject(first + mapOf(
            "purchaseRecordClientKey" to kotlinx.serialization.json.JsonPrimitive("purchase-2"),
            "purchaseSourceId" to kotlinx.serialization.json.JsonPrimitive(secondId)))
        val cached = kotlinx.serialization.json.buildJsonObject {
            put("observationCreated", kotlinx.serialization.json.JsonPrimitive(true))
            put("sources", kotlinx.serialization.json.JsonArray(listOf(second, first)))
        }
        val transport = QueueTransport(PriceObservationHttpResponse(200, v5AuthorityResponse(secondId)
            .replace("33333333-3333-4333-8333-333333333333", "88888888-8888-4888-8888-888888888888")),
            PriceObservationHttpResponse(200, v5AuthorityResponse()))
        val outcome = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .readAcceptedPurchaseResponses(envelope, cached) as PriceTraceCanonicalOutcome.Success
        assertEquals("33333333-3333-4333-8333-333333333333", PurchaseNutritionIdentity.exact(envelope, "food-1", outcome.response.toString())!!.restaurantMenuId)
        assertEquals(2, transport.requests.size)
        assertTrue(transport.requests.all { it.url.endsWith("/get_purchase_price_ingestion_response_v1") })
    }

    @Test
    fun v5SelectedFitnessPipelineRunsPurchaseThenV3PrivateImportThenPublicationAndReplaySkipsSinks() = runTest {
        val calls = mutableListOf<String>()
        var contextReads = 0
        val ptTransport = object : PriceObservationHttpTransport {
            override suspend fun execute(request: PriceObservationHttpRequest): PriceObservationHttpResponse {
                if (request.url.endsWith("/get_purchase_price_ingestion_response_v1") || request.url.endsWith("/resolve_purchase_owner_platform_v1")) {
                    contextReads++
                    assertEquals(v5SourceId,Json.parseToJsonElement(request.body!!).jsonObject["p_purchase_source_id"]!!.jsonPrimitive.content)
                    return PriceObservationHttpResponse(200,v5AuthorityResponse())
                }
                calls += "purchase"
                assertTrue(request.url.endsWith("/ingest_verified_purchase_price_observation_v1"))
                assertFalse(Json.parseToJsonElement(request.body!!).jsonObject["p_purchase"]!!.jsonObject["items"]!!.jsonArray.single().jsonObject.containsKey("seller"))
                return PriceObservationHttpResponse(200, v5AuthorityResponse())
            }
        }
        val nutritionConfig = com.pricetrace.receiptocr.fitness.NutritionSupabaseConfig(
            url = "https://nutrition.example.com", publishableKey = "publishable-key-with-safe-length",
            userId = "user-1", accessToken = "access-token", refreshToken = "refresh-token",
        )
        val nutritionStore = object : com.pricetrace.receiptocr.fitness.NutritionSupabaseStore {
            override fun read() = nutritionConfig
            override fun saveConnection(url: String, publishableKey: String) = Result.success(nutritionConfig)
            override fun saveSession(userId: String, email: String, accessToken: String, refreshToken: String) = Result.success(nutritionConfig)
            override fun clearSession() = true
        }
        val nutritionTransport = object : com.pricetrace.receiptocr.fitness.NutritionHttpTransport {
            override suspend fun execute(request: com.pricetrace.receiptocr.fitness.NutritionHttpRequest): com.pricetrace.receiptocr.fitness.NutritionHttpResponse {
                val body = Json.parseToJsonElement(request.body!!).jsonObject
                return when {
                    request.url.endsWith("/import_canonical_nutrition_v3") -> {
                        calls += "private_import_v3"
                        assertEquals(JsonNull, body["p_pricetrace_identity"])
                        assertEquals("food-estimate.v1", body["p_input_contract"]!!.jsonPrimitive.content)
                        com.pricetrace.receiptocr.fitness.NutritionHttpResponse(200,
                            """[{"canonical_import_id":"canonical-v5","idempotent_replay":false,"nutrition_food_id":"food-v5","input_contract":"food-estimate.v1","projection_source_type":"food_image_estimate","projection_import_id":null,"catalog_product_id":null,"estimation_evidence_id":"evidence-v5","visibility":"private"}]""")
                    }
                    request.url.endsWith("/publish_verified_ocr_dining_out_nutrition_v1") -> {
                        calls += "public_publication"
                        assertEquals("33333333-3333-4333-8333-333333333333", body["p_restaurant_menu_id"]!!.jsonPrimitive.content)
                        com.pricetrace.receiptocr.fitness.NutritionHttpResponse(200,
                            """[{"canonical_import_id":"canonical-v5","nutrition_food_id":"food-v5","restaurant_id":"11111111-1111-4111-8111-111111111111","restaurant_location_id":"22222222-2222-4222-8222-222222222222","restaurant_menu_id":"33333333-3333-4333-8333-333333333333","catalog_product_id":"44444444-4444-4444-8444-444444444444","nutrition_link_id":"link-v5","nutrition_link_revision":1,"visibility":"public","food_revision":1,"publication_revision":1,"published_at":"2026-10-09T00:00:00Z","replayed":false}]""")
                    }
                    else -> error("unexpected Nutrition route: ${request.url}")
                }
            }
        }
        val useCase = CanonicalIngestionUseCase(InMemoryIngestionSessionStore(), mapOf(
            IngestionProjection.PRICETRACE_PRICE_OBSERVATION to PriceTraceCanonicalProjectionSubmitter(PriceTraceCanonicalGateway(FakeStore(signedIn()), ptTransport)),
            IngestionProjection.FITNESS_NUTRITION to com.pricetrace.receiptocr.fitness.FitnessCanonicalProjectionSubmitter(
                com.pricetrace.receiptocr.fitness.NutritionSupabaseGateway(nutritionStore, nutritionTransport)),
        ))
        val envelope = v5Envelope()
        val canonical = YeonsikOcrEnvelopeCodec.encode(envelope)
        val evidence = envelope.source.sourceFiles.map { LocalEvidence(it.id, it.type, true) }
        val imported = useCase.importJson(canonical, "v5-document", "v5-pipeline", evidence,
            bundleFingerprint = "a".repeat(64)) as CanonicalImportResult.Success
        val confirmed = useCase.confirm("v5-pipeline", imported.envelope, evidence)
        val states = useCase.submitSelected("v5-pipeline", confirmed.envelope, setOf(IngestionProjection.FITNESS_NUTRITION))
        assertEquals(ProjectionStatus.UPLOADED, states.single { it.projection == IngestionProjection.FITNESS_NUTRITION }.status)
        assertEquals(listOf("purchase", "private_import_v3", "public_publication"), calls)
        assertTrue((useCase.importJson(canonical, "v5-document", "v5-pipeline", evidence,
            bundleFingerprint = "a".repeat(64)) as CanonicalImportResult.Success).startResult is IngestionStartResult.Duplicate)
        useCase.submitSelected("v5-pipeline", confirmed.envelope, setOf(IngestionProjection.FITNESS_NUTRITION))
        assertEquals(3, calls.size)
        assertEquals(2,contextReads)
        useCase.submitSelected("v5-pipeline", confirmed.envelope, setOf(IngestionProjection.FITNESS_NUTRITION))
        assertEquals(3,calls.size)
        assertEquals(2,contextReads)
    }

    @Test
    fun acceptedReceiptReadRestoresResolutionTokenWithoutIngestionPost() = runTest {
        val receiptId = "11111111-1111-4111-8111-111111111111"
        val response = """{"receiptId":"$receiptId","merchantResolutionStatus":"needs_ocr_resolution","ocrResolution":{"status":"needs_ocr_resolution","resolutionId":"pt-resolution","reasonCode":"legacy_source_identity_unresolved","requiredSourceFacts":["business_registration_number"]}}"""
        val transport = QueueTransport(PriceObservationHttpResponse(200, response))
        val submitter = PriceTraceCanonicalProjectionSubmitter(PriceTraceCanonicalGateway(FakeStore(signedIn()), transport))
        val result = submitter.readAcceptedProjection(ProjectionRequest(
            "ingestion", IngestionProjection.PRICETRACE_RECEIPT, "{}", "original-key",
            previousMetadataJson = """{"receiptId":"$receiptId","merchantResolutionStatus":"needs_user_selection"}""",
        )) as ProjectionSubmission.Success
        assertTrue(result.requiresReview)
        assertTrue(result.metadataJson!!.contains("pt-resolution"))
        assertEquals(1, transport.requests.size)
        assertTrue(transport.requests.single().url.endsWith("/rpc/get_verified_receipt_ingestion_response_v1"))
        assertEquals(setOf("p_receipt_id"), Json.parseToJsonElement(transport.requests.single().body!!).jsonObject.keys)
    }

    @Test
    fun acceptedReceiptReadRejectsAnotherServerReceipt() = runTest {
        val transport = QueueTransport(PriceObservationHttpResponse(200,
            """{"receiptId":"22222222-2222-4222-8222-222222222222"}"""))
        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .readAcceptedReceiptResponse("11111111-1111-4111-8111-111111111111")
        assertTrue(result is PriceTraceCanonicalOutcome.Failure)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun standaloneRecoveryReadsExactHashedKeyAndPreservesClientCorrelation() = runTest {
        val expectedKey = com.pricetrace.receiptscanner.domain.StableIds.sha256("old-key|observation=price-client")
        val transport = QueueTransport(PriceObservationHttpResponse(200,
            """[{"idempotency_key":"$expectedKey","response":{"observationId":"observation-1","merchantResolutionStatus":"exact"}}]"""))
        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .readAcceptedStandaloneResponses("old-key", listOf("price-client")) as PriceTraceCanonicalOutcome.Success
        assertEquals("GET", transport.requests.single().method)
        assertTrue(transport.requests.single().url.contains("idempotency_key=eq.$expectedKey"))
        val row = result.response["observations"]!!.jsonArray.single().jsonObject
        assertEquals("price-client", row["priceObservationClientKey"]!!.jsonPrimitive.content)
    }

    @Test
    fun standaloneRecoveryFailsClosedOnMissingOrDuplicateOwnerRows() = runTest {
        for (body in listOf("[]", "[{},{}]")) {
            val transport = QueueTransport(PriceObservationHttpResponse(200, body))
            val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
                .readAcceptedStandaloneResponses("old-key", listOf("price-client"))
            assertTrue(result is PriceTraceCanonicalOutcome.Failure)
            assertEquals("GET", transport.requests.single().method)
            assertEquals(1, transport.requests.size)
        }
    }

    @Test
    fun verifiedReceiptRpcSanitizesPrivateEvidenceAndKeepsNullSourceId() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(200, """{"receiptId":"receipt-1"}"""),
        )
        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitVerifiedReceipt("pricetrace-idempotency-1", receipt())

        val success = result as PriceTraceCanonicalOutcome.Success
        assertEquals("receipt-1", success.response["receiptId"]?.jsonPrimitive?.content)

        val request = transport.requests.single()
        assertEquals("POST", request.method)
        assertEquals(
            "https://pricetrace.example.com/rest/v1/rpc/submit_verified_receipt_v2",
            request.url,
        )
        assertEquals("price-trace-publishable-key", request.headers["apikey"])
        assertEquals("Bearer access-token", request.headers["Authorization"])

        val body = Json.parseToJsonElement(requireNotNull(request.body)).jsonObject
        assertEquals(setOf("p_idempotency_key", "p_receipt"), body.keys)
        assertEquals("pricetrace-idempotency-1", body["p_idempotency_key"]?.jsonPrimitive?.content)

        val sentReceipt = body["p_receipt"]!!.jsonObject
        val merchant = sentReceipt["merchant"]!!.jsonObject
        assertEquals("Main", merchant["branch_name"]?.jsonPrimitive?.content)
        assertEquals("서울시 중구 테스트로 1", merchant["address"]?.jsonPrimitive?.content)
        assertEquals("02-1234-5678", merchant["phone"]?.jsonPrimitive?.content)
        assertEquals("123-45-67890", merchant["business_registration_number"]?.jsonPrimitive?.content)
        val document = sentReceipt["document"]!!.jsonObject
        assertEquals(JsonNull, document["id"])
        assertFalse(document.containsKey("localDocumentId"))
        assertEquals("dine_in", document["fulfillment"]!!.jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("printed", document["fulfillment"]!!.jsonObject["evidence"]?.jsonPrimitive?.content)

        val source = document["source"]!!.jsonObject
        assertEquals("source-document-1", source["original_document_id"]?.jsonPrimitive?.content)
        assertEquals(0, source["source_images"]!!.jsonArray.size)
        assertEquals(JsonNull, source["raw_text"])
        assertFalse(requireNotNull(request.body).contains("ocr-local-only"))

        val payment = sentReceipt["payments"]!!.jsonArray.single().jsonObject
        assertEquals(JsonNull, payment["reference"])
        assertEquals("SKU-1", sentReceipt["line_items"]!!.jsonArray.single()
            .jsonObject["identifiers"]!!.jsonArray.single().jsonObject["value"]?.jsonPrimitive?.content)
    }

    @Test
    fun merchantOnlyUsesMerchantCandidateRpc() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(200, """{"candidateId":"candidate-1"}"""),
        )
        val merchant = com.pricetrace.receiptscanner.ingestion.MerchantCandidate(
            name = "Test Mart",
            branchName = "Main",
            businessKind = BusinessKind.RETAIL,
            sourceNamespace = "naver",
            sourceLocationCode = "store-1",
        )

        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitMerchantCandidate("merchant-idempotency-1", merchant)

        val success = result as PriceTraceCanonicalOutcome.Success
        assertEquals("candidate-1", success.response["candidateId"]?.jsonPrimitive?.content)
        val request = transport.requests.single()
        assertEquals(
            "https://pricetrace.example.com/rest/v1/rpc/submit_merchant_identity_candidate_v1",
            request.url,
        )
        val body = Json.parseToJsonElement(requireNotNull(request.body)).jsonObject
        assertEquals(setOf("p_idempotency_key", "p_merchant", "p_user_verified"), body.keys)
        assertTrue(body["p_user_verified"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("retail", body["p_merchant"]!!.jsonObject["business_kind"]?.jsonPrimitive?.content)
        assertEquals("naver", body["p_merchant"]!!.jsonObject["source_namespace"]?.jsonPrimitive?.content)
    }

    @Test
    fun ocrMerchantResolutionUsesPtIssuedResolutionIdAndAuthenticatedOwnerRpc() = runTest {
        val rawResponse = """{"receiptId":"receipt-1","merchantResolutionStatus":"exact","restaurantId":"restaurant-1","restaurantLocationId":"location-1","ocrResolution":{"schemaVersion":"ocr-resolution.v1","status":"resolved","resolutionId":"pt-resolution-1","reasonCode":null,"requiredSourceFacts":[]}}"""
        val transport = QueueTransport(PriceObservationHttpResponse(200, rawResponse))
        val merchant = MerchantCandidate(
            name = "Reviewed Restaurant",
            branchName = "Main",
            address = "서울시 중구 테스트로 1",
            businessKind = BusinessKind.FOOD_SERVICE,
            sourceNamespace = "demo",
            sourceLocationCode = "main-1",
        )

        val result = PriceTraceCanonicalProjectionSubmitter(
            PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
        ).resolveMerchantIdentity(
            OcrMerchantIdentityResolutionRequest(
                resolutionId = "pt-resolution-1",
                merchant = merchant,
                receipt = receipt().copy(merchant = receipt().merchant.copy(businessKind = BusinessKind.FOOD_SERVICE)),
            ),
        )

        assertTrue("$result", result is ProjectionSubmission.Success)
        result as ProjectionSubmission.Success
        assertFalse(result.requiresReview)
        assertEquals(rawResponse, result.metadataJson)
        val request = transport.requests.single()
        assertEquals(
            "https://pricetrace.example.com/rest/v1/rpc/resolve_ocr_merchant_identity_v1",
            request.url,
        )
        assertEquals("Bearer access-token", request.headers["Authorization"])
        val body = Json.parseToJsonElement(requireNotNull(request.body)).jsonObject
        assertEquals(setOf("p_resolution_id", "p_merchant", "p_user_verified"), body.keys)
        assertEquals("pt-resolution-1", body["p_resolution_id"]?.jsonPrimitive?.content)
        assertEquals("true", body["p_user_verified"]?.jsonPrimitive?.content)
        val sentMerchant = body["p_merchant"]!!.jsonObject
        assertEquals("Reviewed Restaurant", sentMerchant["merchant_name"]?.jsonPrimitive?.content)
        assertEquals("food_service", sentMerchant["business_kind"]?.jsonPrimitive?.content)
        assertEquals("demo", sentMerchant["source_namespace"]?.jsonPrimitive?.content)
        assertEquals("main-1", sentMerchant["source_location_code"]?.jsonPrimitive?.content)
    }

    @Test
    fun ocrReceiptMenuResolutionUsesPtIssuedLineResolutionIdAndAuthenticatedOwnerRpc() = runTest {
        val rawResponse = """{"receiptId":"receipt-1","merchantResolutionStatus":"exact","restaurantId":"restaurant-1","restaurantLocationId":"location-1","lines":[{"sourceLineId":"line-1","resolutionStatus":"resolved","restaurantMenuId":"menu-1","catalogProductId":"catalog-1","ocrResolution":null}]}"""
        val transport = QueueTransport(PriceObservationHttpResponse(200, rawResponse))
        val foodServiceReceipt = receipt().copy(
            merchant = receipt().merchant.copy(
                businessKind = BusinessKind.FOOD_SERVICE,
                catalogNamespace = "menu-source",
            ),
        )

        val result = PriceTraceCanonicalProjectionSubmitter(
            PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
        ).resolveReceiptMenuIdentity(
            OcrReceiptMenuResolutionRequest(
                resolutionId = "pt-menu-resolution-1",
                sourceLineId = "line-1",
                menuFacts = OcrMenuSourceFacts(
                    itemName = "Reviewed Noodles",
                    sourceMenuCodeNamespace = "menu-source",
                    sourceMenuCode = "SKU-1",
                ),
                receipt = foodServiceReceipt,
            ),
        )

        assertTrue("$result", result is ProjectionSubmission.Success)
        result as ProjectionSubmission.Success
        assertFalse(result.requiresReview)
        assertEquals(rawResponse, result.metadataJson)
        val request = transport.requests.single()
        assertEquals(
            "https://pricetrace.example.com/rest/v1/rpc/resolve_ocr_receipt_menu_identity_v1",
            request.url,
        )
        assertEquals("Bearer access-token", request.headers["Authorization"])
        val body = Json.parseToJsonElement(requireNotNull(request.body)).jsonObject
        assertEquals(setOf("p_resolution_id", "p_menu_facts", "p_user_verified"), body.keys)
        assertEquals("pt-menu-resolution-1", body["p_resolution_id"]?.jsonPrimitive?.content)
        assertEquals("true", body["p_user_verified"]?.jsonPrimitive?.content)
        val facts = body["p_menu_facts"]!!.jsonObject
        assertEquals("Reviewed Noodles", facts["item_name"]?.jsonPrimitive?.content)
        assertEquals("menu-source", facts["source_product_code_namespace"]?.jsonPrimitive?.content)
        assertEquals("SKU-1", facts["source_product_code"]?.jsonPrimitive?.content)
    }

    @Test
    fun ocrReceiptMenuResolutionPreservesPtIssuedNeedsReviewEnvelope() = runTest {
        val rawResponse = """{"schemaVersion":"ocr-resolution.v1","status":"needs_ocr_resolution","resolutionId":"pt-menu-resolution-2","reasonCode":"menu_identity_ambiguous","requiredSourceFacts":["item_name"]}"""
        val transport = QueueTransport(PriceObservationHttpResponse(200, rawResponse))
        val receipt = receipt().copy(merchant = receipt().merchant.copy(businessKind = BusinessKind.FOOD_SERVICE))

        val result = PriceTraceCanonicalProjectionSubmitter(
            PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
        ).resolveReceiptMenuIdentity(
            OcrReceiptMenuResolutionRequest(
                resolutionId = "pt-menu-resolution-2",
                sourceLineId = "line-1",
                menuFacts = OcrMenuSourceFacts(itemName = "Noodles"),
                receipt = receipt,
            ),
        )

        assertTrue("$result", result is ProjectionSubmission.Success)
        result as ProjectionSubmission.Success
        assertTrue(result.requiresReview)
        assertEquals("pt-menu-resolution-2", result.remoteId)
        assertEquals(rawResponse, result.metadataJson)
    }

    @Test
    fun ocrStandaloneMenuResolutionUsesPtIssuedResolutionIdAndV5ExactAuthority() = runTest {
        val rawResponse = """{"kind":"restaurant_purchase","observationId":"observation-1","authorityStatus":"exact","merchantResolutionStatus":"exact","menuResolutionStatus":"exact","ocrResolution":null,"authoritativeIds":{"restaurantId":"restaurant-1","restaurantLocationId":"location-1","restaurantMenuId":"menu-1","catalogProductId":"catalog-1"}}"""
        val transport = QueueTransport(PriceObservationHttpResponse(200, rawResponse))
        val result = PriceTraceCanonicalProjectionSubmitter(
            PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
        ).resolveStandaloneMenuIdentity(
            OcrStandaloneMenuResolutionRequest(
                resolutionId = "pt-standalone-menu-resolution-1",
                priceObservationClientKey = "price-observation-1",
                merchant = MerchantCandidate(
                    name = "Reviewed Restaurant",
                    branchName = "Main",
                    businessKind = BusinessKind.FOOD_SERVICE,
                    sourceNamespace = "restaurant-source",
                    sourceLocationCode = "branch-1",
                ),
                menuFacts = OcrMenuSourceFacts(
                    itemName = "Reviewed Noodles",
                    sourceMenuCodeNamespace = "menu-source",
                    sourceMenuCode = "MENU-7",
                ),
            ),
        )

        assertTrue("$result", result is ProjectionSubmission.Success)
        result as ProjectionSubmission.Success
        assertFalse(result.requiresReview)
        assertTrue(result.primaryUploaded)
        assertEquals(rawResponse, result.metadataJson)
        val request = transport.requests.single()
        assertEquals(
            "https://pricetrace.example.com/rest/v1/rpc/resolve_ocr_standalone_restaurant_menu_v1",
            request.url,
        )
        assertEquals("Bearer access-token", request.headers["Authorization"])
        val body = Json.parseToJsonElement(requireNotNull(request.body)).jsonObject
        assertEquals(setOf("p_resolution_id", "p_merchant", "p_item", "p_user_verified"), body.keys)
        assertEquals("pt-standalone-menu-resolution-1", body["p_resolution_id"]?.jsonPrimitive?.content)
        assertEquals("true", body["p_user_verified"]?.jsonPrimitive?.content)
        val merchant = body["p_merchant"]!!.jsonObject
        assertEquals("Reviewed Restaurant", merchant["merchant_name"]?.jsonPrimitive?.content)
        assertEquals("restaurant-source", merchant["source_namespace"]?.jsonPrimitive?.content)
        val item = body["p_item"]!!.jsonObject
        assertEquals("Reviewed Noodles", item["item_name"]?.jsonPrimitive?.content)
        assertEquals("menu-source", item["source_menu_code_namespace"]?.jsonPrimitive?.content)
        assertEquals("MENU-7", item["source_menu_code"]?.jsonPrimitive?.content)
    }

    @Test
    fun ocrStandaloneMenuResolutionPreservesPtIssuedNeedsReviewResponse() = runTest {
        val rawResponse = """{"kind":"restaurant_purchase","observationId":null,"authorityStatus":"needs_ocr_resolution","merchantResolutionStatus":"exact","menuResolutionStatus":"needs_ocr_resolution","authoritativeIds":{"restaurantId":null,"restaurantLocationId":null,"restaurantMenuId":null,"catalogProductId":null},"ocrResolution":{"schemaVersion":"ocr-resolution.v1","status":"needs_ocr_resolution","resolutionId":"pt-standalone-resolution-2","reasonCode":"menu_identity_ambiguous","requiredSourceFacts":["item_name"]}}"""
        val transport = QueueTransport(PriceObservationHttpResponse(200, rawResponse))

        val result = PriceTraceCanonicalProjectionSubmitter(
            PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
        ).resolveStandaloneMenuIdentity(
            OcrStandaloneMenuResolutionRequest(
                resolutionId = "pt-standalone-resolution-2",
                priceObservationClientKey = "price-observation-2",
                merchant = MerchantCandidate(name = "Reviewed Restaurant", businessKind = BusinessKind.FOOD_SERVICE),
                menuFacts = OcrMenuSourceFacts(itemName = "Noodles"),
            ),
        )

        assertTrue("$result", result is ProjectionSubmission.Success)
        result as ProjectionSubmission.Success
        assertTrue(result.requiresReview)
        assertFalse(result.primaryUploaded)
        assertEquals("pt-standalone-resolution-2", result.remoteId)
        assertEquals(rawResponse, result.metadataJson)
    }

    @Test
    fun standalonePriceObservationUsesDedicatedRpcAndKeepsCashOsOutOfThePayload() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(200, """{"observationId":"observation-1","replayed":false}"""),
        )
        val candidate = ProductCandidate(
            clientKey = "product-1",
            productName = "Test Drink",
            brand = "Test Brand",
            subBrand = "Test Sub Brand",
            manufacturer = "Test Foods",
            variant = "Zero",
            sourceAttachmentIds = listOf("product-photo-1"),
            evidence = listOf(
                ProductCandidateEvidence(
                    sourceAttachmentIds = listOf("product-photo-1"),
                    sourceType = "product_photo",
                    sourceRef = "product-photo-1",
                    field = "product_name",
                    observedValue = "Test Drink",
                ),
            ),
        )
        val envelope = YeonsikOcrEnvelope(
            mode = IngestionMode.PACKAGED_PRODUCT,
            source = IngestionSource(
                producer = "chatgpt",
                sourceFiles = listOf(SourceAttachment("product-photo-1", SourceAttachmentType.PRODUCT_PHOTO)),
            ),
            merchantCandidate = MerchantCandidate(
                name = "Test Mart",
                branchName = "Main",
                businessKind = BusinessKind.RETAIL,
                sourceNamespace = "demo",
                sourceLocationCode = "store-1",
            ),
            productCandidates = listOf(candidate),
            priceObservations = listOf(
                StandalonePriceObservation(
                    clientKey = "price-1",
                    kind = StandalonePriceObservationKind.RETAIL_PURCHASE,
                    productClientKey = "product-1",
                    observedOn = "2026-09-07",
                    quantity = StandalonePriceObservationQuantity(2.0, "each"),
                    unitPriceAmountMinor = 500,
                    grossAmountMinor = 1_000,
                    discountAmountMinor = 0,
                    netAmountMinor = 1_000,
                    sourceAttachmentIds = listOf("product-photo-1"),
                    evidence = listOf(
                        StandalonePriceObservationEvidence(
                            sourceType = "product_photo",
                            sourceAttachmentIds = listOf("product-photo-1"),
                            field = "net_amount_minor",
                            observedValue = "1000",
                        ),
                    ),
                    confidence = 0.9,
                ),
            ),
            review = IngestionReview(
                status = IngestionReviewStatus.READY,
                verificationBasis = VerificationBasis.MANUAL_CANONICAL_REVIEW,
            ),
            schemaVersion = YEONSIK_OCR_V3_SCHEMA,
        )

        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitStandalonePriceObservations("standalone-price-key", envelope)
        val success = result as PriceTraceCanonicalOutcome.Success
        val observationResult = success.response["observations"]!!.jsonArray.single().jsonObject
        assertEquals("price-1", observationResult["priceObservationClientKey"]?.jsonPrimitive?.content)
        assertEquals("observation-1", observationResult["response"]!!.jsonObject
            ["observationId"]?.jsonPrimitive?.content)

        val request = transport.requests.single()
        assertEquals(
            "https://pricetrace.example.com/rest/v1/rpc/ingest_verified_standalone_price_observation_v1",
            request.url,
        )
        val body = Json.parseToJsonElement(requireNotNull(request.body)).jsonObject
        assertEquals(setOf("p_idempotency_key", "p_observation"), body.keys)
        val sentIdempotencyKey = body["p_idempotency_key"]?.jsonPrimitive?.content
        assertTrue(!sentIdempotencyKey.isNullOrBlank())
        assertTrue(sentIdempotencyKey != "standalone-price-key")
        val observation = body["p_observation"]!!.jsonObject
        assertEquals("receipt-independent-price-observation.v3", observation["schema_version"]?.jsonPrimitive?.content)
        assertEquals("price-observation.v3", observation["contract_version"]?.jsonPrimitive?.content)
        assertEquals("retail_purchase", observation["kind"]?.jsonPrimitive?.content)
        assertEquals("manual_canonical_review", observation["verification_basis"]?.jsonPrimitive?.content)
        assertEquals("user_verified", observation["transcription_status"]?.jsonPrimitive?.content)
        assertEquals("KRW", observation["currency"]?.jsonPrimitive?.content)
        assertEquals("2", observation["quantity"]?.jsonPrimitive?.content)
        assertEquals("500", observation["unit_price"]?.jsonPrimitive?.content)
        assertEquals("1000", observation["gross_price"]?.jsonPrimitive?.content)
        assertEquals("0", observation["discount"]?.jsonPrimitive?.content)
        assertEquals("1000", observation["net_price"]?.jsonPrimitive?.content)
        assertFalse(observation.containsKey("unit_price_amount_minor"))
        assertFalse(observation.containsKey("gross_amount_minor"))
        assertFalse(observation.containsKey("source_attachment_ids"))
        assertFalse(observation.containsKey("evidence"))
        assertEquals("Test Mart", observation["merchant"]!!.jsonObject["merchant_name"]?.jsonPrimitive?.content)
        assertEquals("store-1", observation["merchant"]!!.jsonObject["source_code"]?.jsonPrimitive?.content)
        val product = observation["product"]!!.jsonObject
        assertEquals(candidate.clientKey, product["product_client_key"]?.jsonPrimitive?.content)
        assertEquals(JsonNull, product["merchant_sku"])
        assertEquals("Test Sub Brand", product["sub_brand"]?.jsonPrimitive?.content)
        assertEquals("Test Foods", product["manufacturer"]?.jsonPrimitive?.content)
        assertFalse(observation.containsKey("cashos"))
        assertFalse(observation.containsKey("user_verified"))
    }

    @Test
    fun purchasePriceObservationUsesTheConfirmedV4RpcAndDoesNotSendRawEvidence() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(
                200,
                """[{"purchaseSourceId":"purchase-source-1","observationIds":["observation-1"],"replayed":false,"deduplicated":false}]""",
            ),
        )
        val record = PurchaseRecord(
            clientKey = "purchase-1",
            platform = "쿠팡",
            platformCode = "coupang",
            seller = "공식 판매자",
            sellerBusinessKind = "retail",
            purchaseKind = PurchaseKind.RETAIL,
            orderedOn = "2026-09-11",
            paidOn = "2026-09-11",
            status = PurchaseRecordStatus.PAID,
            totals = PurchaseRecordTotals(
                subtotalAmountKrw = 1100,
                discountAmountKrw = 0,
                shippingAmountKrw = 0,
                taxAmountKrw = 0,
                grandTotalAmountKrw = 1100,
                paidAmountKrw = 1100,
            ),
            payment = PurchaseRecordPayment(method = "card", status = "paid"),
            lineItems = listOf(
                PurchaseRecordLine(
                    productClientKey = "product-client-1",
                    description = "생수",
                    quantity = 2.0,
                    unitPriceAmountKrw = 550,
                    grossAmountKrw = 1100,
                    discountAmountKrw = 0,
                    netAmountKrw = 1100,
                ),
            ),
            evidence = listOf(
                PurchaseRecordEvidence(
                    sourceType = "order_history",
                    sourceAttachmentIds = listOf("private-order-image"),
                    field = "seller",
                    observedValue = "공식 판매자",
                ),
            ),
            confidence = 0.98,
        )
        val envelope = YeonsikOcrEnvelope(
            mode = IngestionMode.PURCHASE,
            source = IngestionSource(
                producer = "chatgpt",
                sourceFiles = listOf(SourceAttachment("private-order-image", SourceAttachmentType.ORDER_HISTORY)),
                userText = "private statement",
            ),
            targets = setOf(IngestionProjection.PRICETRACE_PRICE_OBSERVATION),
            review = IngestionReview(
                status = IngestionReviewStatus.READY,
                verificationBasis = VerificationBasis.MANUAL_CANONICAL_REVIEW,
            ),
            schemaVersion = YEONSIK_OCR_V4_SCHEMA,
            purchaseRecords = listOf(record),
        )

        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitPurchasePriceObservationsV4("purchase-request-key", envelope)
        val success = result as PriceTraceCanonicalOutcome.Success
        assertEquals("purchase-source-1", success.response["sources"]!!.jsonArray.single()
            .jsonObject["purchaseSourceId"]?.jsonPrimitive?.content)
        assertEquals(true, success.response["sourceSaved"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals(true, success.response["observationCreated"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals(1, success.response["observationCount"]?.jsonPrimitive?.intOrNull)

        val request = transport.requests.single()
        assertEquals(
            "https://pricetrace.example.com/rest/v1/rpc/ingest_verified_purchase_price_observation_v1",
            request.url,
        )
        val body = Json.parseToJsonElement(requireNotNull(request.body)).jsonObject
        assertEquals(setOf("p_idempotency_key", "p_purchase"), body.keys)
        assertTrue(body["p_idempotency_key"]!!.jsonPrimitive.content != "purchase-request-key")
        val purchase = body["p_purchase"]!!.jsonObject
        assertEquals("purchase-price-observation.v4", purchase["schema_version"]?.jsonPrimitive?.content)
        assertEquals("purchase-price.v4", purchase["contract_version"]?.jsonPrimitive?.content)
        assertEquals("retail_purchase", purchase["kind"]?.jsonPrimitive?.content)
        assertEquals("공식 판매자", purchase["seller"]!!.jsonObject["seller_name"]?.jsonPrimitive?.content)
        assertEquals("line-1", purchase["items"]!!.jsonArray.single().jsonObject["line_key"]?.jsonPrimitive?.content)
        assertFalse(purchase.containsKey("evidence"))
        assertFalse(purchase.toString().contains("private-order-image"))
        assertFalse(purchase.toString().contains("private statement"))
    }

    @Test
    fun fractionalV4QuantityIsRejectedAsPlanningCompatibilityWithoutCallingPriceTrace() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(200, """[{"purchaseSourceId":"unexpected"}]"""),
        )
        val record = PurchaseRecord(
            clientKey = "fractional-purchase-1",
            platform = "쿠팡",
            purchaseKind = PurchaseKind.RETAIL,
            orderedOn = "2026-09-11",
            paidOn = "2026-09-11",
            status = PurchaseRecordStatus.PAID,
            totals = PurchaseRecordTotals(
                subtotalAmountKrw = 500,
                discountAmountKrw = 0,
                shippingAmountKrw = 0,
                taxAmountKrw = 0,
                grandTotalAmountKrw = 500,
                paidAmountKrw = 500,
            ),
            payment = PurchaseRecordPayment(method = "card", status = "paid"),
            lineItems = listOf(
                PurchaseRecordLine(
                    description = "중량 상품",
                    quantity = 0.5,
                    unitPriceAmountKrw = 1000,
                    grossAmountKrw = 500,
                    netAmountKrw = 500,
                ),
            ),
            evidence = listOf(
                PurchaseRecordEvidence("user_statement", field = "quantity", observedValue = "0.5"),
            ),
            confidence = 0.98,
        )
        val envelope = YeonsikOcrEnvelope(
            mode = IngestionMode.PURCHASE,
            source = IngestionSource("chatgpt", emptyList(), "중량 상품 0.5개"),
            review = IngestionReview(
                status = IngestionReviewStatus.READY,
                verificationBasis = VerificationBasis.SOURCE_EVIDENCE,
            ),
            schemaVersion = YEONSIK_OCR_V4_SCHEMA,
            purchaseRecords = listOf(record),
        )

        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitPurchasePriceObservationsV4("fractional-request-key", envelope)

        assertEquals(
            "pricetrace_v4_quantity_positive_integer_required",
            (result as PriceTraceCanonicalOutcome.Failure).message,
        )
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun mixedV4RecordsOnlySubmitCompatibleRecordAndPreserveBothCanonicalFacts() = runTest {
        val compatible = purchaseRecordForGateway("purchase-compatible", quantity = 2.0, total = 1100)
        val incompatible = purchaseRecordForGateway("purchase-fractional", quantity = 0.5, total = 500)
        val envelope = YeonsikOcrEnvelope(
            mode = IngestionMode.PURCHASE,
            source = IngestionSource("chatgpt", emptyList(), "혼합 구매 기록"),
            review = IngestionReview(
                status = IngestionReviewStatus.READY,
                verificationBasis = VerificationBasis.SOURCE_EVIDENCE,
            ),
            schemaVersion = YEONSIK_OCR_V4_SCHEMA,
            purchaseRecords = listOf(compatible, incompatible),
        )
        val canonicalJson = YeonsikOcrV4Json.encode(envelope)
        val transport = QueueTransport(
            PriceObservationHttpResponse(
                200,
                """[{"purchaseSourceId":"purchase-source-compatible","observationIds":["observation-compatible"],"replayed":false,"deduplicated":false}]""",
            ),
        )

        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitPurchasePriceObservationsV4("mixed-records-key", envelope)

        assertTrue(result is PriceTraceCanonicalOutcome.Success)
        assertEquals(1, transport.requests.size)
        val purchaseJson = Json.parseToJsonElement(requireNotNull(transport.requests.single().body))
            .jsonObject["p_purchase"]!!.jsonObject
        assertEquals(1, purchaseJson["items"]!!.jsonArray.size)
        assertEquals(
            "2",
            purchaseJson["items"]!!.jsonArray.single().jsonObject["quantity"]?.jsonPrimitive?.content,
        )
        assertFalse(requireNotNull(transport.requests.single().body).contains("0.5"))

        val roundTripped = YeonsikOcrV4Json.decode(canonicalJson, "mixed-records")
        assertEquals(
            listOf(2.0, 0.5),
            roundTripped.purchaseRecords.map { it.lineItems.single().quantity },
        )
        val plan = CanonicalProjectionPlanner.plan(roundTripped)
        assertTrue(IngestionProjection.PRICETRACE_PRICE_OBSERVATION in plan.eligible)
        assertTrue(IngestionProjection.CASHOS_TRANSACTION in plan.eligible)
        assertTrue(roundTripped.purchaseRecords.all(PurchaseRecord::cashOsTransactionEligible))

        assertEquals(
            ReviewDestinationStatus.PLANNED,
            ReviewViewModel.fromCanonical(roundTripped).rows
                .single { it.id == "purchase:purchase-compatible:플랫폼" }
                .destinations.single { it.destination == ReviewDestination.PRICE_TRACE }.status,
        )
        val incompatibleBadge = ReviewViewModel.fromCanonical(roundTripped).rows
            .single { it.id == "purchase:purchase-fractional:플랫폼" }
            .destinations.single { it.destination == ReviewDestination.PRICE_TRACE }
        assertEquals(ReviewDestinationStatus.CONDITION_UNMET, incompatibleBadge.status)
        assertEquals(
            PriceTraceV4SubmissionReason.QUANTITY_POSITIVE_INTEGER_REQUIRED,
            incompatibleBadge.reason,
        )
    }

    @Test
    fun v4RangeIncompatibilitiesFailBeforePriceTraceTransport() = runTest {
        val cases = listOf(
            purchaseRecordForGateway(
                clientKey = "quantity-overflow",
                quantity = (PRICETRACE_V4_MAX_INTEGER + 1L).toDouble(),
                total = PRICETRACE_V4_MAX_INTEGER + 1L,
                netAmount = null,
            ) to PriceTraceV4SubmissionReason.QUANTITY_INTEGER_RANGE_REQUIRED,
            purchaseRecordForGateway(
                clientKey = "line-amount-overflow",
                quantity = 1.0,
                total = 1100,
                unitPrice = PRICETRACE_V4_MAX_INTEGER + 1L,
                grossAmount = null,
                netAmount = null,
            ) to PriceTraceV4SubmissionReason.LINE_AMOUNT_INTEGER_RANGE_REQUIRED,
            purchaseRecordForGateway(
                clientKey = "payment-amount-overflow",
                quantity = 1.0,
                total = 550,
                totalsOverride = PurchaseRecordTotals(
                    grandTotalAmountKrw = PRICETRACE_V4_MAX_INTEGER + 1L,
                    paidAmountKrw = PRICETRACE_V4_MAX_INTEGER + 1L,
                ),
            ) to PriceTraceV4SubmissionReason.PAYMENT_AMOUNT_INTEGER_RANGE_REQUIRED,
        )

        cases.forEach { (record, reason) ->
            val transport = QueueTransport(
                PriceObservationHttpResponse(200, "[{\"purchaseSourceId\":\"unexpected\"}]"),
            )
            val envelope = YeonsikOcrEnvelope(
                mode = IngestionMode.PURCHASE,
                source = IngestionSource("chatgpt", emptyList(), "범위 테스트"),
                review = IngestionReview(
                    status = IngestionReviewStatus.READY,
                    verificationBasis = VerificationBasis.SOURCE_EVIDENCE,
                ),
                schemaVersion = YEONSIK_OCR_V4_SCHEMA,
                purchaseRecords = listOf(record),
            )
            val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
                .submitPurchasePriceObservationsV4("range-${record.clientKey}", envelope)
            assertEquals(reason, (result as PriceTraceCanonicalOutcome.Failure).message)
            assertTrue(transport.requests.isEmpty())
            assertTrue(record.cashOsTransactionEligible)
        }
    }

    @Test
    fun purchaseSourceCanBeSavedWithoutClaimingPriceObservationWhenSellerIsUnknown() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(
                200,
                """[{"purchaseSourceId":"purchase-source-only","observationIds":[],"observationCreated":false,"replayed":false,"deduplicated":false}]""",
            ),
        )
        val record = PurchaseRecord(
            clientKey = "purchase-source-only",
            platform = "쿠팡",
            purchaseKind = PurchaseKind.RETAIL,
            orderedOn = "2026-09-11",
            paidOn = "2026-09-11",
            status = PurchaseRecordStatus.PAID,
            totals = PurchaseRecordTotals(
                subtotalAmountKrw = 1100,
                discountAmountKrw = 0,
                shippingAmountKrw = 0,
                taxAmountKrw = 0,
                grandTotalAmountKrw = 1100,
                paidAmountKrw = 1100,
            ),
            payment = PurchaseRecordPayment(method = "card", status = "paid"),
            lineItems = listOf(
                PurchaseRecordLine(
                    productClientKey = null,
                    description = "판매자 미상 상품",
                    quantity = 1.0,
                    unitPriceAmountKrw = 1100,
                    grossAmountKrw = 1100,
                    netAmountKrw = 1100,
                ),
            ),
            evidence = listOf(
                PurchaseRecordEvidence(
                    sourceType = "order_history",
                    sourceAttachmentIds = listOf("order-history-source-only"),
                    field = "platform",
                    observedValue = "쿠팡",
                ),
            ),
            confidence = 0.9,
        )
        val envelope = YeonsikOcrEnvelope(
            mode = IngestionMode.PURCHASE,
            source = IngestionSource(
                producer = "chatgpt",
                sourceFiles = listOf(
                    SourceAttachment("order-history-source-only", SourceAttachmentType.ORDER_HISTORY),
                ),
            ),
            targets = setOf(IngestionProjection.PRICETRACE_PRICE_OBSERVATION),
            review = IngestionReview(
                status = IngestionReviewStatus.READY,
                verificationBasis = VerificationBasis.SOURCE_EVIDENCE,
            ),
            schemaVersion = YEONSIK_OCR_V4_SCHEMA,
            purchaseRecords = listOf(record),
        )
        val request = ProjectionRequest(
            ingestionId = "source-only-ingestion",
            projection = IngestionProjection.PRICETRACE_PRICE_OBSERVATION,
            canonicalPayload = YeonsikOcrV4Json.encode(envelope),
            idempotencyKey = "source-only-key",
            envelope = envelope,
            localDocumentId = "source-only-document",
        )

        val result = PriceTraceCanonicalProjectionSubmitter(
            PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
        ).submit(request) as ProjectionSubmission.Success

        assertFalse(result.primaryUploaded)
        assertEquals("price_observation_not_created", result.primaryPendingReason)
        val metadata = Json.parseToJsonElement(requireNotNull(result.metadataJson)).jsonObject
        assertEquals(true, metadata["sourceSaved"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals(false, metadata["observationCreated"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals(0, metadata["observationCount"]?.jsonPrimitive?.intOrNull)
        val purchase = Json.parseToJsonElement(requireNotNull(transport.requests.single().body))
            .jsonObject["p_purchase"]!!.jsonObject
        assertEquals(JsonNull, purchase["seller"])
        assertEquals("retail", purchase["purchase_kind"]?.jsonPrimitive?.content)
    }

    @Test
    fun standaloneRetailObservationPreservesUnknownAmountsDateOnlyAndObservedSku() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(200, """{"observationId":"observation-unknowns","replayed":false}"""),
        )
        val candidate = ProductCandidate(
            clientKey = "product-unknowns",
            productName = "Observed Drink",
            brand = "Observed Brand",
            manufacturer = "Observed Foods",
            merchantSku = "SKU-OBSERVED",
            sourceAttachmentIds = listOf("product-photo-unknowns"),
            evidence = listOf(
                ProductCandidateEvidence(
                    sourceAttachmentIds = listOf("product-photo-unknowns"),
                    sourceType = "product_photo",
                    sourceRef = "product-photo-unknowns",
                    field = "merchant_sku",
                    observedValue = "SKU-OBSERVED",
                ),
            ),
        )
        val envelope = YeonsikOcrEnvelope(
            mode = IngestionMode.PACKAGED_PRODUCT,
            source = IngestionSource("chatgpt", emptyList()),
            merchantCandidate = MerchantCandidate(
                name = "Observed Mart",
                businessKind = BusinessKind.RETAIL,
            ),
            productCandidates = listOf(candidate),
            priceObservations = listOf(
                StandalonePriceObservation(
                    clientKey = "price-unknowns",
                    kind = StandalonePriceObservationKind.RETAIL_PURCHASE,
                    productClientKey = candidate.clientKey,
                    observedOn = "2026-09-07",
                    quantity = null,
                    unitPriceAmountMinor = 500,
                    grossAmountMinor = null,
                    discountAmountMinor = null,
                    netAmountMinor = null,
                    sourceAttachmentIds = listOf("product-photo-unknowns"),
                    evidence = listOf(
                        StandalonePriceObservationEvidence(
                            sourceType = "product_photo",
                            sourceAttachmentIds = listOf("product-photo-unknowns"),
                            field = "unit_price_amount_minor",
                            observedValue = "500",
                        ),
                    ),
                    confidence = 0.8,
                ),
            ),
            review = IngestionReview(
                status = IngestionReviewStatus.READY,
                verificationBasis = VerificationBasis.MANUAL_CANONICAL_REVIEW,
            ),
            schemaVersion = YEONSIK_OCR_V3_SCHEMA,
        )

        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitStandalonePriceObservations("unknown-price-key", envelope)
        assertTrue(result is PriceTraceCanonicalOutcome.Failure)
        assertEquals(PriceObservationFailureKind.CONTRACT, (result as PriceTraceCanonicalOutcome.Failure).kind)
        assertEquals("price_observation_net_amount_required", result.message)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun standaloneRestaurantObservationUsesItemAndRestaurantLocationContract() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(200, """{"observationId":"restaurant-observation-1","replayed":false}"""),
        )
        val envelope = YeonsikOcrEnvelope(
            mode = IngestionMode.RESTAURANT,
            source = IngestionSource("chatgpt", emptyList()),
            merchantCandidate = MerchantCandidate(
                name = "Test Noodle House",
                branchName = "Main",
                businessKind = BusinessKind.FOOD_SERVICE,
                sourceNamespace = "demo",
                sourceLocationCode = "restaurant-location-1",
            ),
            priceObservations = listOf(
                StandalonePriceObservation(
                    clientKey = "restaurant-price-1",
                    kind = StandalonePriceObservationKind.RESTAURANT_PURCHASE,
                    itemName = "Noodles",
                    observedOn = "2026-09-07",
                    quantity = StandalonePriceObservationQuantity(1.0, "serving"),
                    unitPriceAmountMinor = 11_000,
                    grossAmountMinor = 11_000,
                    discountAmountMinor = 0,
                    netAmountMinor = 11_000,
                    sourceAttachmentIds = listOf("menu-photo-1"),
                    evidence = listOf(
                        StandalonePriceObservationEvidence(
                            sourceType = "menu_photo",
                            sourceAttachmentIds = listOf("menu-photo-1"),
                            field = "net_amount_minor",
                            observedValue = "11000",
                        ),
                    ),
                    confidence = 0.9,
                ),
            ),
            review = IngestionReview(
                status = IngestionReviewStatus.READY,
                verificationBasis = VerificationBasis.MANUAL_CANONICAL_REVIEW,
            ),
            schemaVersion = YEONSIK_OCR_V3_SCHEMA,
        )

        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitStandalonePriceObservations("restaurant-price-key", envelope)
        val success = result as PriceTraceCanonicalOutcome.Success
        val observationResult = success.response["observations"]!!.jsonArray.single().jsonObject
        assertEquals("restaurant-price-1", observationResult["priceObservationClientKey"]?.jsonPrimitive?.content)
        assertEquals("restaurant-observation-1", observationResult["response"]!!.jsonObject
            ["observationId"]?.jsonPrimitive?.content)

        val request = transport.requests.single()
        val body = Json.parseToJsonElement(requireNotNull(request.body)).jsonObject
        val observation = body["p_observation"]!!.jsonObject
        assertEquals("restaurant_purchase", observation["kind"]?.jsonPrimitive?.content)
        assertEquals("1", observation["quantity"]?.jsonPrimitive?.content)
        assertEquals("restaurant-location-1", observation["merchant"]!!.jsonObject["source_location_code"]?.jsonPrimitive?.content)
        assertFalse(observation["merchant"]!!.jsonObject.containsKey("source_code"))
        assertEquals("Noodles", observation["item"]!!.jsonObject["item_name"]?.jsonPrimitive?.content)
        assertFalse(observation.containsKey("product"))
        assertFalse(observation.containsKey("cashos"))
    }

    @Test
    fun productCandidateSendsObservableFactsAndAcceptsServerIdentityOnly() = runTest {
        val candidate = ProductCandidate(
            clientKey = "product-1",
            productName = "Test cereal",
            brand = "Test brand",
            manufacturer = "Test Foods",
            specification = "Original",
            contentAmount = 500.0,
            contentUnit = "g",
            packageCount = 1,
            variant = "Original",
            barcodes = listOf(ProductCandidateBarcode(type = "ean13", value = "8801234567890")),
            sourceVersion = "chatgpt-vision-v2",
            evidence = listOf(
                ProductCandidateEvidence(
                    sourceAttachmentIds = listOf("product-photo-1"),
                    source = "product photo",
                    sourceType = "product_photo",
                    sourceRef = "product-photo-1",
                    field = "product_name",
                    observedValue = "Test cereal",
                ),
            ),
        )
        val transport = QueueTransport(
            PriceObservationHttpResponse(
                200,
                """{"schemaVersion":"product-candidate.v1","contract":"PRICETRACE_PRODUCT_CANDIDATE","outcome":"catalog_product_reused","catalogProductId":"$CATALOG_PRODUCT_ID","candidateId":"candidate-1","verificationStatus":"verified","productRevision":"sha256:${"c".repeat(64)}"}""",
            ),
        )
        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitProductCandidates("product-candidate-key", listOf(candidate))

        val success = result as PriceTraceCanonicalOutcome.Success
        val products = success.response["products"]!!.jsonArray.single().jsonObject
        assertEquals("product-1", products["clientKey"]?.jsonPrimitive?.content)
        assertEquals(CATALOG_PRODUCT_ID, products["catalogProductId"]?.jsonPrimitive?.content)
        val request = transport.requests.single()
        assertEquals(
            "https://pricetrace.example.com/rest/v1/rpc/submit_product_candidate_v1",
            request.url,
        )
        val body = Json.parseToJsonElement(requireNotNull(request.body)).jsonObject
        val sent = body["p_candidate"]!!.jsonObject
        assertEquals(setOf("p_idempotency_key", "p_candidate"), body.keys)
        assertEquals("PRICETRACE_PRODUCT_CANDIDATE", sent["schema_version"]?.jsonPrimitive?.content)
        assertEquals("product-candidate.v1", sent["contract_version"]?.jsonPrimitive?.content)
        val submissionKey = sent.getValue("client_key").jsonPrimitive.content
        assertTrue(submissionKey.matches(Regex("ocr-product-[0-9a-f]{64}")))
        assertEquals(submissionKey, success.response["productSubmissionKeys"]?.jsonObject?.get("product-1")?.jsonPrimitive?.content)
        assertEquals(JsonNull, sent["sub_brand"])
        val identifier = sent["identifiers"]!!.jsonArray.single().jsonObject
        assertEquals("ean", identifier["scheme"]?.jsonPrimitive?.content)
        assertEquals("8801234567890", identifier["value"]?.jsonPrimitive?.content)
        assertFalse(sent.containsKey("catalog_product_id"))
        assertFalse(sent.containsKey("standard_product_id"))
        assertFalse(sent.containsKey("restaurant_menu_id"))
        assertFalse(sent.containsKey("user_verified"))
        assertFalse(requireNotNull(request.body).contains("access_token"))
    }

    @Test
    fun approvedV4PurchaseRetriesBlockedLegacyCandidateAndUsesItsAcceptedKey() = runTest {
        val productProjection = IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE
        val purchaseProjection = IngestionProjection.PRICETRACE_PRICE_OBSERVATION
        val transport = QueueTransport(
            PriceObservationHttpResponse(200,
                """{"candidateId":"candidate-1","outcome":"catalog_product_reused","catalogProductId":"$CATALOG_PRODUCT_ID"}"""),
            PriceObservationHttpResponse(200, """{"purchaseSourceId":"purchase-source-1","observationCreated":true,"observationIds":["observation-1"]}"""),
        )
        val gateway = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
        val store = InMemoryIngestionSessionStore()
        val useCase = CanonicalIngestionUseCase(store, submitters = mapOf(
            productProjection to PriceTraceProductCandidateProjectionSubmitter(gateway),
            purchaseProjection to PriceTraceCanonicalProjectionSubmitter(gateway),
        ))
        val raw = java.io.File("../examples/yeonsik-ocr.v4.purchase.example.json").readText()
        val parsed = YeonsikOcrV4Json.decode(raw, "approved-v4-product")
        val evidence = parsed.source.sourceFiles.map { LocalEvidence(it.id, it.type, true) }
        val imported = useCase.importJson(raw, "approved-v4-product", evidence = evidence) as CanonicalImportResult.Success
        val id = imported.session.ingestionId
        val confirmed = useCase.confirm(id, imported.envelope, evidence)
        assertTrue(confirmed.result is IngestionStartResult.Success)
        val approved = requireNotNull(store.get(id))
        val oldIdempotencyKey = "pre-update-product-attempt"
        store.save(approved.copy(projections = approved.projections.map { state ->
            when (state.projection) {
                productProjection -> state.copy(
                    status = ProjectionStatus.BLOCKED,
                    idempotencyKey = oldIdempotencyKey,
                    attemptCount = 1,
                    lastError = """{"code":"23505","message":"client_key was already used for another product candidate payload"}""",
                )
                purchaseProjection -> state.copy(status = ProjectionStatus.BLOCKED,
                    lastError = "dependency_pending:pricetrace_product_candidate")
                else -> state
            }
        }))

        val result = useCase.submitSelected(id, confirmed.envelope, setOf(purchaseProjection)).associateBy { it.projection }
        assertEquals(ProjectionStatus.UPLOADED, result.getValue(productProjection).status)
        assertEquals(oldIdempotencyKey, result.getValue(productProjection).idempotencyKey)
        assertEquals(ProjectionStatus.UPLOADED, result.getValue(purchaseProjection).status)
        assertEquals(approved.verifiedCanonicalFingerprint, store.get(id)?.verifiedCanonicalFingerprint)
        val candidate = Json.parseToJsonElement(transport.requests[0].body!!).jsonObject
        val purchase = Json.parseToJsonElement(transport.requests[1].body!!).jsonObject
        val key = candidate.getValue("p_candidate").jsonObject.getValue("client_key").jsonPrimitive.content
        val localKey = confirmed.envelope.productCandidates.single().clientKey
        assertTrue(key != localKey)
        assertEquals(key, purchase.getValue("p_purchase").jsonObject.getValue("items").jsonArray.single().jsonObject
            .getValue("product").jsonObject.getValue("client_key").jsonPrimitive.content)
        assertEquals(localKey, confirmed.envelope.purchaseRecords.single().lineItems.single().productClientKey)
    }

    @Test
    fun legacyPartialSubmissionReplaysAndLaterDocumentsGetDifferentCandidateKeys() = runTest {
        val accepted = PriceObservationHttpResponse(200, """{"candidateId":"existing-candidate","outcome":"pending_review"}""")
        val transport = QueueTransport(
            PriceObservationHttpResponse(409,
                """{"code":"23505","message":"idempotency key was already used for another product candidate"}"""),
            accepted, accepted, accepted,
        )
        val gateway = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
        val candidate = textOnlyEnvelope().productCandidates.single().copy(clientKey = "product-1")
        val result = gateway.submitProductCandidates("document-1", listOf(candidate)) as PriceTraceCanonicalOutcome.Success
        assertEquals("product-1", result.response["productSubmissionKeys"]?.jsonObject?.get("product-1")?.jsonPrimitive?.content)
        assertTrue(gateway.submitProductCandidates("document-2", listOf(candidate)) is PriceTraceCanonicalOutcome.Success)
        assertTrue(gateway.submitProductCandidates("document-2", listOf(candidate)) is PriceTraceCanonicalOutcome.Success)
        val requests = transport.requests.map { Json.parseToJsonElement(it.body!!).jsonObject }
        val keys = requests.map { it.getValue("p_candidate").jsonObject.getValue("client_key").jsonPrimitive.content }
        assertEquals(requests[0]["p_idempotency_key"], requests[1]["p_idempotency_key"])
        assertEquals("product-1", keys[1])
        assertTrue(keys[0] != keys[2])
        assertEquals(keys[2], keys[3])
        assertEquals(requests[2]["p_idempotency_key"], requests[3]["p_idempotency_key"])
    }

    @Test
    fun v4OrderHistoryProductCandidateUsesPriceTraceEvidenceVocabularyAndIdentifiers() = runTest {
        val candidate = ProductCandidate(
            clientKey = "order-history-product-1",
            productName = "Coupang cereal",
            brand = "Brand fact",
            subBrand = "Sub-brand fact",
            manufacturer = "Manufacturer fact",
            specification = "500 g",
            variant = "Original",
            barcodes = listOf(ProductCandidateBarcode(type = "ean13", value = "8801234567890")),
            evidence = listOf(
                ProductCandidateEvidence(
                    sourceAttachmentIds = listOf("order-history-1"),
                    sourceType = "order_history",
                    sourceRef = "order-history-1",
                    field = "product_name",
                    observedValue = "Coupang cereal",
                ),
                ProductCandidateEvidence(
                    sourceAttachmentIds = listOf("order-history-1"),
                    sourceType = "order_history",
                    sourceRef = "order-history-1",
                    field = "brand_name",
                    observedValue = "Brand fact",
                ),
                ProductCandidateEvidence(
                    sourceAttachmentIds = listOf("order-history-1"),
                    sourceType = "order_history",
                    sourceRef = "order-history-1",
                    field = "manufacturer_name",
                    observedValue = "Manufacturer fact",
                ),
                ProductCandidateEvidence(
                    sourceAttachmentIds = listOf("order-history-1"),
                    sourceType = "order_history",
                    sourceRef = "order-history-1",
                    field = "variant_name",
                    observedValue = "Original",
                ),
                ProductCandidateEvidence(
                    sourceAttachmentIds = listOf("order-history-1"),
                    sourceType = "order_history",
                    sourceRef = "order-history-1",
                    field = "specification_text",
                    observedValue = "500 g",
                ),
                ProductCandidateEvidence(
                    sourceAttachmentIds = listOf("order-history-1"),
                    sourceType = "order_history",
                    sourceRef = "order-history-1",
                    field = "barcodes",
                    observedValue = "ean13:8801234567890",
                ),
                ProductCandidateEvidence(
                    sourceAttachmentIds = listOf("order-history-1"),
                    sourceType = "order_history",
                    sourceRef = "order-history-1",
                    field = "sub_brand_name",
                    observedValue = "Sub-brand fact",
                ),
            ),
        )
        val transport = QueueTransport(
            PriceObservationHttpResponse(
                200,
                """{"schemaVersion":"product-candidate.v1","contract":"PRICETRACE_PRODUCT_CANDIDATE","outcome":"pending_review","catalogProductId":null}""",
            ),
        )

        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitProductCandidates("order-history-product-key", listOf(candidate))
        assertTrue(result is PriceTraceCanonicalOutcome.Success)

        val body = Json.parseToJsonElement(requireNotNull(transport.requests.single().body)).jsonObject
        val sent = body["p_candidate"]!!.jsonObject
        assertEquals("Sub-brand fact", sent["sub_brand"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("product_name", "brand", "manufacturer", "variant", "specification", "sub_brand"),
            sent["evidence"]!!.jsonArray.map { it.jsonObject["field"]!!.jsonPrimitive.content },
        )
        assertFalse(sent.toString().contains("brand_name"))
        assertFalse(sent.toString().contains("manufacturer_name"))
        assertFalse(sent.toString().contains("variant_name"))
        assertFalse(sent.toString().contains("specification_text"))
        assertFalse(sent.toString().contains("barcodes"))
        assertFalse(sent.toString().contains("sub_brand_name"))
        val identifier = sent["identifiers"]!!.jsonArray.single().jsonObject
        assertEquals("ean", identifier["scheme"]?.jsonPrimitive?.content)
        assertEquals("8801234567890", identifier["value"]?.jsonPrimitive?.content)
    }

    @Test
    fun textOnlyProductCandidateAndStandalonePricePreserveUserStatementEvidence() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(
                200,
                """{"schemaVersion":"product-candidate.v1","contract":"PRICETRACE_PRODUCT_CANDIDATE","outcome":"pending_review","catalogProductId":null}""",
            ),
            PriceObservationHttpResponse(
                200,
                """{"observationId":"text-only-observation-1","replayed":false}""",
            ),
        )
        val envelope = textOnlyEnvelope()

        val productResult = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .submitProductCandidates("text-only-product-key", envelope.productCandidates)
        assertTrue(productResult is PriceTraceCanonicalOutcome.Success)

        val candidateRequest = transport.requests[0]
        assertEquals(
            "https://pricetrace.example.com/rest/v1/rpc/submit_product_candidate_v1",
            candidateRequest.url,
        )
        val candidateBody = Json.parseToJsonElement(requireNotNull(candidateRequest.body)).jsonObject
        val sentCandidate = candidateBody["p_candidate"]!!.jsonObject
        assertFalse(sentCandidate.containsKey("merchant_sku"))
        val sentEvidence = sentCandidate["evidence"]!!.jsonArray
        assertEquals(2, sentEvidence.size)
        assertTrue(sentEvidence.all {
            it.jsonObject["source_type"]?.jsonPrimitive?.content == "user_statement"
        })
        assertTrue(sentEvidence.all {
            it.jsonObject["source_ref"]?.jsonPrimitive?.content == "user-statement:purchase-20260910-1"
        })
        assertTrue(sentEvidence.all { it.jsonObject["content_hash"] == JsonNull })
        assertFalse(requireNotNull(candidateRequest.body).contains("product-photo"))

        val priceResult = PriceTraceCanonicalProjectionSubmitter(PriceTraceCanonicalGateway(FakeStore(signedIn()), transport))
            .submit(ProjectionRequest(
                ingestionId = "text-only",
                projection = IngestionProjection.PRICETRACE_PRICE_OBSERVATION,
                canonicalPayload = "",
                idempotencyKey = "text-only-price-key",
                envelope = envelope,
                dependencyMetadataJson = mapOf(IngestionProjection.PRICETRACE_PRODUCT_CANDIDATE to
                    (productResult as PriceTraceCanonicalOutcome.Success).response.toString()),
            ))
        assertTrue(priceResult is ProjectionSubmission.Success)

        val priceBody = Json.parseToJsonElement(requireNotNull(transport.requests[1].body)).jsonObject
        val observation = priceBody["p_observation"]!!.jsonObject
        assertEquals("manual_canonical_review", observation["verification_basis"]?.jsonPrimitive?.content)
        assertEquals("KRW", observation["currency"]?.jsonPrimitive?.content)
        assertEquals(JsonNull, observation["gross_price"])
        assertEquals(JsonNull, observation["discount"])
        assertEquals(JsonNull, observation["unit_price"])
        assertEquals("2900", observation["net_price"]?.jsonPrimitive?.content)
        assertFalse(observation.containsKey("source_attachment_ids"))
        assertFalse(observation.containsKey("evidence"))
        val product = observation["product"]!!.jsonObject
        assertEquals(sentCandidate["client_key"], product["product_client_key"])
        assertEquals(JsonNull, product["merchant_sku"])
        assertEquals("브랜드X 닭가슴살", product["product_name"]?.jsonPrimitive?.content)
    }

    @Test
    fun exactProductReadUsesCatalogScopedRpcAndRefreshesExpiredSession() = runTest {
        val revision = "sha256:" + "d".repeat(64)
        val transport = QueueTransport(
            PriceObservationHttpResponse(401, "JWT expired"),
            PriceObservationHttpResponse(
                200,
                """{"access_token":"access-2","refresh_token":"refresh-2","user":{"id":"user-1","email":"user@example.com"}}""",
            ),
            PriceObservationHttpResponse(
                200,
                productReadJson().replace("\"revision\":\"revision-1\"", "\"revision\":\"$revision\"") ,
            ),
        )

        val result = PriceTraceCanonicalGateway(FakeStore(signedIn()), transport)
            .readExactProductRevision(CATALOG_PRODUCT_ID)

        assertEquals(PriceTraceProductReadOutcome.Success(revision), result)
        assertEquals(3, transport.requests.size)
        val readBody = Json.parseToJsonElement(requireNotNull(transport.requests[2].body)).jsonObject
        assertEquals(CATALOG_PRODUCT_ID, readBody["p_catalog_product_id"]?.jsonPrimitive?.content)
        assertEquals(JsonNull, readBody["p_query"])
        assertEquals("Bearer access-2", transport.requests[2].headers["Authorization"])
        assertTrue(transport.requests[1].url.contains("grant_type=refresh_token"))
    }

    @Test
    fun canonicalProjectionSeparatesReceiptAndObservationResults() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(
                200,
                """{"receiptId":"receipt-1","storeId":"store-1","restaurantId":"restaurant-1","restaurantLocationId":"location-1","merchantResolutionStatus":"exact","observationIds":[],"lines":[{"sourceLineId":"line-1","receiptItemId":"item-1","productId":"product-1","storeProductId":"store-product-1","catalogProductId":"catalog-1","restaurantMenuId":"menu-1","observationId":null,"restaurantObservationId":null,"resolutionStatus":"unresolved_catalog"}]}""",
            ),
            PriceObservationHttpResponse(
                200,
                """{"receiptId":"receipt-1","restaurantId":"restaurant-1","restaurantLocationId":"location-1","merchantResolutionStatus":"exact","ocrResolution":{"schemaVersion":"ocr-resolution.v1","status":"resolved","resolutionId":"00000000-0000-4000-8000-000000000001","reasonCode":null,"requiredSourceFacts":[]},"observationIds":["observation-1"],"lines":[{"sourceLineId":"line-1","observationId":"observation-1","restaurantObservationId":null,"restaurantMenuId":"menu-1","catalogProductId":"catalog-1","resolutionStatus":"resolved"}]}""",
            ),
            PriceObservationHttpResponse(
                200,
                """{"receiptId":"receipt-1","merchantResolutionStatus":"exact","observationIds":[],"lines":[{"sourceLineId":"line-1","observationId":null,"restaurantObservationId":null,"resolutionStatus":"unresolved_catalog"}]}""",
            ),
        )
        val submitter = PriceTraceCanonicalProjectionSubmitter(
            PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
        )
        val envelope = YeonsikOcrEnvelope(
            mode = IngestionMode.MERCHANT,
            source = IngestionSource("ocr_app", emptyList()),
            receipt = receipt(),
        )
        fun request(projection: IngestionProjection) = ProjectionRequest(
            ingestionId = "ingestion-1",
            projection = projection,
            canonicalPayload = YeonsikOcrEnvelopeJson.encode(envelope),
            resolvedIdentity = null,
            idempotencyKey = "projection-key-" + projection.wireValue,
            envelope = envelope,
            localDocumentId = "ocr-local-only",
            revisionSeq = 1,
            canonicalFingerprint = "a".repeat(64),
        )

        val receiptResult = submitter.submit(request(IngestionProjection.PRICETRACE_RECEIPT))
            as ProjectionSubmission.Success
        assertTrue(receiptResult.primaryUploaded)
        assertTrue(receiptResult.requiresReview)
        assertTrue(receiptResult.alsoUploaded.isEmpty())
        assertEquals(
            PriceTraceIdentity(
                receiptId = "receipt-1",
                storeId = "store-1",
                restaurantId = "restaurant-1",
                restaurantLocationId = "location-1",
                merchantResolutionStatus = "exact",
                lines = listOf(
                    PriceTraceLineIdentity(
                        sourceLineId = "line-1",
                        receiptItemId = "item-1",
                        productId = "product-1",
                        storeProductId = "store-product-1",
                        catalogProductId = "catalog-1",
                        restaurantMenuId = "menu-1",
                        resolutionStatus = "unresolved_catalog",
                    ),
                ),
            ),
            PriceTraceIdentityJson.tryDecode(receiptResult.metadataJson),
        )

        val completeObservationResult = submitter.submit(request(IngestionProjection.PRICETRACE_PRICE_OBSERVATION))
            as ProjectionSubmission.Success
        assertTrue(completeObservationResult.primaryUploaded)
        assertEquals(
            setOf(IngestionProjection.PRICETRACE_RECEIPT),
            completeObservationResult.alsoUploaded,
        )

        val incompleteObservationResult = submitter.submit(request(IngestionProjection.PRICETRACE_PRICE_OBSERVATION))
            as ProjectionSubmission.Success
        assertFalse(incompleteObservationResult.primaryUploaded)
        assertTrue(incompleteObservationResult.requiresReview)
        assertEquals(
            setOf(IngestionProjection.PRICETRACE_RECEIPT),
            incompleteObservationResult.alsoUploaded,
        )
        assertEquals("price_observation_incomplete", incompleteObservationResult.primaryPendingReason)
    }

    @Test
    fun benefit_lines_are_sent_with_the_receipt_but_excluded_from_normal_observations() = runTest {
        val transport = QueueTransport(
            PriceObservationHttpResponse(
                200,
                """{"receiptId":"receipt-benefit","storeId":"store-1","restaurantId":"restaurant-1","restaurantLocationId":"location-1","observationIds":["observation-1"],"lines":[{"sourceLineId":"review-line","receiptItemId":"item-review","productId":"product-review","storeProductId":"store-product-review","catalogProductId":"catalog-review","restaurantMenuId":"menu-review","observationId":null,"restaurantObservationId":null,"resolutionStatus":"semantic_only"},{"sourceLineId":"line-1","receiptItemId":"item-1","productId":"product-1","storeProductId":"store-product-1","catalogProductId":"catalog-1","restaurantMenuId":"menu-1","observationId":"observation-1","restaurantObservationId":null,"resolutionStatus":"resolved"}]}""",
            ),
        )
        val submitter = PriceTraceCanonicalProjectionSubmitter(
            PriceTraceCanonicalGateway(FakeStore(signedIn()), transport),
        )
        val sourceReceipt = receipt().copy(
            merchant = receipt().merchant.copy(businessKind = BusinessKind.FOOD_SERVICE),
            lineItems = listOf(
                receipt().lineItems.single().copy(
                    id = "review-line",
                    description = "리뷰 이벤트",
                    netAmountMinor = 100,
                    foodService = ReceiptFoodService(
                        role = FoodServiceRole.OPTION,
                        appliesToLineId = "line-1",
                        benefitKind = ReceiptBenefitKind.REVIEW_EVENT,
                    ),
                ),
                receipt().lineItems.single().copy(id = "line-1"),
            ),
        )
        val envelope = YeonsikOcrEnvelope(
            mode = IngestionMode.RESTAURANT,
            source = IngestionSource("ocr_app", emptyList()),
            receipt = sourceReceipt,
        )
        val result = submitter.submit(
            ProjectionRequest(
                ingestionId = "benefit-ingestion",
                projection = IngestionProjection.PRICETRACE_PRICE_OBSERVATION,
                canonicalPayload = "{}",
                idempotencyKey = "benefit-projection",
                envelope = envelope,
            ),
        ) as ProjectionSubmission.Success

        assertTrue(result.primaryUploaded)
        assertEquals(setOf(IngestionProjection.PRICETRACE_RECEIPT), result.alsoUploaded)
        val requestReceipt = Json.parseToJsonElement(requireNotNull(transport.requests.single().body))
            .jsonObject["p_receipt"]!!.jsonObject
        val reviewLine = requestReceipt["line_items"]!!.jsonArray
            .single { it.jsonObject["id"]!!.jsonPrimitive.content == "review-line" }.jsonObject
        assertEquals(
            "review_event",
            reviewLine["food_service"]!!.jsonObject["benefit_kind"]!!.jsonPrimitive.content,
        )
        assertEquals("100", reviewLine["net_amount_minor"]!!.jsonPrimitive.content)
    }

    private fun purchaseRecordForGateway(
        clientKey: String,
        quantity: Double,
        total: Long,
        unitPrice: Long? = null,
        grossAmount: Long? = total,
        netAmount: Long? = total,
        totalsOverride: PurchaseRecordTotals? = null,
    ) = PurchaseRecord(
        clientKey = clientKey,
        platform = "쿠팡",
        seller = "공식 판매자",
        sellerBusinessKind = "retail",
        purchaseKind = PurchaseKind.RETAIL,
        orderedOn = "2026-09-11",
        paidOn = "2026-09-11",
        status = PurchaseRecordStatus.PAID,
        totals = totalsOverride ?: PurchaseRecordTotals(
            subtotalAmountKrw = total,
            discountAmountKrw = 0,
            shippingAmountKrw = 0,
            taxAmountKrw = 0,
            grandTotalAmountKrw = total,
            paidAmountKrw = total,
        ),
        payment = PurchaseRecordPayment(method = "card", status = "paid"),
        lineItems = listOf(
            PurchaseRecordLine(
                productClientKey = "$clientKey-product",
                description = "상품 $clientKey",
                quantity = quantity,
                unitPriceAmountKrw = unitPrice ?: when {
                    quantity == 0.5 -> 1000
                    quantity > PRICETRACE_V4_MAX_INTEGER.toDouble() -> 1
                    else -> 550
                },
                grossAmountKrw = grossAmount,
                discountAmountKrw = 0,
                netAmountKrw = netAmount,
            ),
        ),
        evidence = listOf(
            PurchaseRecordEvidence("user_statement", field = "quantity", observedValue = quantity.toString()),
        ),
        confidence = 0.98,
    )

    private fun receipt() = ReceiptV2(
        document = ReceiptDocument(
            id = null,
            localDocumentId = "ocr-local-only",
            type = "receipt",
            status = ReceiptStatus.FINAL,
            issuedOn = "2026-08-27",
            issuedAt = "2026-08-27T12:34:00+09:00",
            currency = "KRW",
            fulfillment = ReceiptFulfillment(
                type = ReceiptFulfillmentType.DINE_IN,
                evidence = ReceiptFulfillmentEvidence.PRINTED,
            ),
            source = ReceiptSource(
                captureMethod = "ocr",
                originalDocumentId = "source-document-1",
                sourceImages = listOf("private-image"),
                transcriptionStatus = TranscriptionStatus.USER_VERIFIED,
                notes = listOf("parser_version=test"),
                rawText = "private raw text",
            ),
        ),
        merchant = ReceiptMerchant(
            name = "Test Mart",
            branchName = "Main",
            businessKind = BusinessKind.RETAIL,
            retailChannel = RetailChannel.REGULAR,
            catalogNamespace = null,
            merchantId = null,
            businessRegistrationNumber = "123-45-67890",
            address = "서울시 중구 테스트로 1",
            phone = "02-1234-5678",
        ),
        lineItems = listOf(
            ReceiptV2LineItem(
                id = "line-1",
                type = ReceiptLineType.PRODUCT,
                description = "Coffee",
                sourceLineReferences = listOf("source-line-1"),
                identifiers = listOf(ReceiptIdentifier("merchant_sku", "SKU-1")),
                quantity = ReceiptQuantity("1"),
                unitPriceAmountMinor = 1590,
                grossAmountMinor = 1590,
                discountAmountMinor = 0,
                taxAmountMinor = 0,
                netAmountMinor = 1590,
                confidence = ConfidenceLevel.USER_VERIFIED,
                taxRatePercent = null,
            ),
        ),
        totals = ReceiptV2Totals(
            itemsGrossAmountMinor = 1590,
            discountAmountMinor = 0,
            taxAmountMinor = 0,
            feeAmountMinor = 0,
            tipAmountMinor = 0,
            roundingAmountMinor = 0,
            grandTotalAmountMinor = 1590,
        ),
        payments = listOf(
            ReceiptV2Payment(
                method = "card",
                amountMinor = 1590,
                status = "paid",
                reference = "private-payment-reference",
            ),
        ),
    )

    private fun signedIn() = PriceTraceSupabaseConfig(
        url = "https://pricetrace.example.com",
        publishableKey = "price-trace-publishable-key",
        userId = "user-1",
        email = "user@example.com",
        accessToken = "access-token",
        refreshToken = "refresh-token",
    )

    private fun textOnlyEnvelope(): YeonsikOcrEnvelope {
        val file = sequenceOf(
            java.io.File("examples", "yeonsik-ocr.v3.text-only-retail.example.json"),
            java.io.File("../examples", "yeonsik-ocr.v3.text-only-retail.example.json"),
        ).firstOrNull(java.io.File::isFile) ?: error("text-only retail example not found")
        return YeonsikOcrV3Json.decode(file.readText(), "gateway-text-only").copy(
            review = IngestionReview(
                status = IngestionReviewStatus.READY,
                verificationBasis = VerificationBasis.MANUAL_CANONICAL_REVIEW,
            ),
        )
    }

    private fun productReadJson() =
        """{"schemaVersion":"product-read.v1","namespace":"pricetrace","revision":"revision-1","products":[{"standardProduct":{"id":"$STANDARD_PRODUCT_ID","name":"Coffee","brand":null,"updatedAt":"2026-08-01T00:00:00Z"},"catalogProduct":{"id":"$CATALOG_PRODUCT_ID","name":"Coffee 500g","specificationText":"500g","contentAmount":500,"contentUnit":"g","packageCount":1,"referenceUnit":"g","listingReferenceUrl":null,"updatedAt":"2026-08-01T00:00:00Z"},"sellerProducts":[],"observations":[] }]}"""

    private class QueueTransport(
        vararg responses: PriceObservationHttpResponse,
    ) : PriceObservationHttpTransport {
        private val responses = ArrayDeque(responses.toList())
        val requests = mutableListOf<PriceObservationHttpRequest>()

        override suspend fun execute(request: PriceObservationHttpRequest): PriceObservationHttpResponse {
            requests += request
            return responses.removeFirst()
        }
    }

    private class FakeStore(initial: PriceTraceSupabaseConfig) : PriceTraceSupabaseStore {
        private var config = initial

        override fun read(): PriceTraceSupabaseConfig = config

        override fun saveConnection(url: String, publishableKey: String): Result<PriceTraceSupabaseConfig> =
            runCatching {
                config = config.copy(url = url, publishableKey = publishableKey)
                config
            }

        override fun saveSession(
            userId: String,
            email: String,
            accessToken: String,
            refreshToken: String,
        ): Result<PriceTraceSupabaseConfig> = runCatching {
            config = config.copy(
                userId = userId,
                email = email,
                accessToken = accessToken,
                refreshToken = refreshToken,
            )
            config
        }

        override fun clearSession(): Boolean {
            config = config.copy(userId = "", email = "", accessToken = "", refreshToken = "")
            return true
        }
    }

    private companion object {
        const val CATALOG_PRODUCT_ID = "22222222-2222-4222-8222-222222222222"
        const val STANDARD_PRODUCT_ID = "44444444-4444-4444-8444-444444444444"
    }
}
