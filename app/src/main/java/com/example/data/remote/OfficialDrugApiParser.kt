package com.example.data.remote

import com.example.core.PureJson
import com.example.core.UrlSecurityValidator
import com.example.data.local.CommercialProductEntity
import com.example.data.model.DrugRecord
import com.example.data.model.DrugReference
import com.example.data.model.SourceAccessType
import com.example.data.model.SourceAttribution
import java.net.URLEncoder

enum class DrugFetchErrorCode {
    EMPTY_QUERY,
    NO_REGULATORY_RECORD,
    FORCE_OFFLINE,
}

data class OnlineDrugFetchResult(
    val drugRecord: DrugRecord?,
    val retrievedProducts: List<CommercialProductEntity> = emptyList(),
    val retrievedFromApis: List<String> = emptyList(),
    val sourceAttributions: List<SourceAttribution> = emptyList(),
    val medlinePlusSummary: String? = null,
    val errorMessage: String? = null,
    val errorCode: DrugFetchErrorCode? = null,
)

/**
 * Pure-Kotlin official regulatory JSON response parser & query resolver.
 * Supports FDA OpenFDA Label, FDA Drugs@FDA, OpenFDA NDC, DailyMed SPL/Media,
 * NLM RxNorm (BN/IN/SBD/SCD), MedlinePlus Connect (RxCUI/NDC HL7 JSON),
 * and NCBI PubMed responses without ever fabricating fields.
 */
object OfficialDrugApiParser {

    const val MEDLINE_PLUS_RXNORM_OID = "2.16.840.1.113883.6.88"
    const val MEDLINE_PLUS_NDC_OID = "2.16.840.1.113883.6.69"

    fun buildMedlinePlusConnectUrl(
        codeSystemOid: String,
        code: String,
        displayName: String? = null,
    ): String? {
        val cleanCode = code.trim()
        if (cleanCode.isBlank()) return null
        val enc = { s: String -> URLEncoder.encode(s.trim(), "UTF-8") }
        return buildString {
            append("https://connect.medlineplus.gov/service")
            append("?mainSearchCriteria.v.cs=").append(enc(codeSystemOid))
            append("&mainSearchCriteria.v.c=").append(enc(cleanCode))
            if (!displayName.isNullOrBlank()) {
                append("&mainSearchCriteria.v.dn=").append(enc(displayName))
            }
            // MedlinePlus Connect officially supports "en" and "es" only
            append("&informationRecipient.languageCode.c=en")
            append("&knowledgeResponseType=application/json")
        }
    }

    private val fdaQuerySynonyms = mapOf(
        "paracetamol" to "acetaminophen",
        "salbutamol" to "albuterol",
        "frusemide" to "furosemide",
        "lignocaine" to "lidocaine",
        "adrenaline" to "epinephrine",
        "aciclovir" to "acyclovir",
        "amoxycillin" to "amoxicillin",
    )

    /**
     * Resolves clean English regulatory search terms from user query & optional local catalog record.
     * Avoids sending un-searchable formats like "Paracetamol (Acetaminophen)" literally to OpenFDA.
     */
    fun buildSearchTerms(rawQuery: String, existingSeed: DrugRecord?): List<String> {
        val candidates = linkedSetOf<String>()
        fun addTerm(raw: String?) {
            val cleaned = raw?.trim()?.takeIf { it.isNotBlank() } ?: return
            // Strip parenthetical alternatives like "Paracetamol (Acetaminophen)" -> both parts
            val parenMatch = Regex("^(.+?)\\s*\\(([^)]+)\\)$").find(cleaned)
            if (parenMatch != null) {
                val primary = parenMatch.groupValues[1].trim()
                val secondary = parenMatch.groupValues[2].trim()
                if (primary.isNotBlank() && isAsciiSearchable(primary)) candidates.add(primary)
                if (secondary.isNotBlank() && isAsciiSearchable(secondary)) candidates.add(secondary)
            } else if (isAsciiSearchable(cleaned)) {
                candidates.add(cleaned)
            }
            // Handle combination slashes e.g. "Amoxicillin / Clavulanic Acid" -> first primary ingredient
            if (cleaned.contains("/")) {
                cleaned.split("/").firstOrNull()?.trim()?.takeIf { it.isNotBlank() && isAsciiSearchable(it) }?.let {
                    candidates.add(it)
                }
            }
            val lower = cleaned.lowercase()
            fdaQuerySynonyms[lower]?.let { candidates.add(it) }
        }

        if (existingSeed != null) {
            addTerm(existingSeed.genericName)
            addTerm(existingSeed.activeIngredient)
            existingSeed.brandNames.firstOrNull()?.let { addTerm(it) }
        }
        addTerm(rawQuery)

        if (candidates.isEmpty() && rawQuery.isNotBlank()) {
            candidates.add(rawQuery.trim())
        }
        return candidates.toList()
    }

    private fun isAsciiSearchable(text: String): Boolean =
        text.any { it in 'a'..'z' || it in 'A'..'Z' }

    fun mergeOfficialResponses(
        query: String,
        verifiedDateIso: String,
        existingSeed: DrugRecord?,
        fdaLabelJsonRaw: String? = null,
        drugsFdaJsonRaw: String? = null,
        openFdaNdcJsonRaw: String? = null,
        dailyMedSplJsonRaw: String? = null,
        dailyMedMediaJsonRaw: String? = null,
        rxNavDrugsJsonRaw: String? = null,
        rxNavRelatedJsonRaw: String? = null,
        medlinePlusJsonRaw: String? = null,
        pubMedSearchJsonRaw: String? = null,
        pubMedSummaryJsonRaw: String? = null,
    ): OnlineDrugFetchResult {
        val apisUsed = mutableListOf<String>()
        val attributions = mutableListOf<SourceAttribution>()
        val references = mutableListOf<DrugReference>()
        val products = mutableListOf<CommercialProductEntity>()
        var medlinePlusSummaryText: String? = null

        if (existingSeed != null) {
            val importLabel = if (existingSeed.yemenCatalog) {
                "Yemen / Bundled Verified Regulatory Catalog"
            } else {
                "Local Imported Regulatory Catalog"
            }
            attributions.add(
                SourceAttribution(
                    name = importLabel,
                    organization = "AbudRX Local Regulatory Catalog",
                    accessType = SourceAccessType.OFFICIAL_DATA_IMPORT,
                    detail = "Verified local catalog baseline (${existingSeed.verifiedDate})",
                )
            )
        }

        var genericName = existingSeed?.genericName.orEmpty()
        val brandNames = existingSeed?.brandNames?.toMutableList() ?: mutableListOf()
        var activeIngredient = existingSeed?.activeIngredient.orEmpty()
        var pharmClass = existingSeed?.pharmaceuticalClass.orEmpty()
        val therapeuticClass = existingSeed?.therapeuticClass.orEmpty()
        val strengths = existingSeed?.strengths?.toMutableList() ?: mutableListOf()
        val dosageForms = existingSeed?.dosageForms?.toMutableList() ?: mutableListOf()
        val manufacturers = existingSeed?.manufacturers?.toMutableList() ?: mutableListOf()
        var indications = existingSeed?.indications.orEmpty()
        var contraindications = existingSeed?.contraindications.orEmpty()
        var adverseEffects = existingSeed?.adverseEffects.orEmpty()
        var drugInteractions = existingSeed?.drugInteractions.orEmpty()
        var precautions = existingSeed?.precautions.orEmpty()
        var storageInfo = existingSeed?.storageInfo.orEmpty()
        var resolvedImageUrl = existingSeed?.imageUrl

        fun addDistinctIgnoreCase(target: MutableList<String>, value: String?) {
            val clean = value?.trim()?.takeIf { it.isNotBlank() } ?: return
            if (target.none { it.equals(clean, ignoreCase = true) }) {
                target.add(clean)
            }
        }

        // 1. OpenFDA Drug Label API
        val fdaRoot = fdaLabelJsonRaw?.let { PureJson.parseObject(it) }
        val fdaResults = fdaRoot?.get("results") as? List<*>
        val targetMatchTerms = buildSearchTerms(query, existingSeed).map { it.lowercase() }
        val firstFda = selectBestFdaLabel(fdaResults, targetMatchTerms)
        if (firstFda != null) {
            apisUsed.add("FDA OpenFDA Label")
            attributions.add(
                SourceAttribution(
                    name = "FDA OpenFDA Label",
                    organization = "U.S. FDA",
                    accessType = SourceAccessType.LIVE_CONNECTOR,
                    detail = "api.fda.gov/drug/label.json",
                )
            )
            val openFda = firstFda["openfda"] as? Map<*, *>
            val fdaGeneric = stringList(openFda, "generic_name").firstOrNull()
            if (genericName.isBlank() && !fdaGeneric.isNullOrBlank()) {
                genericName = formatTitleCase(fdaGeneric)
            }
            stringList(openFda, "brand_name").forEach { addDistinctIgnoreCase(brandNames, formatTitleCaseIfUpper(it)) }
            stringList(openFda, "substance_name").takeIf { it.isNotEmpty() }?.let { subs ->
                if (activeIngredient.isBlank()) activeIngredient = subs.joinToString(", ") { formatTitleCaseIfUpper(it) }
            }
            stringList(openFda, "pharm_class_epc").takeIf { it.isNotEmpty() }?.let { cls ->
                if (pharmClass.isBlank()) pharmClass = cls.joinToString("; ")
            }
            stringList(openFda, "manufacturer_name").forEach { addDistinctIgnoreCase(manufacturers, it) }
            stringList(openFda, "dosage_form").forEach { addDistinctIgnoreCase(dosageForms, formatTitleCaseIfUpper(it)) }

            firstString(firstFda, "indications_and_usage")?.let { indications = it.take(3500) }
            firstString(firstFda, "contraindications")?.let { contraindications = it.take(3500) }
            firstString(firstFda, "adverse_reactions")?.let { adverseEffects = it.take(3500) }
            firstString(firstFda, "drug_interactions")?.let { drugInteractions = it.take(3500) }
            (firstString(firstFda, "warnings_and_cautions") ?: firstString(firstFda, "precautions"))?.let {
                precautions = it.take(3500)
            }
            firstString(firstFda, "storage_and_handling")?.let { storageInfo = it.take(900) }

            val labelSetId = stringList(openFda, "spl_set_id").firstOrNull()
            val refUrl = if (!labelSetId.isNullOrBlank()) {
                "https://dailymed.nlm.nih.gov/dailymed/drugInfo.cfm?setid=$labelSetId"
            } else {
                "https://labels.fda.gov/"
            }
            references.add(
                DrugReference(
                    title = "FDA Drug Label: ${fdaGeneric?.let(::formatTitleCase) ?: genericName.ifBlank { query }}",
                    organization = "U.S. FDA",
                    url = refUrl,
                    officialRegulatory = true,
                    accessType = SourceAccessType.REFERENCE_LINK,
                )
            )
        }

        // 2. FDA Drugs@FDA (Official Approved Brand & Generic Products)
        val drugsFdaRoot = drugsFdaJsonRaw?.let { PureJson.parseObject(it) }
        val rawDrugsFdaResults = drugsFdaRoot?.get("results") as? List<*>
        val drugsFdaResults = prioritizeDrugsFdaResults(rawDrugsFdaResults, targetMatchTerms)
        if (drugsFdaResults.isNotEmpty()) {
            apisUsed.add("Drugs@FDA")
            attributions.add(
                SourceAttribution(
                    name = "Drugs@FDA",
                    organization = "U.S. FDA",
                    accessType = SourceAccessType.LIVE_CONNECTOR,
                    detail = "api.fda.gov/drug/drugsfda.json",
                )
            )
            drugsFdaResults.take(4).forEachIndexed { rIdx, obj ->
                val appNum = PureJson.cleanNullableString(obj["application_number"]).orEmpty()
                val sponsor = PureJson.cleanNullableString(obj["sponsor_name"]).orEmpty()
                addDistinctIgnoreCase(manufacturers, formatTitleCaseIfUpper(sponsor))
                val prodList = obj["products"] as? List<*> ?: emptyList<Any?>()
                prodList.take(5).forEachIndexed { pIdx, pItem ->
                    val prod = pItem as? Map<*, *> ?: return@forEachIndexed
                    val bName = PureJson.cleanNullableString(prod["brand_name"])?.let(::formatTitleCaseIfUpper).orEmpty()
                    val dForm = PureJson.cleanNullableString(prod["dosage_form"])?.let(::formatTitleCaseIfUpper).orEmpty()
                    val route = PureJson.cleanNullableString(prod["route"])?.let(::formatTitleCaseIfUpper).orEmpty()
                    val ingArr = prod["active_ingredients"] as? List<*> ?: emptyList<Any?>()
                    val ingStrength = ingArr.mapNotNull { ing ->
                        val im = ing as? Map<*, *> ?: return@mapNotNull null
                        val s = PureJson.cleanNullableString(im["strength"])
                            ?.replace(Regex("\\s*\\*\\*Federal Register determination.*$", RegexOption.IGNORE_CASE), "")
                            ?.trim()
                            ?.takeIf { it.isNotBlank() }
                        val n = PureJson.cleanNullableString(im["name"])
                        if (activeIngredient.isBlank() && !n.isNullOrBlank()) {
                            activeIngredient = formatTitleCaseIfUpper(n)
                        }
                        s?.also { addDistinctIgnoreCase(strengths, it) }
                    }.joinToString(" / ")

                    addDistinctIgnoreCase(brandNames, bName)
                    addDistinctIgnoreCase(dosageForms, dForm)

                    if (bName.isNotBlank()) {
                        products.add(
                            CommercialProductEntity(
                                productId = "fda_${sanitizeId(appNum.ifBlank { "${rIdx}_$pIdx" })}_${sanitizeId(bName)}_${pIdx}",
                                drugKey = "", // filled once resolvedKey is known
                                brandName = bName,
                                brandNameAr = "",
                                strength = ingStrength.ifBlank { "See FDA label" },
                                dosageForm = dForm.ifBlank { "Formulation" },
                                route = route.ifBlank { "Oral / Systemic" },
                                manufacturer = sponsor.ifBlank { "FDA Approved Sponsor" },
                                country = "USA (FDA)",
                                yemenRegistered = false,
                                verifiedSource = if (appNum.isNotBlank()) "Drugs@FDA ($appNum)" else "Drugs@FDA",
                            )
                        )
                    }
                }
                if (rIdx == 0 && appNum.isNotBlank()) {
                    references.add(
                        DrugReference(
                            title = "Drugs@FDA Approval Record ($appNum)",
                            organization = "U.S. FDA Drugs@FDA",
                            url = "https://www.accessdata.fda.gov/scripts/cder/daf/index.cfm?event=overview.process&ApplNo=${appNum.filter { it.isDigit() }}",
                            officialRegulatory = true,
                            accessType = SourceAccessType.REFERENCE_LINK,
                        )
                    )
                }
            }
        }

        // 3. OpenFDA NDC Directory (Official Packaged Products & Manufacturers)
        val ndcRoot = openFdaNdcJsonRaw?.let { PureJson.parseObject(it) }
        val ndcResults = ndcRoot?.get("results") as? List<*>
        if (!ndcResults.isNullOrEmpty()) {
            apisUsed.add("OpenFDA NDC")
            attributions.add(
                SourceAttribution(
                    name = "OpenFDA NDC",
                    organization = "U.S. FDA",
                    accessType = SourceAccessType.LIVE_CONNECTOR,
                    detail = "api.fda.gov/drug/ndc.json",
                )
            )
            ndcResults.take(5).forEachIndexed { idx, item ->
                val obj = item as? Map<*, *> ?: return@forEachIndexed
                val bName = PureJson.cleanNullableString(obj["brand_name"])?.let(::formatTitleCaseIfUpper).orEmpty()
                val gName = PureJson.cleanNullableString(obj["generic_name"])?.let(::formatTitleCaseIfUpper).orEmpty()
                val labeler = PureJson.cleanNullableString(obj["labeler_name"]).orEmpty()
                val dForm = PureJson.cleanNullableString(obj["dosage_form"])?.let(::formatTitleCaseIfUpper).orEmpty()
                val route = (obj["route"] as? List<*>)?.firstOrNull()?.toString()?.let(::formatTitleCaseIfUpper).orEmpty()
                val ndcCode = PureJson.cleanNullableString(obj["product_ndc"]).orEmpty()
                if (genericName.isBlank() && gName.isNotBlank()) genericName = gName
                addDistinctIgnoreCase(brandNames, bName)
                addDistinctIgnoreCase(manufacturers, labeler)
                addDistinctIgnoreCase(dosageForms, dForm)

                val ingArr = obj["active_ingredients"] as? List<*> ?: emptyList<Any?>()
                val strText = ingArr.mapNotNull { iObj ->
                    (iObj as? Map<*, *>)?.get("strength")?.toString()?.trim()?.takeIf { it.isNotBlank() }
                }.onEach { addDistinctIgnoreCase(strengths, it) }.joinToString(" / ")

                (obj["pharm_class"] as? List<*>)?.mapNotNull { PureJson.cleanNullableString(it) }
                    ?.takeIf { it.isNotEmpty() && pharmClass.isBlank() }
                    ?.let { pharmClass = it.take(3).joinToString("; ") }

                if (bName.isNotBlank() && products.none { it.brandName.equals(bName, ignoreCase = true) && it.manufacturer.equals(labeler, ignoreCase = true) }) {
                    products.add(
                        CommercialProductEntity(
                            productId = "ndc_${sanitizeId(ndcCode.ifBlank { "${idx}_$bName" })}",
                            drugKey = "",
                            brandName = bName,
                            brandNameAr = "",
                            strength = strText.ifBlank { "Per NDC label" },
                            dosageForm = dForm.ifBlank { "Commercial Pack" },
                            route = route.ifBlank { "See label" },
                            manufacturer = labeler.ifBlank { "FDA Registered Labeler" },
                            country = "USA (NDC)",
                            yemenRegistered = false,
                            verifiedSource = if (ndcCode.isNotBlank()) "FDA NDC ($ndcCode)" else "OpenFDA NDC",
                        )
                    )
                }
            }
        }

        // 4. NLM DailyMed SPL Search + Verified Packaging Media
        val dailyMedRoot = dailyMedSplJsonRaw?.let { PureJson.parseObject(it) }
        val splData = dailyMedRoot?.get("data") as? List<*>
        val firstSpl = splData?.firstOrNull() as? Map<*, *>
        if (firstSpl != null) {
            apisUsed.add("DailyMed (NIH)")
            attributions.add(
                SourceAttribution(
                    name = "DailyMed (NIH)",
                    organization = "U.S. NLM / NIH",
                    accessType = SourceAccessType.LIVE_CONNECTOR,
                    detail = "dailymed.nlm.nih.gov/dailymed/services/v2",
                )
            )
            val setId = PureJson.cleanNullableString(firstSpl["setid"]).orEmpty()
            val title = PureJson.cleanNullableString(firstSpl["title"]) ?: "DailyMed SPL Monograph"
            if (setId.isNotBlank()) {
                references.add(
                    DrugReference(
                        title = title.take(120),
                        organization = "DailyMed / NLM",
                        url = "https://dailymed.nlm.nih.gov/dailymed/drugInfo.cfm?setid=$setId",
                        officialRegulatory = true,
                        accessType = SourceAccessType.REFERENCE_LINK,
                    )
                )
            }
            val mediaRoot = dailyMedMediaJsonRaw?.let { PureJson.parseObject(it) }
            val mediaData = mediaRoot?.get("data") as? Map<*, *>
            val mediaArr = mediaData?.get("media") as? List<*>
            if (resolvedImageUrl.isNullOrBlank() && !mediaArr.isNullOrEmpty()) {
                for (mItem in mediaArr) {
                    val mObj = mItem as? Map<*, *> ?: continue
                    val url = PureJson.cleanNullableString(mObj["url"]).orEmpty()
                    val mime = PureJson.cleanNullableString(mObj["mime_type"]).orEmpty().lowercase()
                    if (url.startsWith("https://") && mime.startsWith("image/")) {
                        resolvedImageUrl = url
                        break
                    }
                }
            }
        }

        // 5. NLM RxNorm Concept & Brand/Ingredient Relations
        val rxDrugsRoot = rxNavDrugsJsonRaw?.let { PureJson.parseObject(it) }
        val conceptGroups = (rxDrugsRoot?.get("drugGroup") as? Map<*, *>)?.get("conceptGroup") as? List<*>
        val strengthRegex = Regex("\\b\\d+(?:\\.\\d+)?\\s*(?:MG|MCG|G|ML|%)\\b", RegexOption.IGNORE_CASE)
        if (!conceptGroups.isNullOrEmpty()) {
            var foundRxConcept = false
            for (grpEntry in conceptGroups) {
                val grp = grpEntry as? Map<*, *> ?: continue
                val tty = PureJson.cleanNullableString(grp["tty"]).orEmpty()
                val props = grp["conceptProperties"] as? List<*> ?: continue
                if (props.isNotEmpty()) foundRxConcept = true
                for (propEntry in props.take(10)) {
                    val prop = propEntry as? Map<*, *> ?: continue
                    val fullName = PureJson.cleanNullableString(prop["name"]).orEmpty()
                    strengthRegex.find(fullName)?.value?.let { addDistinctIgnoreCase(strengths, it) }
                    if (tty == "SBD" || tty == "BN") {
                        // Extract bracketed brand name in RxNorm SBD: e.g., "... [Augmentin]"
                        val bracketBrand = Regex("\\[([^\\]]+)]").find(fullName)?.groupValues?.getOrNull(1)
                        addDistinctIgnoreCase(brandNames, bracketBrand)
                    }
                }
            }
            if (foundRxConcept) {
                apisUsed.add("NLM RxNorm")
                attributions.add(
                    SourceAttribution(
                        name = "NLM RxNorm",
                        organization = "U.S. NLM / NIH",
                        accessType = SourceAccessType.LIVE_CONNECTOR,
                        detail = "rxnav.nlm.nih.gov/REST",
                    )
                )
                references.add(
                    DrugReference(
                        title = "NLM RxNorm Registry: ${genericName.ifBlank { query }}",
                        organization = "U.S. National Library of Medicine",
                        url = "https://mor.nlm.nih.gov/RxNav/",
                        officialRegulatory = true,
                        accessType = SourceAccessType.REFERENCE_LINK,
                    )
                )
            }
        }

        val rxRelatedRoot = rxNavRelatedJsonRaw?.let { PureJson.parseObject(it) }
        val relGroups = (rxRelatedRoot?.get("relatedGroup") as? Map<*, *>)?.get("conceptGroup") as? List<*>
        if (!relGroups.isNullOrEmpty()) {
            if ("NLM RxNorm" !in apisUsed) {
                apisUsed.add("NLM RxNorm")
                attributions.add(
                    SourceAttribution(
                        name = "NLM RxNorm",
                        organization = "U.S. NLM / NIH",
                        accessType = SourceAccessType.LIVE_CONNECTOR,
                        detail = "rxnav.nlm.nih.gov/REST",
                    )
                )
            }
            for (grpEntry in relGroups) {
                val grp = grpEntry as? Map<*, *> ?: continue
                val tty = PureJson.cleanNullableString(grp["tty"]).orEmpty()
                val props = grp["conceptProperties"] as? List<*> ?: continue
                for (propEntry in props.take(12)) {
                    val prop = propEntry as? Map<*, *> ?: continue
                    val conceptName = PureJson.cleanNullableString(prop["name"]).orEmpty()
                    if (tty == "BN") addDistinctIgnoreCase(brandNames, conceptName)
                    if (tty == "IN") {
                        if (genericName.isBlank()) genericName = formatTitleCase(conceptName)
                        if (activeIngredient.isBlank()) activeIngredient = formatTitleCase(conceptName)
                    }
                }
            }
        }

        // 5b. MedlinePlus Connect Web Service (HL7 Infobutton Atom-JSON via RxCUI / NDC)
        val medlineEntries = parseMedlinePlusEntries(medlinePlusJsonRaw)
        if (medlineEntries.isNotEmpty()) {
            apisUsed.add("MedlinePlus Connect (NIH)")
            attributions.add(
                SourceAttribution(
                    name = "MedlinePlus Connect (NIH)",
                    organization = "U.S. NLM / NIH",
                    accessType = SourceAccessType.LIVE_CONNECTOR,
                    detail = "connect.medlineplus.gov/service (HL7 JSON)",
                )
            )
            medlineEntries.forEach { entry ->
                if (medlinePlusSummaryText.isNullOrBlank() && entry.summaryText.isNotBlank()) {
                    medlinePlusSummaryText = entry.summaryText.take(1200)
                }
                if (entry.url.isNotBlank()) {
                    references.add(
                        DrugReference(
                            title = entry.title.ifBlank { "MedlinePlus Drug Information" }.take(120),
                            organization = "MedlinePlus (NIH/NLM)",
                            url = entry.url,
                            officialRegulatory = true,
                            accessType = SourceAccessType.REFERENCE_LINK,
                        )
                    )
                }
            }
        }

        // 6. NCBI PubMed Literature Verification
        val pubRoot = pubMedSearchJsonRaw?.let { PureJson.parseObject(it) }
        val pmIds = (pubRoot?.get("esearchresult") as? Map<*, *>)?.get("idlist") as? List<*>
        val summaryRoot = pubMedSummaryJsonRaw?.let { PureJson.parseObject(it) }
        val summaryResult = summaryRoot?.get("result") as? Map<*, *>
        if (!pmIds.isNullOrEmpty()) {
            apisUsed.add("PubMed (NCBI)")
            attributions.add(
                SourceAttribution(
                    name = "PubMed (NCBI)",
                    organization = "U.S. NCBI / NIH",
                    accessType = SourceAccessType.LIVE_CONNECTOR,
                    detail = "eutils.ncbi.nlm.nih.gov/entrez/eutils",
                )
            )
            pmIds.take(2).forEach { idAny ->
                val pmid = PureJson.cleanNullableString(idAny).orEmpty()
                if (pmid.isNotBlank()) {
                    val docMeta = summaryResult?.get(pmid) as? Map<*, *>
                    val articleTitle = PureJson.cleanNullableString(docMeta?.get("title"))
                    val journal = PureJson.cleanNullableString(docMeta?.get("source"))
                    val label = if (!articleTitle.isNullOrBlank()) {
                        "${articleTitle.take(88)}${if (!journal.isNullOrBlank()) " ($journal)" else ""}"
                    } else {
                        "PubMed Clinical Pharmacology Reference (PMID: $pmid)"
                    }
                    references.add(
                        DrugReference(
                            title = label,
                            organization = "PubMed / NCBI",
                            url = "https://pubmed.ncbi.nlm.nih.gov/$pmid/",
                            officialRegulatory = true,
                            accessType = SourceAccessType.REFERENCE_LINK,
                        )
                    )
                }
            }
        }

        existingSeed?.references?.forEach { seedRef ->
            if (references.none { it.url == seedRef.url }) {
                references.add(seedRef)
            }
        }

        if (apisUsed.isEmpty() && existingSeed == null) {
            return OnlineDrugFetchResult(
                drugRecord = null,
                retrievedProducts = emptyList(),
                retrievedFromApis = emptyList(),
                sourceAttributions = emptyList(),
                medlinePlusSummary = null,
                errorMessage = "No matching regulatory drug record found across FDA, Drugs@FDA, DailyMed, NLM RxNorm, MedlinePlus Connect, or PubMed (or network unavailable).",
                errorCode = DrugFetchErrorCode.NO_REGULATORY_RECORD,
            )
        }

        val resolvedGeneric = genericName.ifBlank { existingSeed?.genericName ?: query.trim() }
        val resolvedKey = existingSeed?.drugKey
            ?: resolvedGeneric.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "drug_${System.currentTimeMillis()}" }

        val assignedProducts = products.map { it.copy(drugKey = resolvedKey) }
        val dedupedRefs = references.distinctBy { it.url }.take(14)
        dedupedRefs.forEach { ref ->
            attributions.add(
                SourceAttribution(
                    name = ref.title,
                    organization = ref.organization,
                    accessType = ref.accessType,
                    detail = ref.url,
                )
            )
        }

        val merged = DrugRecord(
            drugKey = resolvedKey,
            genericName = resolvedGeneric,
            genericNameAr = existingSeed?.genericNameAr.orEmpty(),
            brandNames = brandNames.distinct().take(25),
            activeIngredient = activeIngredient.ifBlank { existingSeed?.activeIngredient.orEmpty() },
            pharmaceuticalClass = pharmClass.ifBlank { existingSeed?.pharmaceuticalClass.orEmpty() },
            therapeuticClass = therapeuticClass,
            strengths = strengths.distinct().take(25),
            dosageForms = dosageForms.distinct().take(20),
            manufacturers = manufacturers.distinct().take(25),
            countryOfManufacture = existingSeed?.countryOfManufacture.orEmpty(),
            indications = indications,
            indicationsAr = existingSeed?.indicationsAr.orEmpty(),
            contraindications = contraindications,
            contraindicationsAr = existingSeed?.contraindicationsAr.orEmpty(),
            adverseEffects = adverseEffects,
            adverseEffectsAr = existingSeed?.adverseEffectsAr.orEmpty(),
            drugInteractions = drugInteractions,
            drugInteractionsAr = existingSeed?.drugInteractionsAr.orEmpty(),
            precautions = precautions,
            precautionsAr = existingSeed?.precautionsAr.orEmpty(),
            storageInfo = storageInfo,
            storageInfoAr = existingSeed?.storageInfoAr.orEmpty(),
            references = dedupedRefs,
            verifiedDate = verifiedDateIso,
            yemenCatalog = existingSeed?.yemenCatalog ?: false,
            savedOffline = existingSeed?.savedOffline ?: false,
            imageUrl = resolvedImageUrl,
        )

        return OnlineDrugFetchResult(
            drugRecord = merged,
            retrievedProducts = assignedProducts,
            retrievedFromApis = apisUsed.distinct(),
            sourceAttributions = attributions.distinctBy { "${it.accessType}:${it.name}" },
            medlinePlusSummary = medlinePlusSummaryText,
            errorMessage = null,
        )
    }

    data class ParsedMedlinePlusEntry(
        val title: String,
        val url: String,
        val summaryText: String,
    )

    fun parseMedlinePlusEntries(rawJson: String?): List<ParsedMedlinePlusEntry> {
        if (rawJson.isNullOrBlank()) return emptyList()
        val root = PureJson.parseObject(rawJson) ?: return emptyList()
        val feed = root["feed"] as? Map<*, *> ?: return emptyList()
        val entryRaw = feed["entry"] ?: return emptyList()
        val entryList: List<Map<*, *>> = when (entryRaw) {
            is List<*> -> entryRaw.mapNotNull { it as? Map<*, *> }
            is Map<*, *> -> listOf(entryRaw)
            else -> emptyList()
        }
        return entryList.take(2).mapNotNull { entry ->
            val title = extractAtomText(entry["title"]).orEmpty()
            val url = extractAtomLink(entry["link"]).orEmpty()
            val summary = stripHtmlTags(extractAtomText(entry["summary"]).orEmpty())
            if (url.isBlank() && title.isBlank()) null
            else ParsedMedlinePlusEntry(title = title, url = url, summaryText = summary)
        }
    }

    private fun extractAtomText(node: Any?): String? = when (node) {
        is Map<*, *> -> PureJson.cleanNullableString(node["_value"]) ?: PureJson.cleanNullableString(node["value"])
        else -> PureJson.cleanNullableString(node)
    }

    private fun extractAtomLink(node: Any?): String? {
        val rawHref = when (node) {
            is List<*> -> {
                val maps = node.mapNotNull { it as? Map<*, *> }
                val alt = maps.firstOrNull { PureJson.cleanNullableString(it["rel"]) == "alternate" }
                val first = alt ?: maps.firstOrNull()
                PureJson.cleanNullableString(first?.get("href"))
            }
            is Map<*, *> -> PureJson.cleanNullableString(node["href"])
            else -> PureJson.cleanNullableString(node)
        }
        return UrlSecurityValidator.sanitizeHttpsUrlOrNull(rawHref)
    }

    internal fun stripHtmlTags(html: String): String {
        if (html.isBlank()) return ""
        return html
            .replace(Regex("(?i)<(?:br|/p|/li|/div)\\s*/?>"), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("\\s+"), " ")
            .replace(Regex("\\s+([.,;:!?])"), "$1")
            .trim()
    }

    private fun stringList(map: Map<*, *>?, key: String): List<String> {
        val list = map?.get(key) as? List<*> ?: return emptyList()
        return list.mapNotNull { PureJson.cleanNullableString(it) }.distinct()
    }

    private fun firstString(map: Map<*, *>?, key: String): String? {
        val list = map?.get(key) as? List<*> ?: return PureJson.cleanNullableString(map?.get(key))
        return PureJson.cleanNullableString(list.firstOrNull())
    }

    private fun formatTitleCase(text: String): String =
        text.trim().lowercase().split(Regex("\\s+")).joinToString(" ") { w ->
            w.replaceFirstChar { it.uppercase() }
        }

    private fun formatTitleCaseIfUpper(text: String): String {
        val trimmed = text.trim()
        return if (trimmed.length > 2 && trimmed == trimmed.uppercase()) formatTitleCase(trimmed) else trimmed
    }

    private fun selectBestFdaLabel(
        results: List<*>?,
        targetTerms: List<String>,
    ): Map<*, *>? {
        val maps = results?.mapNotNull { it as? Map<*, *> } ?: return null
        if (maps.size <= 1 || targetTerms.isEmpty()) return maps.firstOrNull()
        val wantsCombination = targetTerms.any { it.contains(" and ") || it.contains("/") || it.contains("+") }
        return maps.maxByOrNull { entry ->
            val openFda = entry["openfda"] as? Map<*, *>
            val generics = stringList(openFda, "generic_name").map { it.lowercase() }
            val brands = stringList(openFda, "brand_name").map { it.lowercase() }
            val substances = stringList(openFda, "substance_name").map { it.lowercase() }
            var score = 0
            for (term in targetTerms) {
                if (generics.any { it == term || it == "$term hydrochloride" || it == "$term sodium" || it == "$term potassium" }) {
                    score += 100
                } else if (generics.any { it.startsWith("$term ") }) {
                    score += 40
                } else if (generics.any { it.contains(term) }) {
                    score += 15
                }
                if (brands.any { it == term }) score += 80
                else if (brands.any { it.contains(term) }) score += 20
            }
            if (!wantsCombination) {
                if (substances.size > 1 || generics.any { it.contains(" and ") || it.contains(";") || it.contains("/") }) {
                    score -= 60
                }
            }
            score
        } ?: maps.firstOrNull()
    }

    private fun prioritizeDrugsFdaResults(
        results: List<*>?,
        targetTerms: List<String>,
    ): List<Map<*, *>> {
        val maps = results?.mapNotNull { it as? Map<*, *> } ?: return emptyList()
        if (maps.size <= 1 || targetTerms.isEmpty()) return maps
        val wantsCombination = targetTerms.any { it.contains(" and ") || it.contains("/") || it.contains("+") }
        return maps.sortedByDescending { entry ->
            val openFda = entry["openfda"] as? Map<*, *>
            val openFdaGenerics = stringList(openFda, "generic_name").map { it.lowercase() }
            val products = (entry["products"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
            val ingredientNames = products.flatMap { prod ->
                ((prod["active_ingredients"] as? List<*>) ?: emptyList<Any?>()).mapNotNull { ing ->
                    PureJson.cleanNullableString((ing as? Map<*, *>)?.get("name"))?.lowercase()
                }
            }.distinct()
            val brandNames = products.mapNotNull { PureJson.cleanNullableString(it["brand_name"])?.lowercase() }
            var score = 0
            for (term in targetTerms) {
                if (openFdaGenerics.any { it == term || it.startsWith("$term ") } ||
                    ingredientNames.any { it == term || it.startsWith("$term ") }
                ) {
                    score += 80
                }
                if (brandNames.any { it == term || it.startsWith("$term ") }) {
                    score += 60
                }
            }
            if (!wantsCombination && (ingredientNames.size > 1 || brandNames.any { it.contains(" and ") || it.contains("copackaged") })) {
                score -= 70
            }
            score
        }
    }

    private fun sanitizeId(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(40)
}
