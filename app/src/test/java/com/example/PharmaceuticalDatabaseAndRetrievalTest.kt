package com.example

import com.example.core.PureJson
import com.example.data.DrugCatalogMatcher
import com.example.data.SearchMatchFilter
import com.example.data.SearchMatchKind
import com.example.data.local.DrugCatalogEntity
import com.example.data.local.SeedCatalog
import com.example.data.model.DrugRecord
import com.example.data.model.DrugReference
import com.example.data.remote.OfficialDrugApiParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PharmaceuticalDatabaseAndRetrievalTest {

    private fun DrugCatalogEntity.toDomainForTest(): DrugRecord {
        val refs = (PureJson.parseArray(referencesJson) ?: emptyList<Any?>()).mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            DrugReference(
                title = obj["title"]?.toString().orEmpty(),
                organization = obj["organization"]?.toString().orEmpty(),
                url = obj["url"]?.toString().orEmpty(),
                officialRegulatory = obj["officialRegulatory"] as? Boolean ?: true,
            )
        }
        return DrugRecord(
            drugKey = drugKey,
            genericName = genericName,
            genericNameAr = genericNameAr,
            brandNames = DrugCatalogMatcher.splitCatalogList(brandNamesCsv),
            activeIngredient = activeIngredient,
            pharmaceuticalClass = pharmaceuticalClass,
            therapeuticClass = therapeuticClass,
            strengths = DrugCatalogMatcher.splitCatalogList(strengthsCsv),
            dosageForms = DrugCatalogMatcher.splitCatalogList(dosageFormsCsv),
            manufacturers = DrugCatalogMatcher.splitCatalogList(manufacturersCsv),
            countryOfManufacture = countryOfManufacture,
            indications = indications,
            indicationsAr = indicationsAr,
            contraindications = contraindications,
            contraindicationsAr = contraindicationsAr,
            adverseEffects = adverseEffects,
            adverseEffectsAr = adverseEffectsAr,
            drugInteractions = drugInteractions,
            drugInteractionsAr = drugInteractionsAr,
            precautions = precautions,
            precautionsAr = precautionsAr,
            storageInfo = storageInfo,
            storageInfoAr = storageInfoAr,
            references = refs,
            verifiedDate = verifiedDate,
            yemenCatalog = yemenCatalog,
            savedOffline = savedOffline,
            imageUrl = imageUrl,
        )
    }

    private val domainDrugs: List<DrugRecord> by lazy {
        SeedCatalog.initialDrugs.map { it.toDomainForTest() }
    }

    @Test
    fun `seed catalog maintains full relational parity and verified regulatory references`() {
        assertTrue(domainDrugs.size >= 24)
        val keys = domainDrugs.map { it.drugKey }.toSet()
        assertEquals(domainDrugs.size, keys.size)

        // Every commercial product links to an existing drugKey with non-empty verified metadata
        assertTrue(SeedCatalog.initialCommercialProducts.size >= 50)
        SeedCatalog.initialCommercialProducts.forEach { prod ->
            assertTrue("Orphan drugKey ${prod.drugKey}", prod.drugKey in keys)
            assertTrue(prod.brandName.isNotBlank())
            assertTrue(prod.manufacturer.isNotBlank())
            assertTrue(prod.strength.isNotBlank())
            assertTrue(prod.dosageForm.isNotBlank())
            assertTrue(prod.verifiedSource.isNotBlank())
        }

        // Interaction-referenced drugs must exist in catalog
        assertTrue("clopidogrel" in keys)
        assertTrue("tizanidine" in keys)
        assertTrue("ciprofloxacin" in keys)
        assertTrue("omeprazole" in keys)
    }

    @Test
    fun `generic to brand matching works in English, Arabic, and INN-USAN equivalents`() {
        val amoxMatches = DrugCatalogMatcher.searchAndRank(
            rawQuery = "Amoxicillin",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
            filter = SearchMatchFilter.GENERIC_TO_BRAND,
        )
        assertTrue(amoxMatches.isNotEmpty())
        assertEquals("amoxicillin", amoxMatches.first().drug.drugKey)
        assertEquals(SearchMatchKind.GENERIC, amoxMatches.first().matchKind)
        assertTrue(amoxMatches.first().drug.brandNames.contains("Amoxil"))

        val arabicOmep = DrugCatalogMatcher.searchAndRank(
            rawQuery = "أوميبرازول",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
            filter = SearchMatchFilter.GENERIC_TO_BRAND,
        )
        assertEquals("omeprazole", arabicOmep.first().drug.drugKey)
        assertEquals(SearchMatchKind.ARABIC_GENERIC, arabicOmep.first().matchKind)

        // USAN Acetaminophen resolves to Paracetamol (Acetaminophen)
        val acetaminophenHits = DrugCatalogMatcher.searchAndRank(
            rawQuery = "Acetaminophen",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
            filter = SearchMatchFilter.GENERIC_TO_BRAND,
        )
        assertTrue(acetaminophenHits.any { it.drug.drugKey == "paracetamol" })

        // USAN Albuterol resolves to Salbutamol (Albuterol)
        val albuterolHits = DrugCatalogMatcher.searchAndRank(
            rawQuery = "Albuterol",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
            filter = SearchMatchFilter.GENERIC_TO_BRAND,
        )
        assertTrue(albuterolHits.any { it.drug.drugKey == "salbutamol" })
    }

    @Test
    fun `brand to generic matching resolves English and Arabic commercial names accurately`() {
        val augmentin = DrugCatalogMatcher.searchAndRank(
            rawQuery = "Augmentin",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
            filter = SearchMatchFilter.BRAND_TO_GENERIC,
        )
        assertEquals(1, augmentin.size)
        assertEquals("amoxicillin_clavulanate", augmentin.first().drug.drugKey)
        assertEquals(SearchMatchKind.BRAND, augmentin.first().matchKind)

        val arabicFlagyl = DrugCatalogMatcher.searchAndRank(
            rawQuery = "فلاجيل",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
            filter = SearchMatchFilter.BRAND_TO_GENERIC,
        )
        assertEquals(1, arabicFlagyl.size)
        assertEquals("metronidazole", arabicFlagyl.first().drug.drugKey)
        assertEquals(SearchMatchKind.ARABIC_BRAND, arabicFlagyl.first().matchKind)

        val plavix = DrugCatalogMatcher.searchAndRank(
            rawQuery = "Plavix",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
            filter = SearchMatchFilter.BRAND_TO_GENERIC,
        )
        assertEquals("clopidogrel", plavix.first().drug.drugKey)
    }

    @Test
    fun `search supports manufacturer, strength, dosage form, drug class, and multi-token queries`() {
        val shaphaco = DrugCatalogMatcher.searchAndRank(
            rawQuery = "Shaphaco",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
        )
        assertTrue(shaphaco.size >= 8)
        assertTrue(shaphaco.all { it.matchKind == SearchMatchKind.MANUFACTURER || it.drug.manufacturers.any { m -> m.contains("Shaphaco", ignoreCase = true) } })

        val multiToken = DrugCatalogMatcher.searchAndRank(
            rawQuery = "Augmentin 1 g",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
        )
        assertEquals(1, multiToken.size)
        assertEquals("amoxicillin_clavulanate", multiToken.first().drug.drugKey)

        val fluoroquinolones = DrugCatalogMatcher.searchAndRank(
            rawQuery = "Fluoroquinolone",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
        )
        assertTrue(fluoroquinolones.any { it.drug.drugKey == "ciprofloxacin" })
        assertTrue(fluoroquinolones.any { it.drug.drugKey == "levofloxacin" })

        val inhalers = DrugCatalogMatcher.searchAndRank(
            rawQuery = "MDI Inhaler",
            drugs = domainDrugs,
            commercialProducts = SeedCatalog.initialCommercialProducts,
        )
        assertTrue(inhalers.any { it.drug.drugKey == "salbutamol" })
    }

    @Test
    fun `splitCatalogList preserves corporate commas safely`() {
        val parsed = DrugCatalogMatcher.splitCatalogList(
            "Eli Lilly and Company, Inc.; Pfizer Laboratories Div Pfizer, LLC; GlaxoSmithKline"
        )
        assertEquals(
            listOf("Eli Lilly and Company, Inc.", "Pfizer Laboratories Div Pfizer, LLC", "GlaxoSmithKline"),
            parsed
        )
    }

    @Test
    fun `buildSearchTerms resolves parenthetical INN-USAN and combinations cleanly`() {
        val paracetamol = domainDrugs.first { it.drugKey == "paracetamol" }
        val terms = OfficialDrugApiParser.buildSearchTerms("بانادول", paracetamol)
        assertTrue(terms.any { it.equals("Paracetamol", ignoreCase = true) })
        assertTrue(terms.any { it.equals("Acetaminophen", ignoreCase = true) })
        assertFalse(terms.any { it == "Paracetamol (Acetaminophen)" })
    }

    @Test
    fun `official drug API parser merges FDA, DrugsAtFDA, NDC, DailyMed, RxNorm, and PubMed without fabricating missing fields`() {
        val fdaLabelJson = """
            {
              "results": [
                {
                  "openfda": {
                    "generic_name": ["METFORMIN HYDROCHLORIDE"],
                    "brand_name": ["GLUCOPHAGE", "FORTAMET"],
                    "substance_name": ["METFORMIN HYDROCHLORIDE"],
                    "pharm_class_epc": ["Biguanide [EPC]"],
                    "manufacturer_name": ["Merck Sharp & Dohme"],
                    "dosage_form": ["TABLET"],
                    "spl_set_id": ["set-1234-abcd"]
                  },
                  "indications_and_usage": ["Indicated as an adjunct to diet and exercise to improve glycemic control in adults with type 2 diabetes mellitus."],
                  "adverse_reactions": ["Diarrhea, nausea/vomiting, flatulence, asthenia."]
                }
              ]
            }
        """.trimIndent()

        val drugsFdaJson = """
            {
              "results": [
                {
                  "application_number": "NDA020357",
                  "sponsor_name": "EMD SERONO",
                  "products": [
                    {
                      "brand_name": "GLUCOPHAGE",
                      "dosage_form": "TABLET",
                      "route": "ORAL",
                      "active_ingredients": [{"name": "METFORMIN HYDROCHLORIDE", "strength": "500MG"}]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val ndcJson = """
            {
              "results": [
                {
                  "product_ndc": "0087-6060",
                  "generic_name": "Metformin Hydrochloride",
                  "brand_name": "Glucophage XR",
                  "labeler_name": "Bristol-Myers Squibb, Inc.",
                  "dosage_form": "TABLET, EXTENDED RELEASE",
                  "route": ["ORAL"],
                  "active_ingredients": [{"strength": "750 mg/1"}]
                }
              ]
            }
        """.trimIndent()

        val dailyMedSplJson = """
            {
              "data": [
                {
                  "setid": "dm-set-999",
                  "title": "METFORMIN HYDROCHLORIDE TABLET [SANDOZ]"
                }
              ]
            }
        """.trimIndent()

        val dailyMedMediaJson = """
            {
              "data": {
                "media": [
                  {"mime_type": "image/jpeg", "url": "https://dailymed.nlm.nih.gov/dailymed/image.cfm?id=999"}
                ]
              }
            }
        """.trimIndent()

        val rxDrugsJson = """
            {
              "drugGroup": {
                "conceptGroup": [
                  {
                    "tty": "SBD",
                    "conceptProperties": [
                      {"name": "metformin hydrochloride 850 MG Oral Tablet [Glucophage]"}
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val pubMedSearchJson = """{"esearchresult":{"idlist":["38123456"]}}"""
        val pubMedSummaryJson = """
            {
              "result": {
                "38123456": {
                  "title": "Clinical pharmacokinetics of metformin in Type 2 diabetes",
                  "source": "Clin Pharmacokinet"
                }
              }
            }
        """.trimIndent()

        val merged = OfficialDrugApiParser.mergeOfficialResponses(
            query = "Glucophage",
            verifiedDateIso = "2026-12-04",
            existingSeed = null,
            fdaLabelJsonRaw = fdaLabelJson,
            drugsFdaJsonRaw = drugsFdaJson,
            openFdaNdcJsonRaw = ndcJson,
            dailyMedSplJsonRaw = dailyMedSplJson,
            dailyMedMediaJsonRaw = dailyMedMediaJson,
            rxNavDrugsJsonRaw = rxDrugsJson,
            pubMedSearchJsonRaw = pubMedSearchJson,
            pubMedSummaryJsonRaw = pubMedSummaryJson,
        )

        val drug = merged.drugRecord
        assertNotNull(drug)
        drug!!
        assertEquals("Metformin Hydrochloride", drug.genericName)
        assertTrue(drug.brandNames.any { it.equals("Glucophage", ignoreCase = true) })
        assertTrue(drug.brandNames.any { it.equals("Glucophage Xr", ignoreCase = true) || it.equals("Glucophage XR", ignoreCase = true) })
        assertTrue(drug.strengths.contains("850 MG"))
        assertTrue(drug.strengths.contains("500MG"))
        assertTrue(drug.manufacturers.any { it.contains("Bristol-Myers", ignoreCase = true) })
        assertEquals("2026-12-04", drug.verifiedDate)
        assertEquals("https://dailymed.nlm.nih.gov/dailymed/image.cfm?id=999", drug.imageUrl)

        // Official sources retrieved & zero-fabrication for omitted sections
        assertTrue(merged.retrievedFromApis.contains("FDA OpenFDA Label"))
        assertTrue(merged.retrievedFromApis.contains("Drugs@FDA"))
        assertTrue(merged.retrievedFromApis.contains("OpenFDA NDC"))
        assertTrue(merged.retrievedFromApis.contains("DailyMed (NIH)"))
        assertTrue(merged.retrievedFromApis.contains("NLM RxNorm"))
        assertTrue(merged.retrievedFromApis.contains("PubMed (NCBI)"))
        assertTrue(merged.retrievedProducts.size >= 2)
        assertTrue(merged.retrievedProducts.all { it.drugKey == drug.drugKey })
        assertTrue(drug.references.any { it.url == "https://pubmed.ncbi.nlm.nih.gov/38123456/" && it.title.contains("Clin Pharmacokinet") })
        // Field absent in mock official payload must remain empty, never fabricated!
        assertEquals("", drug.contraindications)
        assertEquals("", drug.storageInfo)
    }

    @Test
    fun `official drug API parser never fabricates a record when all regulatory APIs return empty`() {
        val result = OfficialDrugApiParser.mergeOfficialResponses(
            query = "UnlistedFakeCompoundXYZ",
            verifiedDateIso = "2026-12-04",
            existingSeed = null,
            fdaLabelJsonRaw = """{"error":{"code":"NOT_FOUND"}}""",
            drugsFdaJsonRaw = null,
            openFdaNdcJsonRaw = null,
            dailyMedSplJsonRaw = """{"data":[]}""",
            rxNavDrugsJsonRaw = """{"drugGroup":{}}""",
            pubMedSearchJsonRaw = """{"esearchresult":{"idlist":[]}}""",
        )

        assertNull(result.drugRecord)
        assertTrue(result.retrievedProducts.isEmpty())
        assertTrue(result.retrievedFromApis.isEmpty())
        assertNotNull(result.errorMessage)
    }
}
