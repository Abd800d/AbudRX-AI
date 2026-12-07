package com.example.data.remote

import com.example.core.PureJson
import com.example.core.UrlSecurityValidator
import com.example.data.local.CommercialProductEntity
import com.example.data.model.DrugRecord
import com.example.data.model.DrugReference
import com.example.data.model.SourceAccessType
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

enum class OfficialDatasetKind {
    EMA_MEDICINES_EXPORT,
    WHO_EEML_EXPORT,
    UNKNOWN,
}

data class OfficialSourceRegistryEntry(
    val id: String,
    val nameEn: String,
    val nameAr: String,
    val organization: String,
    val accessType: SourceAccessType,
    val verifiedEndpointOrFormat: String,
    val capabilitiesNoteEn: String,
    val capabilitiesNoteAr: String,
    val portalUrl: String,
)

data class OfficialDatasetImportResult(
    val datasetKind: OfficialDatasetKind,
    val importedDrugs: List<DrugRecord> = emptyList(),
    val importedProducts: List<CommercialProductEntity> = emptyList(),
    val skippedRows: Int = 0,
    val errorMessage: String? = null,
) {
    val isSuccess: Boolean get() = errorMessage == null && importedDrugs.isNotEmpty()
}

/**
 * Authoritative registry classifying every external & local regulatory source
 * into LIVE_CONNECTOR, OFFICIAL_DATA_IMPORT, or REFERENCE_LINK strictly per verified docs.
 */
object OfficialRegulatorySourceRegistry {

    val allSources: List<OfficialSourceRegistryEntry> = listOf(
        OfficialSourceRegistryEntry(
            id = "fda_openfda",
            nameEn = "FDA OpenFDA Label, Drugs@FDA & NDC",
            nameAr = "إدارة الغذاء والدواء الأمريكية (OpenFDA / Drugs@FDA / NDC)",
            organization = "U.S. FDA",
            accessType = SourceAccessType.LIVE_CONNECTOR,
            verifiedEndpointOrFormat = "api.fda.gov/drug/{label,drugsfda,ndc}.json",
            capabilitiesNoteEn = "Real-time REST/JSON query for prescribing labels, FDA approvals, strengths, and packaged NDC products.",
            capabilitiesNoteAr = "استعلام مباشر لحظي عن النشرات الدوائية والاعتمادات والتركيزات ورموز NDC.",
            portalUrl = "https://open.fda.gov/apis/drug/",
        ),
        OfficialSourceRegistryEntry(
            id = "nih_dailymed",
            nameEn = "NIH DailyMed SPL & Packaging Media",
            nameAr = "قاعدة DailyMed للمعاهد الوطنية الأمريكية للصحة",
            organization = "U.S. NLM / NIH",
            accessType = SourceAccessType.LIVE_CONNECTOR,
            verifiedEndpointOrFormat = "dailymed.nlm.nih.gov/dailymed/services/v2/spls.json",
            capabilitiesNoteEn = "Real-time SPL monograph search and verified packaging media images.",
            capabilitiesNoteAr = "بحث مباشر عن النشرات المعيارية SPL وصور العبوات الموثقة.",
            portalUrl = "https://dailymed.nlm.nih.gov/dailymed/",
        ),
        OfficialSourceRegistryEntry(
            id = "nlm_rxnorm",
            nameEn = "NLM RxNorm Concept & Brand Relations",
            nameAr = "نظام RxNorm من المكتبة الوطنية للطب",
            organization = "U.S. NLM / NIH",
            accessType = SourceAccessType.LIVE_CONNECTOR,
            verifiedEndpointOrFormat = "rxnav.nlm.nih.gov/REST/{drugs,rxcui,related}.json",
            capabilitiesNoteEn = "Real-time RxCUI normalization and generic-to-brand/ingredient linkage.",
            capabilitiesNoteAr = "توحيد الأسماء العلمية وربط المادة الفعالة بالأسماء التجارية عبر RxCUI.",
            portalUrl = "https://mor.nlm.nih.gov/RxNav/",
        ),
        OfficialSourceRegistryEntry(
            id = "nih_medlineplus_connect",
            nameEn = "MedlinePlus Connect Web Service",
            nameAr = "خدمة MedlinePlus Connect الرسمية (NIH)",
            organization = "U.S. NLM / NIH",
            accessType = SourceAccessType.LIVE_CONNECTOR,
            verifiedEndpointOrFormat = "connect.medlineplus.gov/service (RxCUI 2.16.840.1.113883.6.88 / NDC 2.16.840.1.113883.6.69, JSON)",
            capabilitiesNoteEn = "Real-time HL7 Infobutton JSON lookup using verified RxCUI or NDC codes; returns patient/clinician summaries & medlineplus.gov links (EN/ES).",
            capabilitiesNoteAr = "استعلام HL7 JSON مباشر عبر رموز RxCUI أو NDC الموثقة مع روابط وملخصات MedlinePlus الرسمية.",
            portalUrl = "https://medlineplus.gov/medlineplus-connect/",
        ),
        OfficialSourceRegistryEntry(
            id = "ncbi_pubmed",
            nameEn = "NCBI PubMed E-Utilities",
            nameAr = "قاعدة أبحاث PubMed الطبية",
            organization = "U.S. NCBI / NIH",
            accessType = SourceAccessType.LIVE_CONNECTOR,
            verifiedEndpointOrFormat = "eutils.ncbi.nlm.nih.gov/entrez/eutils/{esearch,esummary}.fcgi",
            capabilitiesNoteEn = "Real-time peer-reviewed clinical pharmacology citation search.",
            capabilitiesNoteAr = "بحث مباشر عن المراجع والأبحاث السريرية المحكمة.",
            portalUrl = "https://pubmed.ncbi.nlm.nih.gov/",
        ),
        OfficialSourceRegistryEntry(
            id = "yemen_seed_catalog",
            nameEn = "Yemen & Regional Verified Catalog (Bundled)",
            nameAr = "دليل اليمن والمراجع الإقليمية الموثقة (محلي)",
            organization = "AbudRX Local Regulatory Catalog",
            accessType = SourceAccessType.OFFICIAL_DATA_IMPORT,
            verifiedEndpointOrFormat = "Local Room database (pre-seeded bilingual monographs & Shaphaco/GCC/global brands)",
            capabilitiesNoteEn = "Offline verified catalog stored in Room for rapid local bilingual retrieval.",
            capabilitiesNoteAr = "قاعدة محلية موثقة في Room للبحث السريع باللغتين دون إنترنت.",
            portalUrl = "https://list.essentialmeds.org/",
        ),
        OfficialSourceRegistryEntry(
            id = "ema_medicines_import",
            nameEn = "European Medicines Agency (EMA) Dataset Import",
            nameAr = "استيراد بيانات وكالة الأدوية الأوروبية (EMA)",
            organization = "EMA (Europa)",
            accessType = SourceAccessType.OFFICIAL_DATA_IMPORT,
            verifiedEndpointOrFormat = "Official EMA JSON / CSV medicine data downloads (no live per-drug search REST API)",
            capabilitiesNoteEn = "Imports official EMA website JSON or medicine table exports into local Room catalog without fabricating API endpoints.",
            capabilitiesNoteAr = "استيراد ملفات JSON أو CSV الرسمية الصادرة عن EMA إلى القاعدة المحلية دون اختلاق واجهات API غير موجودة.",
            portalUrl = "https://www.ema.europa.eu/en/medicines/download-medicine-data",
        ),
        OfficialSourceRegistryEntry(
            id = "who_eeml_import",
            nameEn = "WHO Model List of Essential Medicines (eEML) Import",
            nameAr = "استيراد قائمة منظمة الصحة العالمية للأدوية الأساسية (WHO eEML)",
            organization = "WHO",
            accessType = SourceAccessType.OFFICIAL_DATA_IMPORT,
            verifiedEndpointOrFormat = "Official WHO eEML Excel (.xlsx) / CSV / JSON export (no public unauthenticated REST search API)",
            capabilitiesNoteEn = "Imports structured WHO eEML Excel (.xlsx), CSV, or JSON essential medicines exports into Room with section and ATC provenance.",
            capabilitiesNoteAr = "استيراد ملفات قائمة الأدوية الأساسية لمنظمة الصحة العالمية (.xlsx أو CSV أو JSON) إلى Room مع توثيق المصدر.",
            portalUrl = "https://list.essentialmeds.org/",
        ),
        OfficialSourceRegistryEntry(
            id = "official_reference_portals",
            nameEn = "Verified Regulatory Reference Portals",
            nameAr = "الروابط المرجعية التنظيمية الرسمية",
            organization = "FDA / DailyMed / MedlinePlus / EMA / WHO / PubMed",
            accessType = SourceAccessType.REFERENCE_LINK,
            verifiedEndpointOrFormat = "Sanitized HTTPS portal & EPAR/SPL monograph URLs",
            capabilitiesNoteEn = "Direct HTTPS links verified via UrlSecurityValidator to official monographs and portals.",
            capabilitiesNoteAr = "روابط HTTPS مباشرة ومفحوصة أمنياً للمواقع والنشرات التنظيمية الرسمية.",
            portalUrl = "https://medlineplus.gov/",
        ),
    )
}

/**
 * Pure-Kotlin structured parser for official EMA and WHO eEML exported JSON/CSV/TSV datasets.
 * Never fabricates missing clinical sections and preserves strict source provenance.
 */
object OfficialRegulatoryDatasetImporter {

    private const val EMA_PORTAL_URL = "https://www.ema.europa.eu/en/medicines"
    private const val WHO_EEML_PORTAL_URL = "https://list.essentialmeds.org/"

    fun parseAutoDetectedDatasetBytes(
        rawBytes: ByteArray,
        fileNameHint: String = "",
        importedDateIso: String = "2026-12-05",
    ): OfficialDatasetImportResult {
        if (rawBytes.isEmpty()) {
            return OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.UNKNOWN,
                errorMessage = "Selected dataset file is empty.",
            )
        }
        val isZipOrXlsx = (rawBytes.size >= 4 &&
            rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte() &&
            rawBytes[2] == 0x03.toByte() && rawBytes[3] == 0x04.toByte()) ||
            fileNameHint.lowercase().endsWith(".xlsx")

        if (isZipOrXlsx) {
            val xlsxRows = extractXlsxRows(rawBytes)
                ?: return OfficialDatasetImportResult(
                    datasetKind = OfficialDatasetKind.UNKNOWN,
                    errorMessage = "Unable to parse Excel (.xlsx) workbook structure.",
                )
            return parseStructuredRowsAuto(
                rows = xlsxRows,
                fileNameHint = fileNameHint,
                importedDateIso = importedDateIso,
            )
        }
        return parseAutoDetectedDataset(
            rawContent = rawBytes.toString(Charsets.UTF_8),
            fileNameHint = fileNameHint,
            importedDateIso = importedDateIso,
        )
    }

    fun parseAutoDetectedDataset(
        rawContent: String,
        fileNameHint: String = "",
        importedDateIso: String = "2026-12-05",
    ): OfficialDatasetImportResult {
        val trimmed = rawContent.removePrefix("\uFEFF").trim()
        if (trimmed.isBlank()) {
            return OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.UNKNOWN,
                errorMessage = "Selected dataset file is empty.",
            )
        }
        if (trimmed.startsWith("<!DOCTYPE", ignoreCase = true) || trimmed.startsWith("<html", ignoreCase = true)) {
            return OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.UNKNOWN,
                errorMessage = "HTML webpage received instead of structured JSON, CSV/TSV, or XLSX regulatory dataset.",
            )
        }

        val hint = fileNameHint.lowercase()
        val detectedKind = when {
            hint.contains("ema") || hint.contains("epar") || hint.contains("medicines_output") || hint.contains("medicines-output") ->
                OfficialDatasetKind.EMA_MEDICINES_EXPORT
            hint.contains("who") || hint.contains("eeml") || hint.contains("essential") ->
                OfficialDatasetKind.WHO_EEML_EXPORT
            looksLikeEmaPayload(trimmed) -> OfficialDatasetKind.EMA_MEDICINES_EXPORT
            looksLikeWhoEemlPayload(trimmed) -> OfficialDatasetKind.WHO_EEML_EXPORT
            else -> OfficialDatasetKind.UNKNOWN
        }

        return when (detectedKind) {
            OfficialDatasetKind.EMA_MEDICINES_EXPORT -> parseEmaMedicinesDataset(trimmed, importedDateIso)
            OfficialDatasetKind.WHO_EEML_EXPORT -> parseWhoEemlDataset(trimmed, importedDateIso)
            OfficialDatasetKind.UNKNOWN -> OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.UNKNOWN,
                errorMessage = "Unrecognized dataset format. Provide an official EMA medicines JSON/CSV/XLSX or WHO eEML XLSX/CSV/JSON export.",
            )
        }
    }

    private fun parseStructuredRowsAuto(
        rows: List<Map<String, String>>,
        fileNameHint: String,
        importedDateIso: String,
    ): OfficialDatasetImportResult {
        if (rows.isEmpty()) {
            return OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.UNKNOWN,
                errorMessage = "No data rows found in spreadsheet.",
            )
        }
        val hint = fileNameHint.lowercase()
        val headerSample = rows.first().keys.joinToString(" ").lowercase()
        val kind = when {
            hint.contains("ema") || hint.contains("epar") -> OfficialDatasetKind.EMA_MEDICINES_EXPORT
            hint.contains("who") || hint.contains("eeml") || hint.contains("essential") -> OfficialDatasetKind.WHO_EEML_EXPORT
            headerSample.contains("eml section") || headerSample.contains("formulations") || headerSample.contains("atc codes") ->
                OfficialDatasetKind.WHO_EEML_EXPORT
            headerSample.contains("name of medicine") || headerSample.contains("ema_product_number") || headerSample.contains("active substance") ->
                OfficialDatasetKind.EMA_MEDICINES_EXPORT
            headerSample.contains("medicine") && (headerSample.contains("indication") || headerSample.contains("section")) ->
                OfficialDatasetKind.WHO_EEML_EXPORT
            else -> OfficialDatasetKind.UNKNOWN
        }
        return when (kind) {
            OfficialDatasetKind.EMA_MEDICINES_EXPORT -> parseEmaRows(rows, importedDateIso)
            OfficialDatasetKind.WHO_EEML_EXPORT -> parseWhoRows(rows, importedDateIso)
            OfficialDatasetKind.UNKNOWN -> OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.UNKNOWN,
                errorMessage = "Unrecognized spreadsheet columns. Provide an official EMA or WHO eEML export.",
            )
        }
    }

    fun parseEmaMedicinesDataset(
        rawContent: String,
        importedDateIso: String = "2026-12-05",
    ): OfficialDatasetImportResult {
        val cleaned = rawContent.removePrefix("\uFEFF").trim()
        if (cleaned.isBlank()) {
            return OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.EMA_MEDICINES_EXPORT,
                errorMessage = "EMA dataset content is empty.",
            )
        }

        val rows = extractStructuredRows(cleaned)
            ?: return OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.EMA_MEDICINES_EXPORT,
                errorMessage = "Unable to parse EMA JSON or CSV/TSV dataset structure.",
            )
        return parseEmaRows(rows, importedDateIso)
    }

    private fun parseEmaRows(
        rows: List<Map<String, String>>,
        importedDateIso: String,
    ): OfficialDatasetImportResult {
        var skipped = 0
        val grouped = linkedMapOf<String, MutableEmaGroup>()

        for (row in rows) {
            val category = firstField(row, "category", "Category").orEmpty()
            if (category.isNotBlank() && !category.equals("Human", ignoreCase = true)) {
                skipped++
                continue
            }
            val medicineName = firstField(
                row,
                "medicineName", "name_of_medicine", "Name of medicine", "medicine_name", "productName", "name",
            ).orEmpty()
            val activeSubstance = firstField(
                row,
                "activeSubstance", "active_substance", "Active substance",
                "international_non_proprietary_name_common_name",
                "internationalNonProprietaryName", "International non-proprietary name (INN) / common name", "inn",
            ).orEmpty()
            val status = firstField(
                row,
                "authorisationStatus", "authorisation_status", "Authorisation status", "medicine_status", "status",
            ).orEmpty()

            if (medicineName.isBlank() && activeSubstance.isBlank()) {
                skipped++
                continue
            }

            val canonicalGeneric = (activeSubstance.ifBlank { medicineName }).trim()
            val drugKey = toDrugKey(canonicalGeneric)
            val holder = firstField(
                row,
                "marketingAuthorisationHolder", "marketing_authorisation_holder",
                "marketing_authorisation_developer_applicant_holder",
                "Marketing authorisation holder", "company", "mah",
            ).orEmpty()
            val therapeuticArea = firstField(
                row,
                "therapeuticArea", "therapeutic_area", "Therapeutic area",
                "therapeutic_area_mesh", "pharmacotherapeutic_group_human", "condition",
            ).orEmpty()
            val therapeuticIndication = firstField(
                row,
                "therapeutic_indication", "indication", "Therapeutic indication",
            ).orEmpty()
            val pharmForm = firstField(
                row,
                "pharmaceuticalForm", "pharmaceutical_form", "Pharmaceutical form", "dosageForm", "dosage_form",
            ).orEmpty()
            val strength = firstField(row, "strength", "Strength").orEmpty()
            val route = firstField(row, "routeOfAdministration", "route", "Route of administration").orEmpty()
            val productNumber = firstField(
                row,
                "productNumber", "product_number", "Product number", "ema_product_number", "euNumber", "eu_number",
            ).orEmpty()
            val atcCode = firstField(row, "atcCode", "atc_code", "ATC code", "atc_code_human").orEmpty()
            val rawUrl = firstField(row, "emaUrl", "medicine_url", "url", "URL", "eparUrl", "link")
            val safeUrl = UrlSecurityValidator.sanitizeHttpsUrlOrNull(rawUrl) ?: EMA_PORTAL_URL

            val group = grouped.getOrPut(drugKey) {
                MutableEmaGroup(
                    drugKey = drugKey,
                    genericName = formatCanonicalName(canonicalGeneric),
                    activeIngredient = activeSubstance.ifBlank { "" },
                )
            }
            if (medicineName.isNotBlank() && !medicineName.equals(canonicalGeneric, ignoreCase = true)) {
                group.brandNames.add(medicineName)
            }
            if (holder.isNotBlank()) group.manufacturers.add(holder)
            if (pharmForm.isNotBlank()) group.dosageForms.add(pharmForm)
            if (strength.isNotBlank()) group.strengths.add(strength)
            if (therapeuticArea.isNotBlank()) group.therapeuticAreas.add(therapeuticArea)
            if (therapeuticIndication.isNotBlank()) group.indications.add(therapeuticIndication.take(800))
            if (atcCode.isNotBlank()) group.atcCodes.add(atcCode)
            if (status.isNotBlank()) group.statuses.add(status)
            group.urls.add(safeUrl)

            if (medicineName.isNotBlank()) {
                val prodId = "ema_${sanitizeId(productNumber.ifBlank { "${drugKey}_${group.products.size}" })}"
                group.products.add(
                    CommercialProductEntity(
                        productId = prodId,
                        drugKey = drugKey,
                        brandName = medicineName,
                        brandNameAr = "",
                        strength = strength.ifBlank { "Per EMA EPAR" },
                        dosageForm = pharmForm.ifBlank { "Formulation" },
                        route = route.ifBlank { "Per EMA EPAR" },
                        manufacturer = holder.ifBlank { "EMA Authorisation Holder" },
                        country = "European Union (EMA)",
                        yemenRegistered = false,
                        verifiedSource = if (productNumber.isNotBlank()) {
                            "EMA Official Import ($productNumber)"
                        } else {
                            "EMA Official Import"
                        },
                    )
                )
            }
        }

        if (grouped.isEmpty()) {
            return OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.EMA_MEDICINES_EXPORT,
                skippedRows = skipped,
                errorMessage = "No valid EMA medicine rows found in dataset.",
            )
        }

        val drugs = grouped.values.map { g ->
            val refs = buildList {
                add(
                    DrugReference(
                        title = "EMA Medicines Dataset Import: ${g.genericName}" +
                            if (g.statuses.isNotEmpty()) " (${g.statuses.first()})" else "",
                        organization = "European Medicines Agency (Official Data Import)",
                        url = g.urls.firstOrNull() ?: EMA_PORTAL_URL,
                        officialRegulatory = true,
                        accessType = SourceAccessType.OFFICIAL_DATA_IMPORT,
                    )
                )
                g.urls.distinct().take(2).forEach { portal ->
                    add(
                        DrugReference(
                            title = "EMA EPAR / Medicine Portal: ${g.genericName}",
                            organization = "EMA",
                            url = portal,
                            officialRegulatory = true,
                            accessType = SourceAccessType.REFERENCE_LINK,
                        )
                    )
                }
            }
            DrugRecord(
                drugKey = g.drugKey,
                genericName = g.genericName,
                genericNameAr = "",
                brandNames = g.brandNames.toList(),
                activeIngredient = g.activeIngredient,
                pharmaceuticalClass = g.atcCodes.joinToString("; "),
                therapeuticClass = g.therapeuticAreas.joinToString("; "),
                strengths = g.strengths.toList(),
                dosageForms = g.dosageForms.toList(),
                manufacturers = g.manufacturers.toList(),
                countryOfManufacture = "European Union (EMA)",
                indications = (g.indications.takeIf { it.isNotEmpty() } ?: g.therapeuticAreas).joinToString("; "),
                indicationsAr = "",
                contraindications = "",
                contraindicationsAr = "",
                adverseEffects = "",
                adverseEffectsAr = "",
                drugInteractions = "",
                drugInteractionsAr = "",
                precautions = "",
                precautionsAr = "",
                storageInfo = "",
                storageInfoAr = "",
                references = refs,
                verifiedDate = importedDateIso,
                yemenCatalog = false,
                savedOffline = false,
                imageUrl = null,
            )
        }

        val products = grouped.values.flatMap { it.products }.distinctBy { it.productId }
        return OfficialDatasetImportResult(
            datasetKind = OfficialDatasetKind.EMA_MEDICINES_EXPORT,
            importedDrugs = drugs,
            importedProducts = products,
            skippedRows = skipped,
        )
    }

    fun parseWhoEemlDataset(
        rawContent: String,
        importedDateIso: String = "2026-12-05",
    ): OfficialDatasetImportResult {
        val cleaned = rawContent.removePrefix("\uFEFF").trim()
        if (cleaned.isBlank()) {
            return OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.WHO_EEML_EXPORT,
                errorMessage = "WHO eEML dataset content is empty.",
            )
        }

        val rows = extractStructuredRows(cleaned)
            ?: return OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.WHO_EEML_EXPORT,
                errorMessage = "Unable to parse WHO eEML CSV/TSV or JSON dataset structure.",
            )
        return parseWhoRows(rows, importedDateIso)
    }

    private fun parseWhoRows(
        rows: List<Map<String, String>>,
        importedDateIso: String,
    ): OfficialDatasetImportResult {
        var skipped = 0
        val grouped = linkedMapOf<String, MutableWhoGroup>()
        val strengthExtractRegex = Regex("\\b\\d+(?:\\.\\d+)?\\s*(?:mg|mcg|g|ml|iu|%)(?:/\\d+(?:\\.\\d+)?\\s*(?:mg|ml))?\\b", RegexOption.IGNORE_CASE)

        for (row in rows) {
            val status = firstField(row, "Status", "status").orEmpty()
            if (status.equals("Removed", ignoreCase = true)) {
                skipped++
                continue
            }
            val medicineName = firstField(
                row,
                "Medicine", "Medicine name", "medicineName", "medicine_name", "INN", "inn", "name", "genericName",
            ).orEmpty()
            if (medicineName.isBlank()) {
                skipped++
                continue
            }

            val drugKey = toDrugKey(medicineName)
            val section = firstField(row, "Section", "EML section", "section", "Category", "category", "therapeuticClass").orEmpty()
            val listType = firstField(row, "List", "listType", "list_type", "eemlList").orEmpty()
            val indication = firstField(row, "Indication", "indication", "indications").orEmpty()
            val formulation = firstField(row, "Formulation", "Formulations", "formulation", "Dosage form", "dosageForm", "dosage_form").orEmpty()
            val explicitStrength = firstField(row, "Strength", "strength").orEmpty()
            val atcCode = firstField(row, "ATC code", "ATC codes", "atcCode", "atc_code").orEmpty()
            val rawUrl = firstField(row, "url", "URL", "whoUrl")
            val safeUrl = UrlSecurityValidator.sanitizeHttpsUrlOrNull(rawUrl) ?: WHO_EEML_PORTAL_URL

            val group = grouped.getOrPut(drugKey) {
                MutableWhoGroup(
                    drugKey = drugKey,
                    genericName = formatCanonicalName(medicineName),
                )
            }
            if (section.isNotBlank()) group.sections.add(section)
            if (listType.isNotBlank()) group.listTypes.add(listType)
            if (indication.isNotBlank()) group.indications.add(indication)
            if (formulation.isNotBlank()) {
                group.dosageForms.add(formulation)
                if (explicitStrength.isBlank()) {
                    strengthExtractRegex.findAll(formulation).forEach { m ->
                        group.strengths.add(m.value.trim())
                    }
                }
            }
            if (explicitStrength.isNotBlank()) group.strengths.add(explicitStrength)
            if (atcCode.isNotBlank()) group.atcCodes.add(atcCode)
            group.urls.add(safeUrl)
        }

        if (grouped.isEmpty()) {
            return OfficialDatasetImportResult(
                datasetKind = OfficialDatasetKind.WHO_EEML_EXPORT,
                skippedRows = skipped,
                errorMessage = "No valid WHO eEML medicine rows found in dataset.",
            )
        }

        val drugs = grouped.values.map { g ->
            val listBadge = g.listTypes.joinToString(" / ").takeIf { it.isNotBlank() }
            val therapeutic = buildString {
                if (g.sections.isNotEmpty()) append(g.sections.joinToString("; "))
                if (listBadge != null) {
                    if (isNotEmpty()) append(" • ")
                    append("WHO EML: ").append(listBadge)
                }
            }
            val portal = g.urls.firstOrNull() ?: WHO_EEML_PORTAL_URL
            val refs = listOf(
                DrugReference(
                    title = "WHO eEML Dataset Import: ${g.genericName}" + (listBadge?.let { " ($it)" } ?: ""),
                    organization = "WHO Model List of Essential Medicines (Official Data Import)",
                    url = portal,
                    officialRegulatory = true,
                    accessType = SourceAccessType.OFFICIAL_DATA_IMPORT,
                ),
                DrugReference(
                    title = "WHO eEML Portal: ${g.genericName}",
                    organization = "World Health Organization (WHO)",
                    url = portal,
                    officialRegulatory = true,
                    accessType = SourceAccessType.REFERENCE_LINK,
                ),
            )
            DrugRecord(
                drugKey = g.drugKey,
                genericName = g.genericName,
                genericNameAr = "",
                brandNames = emptyList(),
                activeIngredient = g.genericName,
                pharmaceuticalClass = g.atcCodes.joinToString("; "),
                therapeuticClass = therapeutic,
                strengths = g.strengths.toList(),
                dosageForms = g.dosageForms.toList(),
                manufacturers = emptyList(),
                countryOfManufacture = "",
                indications = g.indications.joinToString("; "),
                indicationsAr = "",
                contraindications = "",
                contraindicationsAr = "",
                adverseEffects = "",
                adverseEffectsAr = "",
                drugInteractions = "",
                drugInteractionsAr = "",
                precautions = "",
                precautionsAr = "",
                storageInfo = "",
                storageInfoAr = "",
                references = refs,
                verifiedDate = importedDateIso,
                yemenCatalog = false,
                savedOffline = false,
                imageUrl = null,
            )
        }

        return OfficialDatasetImportResult(
            datasetKind = OfficialDatasetKind.WHO_EEML_EXPORT,
            importedDrugs = drugs,
            importedProducts = emptyList(),
            skippedRows = skipped,
        )
    }

    private fun looksLikeEmaPayload(raw: String): Boolean {
        val sample = raw.take(2500).lowercase()
        return sample.contains("medicinename") ||
            sample.contains("name of medicine") ||
            sample.contains("name_of_medicine") ||
            sample.contains("ema_product_number") ||
            sample.contains("medicine_status") ||
            sample.contains("marketingauthorisationholder") ||
            sample.contains("marketing authorisation holder") ||
            sample.contains("marketing_authorisation_developer_applicant_holder") ||
            sample.contains("authorisationstatus") ||
            sample.contains("ema.europa.eu") ||
            sample.contains("productnumber")
    }

    private fun looksLikeWhoEemlPayload(raw: String): Boolean {
        val sample = raw.take(2500).lowercase()
        return sample.contains("essentialmeds.org") ||
            sample.contains("eeml") ||
            sample.contains("eml section") ||
            (sample.contains("atc codes") && sample.contains("formulations")) ||
            (sample.contains("medicine") && sample.contains("formulation") && (sample.contains("section") || sample.contains("list")))
    }

    private fun extractStructuredRows(cleaned: String): List<Map<String, String>>? {
        if (cleaned.startsWith("{") || cleaned.startsWith("[")) {
            val parsed = runCatching { PureJson.parseValue(cleaned) }.getOrNull() ?: return null
            val rawList: List<*> = when (parsed) {
                is List<*> -> parsed
                is Map<*, *> -> {
                    (parsed["data"] as? List<*>)
                        ?: (parsed["results"] as? List<*>)
                        ?: (parsed["medicines"] as? List<*>)
                        ?: (parsed["items"] as? List<*>)
                        ?: (parsed["records"] as? List<*>)
                        ?: return null
                }
                else -> return null
            }
            return rawList.mapNotNull { item ->
                val map = item as? Map<*, *> ?: return@mapNotNull null
                val out = linkedMapOf<String, String>()
                map.forEach { (k, v) ->
                    val key = k?.toString()?.trim().orEmpty()
                    val value = PureJson.cleanNullableString(v).orEmpty()
                    if (key.isNotBlank() && value.isNotBlank()) {
                        out[key] = value
                    }
                }
                out
            }
        }
        return parseDelimitedTable(cleaned)
    }

    internal fun parseDelimitedTable(raw: String): List<Map<String, String>>? {
        val lines = raw.replace("\r\n", "\n").replace("\r", "\n")
        val firstLine = lines.substringBefore('\n')
        val delimiter = if (firstLine.count { it == '\t' } > firstLine.count { it == ',' }) '\t' else ','
        val rows = parseCsvRows(lines, delimiter)
        if (rows.size < 2) return null
        val headers = rows.first().map { it.trim() }
        if (headers.all { it.isBlank() }) return null
        return rows.drop(1).mapNotNull { cols ->
            if (cols.all { it.isBlank() }) return@mapNotNull null
            val map = linkedMapOf<String, String>()
            headers.forEachIndexed { idx, header ->
                if (header.isNotBlank()) {
                    val value = cols.getOrNull(idx)?.trim().orEmpty()
                    if (value.isNotBlank()) map[header] = value
                }
            }
            map
        }
    }

    private fun parseCsvRows(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                inQuotes -> {
                    if (c == '"') {
                        if (i + 1 < text.length && text[i + 1] == '"') {
                            cell.append('"')
                            i += 2
                            continue
                        } else {
                            inQuotes = false
                        }
                    } else {
                        cell.append(c)
                    }
                }
                c == '"' -> inQuotes = true
                c == delimiter -> {
                    currentRow.add(cell.toString())
                    cell.clear()
                }
                c == '\n' -> {
                    currentRow.add(cell.toString())
                    cell.clear()
                    rows.add(currentRow)
                    currentRow = mutableListOf()
                }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(cell.toString())
            rows.add(currentRow)
        }
        return rows
    }

    private fun firstField(row: Map<String, String>, vararg keys: String): String? {
        for (key in keys) {
            row[key]?.takeIf { it.isNotBlank() }?.let { return it }
            val matchedKey = row.keys.firstOrNull { it.equals(key, ignoreCase = true) }
            if (matchedKey != null) {
                row[matchedKey]?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return null
    }

    private fun toDrugKey(rawName: String): String =
        rawName.lowercase()
            .replace(Regex("\\([^)]*\\)"), " ")
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { "imported_${rawName.hashCode().toUInt()}" }

    private fun formatCanonicalName(raw: String): String {
        val clean = raw.trim()
        return if (clean.length > 2 && clean == clean.uppercase()) {
            clean.lowercase().split(Regex("\\s+")).joinToString(" ") { w ->
                w.replaceFirstChar { it.uppercase() }
            }
        } else clean
    }

    private fun sanitizeId(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(44)

    internal fun extractXlsxRows(xlsxBytes: ByteArray): List<Map<String, String>>? = runCatching {
        var sharedStringsBytes: ByteArray? = null
        var firstSheetBytes: ByteArray? = null
        var fallbackSheetBytes: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(xlsxBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    when (entry.name) {
                        "xl/sharedStrings.xml" -> sharedStringsBytes = zis.readBytes()
                        "xl/worksheets/sheet1.xml" -> firstSheetBytes = zis.readBytes()
                        else -> if (entry.name.startsWith("xl/worksheets/sheet") && entry.name.endsWith(".xml") && fallbackSheetBytes == null) {
                            fallbackSheetBytes = zis.readBytes()
                        }
                    }
                }
                entry = zis.nextEntry
            }
        }
        val sheetBytes = firstSheetBytes ?: fallbackSheetBytes ?: return null
        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val sharedStrings = mutableListOf<String>()
        if (sharedStringsBytes != null) {
            val doc = dbf.newDocumentBuilder().parse(ByteArrayInputStream(sharedStringsBytes))
            val siNodes = doc.getElementsByTagName("si")
            for (i in 0 until siNodes.length) {
                val siEl = siNodes.item(i) as? Element ?: continue
                val tNodes = siEl.getElementsByTagName("t")
                val sb = StringBuilder()
                for (j in 0 until tNodes.length) {
                    sb.append(tNodes.item(j).textContent.orEmpty())
                }
                sharedStrings.add(sb.toString())
            }
        }

        val sheetDoc = dbf.newDocumentBuilder().parse(ByteArrayInputStream(sheetBytes))
        val rowNodes = sheetDoc.getElementsByTagName("row")
        val rawRows = mutableListOf<List<String>>()
        for (i in 0 until rowNodes.length) {
            val rowEl = rowNodes.item(i) as? Element ?: continue
            val cellNodes = rowEl.getElementsByTagName("c")
            if (cellNodes.length == 0) continue
            val colMap = linkedMapOf<Int, String>()
            var maxCol = -1
            var sequentialCol = 0
            for (j in 0 until cellNodes.length) {
                val cellEl = cellNodes.item(j) as? Element ?: continue
                val ref = cellEl.getAttribute("r")
                val colIdx = if (ref.isNotBlank()) excelCellRefToColIndex(ref) else sequentialCol
                sequentialCol = colIdx + 1
                if (colIdx > maxCol) maxCol = colIdx

                val type = cellEl.getAttribute("t")
                val vText = (cellEl.getElementsByTagName("v").item(0) as? Element)?.textContent
                val value = when {
                    type == "s" && vText != null -> {
                        val idx = vText.trim().toIntOrNull()
                        if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                    }
                    type == "inlineStr" -> {
                        val tNodes = cellEl.getElementsByTagName("t")
                        val sb = StringBuilder()
                        for (k in 0 until tNodes.length) {
                            sb.append(tNodes.item(k).textContent.orEmpty())
                        }
                        sb.toString()
                    }
                    else -> vText.orEmpty()
                }.trim()
                if (value.isNotEmpty()) {
                    colMap[colIdx] = value
                }
            }
            if (colMap.isNotEmpty() && maxCol >= 0) {
                val rowList = List(maxCol + 1) { colMap[it].orEmpty() }
                rawRows.add(rowList)
            }
        }
        if (rawRows.size < 2) return null
        val headers = rawRows.first().map { it.trim() }
        if (headers.all { it.isBlank() }) return null
        rawRows.drop(1).mapNotNull { cols ->
            if (cols.all { it.isBlank() }) return@mapNotNull null
            val map = linkedMapOf<String, String>()
            headers.forEachIndexed { idx, header ->
                if (header.isNotBlank()) {
                    val v = cols.getOrNull(idx)?.trim().orEmpty()
                    if (v.isNotBlank()) map[header] = v
                }
            }
            map
        }
    }.getOrNull()

    private fun excelCellRefToColIndex(ref: String): Int {
        var col = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return (col - 1).coerceAtLeast(0)
    }

    private class MutableEmaGroup(
        val drugKey: String,
        val genericName: String,
        val activeIngredient: String,
        val brandNames: LinkedHashSet<String> = linkedSetOf(),
        val manufacturers: LinkedHashSet<String> = linkedSetOf(),
        val dosageForms: LinkedHashSet<String> = linkedSetOf(),
        val strengths: LinkedHashSet<String> = linkedSetOf(),
        val therapeuticAreas: LinkedHashSet<String> = linkedSetOf(),
        val indications: LinkedHashSet<String> = linkedSetOf(),
        val atcCodes: LinkedHashSet<String> = linkedSetOf(),
        val statuses: LinkedHashSet<String> = linkedSetOf(),
        val urls: LinkedHashSet<String> = linkedSetOf(),
        val products: MutableList<CommercialProductEntity> = mutableListOf(),
    )

    private class MutableWhoGroup(
        val drugKey: String,
        val genericName: String,
        val sections: LinkedHashSet<String> = linkedSetOf(),
        val listTypes: LinkedHashSet<String> = linkedSetOf(),
        val indications: LinkedHashSet<String> = linkedSetOf(),
        val dosageForms: LinkedHashSet<String> = linkedSetOf(),
        val strengths: LinkedHashSet<String> = linkedSetOf(),
        val atcCodes: LinkedHashSet<String> = linkedSetOf(),
        val urls: LinkedHashSet<String> = linkedSetOf(),
    )
}
