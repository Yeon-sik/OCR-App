package com.pricetrace.receiptocr.pricetrace

import com.pricetrace.receiptscanner.domain.StableIds
import com.pricetrace.receiptscanner.ingestion.*
import kotlinx.serialization.json.*

data class PriceTraceCandidateRevision(val logicalClientKey: String, val authorityClientKey: String, val sourceRevisionFingerprint: String)

/** One source builder drives both the revision hash and the final PT request. */
object PriceTraceCandidatePayload {
    private val documentScopedAuthority = Regex("ocr-product-[0-9a-f]{64}")

    fun revision(candidate: ProductCandidate): PriceTraceCandidateRevision {
        val material = buildJsonObject { put("logical_client_key", candidate.clientKey); put("source", sorted(source(candidate))) }
        val hash = StableIds.sha256(material.toString())
        return PriceTraceCandidateRevision(candidate.clientKey, "ocrpc-r1-$hash", hash)
    }
    fun wire(candidate: ProductCandidate, authorityKey: String = revision(candidate).authorityClientKey): JsonObject =
        JsonObject(source(candidate) + ("client_key" to JsonPrimitive(authorityKey)))
    private fun sorted(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.toSortedMap().mapValues { sorted(it.value) })
        is JsonArray -> JsonArray(value.map(::sorted))
        else -> value
    }
    /** Accepted keys are recovered by explicit logical key, never response array order. */
    fun acceptedKeys(metadata: String?, candidates: List<ProductCandidate>? = null): Map<String, String> {
        val root = metadata?.let { runCatching { Json.parseToJsonElement(it) as JsonObject }.getOrNull() } ?: return emptyMap()
        val rows = listOf("responses", "products").flatMap { (root[it] as? JsonArray).orEmpty() }
        val current = candidates?.associateBy(ProductCandidate::clientKey)
        val keys = linkedMapOf<String,String>()
        rows.forEach { element ->
            val row = element as? JsonObject ?: return@forEach
            val logical = metadataText(row, "clientKey") ?: return@forEach
            val sourceFingerprint = metadataText(row, "sourceRevisionFingerprint") ?: return@forEach
            if (!hasAcceptedIdentity(row)) return@forEach
            val authority = metadataAuthority(row, logical) ?: return@forEach
            val documentScoped = hasSubmittedKey(root, logical, authority)
            if (current != null) {
                val candidate = current[logical] ?: return@forEach
                if (sourceFingerprint != revision(candidate).sourceRevisionFingerprint) return@forEach
                require(isAcceptedAuthorityForCandidate(candidate, authority, sourceFingerprint, documentScoped)) { "invalid_candidate_authority_key" }
            } else {
                // 현재 후보 없이 읽을 때도 metadata 내부의 logical/revision 두 identity만 허용한다.
                require(sourceFingerprint.matches(Regex("[0-9a-f]{64}")) &&
                    (authority == logical || authority == "ocrpc-r1-$sourceFingerprint" || documentScoped)) { "invalid_candidate_authority_key" }
            }
            require(keys[logical] == null || keys[logical] == authority) { "conflicting_candidate_authority_key" }
            keys[logical] = authority
        }
        return keys
    }

    /** Aggregate workflow resets must retain only independently accepted, exact-source candidates. */
    fun preserveCurrentCandidateAuthorityMetadata(metadata: String?, candidates: List<ProductCandidate>): String? {
        val root = metadata?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return null
        val current = candidates.associateBy(ProductCandidate::clientKey)
        val arrays = listOf("responses", "products").associateWith { field ->
            JsonArray((root[field] as? JsonArray).orEmpty().filter { element ->
                val row = element as? JsonObject ?: return@filter false
                val logical = metadataText(row, "clientKey") ?: return@filter false
                val candidate = current[logical] ?: return@filter false
                val authority = metadataAuthority(row, logical) ?: return@filter false
                hasAcceptedIdentity(row) && isAcceptedAuthorityForCandidate(candidate, authority,
                    metadataText(row, "sourceRevisionFingerprint"), hasSubmittedKey(root, logical, authority))
            })
        }
        if (arrays.values.all { it.isEmpty() }) return null
        val submittedKeys = arrays.values.flatten().mapNotNull { element ->
            val row = element.jsonObject
            val logical = metadataText(row, "clientKey") ?: return@mapNotNull null
            val authority = metadataAuthority(row, logical) ?: return@mapNotNull null
            if (hasSubmittedKey(root, logical, authority)) logical to JsonPrimitive(authority) else null
        }.toMap()
        val preserved = buildJsonObject {
            if (submittedKeys.isNotEmpty()) put("productSubmissionKeys", JsonObject(submittedKeys))
            put("schemaVersion", "product-candidate.v1"); put("contract", "PRICETRACE_PRODUCT_CANDIDATE")
            arrays.forEach { (field, rows) -> put(field, rows) }
        }
        acceptedKeys(preserved.toString(), candidates) // Reject conflicting duplicate representations.
        return preserved.toString()
    }

    private fun isAcceptedAuthorityForCandidate(candidate: ProductCandidate, authority: String,
        storedSourceRevisionFingerprint: String?, documentScoped: Boolean): Boolean {
        val current = revision(candidate)
        // 승인된 legacy key는 UUID 모양이어도 유지하며, source가 바뀌면 재사용하지 않는다.
        return storedSourceRevisionFingerprint == current.sourceRevisionFingerprint &&
            (authority == candidate.clientKey || authority == current.authorityClientKey || documentScoped)
    }

    private fun hasSubmittedKey(root: JsonObject, logical: String, authority: String): Boolean {
        val keys = root["productSubmissionKeys"] as? JsonObject ?: return false
        return documentScopedAuthority.matches(authority) && metadataText(keys, logical) == authority
    }

    private fun metadataText(row: JsonObject, key: String) =
        (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun hasAcceptedIdentity(row: JsonObject) =
        listOf("candidateId", "catalogProductId", "catalog_product_id").any { !metadataText(row, it).isNullOrBlank() }

    private fun metadataAuthority(row: JsonObject, logical: String): String? = when {
        "priceTraceAuthorityClientKey" in row -> metadataText(row, "priceTraceAuthorityClientKey")
        "productClientKey" in row -> metadataText(row, "productClientKey")
        else -> logical
    }

    /** Add a baseline only when Core has proved the saved canonical source is unchanged. */
    fun annotateCurrentLegacySource(metadata: String, candidates: List<ProductCandidate>): String {
        val root = runCatching { Json.parseToJsonElement(metadata).jsonObject }.getOrNull() ?: return metadata
        val byKey = candidates.associateBy(ProductCandidate::clientKey)
        var changed = false
        val updated = root.toMutableMap()
        for (field in listOf("responses", "products")) {
            val rows = root[field] as? JsonArray ?: continue
            updated[field] = JsonArray(rows.map { element ->
                val row = element as? JsonObject ?: return@map element
                val candidate = byKey[(row["clientKey"] as? JsonPrimitive)?.contentOrNull] ?: return@map row
                if ("sourceRevisionFingerprint" in row) return@map row
                changed = true
                val authority = (root["productSubmissionKeys"] as? JsonObject)?.get(candidate.clientKey) as? JsonPrimitive
                JsonObject(row + mapOf(
                    "sourceRevisionFingerprint" to JsonPrimitive(revision(candidate).sourceRevisionFingerprint),
                    "priceTraceAuthorityClientKey" to (authority ?: JsonPrimitive(metadataAuthority(row, candidate.clientKey) ?: candidate.clientKey)),
                ))
            })
        }
        return if (changed) JsonObject(updated).toString() else metadata
    }

    /** Legacy display/artifact hashes may sort arrays or collide on delimiter-containing facts. */
    fun changedSourceKeys(metadata: String?, candidates: List<ProductCandidate>): Set<String> {
        val root = metadata?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return emptySet()
        val fingerprints = candidates.associate { it.clientKey to revision(it).sourceRevisionFingerprint }
        return listOf("responses", "products").flatMap { (root[it] as? JsonArray).orEmpty() }
            .mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                val key = (row["clientKey"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val stored = (row["sourceRevisionFingerprint"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                key.takeIf { fingerprints[key] != stored }
            }.toSet()
    }
    fun source(candidate: ProductCandidate): JsonObject = buildJsonObject {
        put("schema_version", JsonPrimitive("PRICETRACE_PRODUCT_CANDIDATE"))
        put("contract_version", JsonPrimitive("product-candidate.v1"))
        put("source_app", JsonPrimitive("pricetrace_ocr_app"))
        put("sub_brand", candidate.subBrand?.let(::JsonPrimitive) ?: JsonNull)
        put("source_version", candidate.sourceVersion?.let(::JsonPrimitive) ?: JsonNull)
        put("candidate_type", JsonPrimitive(candidate.candidateType))
        put("product_name", JsonPrimitive(candidate.productName))
        put("brand", candidate.brand?.let(::JsonPrimitive) ?: JsonNull)
        put("manufacturer", candidate.manufacturer?.let(::JsonPrimitive) ?: JsonNull)
        put("specification", candidate.specification?.let(::JsonPrimitive) ?: JsonNull)
        put("content_amount", candidate.contentAmount?.let(::JsonPrimitive) ?: JsonNull)
        put("content_unit", candidate.contentUnit?.let(::JsonPrimitive) ?: JsonNull)
        put("package_count", candidate.packageCount?.let(::JsonPrimitive) ?: JsonNull)
        put("variant", candidate.variant?.let(::JsonPrimitive) ?: JsonNull)
        put("identifiers", JsonArray(candidateIdentifiers(candidate)))
        put("evidence", JsonArray(candidate.evidence.mapNotNull { evidence ->
            val field = priceTraceProductCandidateEvidenceField(evidence)
            if (field == null) {
                null
            } else {
                val sourceRef = evidence.sourceRef?.takeIf(String::isNotBlank)
                    ?: evidence.source?.takeIf(String::isNotBlank)
                    ?: evidence.sourceAttachmentIds.firstOrNull()
                    ?: error("product candidate evidence source_ref is required")
                buildJsonObject {
                    put("source_type", JsonPrimitive(evidence.sourceType))
                    put("source_ref", JsonPrimitive(sourceRef))
                    put("field", JsonPrimitive(field))
                    put("observed_value", evidence.observedValue?.let(::JsonPrimitive) ?: JsonNull)
                    put("content_hash", evidence.contentHash?.let(::JsonPrimitive) ?: JsonNull)
                }
            }
        }))
        put("provenance", buildJsonObject {
            candidate.evidence.firstOrNull()?.sourceAttachmentIds?.firstOrNull()
                ?.let { put("capture_id", JsonPrimitive(it)) }
            put("extraction_method", JsonPrimitive("mixed"))
            put("extractor", JsonPrimitive("ocr-app"))
            candidate.sourceVersion?.let { put("extractor_version", JsonPrimitive(it)) }
            candidate.sourceVersion?.let { put("source_revision", JsonPrimitive(it)) }
        })
    }

    /** Normalize only the V4 order-history aliases at the PriceTrace boundary. */
    private fun priceTraceProductCandidateEvidenceField(
        evidence: ProductCandidateEvidence,
    ): String? = if (evidence.sourceType != "order_history") {
        evidence.field
    } else {
        when (evidence.field) {
            "brand_name" -> "brand"
            "manufacturer_name" -> "manufacturer"
            "variant_name" -> "variant"
            "specification_text" -> "specification"
            "sub_brand_name" -> "sub_brand"
            "barcodes" -> null
            else -> evidence.field
        }
    }

    private fun candidateIdentifiers(candidate: ProductCandidate): List<JsonObject> {
        return candidate.barcodes.map { barcode -> buildJsonObject {
            put("scheme", JsonPrimitive(priceTraceIdentifierScheme(barcode)))
            put("value", JsonPrimitive(barcode.value))
        }}
    }

    /** Convert the Project's barcode observation type to PriceTrace's existing identifier scheme. */
    fun priceTraceIdentifierScheme(barcode: ProductCandidateBarcode): String =
        when (barcode.type.lowercase().replace("-", "").replace("_", "")) {
            "ean", "ean8", "ean13" -> "ean"
            "upc", "upca", "upce" -> "upc"
            "gtin", "gtin8", "gtin12", "gtin13", "gtin14", "barcode" -> "gtin"
            else -> when (barcode.value.filterNot { it == ' ' || it == '-' }.length) {
                8, 13 -> "ean"
                12 -> "upc"
                14 -> "gtin"
                else -> error("unsupported product candidate barcode type: ${barcode.type}")
            }
        }

}
