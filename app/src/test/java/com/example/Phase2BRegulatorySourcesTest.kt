package com.example

import com.example.core.ArabicStrings
import com.example.core.EnglishStrings
import com.example.core.sourceAccessLabel
import com.example.data.PharmaceuticalRepository
import com.example.data.local.AbudRxDao
import com.example.data.local.CachedSearchEntity
import com.example.data.local.CommercialProductEntity
import com.example.data.local.DrugCatalogEntity
import com.example.data.local.LegacyUnownedSavedDrugEntity
import com.example.data.local.PrescriptionDeletionTombstoneEntity
import com.example.data.local.PrescriptionEntity
import com.example.data.local.UserSavedDrugEntity
import com.example.data.model.DrugReference
import com.example.data.model.FirestorePrescriptionDoc
import com.example.data.model.FirestorePrescriptionTombstoneDoc
import com.example.data.model.FirestoreSavedMedicineDoc
import com.example.data.model.ExtractedMedication
import com.example.data.model.SourceAccessType
import com.example.data.remote.CloudSyncGateway
import com.example.data.remote.DrugFetchErrorCode
import com.example.data.remote.OfficialDatasetKind
import com.example.data.remote.OfficialDrugApiParser
import com.example.data.remote.OfficialDrugSearchGateway
import com.example.data.remote.OfficialRegulatoryDatasetImporter
import com.example.data.remote.OfficialRegulatorySourceRegistry
import com.example.data.remote.OnlineDrugFetchResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2BRegulatorySourcesTest {

    // --- Minimal In-Memory Test Doubles preserving Phase 2A.1 semantics ---

    private class InMemoryDao : AbudRxDao {
        val prescriptions = LinkedHashMap<String, PrescriptionEntity>()
        val drugs = LinkedHashMap<String, DrugCatalogEntity>()
        val products = LinkedHashMap<String, CommercialProductEntity>()
        val cachedSearches = LinkedHashMap<String, CachedSearchEntity>()
        val tombstones = LinkedHashMap<String, PrescriptionDeletionTombstoneEntity>()
        val userSavedDrugs = LinkedHashMap<Pair<String, String>, UserSavedDrugEntity>()

        private val drugsFlow = MutableStateFlow<List<DrugCatalogEntity>>(emptyList())
        private val userSavedFlow = MutableStateFlow<List<UserSavedDrugEntity>>(emptyList())

        private fun refreshDrugs() {
            drugsFlow.value = drugs.values.sortedBy { it.genericName }
        }

        private fun refreshUserSaved() {
            userSavedFlow.value = userSavedDrugs.values.sortedBy { it.genericName }
        }

        override fun observePrescriptions(userId: String): Flow<List<PrescriptionEntity>> =
            MutableStateFlow(emptyList())

        override suspend fun getPrescriptionById(id: String): PrescriptionEntity? = prescriptions[id]
        override suspend fun getPendingSyncPrescriptions(userId: String): List<PrescriptionEntity> = emptyList()
        override suspend fun upsertPrescription(entity: PrescriptionEntity) { prescriptions[entity.id] = entity }
        override suspend fun markPrescriptionSynced(id: String) {}
        override suspend fun deletePrescriptionById(id: String) { prescriptions.remove(id) }
        override suspend fun deleteAllUserPrescriptions(userId: String) {}
        override suspend fun deletePrescriptionsOlderThan(userId: String, cutoffMillis: Long) {}

        override fun observeAllDrugs(): Flow<List<DrugCatalogEntity>> = drugsFlow
        override fun observeSavedDrugs(): Flow<List<DrugCatalogEntity>> = MutableStateFlow(emptyList())
        override fun observeYemenDrugs(): Flow<List<DrugCatalogEntity>> =
            drugsFlow.map { it.filter { d -> d.yemenCatalog } }

        override suspend fun searchDrugsLocal(query: String): List<DrugCatalogEntity> =
            drugs.values.filter {
                query.isBlank() ||
                    it.genericName.contains(query, ignoreCase = true) ||
                    it.brandNamesCsv.contains(query, ignoreCase = true) ||
                    it.activeIngredient.contains(query, ignoreCase = true)
            }

        override suspend fun getDrugByKey(drugKey: String): DrugCatalogEntity? = drugs[drugKey]
        override suspend fun getAllDrugKeys(): List<String> = drugs.keys.toList()
        override suspend fun countDrugs(): Int = drugs.size
        override suspend fun upsertDrugs(drugs: List<DrugCatalogEntity>) {
            drugs.forEach { this.drugs[it.drugKey] = it }
            refreshDrugs()
        }

        override suspend fun upsertDrug(drug: DrugCatalogEntity) {
            drugs[drug.drugKey] = drug
            refreshDrugs()
        }

        override suspend fun setDrugSavedOffline(drugKey: String, saved: Boolean) {}
        override suspend fun getPendingSyncDrugs(): List<DrugCatalogEntity> = emptyList()
        override suspend fun updateDrugSyncState(drugKey: String, pending: Boolean, error: String?) {}
        override fun observeAllCommercialProducts(): Flow<List<CommercialProductEntity>> =
            MutableStateFlow(products.values.toList())

        override suspend fun getAllCommercialProducts(): List<CommercialProductEntity> = products.values.toList()
        override suspend fun getAllProductIds(): List<String> = products.keys.toList()
        override suspend fun getCommercialProductsForDrug(drugKey: String): List<CommercialProductEntity> =
            products.values.filter { it.drugKey == drugKey }

        override suspend fun searchCommercialProducts(query: String): List<CommercialProductEntity> = emptyList()
        override suspend fun upsertCommercialProducts(products: List<CommercialProductEntity>) {
            products.forEach { this.products[it.productId] = it }
        }

        override suspend fun getCachedSearch(key: String): CachedSearchEntity? = cachedSearches[key]
        override fun observeCachedSearches(): Flow<List<CachedSearchEntity>> =
            MutableStateFlow(cachedSearches.values.toList())

        override suspend fun upsertCachedSearch(entity: CachedSearchEntity) {
            cachedSearches[entity.cacheKey] = entity
        }

        override suspend fun getDeletionTombstone(prescriptionId: String): PrescriptionDeletionTombstoneEntity? =
            tombstones[prescriptionId]

        override suspend fun getAllDeletionTombstonesForUser(userId: String): List<PrescriptionDeletionTombstoneEntity> =
            tombstones.values.filter { it.userId == userId }

        override suspend fun getPendingDeletionTombstones(userId: String): List<PrescriptionDeletionTombstoneEntity> =
            emptyList()

        override suspend fun upsertDeletionTombstone(tombstone: PrescriptionDeletionTombstoneEntity) {
            tombstones[tombstone.prescriptionId] = tombstone
        }

        override suspend fun markDeletionTombstoneAcknowledged(
            prescriptionId: String,
            userId: String,
            syncedAtMillis: Long,
        ) {}

        override suspend fun updateDeletionTombstoneError(prescriptionId: String, userId: String, error: String?) {}

        override fun observeAllUserDrugStates(userId: String): Flow<List<UserSavedDrugEntity>> =
            userSavedFlow.map { it.filter { d -> d.userId == userId } }

        override fun observeUserSavedDrugs(userId: String): Flow<List<UserSavedDrugEntity>> =
            userSavedFlow.map { it.filter { d -> d.userId == userId && d.savedOffline } }

        override suspend fun getUserSavedDrug(userId: String, drugKey: String): UserSavedDrugEntity? =
            userSavedDrugs[userId to drugKey]

        override suspend fun getAllUserSavedDrugStates(userId: String): List<UserSavedDrugEntity> =
            userSavedDrugs.values.filter { it.userId == userId }

        override suspend fun getPendingSyncUserSavedDrugs(userId: String): List<UserSavedDrugEntity> =
            userSavedDrugs.values.filter { it.userId == userId && it.cloudSyncPending }

        override suspend fun upsertUserSavedDrug(entity: UserSavedDrugEntity) {
            userSavedDrugs[entity.userId to entity.drugKey] = entity
            refreshUserSaved()
        }

        override suspend fun updateUserSavedDrugSyncState(
            userId: String,
            drugKey: String,
            pending: Boolean,
            error: String?,
        ) {}

        override suspend fun getLegacyUnownedSavedDrugs(): List<LegacyUnownedSavedDrugEntity> = emptyList()
    }

    private class NoOpCloudGateway : CloudSyncGateway {
        override suspend fun upsertPrescription(
            entity: PrescriptionEntity,
            medications: List<ExtractedMedication>,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun deletePrescription(prescriptionId: String): Result<Unit> = Result.success(Unit)
        override suspend fun deletePrescriptionWithTombstone(
            prescriptionId: String,
            ownerUserId: String,
            deletedAtMillis: Long,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun fetchCloudPrescriptions(): List<FirestorePrescriptionDoc> = emptyList()
        override suspend fun fetchCloudPrescriptionTombstones(): List<FirestorePrescriptionTombstoneDoc> = emptyList()
        override suspend fun saveMedicineToCloud(drug: com.example.data.model.DrugRecord): Result<Unit> =
            Result.success(Unit)
        override suspend fun removeSavedMedicineFromCloud(drugKey: String): Result<Unit> = Result.success(Unit)
        override suspend fun fetchCloudSavedMedicines(): List<FirestoreSavedMedicineDoc> = emptyList()
        override suspend fun syncUserProfile(
            preferredLanguage: String,
            cloudConsent: Boolean,
            retentionDays: Int,
        ): Result<Unit> = Result.success(Unit)
    }

    // --- Test 1: MedlinePlus Connect URL construction & Atom-JSON parsing ---

    @Test
    fun `medlineplus connect URL builder uses verified HL7 OIDs and JSON format without unsupported params`() {
        val rxUrl = OfficialDrugApiParser.buildMedlinePlusConnectUrl(
            codeSystemOid = OfficialDrugApiParser.MEDLINE_PLUS_RXNORM_OID,
            code = "6809",
            displayName = "Metformin",
        )
        assertNotNull(rxUrl)
        rxUrl!!
        assertTrue(rxUrl.startsWith("https://connect.medlineplus.gov/service?"))
        assertTrue(rxUrl.contains("mainSearchCriteria.v.cs=2.16.840.1.113883.6.88"))
        assertTrue(rxUrl.contains("mainSearchCriteria.v.c=6809"))
        assertTrue(rxUrl.contains("mainSearchCriteria.v.dn=Metformin"))
        assertTrue(rxUrl.contains("knowledgeResponseType=application/json"))
        assertTrue(rxUrl.contains("informationRecipient.languageCode.c=en"))

        val ndcUrl = OfficialDrugApiParser.buildMedlinePlusConnectUrl(
            codeSystemOid = OfficialDrugApiParser.MEDLINE_PLUS_NDC_OID,
            code = "0087-6060",
        )
        assertNotNull(ndcUrl)
        assertTrue(ndcUrl!!.contains("mainSearchCriteria.v.cs=2.16.840.1.113883.6.69"))

        assertNull(OfficialDrugApiParser.buildMedlinePlusConnectUrl(OfficialDrugApiParser.MEDLINE_PLUS_RXNORM_OID, "   "))
    }

    @Test
    fun `medlineplus connect parser handles Atom _value wrappers, HTML cleanup, unsafe URL rejection, and empty feeds`() {
        val validJson = """
            {
              "feed": {
                "title": {"_value": "MedlinePlus Connect"},
                "entry": [
                  {
                    "title": {"_value": "Metformin"},
                    "link": [
                      {"href": "https://medlineplus.gov/druginfo/meds/a696005.html", "rel": "alternate", "type": "text/html"}
                    ],
                    "summary": {"_value": "<p>Metformin is used alone or with other medications to treat <b>type 2 diabetes</b>.</p><p>Follow all directions on your prescription label.</p>"}
                  },
                  {
                    "title": {"_value": "Insecure Redirect Test"},
                    "link": [
                      {"href": "http://insecure.example.com/drug"}
                    ],
                    "summary": {"_value": "Should reject non-https link cleanly"}
                  }
                ]
              }
            }
        """.trimIndent()

        val entries = OfficialDrugApiParser.parseMedlinePlusEntries(validJson)
        assertEquals(2, entries.size)
        assertEquals("Metformin", entries[0].title)
        assertEquals("https://medlineplus.gov/druginfo/meds/a696005.html", entries[0].url)
        assertEquals(
            "Metformin is used alone or with other medications to treat type 2 diabetes. Follow all directions on your prescription label.",
            entries[0].summaryText,
        )
        // Unsafe http:// URL must be sanitized to empty string rather than stored as clickable link
        assertEquals("", entries[1].url)

        // Empty or malformed payloads never crash or fabricate entries
        assertTrue(OfficialDrugApiParser.parseMedlinePlusEntries("""{"feed":{"entry":[]}}""").isEmpty())
        assertTrue(OfficialDrugApiParser.parseMedlinePlusEntries("not-json-at-all").isEmpty())
        assertTrue(OfficialDrugApiParser.parseMedlinePlusEntries(null).isEmpty())
    }

    @Test
    fun `mergeOfficialResponses integrates MedlinePlus Connect as LIVE_CONNECTOR with REFERENCE_LINK output`() {
        val medlinePlusJson = """
            {
              "feed": {
                "entry": [
                  {
                    "title": {"_value": "Amoxicillin"},
                    "link": [{"href": "https://medlineplus.gov/druginfo/meds/a685001.html", "rel": "alternate"}],
                    "summary": {"_value": "<p>Amoxicillin is a penicillin-like antibiotic used to treat bacterial infections.</p>"}
                  }
                ]
              }
            }
        """.trimIndent()
        val rxNormJson = """
            {"drugGroup":{"conceptGroup":[{"tty":"IN","conceptProperties":[{"name":"amoxicillin"}]}]}}
        """.trimIndent()

        val merged = OfficialDrugApiParser.mergeOfficialResponses(
            query = "Amoxicillin",
            verifiedDateIso = "2026-12-05",
            existingSeed = null,
            rxNavDrugsJsonRaw = rxNormJson,
            medlinePlusJsonRaw = medlinePlusJson,
        )

        assertNotNull(merged.drugRecord)
        assertTrue(merged.retrievedFromApis.contains("NLM RxNorm"))
        assertTrue(merged.retrievedFromApis.contains("MedlinePlus Connect (NIH)"))
        assertEquals(
            "Amoxicillin is a penicillin-like antibiotic used to treat bacterial infections.",
            merged.medlinePlusSummary,
        )
        assertTrue(
            merged.sourceAttributions.any {
                it.name == "MedlinePlus Connect (NIH)" && it.accessType == SourceAccessType.LIVE_CONNECTOR
            }
        )
        assertTrue(
            merged.drugRecord!!.references.any {
                it.url == "https://medlineplus.gov/druginfo/meds/a685001.html" &&
                    it.accessType == SourceAccessType.REFERENCE_LINK
            }
        )
    }

    // --- Test 2: EMA Official Data Import (JSON & CSV) ---

    @Test
    fun `ema medicines dataset importer parses official JSON and CSV exports as OFFICIAL_DATA_IMPORT without inventing fields`() {
        val emaJson = """
            {
              "data": [
                {
                  "medicineName": "Ozempic",
                  "activeSubstance": "semaglutide",
                  "authorisationStatus": "Authorised",
                  "marketingAuthorisationHolder": "Novo Nordisk A/S",
                  "therapeuticArea": "Diabetes Mellitus, Type 2",
                  "pharmaceuticalForm": "Solution for injection",
                  "strength": "1 mg",
                  "productNumber": "EMEA/H/C/004174",
                  "atcCode": "A10BJ06",
                  "url": "https://www.ema.europa.eu/en/medicines/human/EPAR/ozempic"
                },
                {
                  "medicineName": "",
                  "activeSubstance": ""
                }
              ]
            }
        """.trimIndent()

        val jsonResult = OfficialRegulatoryDatasetImporter.parseAutoDetectedDataset(
            rawContent = emaJson,
            fileNameHint = "medicines_output_medicines_en.json",
            importedDateIso = "2026-12-05",
        )
        assertTrue(jsonResult.isSuccess)
        assertEquals(OfficialDatasetKind.EMA_MEDICINES_EXPORT, jsonResult.datasetKind)
        assertEquals(1, jsonResult.importedDrugs.size)
        assertEquals(1, jsonResult.skippedRows)
        val semaglutide = jsonResult.importedDrugs.first()
        assertEquals("semaglutide", semaglutide.drugKey)
        assertTrue(semaglutide.brandNames.contains("Ozempic"))
        assertTrue(semaglutide.manufacturers.contains("Novo Nordisk A/S"))
        assertTrue(semaglutide.strengths.contains("1 mg"))
        assertTrue(semaglutide.dosageForms.contains("Solution for injection"))
        assertEquals("A10BJ06", semaglutide.pharmaceuticalClass)
        // Missing sections must stay empty, never fabricated
        assertEquals("", semaglutide.contraindications)
        assertEquals("", semaglutide.storageInfo)
        assertTrue(semaglutide.references.any { it.accessType == SourceAccessType.OFFICIAL_DATA_IMPORT })
        assertTrue(
            semaglutide.references.any {
                it.accessType == SourceAccessType.REFERENCE_LINK &&
                    it.url == "https://www.ema.europa.eu/en/medicines/human/EPAR/ozempic"
            }
        )
        assertEquals("EMA Official Import (EMEA/H/C/004174)", jsonResult.importedProducts.first().verifiedSource)

        val emaCsv = """
            Name of medicine,Active substance,Authorisation status,Marketing authorisation holder,Therapeutic area,Pharmaceutical form,Product number,URL
            "Eliquis","apixaban","Authorised","Bristol-Myers Squibb / Pfizer EEIG","Venous Thromboembolism; Atrial Fibrillation","Film-coated tablet","EMEA/H/C/002148","https://www.ema.europa.eu/en/medicines/human/EPAR/eliquis"
        """.trimIndent()

        val csvResult = OfficialRegulatoryDatasetImporter.parseAutoDetectedDataset(
            rawContent = emaCsv,
            fileNameHint = "ema_medicines_export.csv",
            importedDateIso = "2026-12-05",
        )
        assertTrue(csvResult.isSuccess)
        assertEquals(OfficialDatasetKind.EMA_MEDICINES_EXPORT, csvResult.datasetKind)
        assertEquals("apixaban", csvResult.importedDrugs.first().drugKey)
        assertTrue(csvResult.importedDrugs.first().brandNames.contains("Eliquis"))
        assertTrue(csvResult.importedDrugs.first().manufacturers.contains("Bristol-Myers Squibb / Pfizer EEIG"))
    }

    // --- Test 3: WHO eEML Official Data Import ---

    @Test
    fun `who eeml importer groups multi-formulation essential medicines cleanly and rejects HTML payloads`() {
        val whoCsv = """
            Medicine,Section,List,Indication,Formulation,Strength,ATC code,URL
            "Amoxicillin","6.2.1 Beta-lactam medicines","Core","Community-acquired pneumonia","Powder for oral liquid","125 mg/5 mL","J01CA04","https://list.essentialmeds.org/"
            "Amoxicillin","6.2.1 Beta-lactam medicines","Core","Susceptible bacterial infections","Capsule","500 mg","J01CA04","https://list.essentialmeds.org/"
        """.trimIndent()

        val res = OfficialRegulatoryDatasetImporter.parseAutoDetectedDataset(
            rawContent = whoCsv,
            fileNameHint = "who_eeml_2025.csv",
            importedDateIso = "2026-12-05",
        )
        assertTrue(res.isSuccess)
        assertEquals(OfficialDatasetKind.WHO_EEML_EXPORT, res.datasetKind)
        assertEquals(1, res.importedDrugs.size)
        val amox = res.importedDrugs.first()
        assertEquals("amoxicillin", amox.drugKey)
        assertTrue(amox.strengths.containsAll(listOf("125 mg/5 mL", "500 mg")))
        assertTrue(amox.dosageForms.containsAll(listOf("Powder for oral liquid", "Capsule")))
        assertEquals("J01CA04", amox.pharmaceuticalClass)
        assertTrue(amox.therapeuticClass.contains("WHO EML: Core"))
        assertTrue(amox.references.any { it.accessType == SourceAccessType.OFFICIAL_DATA_IMPORT })
        assertTrue(
            amox.references.any {
                it.accessType == SourceAccessType.REFERENCE_LINK && it.url == "https://list.essentialmeds.org/"
            }
        )

        // HTML error pages must be cleanly rejected
        val htmlErr = OfficialRegulatoryDatasetImporter.parseAutoDetectedDataset(
            rawContent = "<!DOCTYPE html><html><body>404</body></html>",
            fileNameHint = "ema.json",
        )
        assertFalse(htmlErr.isSuccess)
        assertNotNull(htmlErr.errorMessage)
    }

    // --- Test 4: Source Classification Registry Integrity ---

    @Test
    fun `source registry distinguishes LIVE_CONNECTOR, OFFICIAL_DATA_IMPORT, and REFERENCE_LINK accurately`() {
        val sources = OfficialRegulatorySourceRegistry.allSources
        val byId = sources.associateBy { it.id }

        assertEquals(SourceAccessType.LIVE_CONNECTOR, byId["fda_openfda"]?.accessType)
        assertEquals(SourceAccessType.LIVE_CONNECTOR, byId["nih_dailymed"]?.accessType)
        assertEquals(SourceAccessType.LIVE_CONNECTOR, byId["nlm_rxnorm"]?.accessType)
        assertEquals(SourceAccessType.LIVE_CONNECTOR, byId["nih_medlineplus_connect"]?.accessType)
        assertEquals(SourceAccessType.LIVE_CONNECTOR, byId["ncbi_pubmed"]?.accessType)

        // EMA and WHO eEML must NOT be misrepresented as live search REST APIs
        assertEquals(SourceAccessType.OFFICIAL_DATA_IMPORT, byId["ema_medicines_import"]?.accessType)
        assertEquals(SourceAccessType.OFFICIAL_DATA_IMPORT, byId["who_eeml_import"]?.accessType)
        assertEquals(SourceAccessType.OFFICIAL_DATA_IMPORT, byId["yemen_seed_catalog"]?.accessType)

        assertEquals(SourceAccessType.REFERENCE_LINK, byId["official_reference_portals"]?.accessType)
    }

    // --- Test 5: Repository merge, accessType persistence, account isolation & Force Offline ---

    @Test
    fun `repository dataset import preserves existing Arabic metadata, user saved isolation, and Force Offline guard`() =
        runTest {
            val dao = InMemoryDao()
            var onlineCalled = false
            val gateway = object : OfficialDrugSearchGateway {
                override suspend fun searchOfficialOnlineDatabases(
                    query: String,
                    existingSeed: com.example.data.model.DrugRecord?,
                ): OnlineDrugFetchResult {
                    onlineCalled = true
                    return OnlineDrugFetchResult(drugRecord = null, errorCode = DrugFetchErrorCode.NO_REGULATORY_RECORD)
                }
            }
            val repo = PharmaceuticalRepository(dao, NoOpCloudGateway(), gateway)
            repo.ensureSeedCatalogLoaded()

            // User A saves Amoxicillin locally; User B does not
            val seedAmox = repo.getDrugByKey("userA", "amoxicillin")!!
            repo.toggleSaveDrugOffline("userA", seedAmox, offlineModeEnabled = true)

            // Import WHO eEML CSV containing Amoxicillin + new drug Imatinib
            val csv = """
                Medicine,Section,List,Indication,Formulation,Strength,ATC code,URL
                "Amoxicillin","6.2.1 Beta-lactam medicines","Core","Endocarditis prophylaxis","Tablet","1000 mg","J01CA04","https://list.essentialmeds.org/"
                "Imatinib","8.2 Antineoplastic medicines","Complementary","Chronic myeloid leukemia","Tablet","400 mg","L01EA01","https://list.essentialmeds.org/"
            """.trimIndent()

            val outcome = repo.importOfficialRegulatoryDataset(
                rawContent = csv,
                fileNameHint = "who_eeml.csv",
                importedDateIso = "2026-12-05",
            )
            assertTrue(outcome.isSuccess)
            assertEquals(2, outcome.importedDrugs.size)

            // Existing Yemen/Arabic fields on Amoxicillin must remain intact, while new 1000 mg + WHO provenance are merged
            val amoxA = repo.getDrugByKey("userA", "amoxicillin")!!
            assertTrue(amoxA.yemenCatalog)
            assertEquals("أموكسيسيلين", amoxA.genericNameAr)
            assertTrue(amoxA.strengths.contains("1000 mg"))
            assertTrue(amoxA.savedOffline)
            assertTrue(amoxA.references.any { it.accessType == SourceAccessType.OFFICIAL_DATA_IMPORT })

            // User B must remain isolated (not saved for User B)
            val amoxB = repo.getDrugByKey("userB", "amoxicillin")!!
            assertFalse(amoxB.savedOffline)

            // Newly imported drug Imatinib is searchable and persists accessType across Room JSON encoding/decoding
            val imatinib = repo.getDrugByKey("userB", "imatinib")
            assertNotNull(imatinib)
            assertTrue(imatinib!!.references.any { it.accessType == SourceAccessType.OFFICIAL_DATA_IMPORT })
            assertTrue(imatinib.references.any { it.accessType == SourceAccessType.REFERENCE_LINK })

            // Legacy referencesJson row without "accessType" field must still decode backward-compatibly
            val legacyEntity = dao.getDrugByKey("amoxicillin")!!.copy(
                referencesJson = """[{"title":"Legacy FDA","organization":"FDA","url":"https://labels.fda.gov/","officialRegulatory":true}]"""
            )
            dao.upsertDrug(legacyEntity)
            val decodedLegacy = repo.getDrugByKey("userB", "amoxicillin")!!
            assertEquals(SourceAccessType.REFERENCE_LINK, decodedLegacy.references.first().accessType)

            // Force Offline Mode continues to block online lookup (including MedlinePlus Connect)
            val offlineRes = repo.fetchCompleteDrugInfoOnline(
                userId = "userA",
                query = "Metformin",
                existing = null,
                offlineModeEnabled = true,
            )
            assertFalse(onlineCalled)
            assertEquals(DrugFetchErrorCode.FORCE_OFFLINE, offlineRes.errorCode)

            // Observe cached searches contains import audit metadata
            assertTrue(repo.observeCachedSearches().first().any { it.sourceLabel.contains("OFFICIAL_DATA_IMPORT") })
        }

    // --- Test 6: Bilingual EN/AR labels for source access types ---

    @Test
    fun `bilingual EN and AR labels distinguish all three source access classifications`() {
        val enLabels = SourceAccessType.entries.map { sourceAccessLabel(it, EnglishStrings) }
        val arLabels = SourceAccessType.entries.map { sourceAccessLabel(it, ArabicStrings) }

        assertEquals(3, enLabels.distinct().size)
        assertEquals(3, arLabels.distinct().size)
        assertTrue(enLabels.all { it.isNotBlank() })
        assertTrue(arLabels.all { it.isNotBlank() })
    }

    // --- Test 7: OpenFDA single-ingredient prioritization over combination formulations ---

    @Test
    fun `mergeOfficialResponses prioritizes exact single-ingredient FDA label over combination drugs`() {
        val fdaLabelComboFirst = """
            {
              "results": [
                {
                  "openfda": {
                    "generic_name": ["SITAGLIPTIN AND METFORMIN HYDROCHLORIDE"],
                    "brand_name": ["ZITUVIMET"],
                    "substance_name": ["SITAGLIPTIN", "METFORMIN HYDROCHLORIDE"]
                  },
                  "indications_and_usage": ["ZITUVIMET combo indication"]
                },
                {
                  "openfda": {
                    "generic_name": ["METFORMIN HYDROCHLORIDE"],
                    "brand_name": ["Glucophage"],
                    "substance_name": ["METFORMIN HYDROCHLORIDE"]
                  },
                  "indications_and_usage": ["Monotherapy adjunct to diet and exercise to improve glycemic control in type 2 diabetes."]
                }
              ]
            }
        """.trimIndent()

        val merged = OfficialDrugApiParser.mergeOfficialResponses(
            query = "Metformin",
            verifiedDateIso = "2026-12-05",
            existingSeed = null,
            fdaLabelJsonRaw = fdaLabelComboFirst,
        )
        val record = merged.drugRecord!!
        assertEquals("Metformin Hydrochloride", record.genericName)
        assertTrue(record.indications.contains("Monotherapy adjunct"))
        assertFalse(record.indications.contains("ZITUVIMET"))
    }

    // --- Test 8: Real EMA official JSON schema & Veterinary row exclusion ---

    @Test
    fun `ema importer handles live official medicines_json-report schema and skips Veterinary rows`() {
        val realSchemaEmaJson = """
            {
              "meta": {"total_records": 2},
              "data": [
                {
                  "category": "Human",
                  "name_of_medicine": "Pradaxa",
                  "ema_product_number": "EMEA/H/C/000829",
                  "medicine_status": "Authorised",
                  "international_non_proprietary_name_common_name": "dabigatran etexilate",
                  "active_substance": "dabigatran etexilate",
                  "therapeutic_area_mesh": "Atrial Fibrillation;Venous Thromboembolism",
                  "atc_code_human": "B01AE07",
                  "therapeutic_indication": "Prevention of venous thromboembolic events.",
                  "marketing_authorisation_developer_applicant_holder": "Boehringer Ingelheim International GmbH",
                  "medicine_url": "https://www.ema.europa.eu/en/medicines/human/EPAR/pradaxa"
                },
                {
                  "category": "Veterinary",
                  "name_of_medicine": "VetOnlyMed",
                  "ema_product_number": "EMEA/V/C/000999",
                  "active_substance": "vet_substance"
                }
              ]
            }
        """.trimIndent()

        val result = OfficialRegulatoryDatasetImporter.parseAutoDetectedDataset(
            rawContent = realSchemaEmaJson,
            fileNameHint = "medicines-output-medicines_json-report_en.json",
            importedDateIso = "2026-12-05",
        )
        assertTrue(result.isSuccess)
        assertEquals(OfficialDatasetKind.EMA_MEDICINES_EXPORT, result.datasetKind)
        assertEquals(1, result.importedDrugs.size)
        assertEquals(1, result.skippedRows)
        val drug = result.importedDrugs.first()
        assertEquals("dabigatran_etexilate", drug.drugKey)
        assertEquals("B01AE07", drug.pharmaceuticalClass)
        assertTrue(drug.brandNames.contains("Pradaxa"))
        assertTrue(drug.manufacturers.contains("Boehringer Ingelheim International GmbH"))
        assertTrue(drug.indications.contains("Prevention of venous thromboembolic events"))
        assertTrue(drug.references.any { it.url == "https://www.ema.europa.eu/en/medicines/human/EPAR/pradaxa" })
        assertEquals("EMA Official Import (EMEA/H/C/000829)", result.importedProducts.first().verifiedSource)
    }

    // --- Test 9: Pure-JDK WHO eEML OOXML (.xlsx) sparse cell parser ---

    @Test
    fun `who eeml importer parses real OOXML xlsx bytes with sparse cell references and skips Removed rows`() {
        val sharedStringsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <si><t>Medicine name</t></si>
              <si><t>EML section</t></si>
              <si><t>Formulations</t></si>
              <si><t>Indication</t></si>
              <si><t>ATC codes</t></si>
              <si><t>Status</t></si>
              <si><t>abacavir</t></si>
              <si><t>Antiretrovirals</t></si>
              <si><t>Oral > Solid: 300 mg tablet</t></si>
              <si><t>HIV disease</t></si>
              <si><t>J05AF06</t></si>
              <si><t>Added</t></si>
              <si><t>abemaciclib</t></si>
              <si><t>Targeted therapies</t></si>
              <si><t>Breast cancer</t></si>
              <si><t>Removed</t></si>
            </sst>
        """.trimIndent()

        // Row 3 intentionally omits C3 (Formulations) and E3 (ATC codes), testing sparse r="D3" and r="F3"
        val sheetXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1">
                  <c r="A1" t="s"><v>0</v></c>
                  <c r="B1" t="s"><v>1</v></c>
                  <c r="C1" t="s"><v>2</v></c>
                  <c r="D1" t="s"><v>3</v></c>
                  <c r="E1" t="s"><v>4</v></c>
                  <c r="F1" t="s"><v>5</v></c>
                </row>
                <row r="2">
                  <c r="A2" t="s"><v>6</v></c>
                  <c r="B2" t="s"><v>7</v></c>
                  <c r="C2" t="s"><v>8</v></c>
                  <c r="D2" t="s"><v>9</v></c>
                  <c r="E2" t="s"><v>10</v></c>
                  <c r="F2" t="s"><v>11</v></c>
                </row>
                <row r="3">
                  <c r="A3" t="s"><v>12</v></c>
                  <c r="B3" t="s"><v>13</v></c>
                  <c r="D3" t="s"><v>14</v></c>
                  <c r="F3" t="s"><v>15</v></c>
                </row>
              </sheetData>
            </worksheet>
        """.trimIndent()

        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("xl/sharedStrings.xml"))
            zos.write(sharedStringsXml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("xl/worksheets/sheet1.xml"))
            zos.write(sheetXml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val result = OfficialRegulatoryDatasetImporter.parseAutoDetectedDatasetBytes(
            rawBytes = baos.toByteArray(),
            fileNameHint = "who_eml.xlsx",
            importedDateIso = "2026-12-05",
        )
        assertTrue(result.isSuccess)
        assertEquals(OfficialDatasetKind.WHO_EEML_EXPORT, result.datasetKind)
        assertEquals(1, result.importedDrugs.size)
        assertEquals(1, result.skippedRows)
        val abacavir = result.importedDrugs.first()
        assertEquals("abacavir", abacavir.drugKey)
        assertEquals("J05AF06", abacavir.pharmaceuticalClass)
        assertTrue(abacavir.strengths.contains("300 mg"))
        assertTrue(abacavir.dosageForms.contains("Oral > Solid: 300 mg tablet"))
    }
}
