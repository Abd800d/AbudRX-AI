package com.example

import com.example.data.PharmaceuticalRepository
import com.example.data.PrescriptionSyncReconciler
import com.example.data.SearchMatchFilter
import com.example.data.local.AbudRxDao
import com.example.data.local.CachedSearchEntity
import com.example.data.local.CommercialProductEntity
import com.example.data.local.DrugCatalogEntity
import com.example.data.local.LegacyUnownedSavedDrugEntity
import com.example.data.local.PrescriptionDeletionTombstoneEntity
import com.example.data.local.PrescriptionEntity
import com.example.data.local.UserSavedDrugEntity
import com.example.data.model.CaptureSourceType
import com.example.data.model.DrugRecord
import com.example.data.model.ExtractedMedication
import com.example.data.model.FirestorePrescriptionDoc
import com.example.data.model.FirestorePrescriptionTombstoneDoc
import com.example.data.model.FirestoreSavedMedicineDoc
import com.example.data.model.MedicationVerificationStatus
import com.example.data.model.PrescriptionVerificationStatus
import com.example.data.remote.CloudSyncGateway
import com.example.data.remote.DrugFetchErrorCode
import com.example.data.remote.OfficialDrugSearchGateway
import com.example.data.remote.OnlineDrugFetchResult
import com.example.worker.OfflineAwareSyncCoordinator
import com.google.firebase.Timestamp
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
import java.io.IOException
import java.util.Date

class Phase2A1IntegrityHotfixTest {

    // --- Shared persistent in-memory DAO & multi-user Cloud Gateway ---

    private class PersistentInMemoryDao : AbudRxDao {
        val prescriptions = LinkedHashMap<String, PrescriptionEntity>()
        private val prescriptionsFlow = MutableStateFlow<List<PrescriptionEntity>>(emptyList())

        val drugs = LinkedHashMap<String, DrugCatalogEntity>()
        private val drugsFlow = MutableStateFlow<List<DrugCatalogEntity>>(emptyList())

        val products = LinkedHashMap<String, CommercialProductEntity>()
        private val productsFlow = MutableStateFlow<List<CommercialProductEntity>>(emptyList())

        val cachedSearches = LinkedHashMap<String, CachedSearchEntity>()
        private val cachedFlow = MutableStateFlow<List<CachedSearchEntity>>(emptyList())

        val tombstones = LinkedHashMap<String, PrescriptionDeletionTombstoneEntity>()
        val userSavedDrugs = LinkedHashMap<Pair<String, String>, UserSavedDrugEntity>()
        private val userSavedDrugsFlow = MutableStateFlow<List<UserSavedDrugEntity>>(emptyList())
        val legacyUnowned = LinkedHashMap<String, LegacyUnownedSavedDrugEntity>()

        private fun refreshPrescriptions() {
            prescriptionsFlow.value = prescriptions.values.sortedByDescending { it.updatedAtMillis }
        }

        private fun refreshDrugs() {
            drugsFlow.value = drugs.values.sortedBy { it.genericName }
        }

        private fun refreshUserSavedDrugs() {
            userSavedDrugsFlow.value = userSavedDrugs.values.sortedBy { it.genericName }
        }

        /**
         * Simulates the exact SQL statements executed by AbudRxDatabase.MIGRATION_2_3
         * when upgrading legacy drug_catalog rows containing unowned saved/pending state.
         */
        fun simulateMigration2To3Quarantine(nowMillis: Long) {
            drugs.values.filter { it.savedOffline || it.cloudSyncPending }.forEach { dirty ->
                legacyUnowned[dirty.drugKey] = LegacyUnownedSavedDrugEntity(
                    drugKey = dirty.drugKey,
                    genericName = dirty.genericName,
                    wasSavedOffline = dirty.savedOffline,
                    wasCloudSyncPending = dirty.cloudSyncPending,
                    lastSyncError = dirty.lastSyncError,
                    quarantinedAtMillis = nowMillis,
                )
            }
            drugs.entries.forEach { (key, entity) ->
                if (entity.savedOffline || entity.cloudSyncPending || entity.lastSyncError != null) {
                    drugs[key] = entity.copy(
                        savedOffline = false,
                        cloudSyncPending = false,
                        lastSyncError = null,
                    )
                }
            }
            refreshDrugs()
        }

        override fun observePrescriptions(userId: String): Flow<List<PrescriptionEntity>> =
            prescriptionsFlow.map { list -> list.filter { it.userId == userId } }

        override suspend fun getPrescriptionById(id: String): PrescriptionEntity? = prescriptions[id]

        override suspend fun getPendingSyncPrescriptions(userId: String): List<PrescriptionEntity> =
            prescriptions.values.filter { it.userId == userId && !it.syncedToCloud }

        override suspend fun upsertPrescription(entity: PrescriptionEntity) {
            prescriptions[entity.id] = entity
            refreshPrescriptions()
        }

        override suspend fun markPrescriptionSynced(id: String) {
            prescriptions[id]?.let {
                prescriptions[id] = it.copy(syncedToCloud = true)
                refreshPrescriptions()
            }
        }

        override suspend fun deletePrescriptionById(id: String) {
            prescriptions.remove(id)
            refreshPrescriptions()
        }

        override suspend fun deleteAllUserPrescriptions(userId: String) {
            prescriptions.values.filter { it.userId == userId }.map { it.id }.forEach {
                prescriptions.remove(it)
            }
            refreshPrescriptions()
        }

        override suspend fun deletePrescriptionsOlderThan(userId: String, cutoffMillis: Long) {
            prescriptions.values.filter { it.userId == userId && it.createdAtMillis < cutoffMillis }
                .map { it.id }
                .forEach { prescriptions.remove(it) }
            refreshPrescriptions()
        }

        override fun observeAllDrugs(): Flow<List<DrugCatalogEntity>> = drugsFlow

        override fun observeSavedDrugs(): Flow<List<DrugCatalogEntity>> =
            drugsFlow.map { list -> list.filter { it.savedOffline } }

        override fun observeYemenDrugs(): Flow<List<DrugCatalogEntity>> =
            drugsFlow.map { list -> list.filter { it.yemenCatalog } }

        override suspend fun searchDrugsLocal(query: String): List<DrugCatalogEntity> {
            val q = query.trim().lowercase()
            return if (q.isEmpty()) drugs.values.toList()
            else drugs.values.filter {
                it.genericName.lowercase().contains(q) ||
                    it.brandNamesCsv.lowercase().contains(q)
            }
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

        override suspend fun setDrugSavedOffline(drugKey: String, saved: Boolean) {
            drugs[drugKey]?.let {
                drugs[drugKey] = it.copy(savedOffline = saved)
                refreshDrugs()
            }
        }

        override suspend fun getPendingSyncDrugs(): List<DrugCatalogEntity> =
            drugs.values.filter { it.cloudSyncPending }

        override suspend fun updateDrugSyncState(drugKey: String, pending: Boolean, error: String?) {
            drugs[drugKey]?.let {
                drugs[drugKey] = it.copy(cloudSyncPending = pending, lastSyncError = error)
                refreshDrugs()
            }
        }

        override fun observeAllCommercialProducts(): Flow<List<CommercialProductEntity>> = productsFlow

        override suspend fun getAllCommercialProducts(): List<CommercialProductEntity> = products.values.toList()

        override suspend fun getAllProductIds(): List<String> = products.keys.toList()

        override suspend fun getCommercialProductsForDrug(drugKey: String): List<CommercialProductEntity> =
            products.values.filter { it.drugKey == drugKey }

        override suspend fun searchCommercialProducts(query: String): List<CommercialProductEntity> = emptyList()

        override suspend fun upsertCommercialProducts(products: List<CommercialProductEntity>) {
            products.forEach { this.products[it.productId] = it }
            productsFlow.value = this.products.values.toList()
        }

        override suspend fun getCachedSearch(key: String): CachedSearchEntity? = cachedSearches[key]

        override fun observeCachedSearches(): Flow<List<CachedSearchEntity>> = cachedFlow

        override suspend fun upsertCachedSearch(entity: CachedSearchEntity) {
            cachedSearches[entity.cacheKey] = entity
            cachedFlow.value = cachedSearches.values.toList()
        }

        override suspend fun getDeletionTombstone(prescriptionId: String): PrescriptionDeletionTombstoneEntity? =
            tombstones[prescriptionId]

        override suspend fun getAllDeletionTombstonesForUser(userId: String): List<PrescriptionDeletionTombstoneEntity> =
            tombstones.values.filter { it.userId == userId }

        override suspend fun getPendingDeletionTombstones(userId: String): List<PrescriptionDeletionTombstoneEntity> =
            tombstones.values.filter { it.userId == userId && it.syncStatus != "ACKNOWLEDGED" }

        override suspend fun upsertDeletionTombstone(tombstone: PrescriptionDeletionTombstoneEntity) {
            tombstones[tombstone.prescriptionId] = tombstone
        }

        override suspend fun markDeletionTombstoneAcknowledged(
            prescriptionId: String,
            userId: String,
            syncedAtMillis: Long,
        ) {
            tombstones[prescriptionId]?.takeIf { it.userId == userId }?.let {
                tombstones[prescriptionId] = it.copy(
                    syncStatus = "ACKNOWLEDGED",
                    syncedAtMillis = syncedAtMillis,
                    lastError = null,
                )
            }
        }

        override suspend fun updateDeletionTombstoneError(
            prescriptionId: String,
            userId: String,
            error: String?,
        ) {
            tombstones[prescriptionId]?.takeIf { it.userId == userId }?.let {
                tombstones[prescriptionId] = it.copy(lastError = error)
            }
        }

        override fun observeAllUserDrugStates(userId: String): Flow<List<UserSavedDrugEntity>> =
            userSavedDrugsFlow.map { list -> list.filter { it.userId == userId } }

        override fun observeUserSavedDrugs(userId: String): Flow<List<UserSavedDrugEntity>> =
            userSavedDrugsFlow.map { list -> list.filter { it.userId == userId && it.savedOffline } }

        override suspend fun getUserSavedDrug(userId: String, drugKey: String): UserSavedDrugEntity? =
            userSavedDrugs[userId to drugKey]

        override suspend fun getAllUserSavedDrugStates(userId: String): List<UserSavedDrugEntity> =
            userSavedDrugs.values.filter { it.userId == userId }

        override suspend fun getPendingSyncUserSavedDrugs(userId: String): List<UserSavedDrugEntity> =
            userSavedDrugs.values.filter { it.userId == userId && it.cloudSyncPending }

        override suspend fun upsertUserSavedDrug(entity: UserSavedDrugEntity) {
            userSavedDrugs[entity.userId to entity.drugKey] = entity
            refreshUserSavedDrugs()
        }

        override suspend fun updateUserSavedDrugSyncState(
            userId: String,
            drugKey: String,
            pending: Boolean,
            error: String?,
        ) {
            userSavedDrugs[userId to drugKey]?.let {
                userSavedDrugs[userId to drugKey] = it.copy(cloudSyncPending = pending, lastSyncError = error)
                refreshUserSavedDrugs()
            }
        }

        override suspend fun getLegacyUnownedSavedDrugs(): List<LegacyUnownedSavedDrugEntity> =
            legacyUnowned.values.toList()
    }

    private class MultiUserCloudGateway(
        var activeUid: String = "user_a",
    ) : CloudSyncGateway {
        val prescriptionsByUser = LinkedHashMap<Pair<String, String>, FirestorePrescriptionDoc>()
        val tombstonesByUser = LinkedHashMap<Pair<String, String>, FirestorePrescriptionTombstoneDoc>()
        val savedDrugsByUser = LinkedHashMap<Pair<String, String>, FirestoreSavedMedicineDoc>()

        var networkFailure: Throwable? = null
        var deleteWithTombstoneCalls = 0
        var saveMedicineCalls = 0
        var removeMedicineCalls = 0

        override suspend fun fetchCloudPrescriptions(): List<FirestorePrescriptionDoc> {
            networkFailure?.let { throw it }
            return prescriptionsByUser.filterKeys { it.first == activeUid }.values.toList()
        }

        override suspend fun fetchCloudPrescriptionTombstones(): List<FirestorePrescriptionTombstoneDoc> {
            networkFailure?.let { throw it }
            return tombstonesByUser.filterKeys { it.first == activeUid }.values.toList()
        }

        override suspend fun fetchCloudSavedMedicines(): List<FirestoreSavedMedicineDoc> {
            networkFailure?.let { throw it }
            return savedDrugsByUser.filterKeys { it.first == activeUid }.values.toList()
        }

        override suspend fun upsertPrescription(
            entity: PrescriptionEntity,
            medications: List<ExtractedMedication>,
        ): Result<Unit> {
            networkFailure?.let { return Result.failure(it) }
            if (entity.userId != activeUid) {
                return Result.failure(SecurityException("Cross-user write blocked"))
            }
            if (tombstonesByUser.containsKey(activeUid to entity.id)) {
                return Result.failure(IllegalStateException("Tombstone blocks resurrection"))
            }
            prescriptionsByUser[activeUid to entity.id] = FirestorePrescriptionDoc(
                id = entity.id,
                userId = activeUid,
                localId = entity.id,
                title = entity.title,
                sourceType = entity.sourceType,
                pageCount = entity.pageCount.toLong(),
                languageDetected = entity.languageDetected,
                clinicalNotes = entity.clinicalNotes,
                blurDetected = entity.blurDetected,
                verificationStatus = entity.verificationStatus,
                analysisProvider = entity.analysisProvider,
                medications = PrescriptionSyncReconciler.medicationsToFirestoreMaps(medications),
                syncVersion = entity.syncVersion,
                clientUpdatedAtMillis = entity.updatedAtMillis,
                createdAt = Timestamp(Date(entity.createdAtMillis)),
                updatedAt = Timestamp(Date(entity.updatedAtMillis)),
            )
            return Result.success(Unit)
        }

        override suspend fun deletePrescription(prescriptionId: String): Result<Unit> =
            deletePrescriptionWithTombstone(prescriptionId, activeUid, System.currentTimeMillis())

        override suspend fun deletePrescriptionWithTombstone(
            prescriptionId: String,
            ownerUserId: String,
            deletedAtMillis: Long,
        ): Result<Unit> {
            deleteWithTombstoneCalls++
            networkFailure?.let { return Result.failure(it) }
            if (ownerUserId != activeUid) {
                return Result.failure(SecurityException("Cross-user delete blocked"))
            }
            val existing = prescriptionsByUser[activeUid to prescriptionId]
            if (existing != null && existing.userId != activeUid) {
                return Result.failure(SecurityException("Cross-user delete blocked"))
            }
            tombstonesByUser[activeUid to prescriptionId] = FirestorePrescriptionTombstoneDoc(
                id = prescriptionId,
                userId = activeUid,
                prescriptionId = prescriptionId,
                deletedByUid = activeUid,
                deletedAtMillis = deletedAtMillis,
                syncStatus = "ACKNOWLEDGED",
                updatedAt = Timestamp(Date(deletedAtMillis)),
            )
            prescriptionsByUser.remove(activeUid to prescriptionId)
            return Result.success(Unit)
        }

        override suspend fun saveMedicineToCloud(drug: DrugRecord): Result<Unit> {
            saveMedicineCalls++
            networkFailure?.let { return Result.failure(it) }
            savedDrugsByUser[activeUid to drug.drugKey] = FirestoreSavedMedicineDoc(
                userId = activeUid,
                drugKey = drug.drugKey,
                genericName = drug.genericName,
                genericNameAr = drug.genericNameAr,
                brandNames = drug.brandNames,
                activeIngredient = drug.activeIngredient,
                pharmaceuticalClass = drug.pharmaceuticalClass,
                therapeuticClass = drug.therapeuticClass,
                strengths = drug.strengths,
                dosageForms = drug.dosageForms,
                manufacturers = drug.manufacturers,
                countryOfManufacture = drug.countryOfManufacture,
                indications = drug.indications,
                contraindications = drug.contraindications,
                adverseEffects = drug.adverseEffects,
                drugInteractions = drug.drugInteractions,
                precautions = drug.precautions,
                storageInfo = drug.storageInfo,
                sourceLinks = drug.references.map { it.url },
                verifiedDate = drug.verifiedDate,
                yemenCatalog = drug.yemenCatalog,
            )
            return Result.success(Unit)
        }

        override suspend fun removeSavedMedicineFromCloud(drugKey: String): Result<Unit> {
            removeMedicineCalls++
            networkFailure?.let { return Result.failure(it) }
            savedDrugsByUser.remove(activeUid to drugKey)
            return Result.success(Unit)
        }

        override suspend fun syncUserProfile(
            preferredLanguage: String,
            cloudConsent: Boolean,
            retentionDays: Int,
        ): Result<Unit> {
            networkFailure?.let { return Result.failure(it) }
            return Result.success(Unit)
        }
    }

    private class StubOfficialSearchGateway : OfficialDrugSearchGateway {
        override suspend fun searchOfficialOnlineDatabases(
            query: String,
            existingSeed: DrugRecord?,
        ): OnlineDrugFetchResult = OnlineDrugFetchResult(
            drugRecord = null,
            errorCode = DrugFetchErrorCode.NO_REGULATORY_RECORD,
        )
    }

    private fun sampleMed(): ExtractedMedication = ExtractedMedication(
        id = "med_1",
        originalHandwrittenText = "Amoxil 500mg",
        mostLikelyInterpretation = "Amoxicillin 500 mg",
        alternativeInterpretations = emptyList(),
        genericName = "Amoxicillin",
        commercialName = "Amoxil",
        activeIngredient = "Amoxicillin trihydrate",
        strength = "500 mg",
        dosageForm = "Capsule",
        routeOfAdministration = "Oral",
        writtenDosageInstructions = "1 cap TDS",
        frequency = "TID",
        duration = "7 days",
        confidenceScore = 0.95,
        verificationStatus = MedicationVerificationStatus.PHARMACIST_CONFIRMED,
    )

    private fun seedCatalogDrug(
        key: String = "amoxicillin",
        name: String = "Amoxicillin",
        savedOffline: Boolean = false,
        cloudSyncPending: Boolean = false,
    ): DrugCatalogEntity = DrugCatalogEntity(
        drugKey = key,
        genericName = name,
        genericNameAr = "أموكسيسيلين",
        brandNamesCsv = "Amoxil; Julphamox",
        activeIngredient = "$name active",
        pharmaceuticalClass = "Antibacterial",
        therapeuticClass = "Anti-infective",
        strengthsCsv = "500 mg",
        dosageFormsCsv = "Capsule",
        manufacturersCsv = "Shaphaco; GSK",
        countryOfManufacture = "Yemen / UK",
        indications = "Susceptible bacterial infections",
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
        referencesJson = "[]",
        verifiedDate = "2026-12-01",
        yemenCatalog = true,
        savedOffline = savedOffline,
        imageUrl = null,
        cloudSyncPending = cloudSyncPending,
    )

    // =====================================================================
    // TASK 1 — Offline-Safe Prescription Deletion Regression Tests (8 Cases)
    // =====================================================================

    @Test
    fun `task1 scenario1 delete while online deletes locally, removes cloud doc, and acknowledges tombstone`() = runTest {
        val dao = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, StubOfficialSearchGateway())

        repo.savePrescription(
            userId = "user_a", id = "rx_online_del", title = "Online Rx",
            sourceType = CaptureSourceType.CAMERA, originalImagePaths = emptyList(),
            processedImagePaths = emptyList(), pageCount = 1, languageDetected = "en",
            clinicalNotes = "", blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED,
            analysisProvider = "gemini", medications = listOf(sampleMed()),
        ).getOrThrow()

        assertTrue(cloud.prescriptionsByUser.containsKey("user_a" to "rx_online_del"))

        repo.deletePrescription("user_a", "rx_online_del", offlineModeEnabled = false, nowMillis = 10_000L).getOrThrow()

        assertNull(dao.getPrescriptionById("rx_online_del"))
        assertFalse(cloud.prescriptionsByUser.containsKey("user_a" to "rx_online_del"))
        val localTomb = dao.getDeletionTombstone("rx_online_del")!!
        assertEquals("user_a", localTomb.userId)
        assertEquals("ACKNOWLEDGED", localTomb.syncStatus)
        assertEquals(10_000L, localTomb.deletedAtMillis)
        assertTrue(cloud.tombstonesByUser.containsKey("user_a" to "rx_online_del"))
    }

    @Test
    fun `task1 scenario2 delete while offline records pending tombstone and survives sync-down`() = runTest {
        val dao = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, StubOfficialSearchGateway())

        repo.savePrescription(
            userId = "user_a", id = "rx_off_net", title = "Offline Network Rx",
            sourceType = CaptureSourceType.CAMERA, originalImagePaths = emptyList(),
            processedImagePaths = emptyList(), pageCount = 1, languageDetected = "en",
            clinicalNotes = "", blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED,
            analysisProvider = "gemini", medications = listOf(sampleMed()),
        ).getOrThrow()

        cloud.networkFailure = IOException("Network unreachable")
        repo.deletePrescription("user_a", "rx_off_net", offlineModeEnabled = false, nowMillis = 20_000L).getOrThrow()

        assertNull(dao.getPrescriptionById("rx_off_net"))
        assertTrue(cloud.prescriptionsByUser.containsKey("user_a" to "rx_off_net"))
        val tomb = dao.getDeletionTombstone("rx_off_net")!!
        assertEquals("PENDING", tomb.syncStatus)
        assertEquals(20_000L, tomb.deletedAtMillis)
        assertEquals("Network unreachable", tomb.lastError)

        // Network returns, syncDownFromCloud runs BEFORE retryPendingPrescriptionDeletions -> Rx still must NOT resurrect!
        cloud.networkFailure = null
        repo.syncDownFromCloud("user_a", offlineModeEnabled = false).getOrThrow()
        assertNull(dao.getPrescriptionById("rx_off_net"))
    }

    @Test
    fun `task1 scenario3 delete while Force Offline Mode is enabled makes zero cloud calls and records pending tombstone`() = runTest {
        val dao = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, StubOfficialSearchGateway())

        repo.savePrescription(
            userId = "user_a", id = "rx_force_off", title = "Force Offline Rx",
            sourceType = CaptureSourceType.CAMERA, originalImagePaths = emptyList(),
            processedImagePaths = emptyList(), pageCount = 1, languageDetected = "en",
            clinicalNotes = "", blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED,
            analysisProvider = "gemini", medications = listOf(sampleMed()),
        ).getOrThrow()

        val callsBefore = cloud.deleteWithTombstoneCalls
        repo.deletePrescription("user_a", "rx_force_off", offlineModeEnabled = true, nowMillis = 30_000L).getOrThrow()

        assertEquals(callsBefore, cloud.deleteWithTombstoneCalls)
        assertNull(dao.getPrescriptionById("rx_force_off"))
        val tomb = dao.getDeletionTombstone("rx_force_off")!!
        assertEquals("PENDING", tomb.syncStatus)
        assertNull(tomb.lastError)
        assertTrue(cloud.prescriptionsByUser.containsKey("user_a" to "rx_force_off"))
    }

    @Test
    fun `task1 scenario4 restarting app before sync completes preserves tombstone and blocks resurrection`() = runTest {
        val sharedDao = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repoBeforeRestart = PharmaceuticalRepository(sharedDao, cloud, StubOfficialSearchGateway())

        repoBeforeRestart.savePrescription(
            userId = "user_a", id = "rx_restart", title = "Restart Rx",
            sourceType = CaptureSourceType.CAMERA, originalImagePaths = emptyList(),
            processedImagePaths = emptyList(), pageCount = 1, languageDetected = "en",
            clinicalNotes = "", blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW,
            analysisProvider = "gemini", medications = listOf(sampleMed()),
        ).getOrThrow()

        // Delete while Force Offline Mode active
        repoBeforeRestart.deletePrescription("user_a", "rx_restart", offlineModeEnabled = true, nowMillis = 40_000L).getOrThrow()

        // Simulate app process restart -> new repository instance over same persisted DAO
        val repoAfterRestart = PharmaceuticalRepository(sharedDao, cloud, StubOfficialSearchGateway())
        assertTrue(repoAfterRestart.observePrescriptions("user_a").first().isEmpty())
        assertEquals("PENDING", sharedDao.getDeletionTombstone("rx_restart")?.syncStatus)

        // Sync down after restart before delete upload completes: stale cloud record must NOT reappear
        repoAfterRestart.syncDownFromCloud("user_a", offlineModeEnabled = false).getOrThrow()
        assertNull(sharedDao.getPrescriptionById("rx_restart"))
        assertTrue(repoAfterRestart.observePrescriptions("user_a").first().isEmpty())
    }

    @Test
    fun `task1 scenario5 reconnect synchronizes pending deletion via OfflineAwareSyncCoordinator`() = runTest {
        val dao = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, StubOfficialSearchGateway())

        repo.savePrescription(
            userId = "user_a", id = "rx_reconnect", title = "Reconnect Rx",
            sourceType = CaptureSourceType.CAMERA, originalImagePaths = emptyList(),
            processedImagePaths = emptyList(), pageCount = 1, languageDetected = "en",
            clinicalNotes = "", blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED,
            analysisProvider = "gemini", medications = listOf(sampleMed()),
        ).getOrThrow()

        repo.deletePrescription("user_a", "rx_reconnect", offlineModeEnabled = true, nowMillis = 50_000L).getOrThrow()
        assertTrue(cloud.prescriptionsByUser.containsKey("user_a" to "rx_reconnect"))

        val report = OfflineAwareSyncCoordinator.runSyncCycle(
            userId = "user_a",
            dao = dao,
            cloudGateway = cloud,
            retentionDays = 90,
            preferredLanguage = "en",
            cloudConsentGranted = true,
            isOfflineModeEnabled = { false },
            isNetworkConnected = { true },
            retryPendingSavedDrugs = { repo.retryPendingSavedDrugs("user_a", it).getOrDefault(0) },
            reconcileConflictDown = { repo.syncDownFromCloud("user_a", false) },
            onSyncCompleted = {},
            nowMillisProvider = { 55_000L },
            retryPendingDeletions = { repo.retryPendingPrescriptionDeletions("user_a", it) { 55_000L }.getOrDefault(0) },
        )

        assertEquals(1, report.deletedPrescriptions)
        assertFalse(cloud.prescriptionsByUser.containsKey("user_a" to "rx_reconnect"))
        assertTrue(cloud.tombstonesByUser.containsKey("user_a" to "rx_reconnect"))
        val ackTomb = dao.getDeletionTombstone("rx_reconnect")!!
        assertEquals("ACKNOWLEDGED", ackTomb.syncStatus)
        assertEquals(55_000L, ackTomb.syncedAtMillis)
    }

    @Test
    fun `task1 scenario6 deleted prescription never reappears on sync-down or secondary device`() = runTest {
        val daoDevice1 = PersistentInMemoryDao()
        val daoDevice2 = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repoDevice1 = PharmaceuticalRepository(daoDevice1, cloud, StubOfficialSearchGateway())
        val repoDevice2 = PharmaceuticalRepository(daoDevice2, cloud, StubOfficialSearchGateway())

        repoDevice1.savePrescription(
            userId = "user_a", id = "rx_multi_dev", title = "Multi Device Rx",
            sourceType = CaptureSourceType.CAMERA, originalImagePaths = emptyList(),
            processedImagePaths = emptyList(), pageCount = 1, languageDetected = "en",
            clinicalNotes = "", blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED,
            analysisProvider = "gemini", medications = listOf(sampleMed()),
        ).getOrThrow()

        // Device 2 syncs down initially and receives the prescription
        repoDevice2.syncDownFromCloud("user_a", offlineModeEnabled = false).getOrThrow()
        assertNotNull(daoDevice2.getPrescriptionById("rx_multi_dev"))

        // Device 1 deletes it online -> writes cloud tombstone + removes cloud prescription
        repoDevice1.deletePrescription("user_a", "rx_multi_dev", offlineModeEnabled = false, nowMillis = 60_000L).getOrThrow()

        // Even if a stale cloud snapshot somehow still lingered alongside tombstone, reconciler & syncDown reject it
        cloud.prescriptionsByUser["user_a" to "rx_multi_dev"] = FirestorePrescriptionDoc(
            id = "rx_multi_dev", userId = "user_a", localId = "rx_multi_dev",
            title = "Stale Snapshot", syncVersion = 99L,
        )
        repoDevice1.syncDownFromCloud("user_a", offlineModeEnabled = false).getOrThrow()
        assertNull(daoDevice1.getPrescriptionById("rx_multi_dev"))

        // Device 2 syncs down -> receives cloud tombstone, deletes its local copy, and refuses to restore stale snapshot
        repoDevice2.syncDownFromCloud("user_a", offlineModeEnabled = false).getOrThrow()
        assertNull(daoDevice2.getPrescriptionById("rx_multi_dev"))
        assertEquals("ACKNOWLEDGED", daoDevice2.getDeletionTombstone("rx_multi_dev")?.syncStatus)
    }

    @Test
    fun `task1 scenario7 cross-user deletion attempt is rejected without removing victim prescription or tombstone`() = runTest {
        val dao = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, StubOfficialSearchGateway())

        repo.savePrescription(
            userId = "user_a", id = "rx_alice_only", title = "Alice Private Rx",
            sourceType = CaptureSourceType.CAMERA, originalImagePaths = emptyList(),
            processedImagePaths = emptyList(), pageCount = 1, languageDetected = "en",
            clinicalNotes = "", blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED,
            analysisProvider = "gemini", medications = listOf(sampleMed()),
        ).getOrThrow()

        cloud.activeUid = "user_b"
        val result = repo.deletePrescription("user_b", "rx_alice_only", offlineModeEnabled = false)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SecurityException)
        assertNotNull(dao.getPrescriptionById("rx_alice_only"))
        assertNull(dao.getDeletionTombstone("rx_alice_only"))
        assertTrue(cloud.prescriptionsByUser.containsKey("user_a" to "rx_alice_only"))
    }

    @Test
    fun `task1 scenario8 repeated deletion requests and retries are idempotent and preserve original timestamp`() = runTest {
        val dao = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, StubOfficialSearchGateway())

        repo.savePrescription(
            userId = "user_a", id = "rx_idemp", title = "Idempotent Rx",
            sourceType = CaptureSourceType.CAMERA, originalImagePaths = emptyList(),
            processedImagePaths = emptyList(), pageCount = 1, languageDetected = "en",
            clinicalNotes = "", blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW,
            analysisProvider = "gemini", medications = listOf(sampleMed()),
        ).getOrThrow()

        // First offline delete
        repo.deletePrescription("user_a", "rx_idemp", offlineModeEnabled = true, nowMillis = 70_000L).getOrThrow()
        // Duplicate offline delete request later -> preserves original deletedAtMillis = 70_000L
        repo.deletePrescription("user_a", "rx_idemp", offlineModeEnabled = true, nowMillis = 75_000L).getOrThrow()
        assertEquals(70_000L, dao.getDeletionTombstone("rx_idemp")?.deletedAtMillis)
        assertEquals("PENDING", dao.getDeletionTombstone("rx_idemp")?.syncStatus)

        // Retry succeeds once
        val count1 = repo.retryPendingPrescriptionDeletions("user_a", { false }, { 80_000L }).getOrThrow()
        assertEquals(1, count1)
        assertEquals("ACKNOWLEDGED", dao.getDeletionTombstone("rx_idemp")?.syncStatus)

        // Repeated delete call & retry after acknowledgement remain safe no-ops
        val callsBefore = cloud.deleteWithTombstoneCalls
        repo.deletePrescription("user_a", "rx_idemp", offlineModeEnabled = false, nowMillis = 90_000L).getOrThrow()
        val count2 = repo.retryPendingPrescriptionDeletions("user_a", { false }, { 95_000L }).getOrThrow()
        assertEquals(0, count2)
        assertEquals(callsBefore, cloud.deleteWithTombstoneCalls)
        assertEquals("ACKNOWLEDGED", dao.getDeletionTombstone("rx_idemp")?.syncStatus)
        assertEquals(70_000L, dao.getDeletionTombstone("rx_idemp")?.deletedAtMillis)
    }

    // =====================================================================
    // TASK 2 — Local Saved Drug Account Isolation Regression Tests (7 Cases)
    // =====================================================================

    @Test
    fun `task2 scenarios 1-5 user A saved drug is completely isolated across sign-out and sign-in as user B and restored for user A`() = runTest {
        val dao = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, StubOfficialSearchGateway())

        dao.upsertDrug(seedCatalogDrug(key = "amoxicillin", name = "Amoxicillin"))
        dao.upsertDrug(seedCatalogDrug(key = "metformin", name = "Metformin"))

        // 1) User A saves Amoxicillin while Force Offline Mode is enabled (leaves pending upload for User A)
        val amoxA = repo.getDrugByKey("user_a", "amoxicillin")!!
        val outcomeA = repo.toggleSaveDrugOffline("user_a", amoxA, offlineModeEnabled = true).getOrThrow()
        assertTrue(outcomeA.savedOffline)
        assertTrue(outcomeA.cloudSyncPending)
        assertEquals(listOf("amoxicillin"), repo.observeSavedDrugs("user_a").first().map { it.drugKey })

        // 2-3) User A signs out; User B signs in on same device & same DAO
        cloud.activeUid = "user_b"

        // 4) User B cannot see User A's saved drug or trigger User A's pending sync
        assertTrue(repo.observeSavedDrugs("user_b").first().isEmpty())
        val userBCatalog = repo.observeAllDrugs("user_b").first()
        assertTrue(userBCatalog.none { it.savedOffline || it.cloudSyncPending })
        assertFalse(repo.getDrugByKey("user_b", "amoxicillin")!!.savedOffline)

        // Running retryPendingSavedDrugs for User B syncs 0 items & does not touch User A's Firestore saved_medicines
        val retriedForB = repo.retryPendingSavedDrugs("user_b") { false }.getOrThrow()
        assertEquals(0, retriedForB)
        assertFalse(cloud.savedDrugsByUser.containsKey("user_b" to "amoxicillin"))
        assertTrue(dao.getUserSavedDrug("user_a", "amoxicillin")!!.cloudSyncPending)

        // User B independently saves Metformin and toggles Amoxicillin without touching User A
        repo.toggleSaveDrugOffline("user_b", repo.getDrugByKey("user_b", "metformin")!!, offlineModeEnabled = false).getOrThrow()
        assertEquals(listOf("metformin"), repo.observeSavedDrugs("user_b").first().map { it.drugKey })
        assertTrue(cloud.savedDrugsByUser.containsKey("user_b" to "metformin"))
        assertFalse(cloud.savedDrugsByUser.containsKey("user_a" to "metformin"))

        // 5) User A signs back in and still retains User A's saved Amoxicillin offline (and does NOT see User B's Metformin)
        cloud.activeUid = "user_a"
        assertEquals(listOf("amoxicillin"), repo.observeSavedDrugs("user_a").first().map { it.drugKey })
        assertTrue(repo.getDrugByKey("user_a", "amoxicillin")!!.savedOffline)
        assertFalse(repo.getDrugByKey("user_a", "metformin")!!.savedOffline)
    }

    @Test
    fun `task2 scenario6 legacy unowned drug_catalog flags are quarantined cleanly without assigning to any user`() = runTest {
        val dao = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, StubOfficialSearchGateway())

        // Seed pre-migration legacy v2 rows containing unowned savedOffline / cloudSyncPending flags
        dao.upsertDrugs(
            listOf(
                seedCatalogDrug(key = "legacy_saved", name = "Omeprazole", savedOffline = true, cloudSyncPending = true),
                seedCatalogDrug(key = "legacy_normal", name = "Paracetamol", savedOffline = false, cloudSyncPending = false),
            )
        )

        // Run v2 -> v3 quarantine logic matching AbudRxDatabase.MIGRATION_2_3
        dao.simulateMigration2To3Quarantine(nowMillis = 123_456L)

        // Legacy unowned record is quarantined with audit metadata
        val quarantined = repo.getLegacyUnownedSavedDrugs()
        assertEquals(1, quarantined.size)
        assertEquals("legacy_saved", quarantined.single().drugKey)
        assertTrue(quarantined.single().wasSavedOffline)
        assertTrue(quarantined.single().wasCloudSyncPending)

        // Shared drug_catalog flags are cleared and neither User A nor User B inherits the unowned bookmark or pending sync
        assertFalse(dao.getDrugByKey("legacy_saved")!!.savedOffline)
        assertFalse(dao.getDrugByKey("legacy_saved")!!.cloudSyncPending)

        assertTrue(repo.observeSavedDrugs("user_a").first().isEmpty())
        assertTrue(repo.observeSavedDrugs("user_b").first().isEmpty())
        assertEquals(0, repo.retryPendingSavedDrugs("user_a") { false }.getOrThrow())
        assertEquals(0, repo.retryPendingSavedDrugs("user_b") { false }.getOrThrow())
        assertTrue(repo.observeAllDrugs("user_a").first().none { it.savedOffline || it.cloudSyncPending })
        assertTrue(repo.observeAllDrugs("user_b").first().none { it.savedOffline || it.cloudSyncPending })
    }

    @Test
    fun `task2 scenario7 global drug catalog and commercial products remain accessible to both users`() = runTest {
        val dao = PersistentInMemoryDao()
        val cloud = MultiUserCloudGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, StubOfficialSearchGateway())

        dao.upsertDrugs(
            listOf(
                seedCatalogDrug(key = "amoxicillin", name = "Amoxicillin"),
                seedCatalogDrug(key = "azithromycin", name = "Azithromycin"),
            )
        )
        dao.upsertCommercialProducts(
            listOf(
                CommercialProductEntity(
                    productId = "prod_amoxil",
                    drugKey = "amoxicillin",
                    brandName = "Amoxil",
                    brandNameAr = "أموكسيل",
                    strength = "500 mg",
                    dosageForm = "Capsule",
                    route = "Oral",
                    manufacturer = "GSK",
                    country = "UK",
                    yemenRegistered = true,
                    verifiedSource = "FDA / Yemen Registry",
                )
            )
        )

        // User A saves Amoxicillin
        repo.toggleSaveDrugOffline("user_a", repo.getDrugByKey("user_a", "amoxicillin")!!, offlineModeEnabled = true).getOrThrow()

        // Both User A and User B have full access to global catalog, Yemen catalog, brand search, and commercial products
        val allA = repo.observeAllDrugs("user_a").first()
        val allB = repo.observeAllDrugs("user_b").first()
        assertEquals(listOf("amoxicillin", "azithromycin"), allA.map { it.drugKey })
        assertEquals(listOf("amoxicillin", "azithromycin"), allB.map { it.drugKey })
        assertTrue(allA.first { it.drugKey == "amoxicillin" }.savedOffline)
        assertFalse(allB.first { it.drugKey == "amoxicillin" }.savedOffline)

        val yemenA = repo.observeYemenDrugs("user_a").first()
        val yemenB = repo.observeYemenDrugs("user_b").first()
        assertEquals(2, yemenA.size)
        assertEquals(2, yemenB.size)

        val searchB = repo.searchDrugsMatched("Amoxil", SearchMatchFilter.ALL, userId = "user_b")
        assertEquals("amoxicillin", searchB.first().drug.drugKey)
        assertFalse(searchB.first().drug.savedOffline)

        assertEquals(1, repo.getCommercialProducts("amoxicillin").size)
    }
}
