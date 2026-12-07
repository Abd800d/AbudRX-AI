package com.example

import com.example.ai.PrescriptionJsonParser
import com.example.core.ArabicStrings
import com.example.core.EnglishStrings
import com.example.core.appStringsForLanguage
import com.example.data.CloudReconcileDecision
import com.example.data.PharmaceuticalRepository
import com.example.data.PrescriptionSyncReconciler
import com.example.data.SyncConflictException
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
import com.example.data.model.PrescriptionAuditEntry
import com.example.data.model.PrescriptionVerificationStatus
import com.example.data.remote.CloudSyncGateway
import com.example.data.remote.DrugFetchErrorCode
import com.example.data.remote.OfficialDrugApiParser
import com.example.data.remote.OfficialDrugSearchGateway
import com.example.data.remote.OnlineDrugFetchResult
import com.example.scanner.ImageProcessingCore
import com.example.scanner.ImportErrorType
import com.example.worker.OfflineAwareSyncCoordinator
import com.google.firebase.Timestamp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class Phase2ADataIntegrityAndFixesTest {

    // --- In-memory Fake DAO & Gateways (pure JVM) ---

    private class FakeAbudRxDao : AbudRxDao {
        private val prescriptions = LinkedHashMap<String, PrescriptionEntity>()
        private val prescriptionsFlow = MutableStateFlow<List<PrescriptionEntity>>(emptyList())

        private val drugs = LinkedHashMap<String, DrugCatalogEntity>()
        private val drugsFlow = MutableStateFlow<List<DrugCatalogEntity>>(emptyList())

        private val products = LinkedHashMap<String, CommercialProductEntity>()
        private val productsFlow = MutableStateFlow<List<CommercialProductEntity>>(emptyList())

        private val cachedSearches = LinkedHashMap<String, CachedSearchEntity>()
        private val cachedFlow = MutableStateFlow<List<CachedSearchEntity>>(emptyList())

        private val tombstones = LinkedHashMap<String, PrescriptionDeletionTombstoneEntity>()
        private val userSavedDrugs = LinkedHashMap<Pair<String, String>, UserSavedDrugEntity>()
        private val userSavedDrugsFlow = MutableStateFlow<List<UserSavedDrugEntity>>(emptyList())
        private val legacyUnowned = LinkedHashMap<String, LegacyUnownedSavedDrugEntity>()

        private fun refreshPrescriptions() {
            prescriptionsFlow.value = prescriptions.values.sortedByDescending { it.updatedAtMillis }
        }

        private fun refreshDrugs() {
            drugsFlow.value = drugs.values.sortedBy { it.genericName }
        }

        private fun refreshUserSavedDrugs() {
            userSavedDrugsFlow.value = userSavedDrugs.values.sortedBy { it.genericName }
        }

        fun prescriptionCount(): Int = prescriptions.size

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
            val keys = prescriptions.values.filter { it.userId == userId }.map { it.id }
            keys.forEach { prescriptions.remove(it) }
            refreshPrescriptions()
        }

        override suspend fun deletePrescriptionsOlderThan(userId: String, cutoffMillis: Long) {
            val keys = prescriptions.values
                .filter { it.userId == userId && it.createdAtMillis < cutoffMillis }
                .map { it.id }
            keys.forEach { prescriptions.remove(it) }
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
                    it.genericNameAr.lowercase().contains(q) ||
                    it.brandNamesCsv.lowercase().contains(q) ||
                    it.activeIngredient.lowercase().contains(q)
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

    private class FakeCloudSyncGateway(
        var activeUid: String = "user_a",
    ) : CloudSyncGateway {
        val cloudPrescriptions = LinkedHashMap<String, FirestorePrescriptionDoc>()
        val cloudTombstones = LinkedHashMap<String, FirestorePrescriptionTombstoneDoc>()
        val cloudSavedDrugs = LinkedHashMap<String, FirestoreSavedMedicineDoc>()

        var failNextSaveMedicine: Throwable? = null
        var failNextRemoveMedicine: Throwable? = null

        var upsertPrescriptionCalls = 0
        var saveMedicineCalls = 0
        var removeMedicineCalls = 0
        var profileSyncCalls = 0
        var fetchPrescriptionsCalls = 0

        override suspend fun fetchCloudPrescriptions(): List<FirestorePrescriptionDoc> {
            fetchPrescriptionsCalls++
            return cloudPrescriptions.values.filter { it.userId == activeUid }
        }

        override suspend fun fetchCloudPrescriptionTombstones(): List<FirestorePrescriptionTombstoneDoc> {
            return cloudTombstones.values.filter { it.userId == activeUid }
        }

        override suspend fun fetchCloudSavedMedicines(): List<FirestoreSavedMedicineDoc> {
            return cloudSavedDrugs.values.filter { it.userId == activeUid }
        }

        override suspend fun upsertPrescription(
            entity: PrescriptionEntity,
            medications: List<ExtractedMedication>,
        ): Result<Unit> {
            upsertPrescriptionCalls++
            if (entity.userId != activeUid) {
                return Result.failure(SecurityException("Cross-user prescription sync blocked"))
            }
            val existing = cloudPrescriptions[entity.id]
            val localAudit = PrescriptionSyncReconciler.parseAuditHistoryJson(entity.confirmationAuditHistoryJson)
            if (existing != null) {
                if (existing.userId.isNotBlank() && existing.userId != activeUid) {
                    return Result.failure(SecurityException("Cross-user prescription overwrite blocked"))
                }
                if (entity.syncVersion < existing.syncVersion ||
                    (entity.syncVersion == existing.syncVersion && entity.updatedAtMillis < existing.clientUpdatedAtMillis)
                ) {
                    return Result.failure(
                        SyncConflictException(
                            localVersion = entity.syncVersion,
                            remoteVersion = existing.syncVersion,
                            message = "Remote prescription is newer",
                        )
                    )
                }
                val mergedAudit = PrescriptionSyncReconciler.mergeAuditHistories(
                    localAudit,
                    PrescriptionSyncReconciler.firestoreMapsToAuditEntries(existing.confirmationAuditHistory),
                )
                val resolvedStatus = if (
                    existing.verificationStatus == PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name &&
                    entity.verificationStatus == PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name
                ) {
                    PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name
                } else {
                    entity.verificationStatus
                }
                cloudPrescriptions[entity.id] = existing.copy(
                    title = entity.title,
                    clinicalNotes = entity.clinicalNotes,
                    verificationStatus = resolvedStatus,
                    medications = PrescriptionSyncReconciler.medicationsToFirestoreMaps(medications),
                    syncVersion = maxOf(entity.syncVersion, existing.syncVersion),
                    clientUpdatedAtMillis = entity.updatedAtMillis,
                    confirmationAuditHistory = PrescriptionSyncReconciler.auditEntriesToFirestoreMaps(mergedAudit),
                    updatedAt = Timestamp(Date(entity.updatedAtMillis)),
                )
            } else {
                cloudPrescriptions[entity.id] = FirestorePrescriptionDoc(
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
                    confirmationAuditHistory = PrescriptionSyncReconciler.auditEntriesToFirestoreMaps(localAudit),
                    createdAt = Timestamp(Date(entity.createdAtMillis)),
                    updatedAt = Timestamp(Date(entity.updatedAtMillis)),
                )
            }
            return Result.success(Unit)
        }

        override suspend fun deletePrescription(prescriptionId: String): Result<Unit> {
            return deletePrescriptionWithTombstone(prescriptionId, activeUid, System.currentTimeMillis())
        }

        override suspend fun deletePrescriptionWithTombstone(
            prescriptionId: String,
            ownerUserId: String,
            deletedAtMillis: Long,
        ): Result<Unit> {
            if (ownerUserId != activeUid) {
                return Result.failure(SecurityException("Cross-user delete blocked"))
            }
            val doc = cloudPrescriptions[prescriptionId]
            if (doc != null && doc.userId != activeUid) {
                return Result.failure(SecurityException("Cross-user delete blocked"))
            }
            cloudTombstones[prescriptionId] = FirestorePrescriptionTombstoneDoc(
                id = prescriptionId,
                userId = activeUid,
                prescriptionId = prescriptionId,
                deletedByUid = activeUid,
                deletedAtMillis = deletedAtMillis,
                syncStatus = "ACKNOWLEDGED",
                updatedAt = Timestamp(Date(deletedAtMillis)),
            )
            cloudPrescriptions.remove(prescriptionId)
            return Result.success(Unit)
        }

        override suspend fun saveMedicineToCloud(drug: DrugRecord): Result<Unit> {
            saveMedicineCalls++
            failNextSaveMedicine?.let { err ->
                failNextSaveMedicine = null
                return Result.failure(err)
            }
            cloudSavedDrugs[drug.drugKey] = FirestoreSavedMedicineDoc(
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
            failNextRemoveMedicine?.let { err ->
                failNextRemoveMedicine = null
                return Result.failure(err)
            }
            cloudSavedDrugs.remove(drugKey)
            return Result.success(Unit)
        }

        override suspend fun syncUserProfile(
            preferredLanguage: String,
            cloudConsent: Boolean,
            retentionDays: Int,
        ): Result<Unit> {
            profileSyncCalls++
            return Result.success(Unit)
        }
    }

    private class FakeOfficialDrugSearchGateway : OfficialDrugSearchGateway {
        var calls = 0
        override suspend fun searchOfficialOnlineDatabases(
            query: String,
            existingSeed: DrugRecord?,
        ): OnlineDrugFetchResult {
            calls++
            return OnlineDrugFetchResult(
                drugRecord = null,
                errorCode = DrugFetchErrorCode.NO_REGULATORY_RECORD,
            )
        }
    }

    private fun sampleMedication(
        id: String = "med_1",
        generic: String? = "Amoxicillin",
        strength: String? = "500 mg",
        form: String? = "Capsule",
        status: MedicationVerificationStatus = MedicationVerificationStatus.PHARMACIST_CONFIRMED,
    ) = ExtractedMedication(
        id = id,
        originalHandwrittenText = "Amoxil 500 cap",
        mostLikelyInterpretation = "$generic $strength",
        alternativeInterpretations = listOf("Ampicillin"),
        genericName = generic,
        commercialName = "Amoxil",
        activeIngredient = "Amoxicillin trihydrate",
        strength = strength,
        dosageForm = form,
        routeOfAdministration = "Oral",
        writtenDosageInstructions = "1 cap TDS x 7d",
        frequency = "TID",
        duration = "7 days",
        confidenceScore = 0.94,
        verificationStatus = status,
    )

    private fun sampleDrug(
        key: String = "amoxicillin",
        savedOffline: Boolean = false,
    ) = DrugRecord(
        drugKey = key,
        genericName = "Amoxicillin",
        genericNameAr = "أموكسيسيلين",
        brandNames = listOf("Amoxil"),
        activeIngredient = "Amoxicillin trihydrate",
        pharmaceuticalClass = "Aminopenicillin",
        therapeuticClass = "Antibacterial",
        strengths = listOf("500 mg"),
        dosageForms = listOf("Capsule"),
        manufacturers = listOf("GSK"),
        countryOfManufacture = "UK",
        indications = "Bacterial infections",
        indicationsAr = "الالتهابات البكتيرية",
        contraindications = "Penicillin allergy",
        contraindicationsAr = "حساسية البنسلين",
        adverseEffects = "Rash",
        adverseEffectsAr = "طفح",
        drugInteractions = "Warfarin",
        drugInteractionsAr = "وارفارين",
        precautions = "Renal adjustment",
        precautionsAr = "تعديل الجرعة الكلوية",
        storageInfo = "Below 25C",
        storageInfoAr = "أقل من ٢٥",
        references = emptyList(),
        verifiedDate = "2026-12-01",
        yemenCatalog = true,
        savedOffline = savedOffline,
    )

    // =====================================================================
    // TASK 1 — Firestore Prescription Synchronization Regression Tests
    // =====================================================================

    @Test
    fun `task1 editing confirmed prescription syncs medication fields, preserves status, and appends audit history`() = runTest {
        val dao = FakeAbudRxDao()
        val cloud = FakeCloudSyncGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, FakeOfficialDrugSearchGateway())

        val initialMed = sampleMedication(
            generic = "Amoxicillin",
            strength = "500 mg",
            form = "Capsule",
            status = MedicationVerificationStatus.PHARMACIST_CONFIRMED,
        )
        val initialAudit = PrescriptionSyncReconciler.buildConfirmationAuditEntry(
            actorUid = "user_a",
            previousMed = initialMed.copy(verificationStatus = MedicationVerificationStatus.UNCERTAIN_NEEDS_REVIEW),
            updatedMed = initialMed,
            targetStatus = MedicationVerificationStatus.PHARMACIST_CONFIRMED,
            notes = "Initial pharmacist confirmation",
            timestampMillis = 1000L,
        )

        repo.savePrescription(
            userId = "user_a",
            id = "rx_confirmed_1",
            title = "Amoxicillin Rx",
            sourceType = CaptureSourceType.CAMERA,
            originalImagePaths = listOf("/local/orig.jpg"),
            processedImagePaths = listOf("/local/proc.jpg"),
            pageCount = 1,
            languageDetected = "en",
            clinicalNotes = "Initial notes",
            blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED,
            analysisProvider = "gemini",
            medications = listOf(initialMed),
            newAuditEntries = listOf(initialAudit),
        ).getOrThrow()

        // Edit already confirmed prescription: change generic name, strength, dosage form, notes
        val editedMed = initialMed.copy(
            genericName = "Amoxicillin / Clavulanic Acid",
            strength = "875/125 mg",
            dosageForm = "Film-coated Tablet",
        )
        val editAudit = PrescriptionSyncReconciler.buildConfirmationAuditEntry(
            actorUid = "user_a",
            previousMed = initialMed,
            updatedMed = editedMed,
            targetStatus = MedicationVerificationStatus.PHARMACIST_CONFIRMED,
            notes = "Corrected to co-amoxiclav 875/125 mg tablet",
            timestampMillis = 2000L,
        )

        val updated = repo.savePrescription(
            userId = "user_a",
            id = "rx_confirmed_1",
            title = "Co-Amoxiclav Rx",
            sourceType = CaptureSourceType.CAMERA,
            originalImagePaths = listOf("/local/orig.jpg"),
            processedImagePaths = listOf("/local/proc.jpg"),
            pageCount = 1,
            languageDetected = "en",
            clinicalNotes = "Updated pharmacist note",
            blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW, // regression guard
            analysisProvider = "gemini",
            medications = listOf(editedMed),
            newAuditEntries = listOf(editAudit),
        ).getOrThrow()

        assertTrue(updated.syncedToCloud)
        assertEquals(2L, updated.syncVersion)
        assertEquals(PrescriptionVerificationStatus.PHARMACIST_CONFIRMED, updated.verificationStatus)
        assertEquals(2, updated.confirmationAuditHistory.size)
        assertEquals("EDITED_CONFIRMED", updated.confirmationAuditHistory.last().action)

        val cloudDoc = cloud.cloudPrescriptions["rx_confirmed_1"]!!
        assertEquals("Co-Amoxiclav Rx", cloudDoc.title)
        assertEquals("Updated pharmacist note", cloudDoc.clinicalNotes)
        assertEquals(PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name, cloudDoc.verificationStatus)
        assertEquals(2L, cloudDoc.syncVersion)
        assertEquals(2, cloudDoc.confirmationAuditHistory.size)

        val cloudMeds = PrescriptionSyncReconciler.medicationsFromFirestoreMaps(cloudDoc.medications)
        assertEquals("Amoxicillin / Clavulanic Acid", cloudMeds.single().genericName)
        assertEquals("875/125 mg", cloudMeds.single().strength)
        assertEquals("Film-coated Tablet", cloudMeds.single().dosageForm)
    }

    @Test
    fun `task1 conflicting local and remote updates reconcile without silently discarding edits`() = runTest {
        val dao = FakeAbudRxDao()
        val cloud = FakeCloudSyncGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, FakeOfficialDrugSearchGateway())

        // Seed remote v4 (newer than local v1 -> next local bump v2 will hit conflict)
        val remoteMed = sampleMedication(generic = "Azithromycin", strength = "500 mg", form = "Tablet")
        val remoteAudit = PrescriptionSyncReconciler.buildConfirmationAuditEntry(
            actorUid = "user_a",
            previousMed = null,
            updatedMed = remoteMed,
            targetStatus = MedicationVerificationStatus.PHARMACIST_CONFIRMED,
            notes = "Confirmed on secondary workstation",
            timestampMillis = 9000L,
        )
        cloud.cloudPrescriptions["rx_conflict"] = FirestorePrescriptionDoc(
            id = "rx_conflict",
            userId = "user_a",
            localId = "rx_conflict",
            title = "Remote Verified Rx",
            sourceType = CaptureSourceType.CAMERA.name,
            pageCount = 1L,
            languageDetected = "en",
            clinicalNotes = "Remote pharmacist confirmation",
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name,
            analysisProvider = "gemini",
            medications = PrescriptionSyncReconciler.medicationsToFirestoreMaps(listOf(remoteMed)),
            syncVersion = 4L,
            clientUpdatedAtMillis = 9000L,
            confirmationAuditHistory = PrescriptionSyncReconciler.auditEntriesToFirestoreMaps(listOf(remoteAudit)),
        )

        // Local v1 save -> triggers conflict against remote v4, reconciles up to v4 and preserves local audit
        val localAudit = PrescriptionSyncReconciler.buildConfirmationAuditEntry(
            actorUid = "user_a",
            previousMed = null,
            updatedMed = remoteMed,
            targetStatus = MedicationVerificationStatus.PHARMACIST_CONFIRMED,
            notes = "Local tablet confirmation",
            timestampMillis = 8000L,
        )
        val reconciled = repo.savePrescription(
            userId = "user_a",
            id = "rx_conflict",
            title = "Local Rx",
            sourceType = CaptureSourceType.CAMERA,
            originalImagePaths = listOf("/local/page1.jpg"),
            processedImagePaths = listOf("/local/page1_proc.jpg"),
            pageCount = 1,
            languageDetected = "en",
            clinicalNotes = "Local note",
            blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED,
            analysisProvider = "gemini",
            medications = listOf(remoteMed),
            newAuditEntries = listOf(localAudit),
        ).getOrThrow()

        assertEquals(4L, reconciled.syncVersion)
        assertEquals("Remote Verified Rx", reconciled.title)
        assertEquals(listOf("/local/page1.jpg"), reconciled.originalImagePaths)
        assertEquals(2, reconciled.confirmationAuditHistory.size)
        // Because local had an audit entry not yet on remote, syncedToCloud stays false so it pushes up next sync
        assertFalse(reconciled.syncedToCloud)
    }

    @Test
    fun `task1 cross-user prescription modification and sync are blocked`() = runTest {
        val dao = FakeAbudRxDao()
        val cloud = FakeCloudSyncGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, FakeOfficialDrugSearchGateway())

        repo.savePrescription(
            userId = "user_a",
            id = "rx_private_a",
            title = "User A Rx",
            sourceType = CaptureSourceType.CAMERA,
            originalImagePaths = emptyList(),
            processedImagePaths = emptyList(),
            pageCount = 1,
            languageDetected = "en",
            clinicalNotes = "",
            blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED,
            analysisProvider = "gemini",
            medications = listOf(sampleMedication()),
        ).getOrThrow()

        // Cross-user local save attempt by user_b must fail
        val crossSave = repo.savePrescription(
            userId = "user_b",
            id = "rx_private_a",
            title = "Hijacked",
            sourceType = CaptureSourceType.CAMERA,
            originalImagePaths = emptyList(),
            processedImagePaths = emptyList(),
            pageCount = 1,
            languageDetected = "en",
            clinicalNotes = "Malicious edit",
            blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED,
            analysisProvider = "gemini",
            medications = emptyList(),
        )
        assertTrue(crossSave.isFailure)
        assertTrue(crossSave.exceptionOrNull() is SecurityException)

        // Direct cross-user syncDown decision check
        val foreignDecision = PrescriptionSyncReconciler.reconcileCloudToLocal(
            userId = "user_b",
            local = dao.getPrescriptionById("rx_private_a"),
            remote = cloud.cloudPrescriptions["rx_private_a"]!!,
        )
        assertEquals(CloudReconcileDecision.KeepLocal, foreignDecision)
        assertEquals("User A Rx", dao.getPrescriptionById("rx_private_a")?.title)
    }

    // =====================================================================
    // TASK 2 — Saved Medicine Synchronization Errors
    // =====================================================================

    @Test
    fun `task2 saved medicine distinguishes online success, cloud failure, and deferred retry`() = runTest {
        val dao = FakeAbudRxDao()
        val cloud = FakeCloudSyncGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, FakeOfficialDrugSearchGateway())
        val drug = sampleDrug(key = "amoxicillin", savedOffline = false)
        dao.upsertDrug(
            DrugCatalogEntity(
                drugKey = drug.drugKey,
                genericName = drug.genericName,
                genericNameAr = drug.genericNameAr,
                brandNamesCsv = "Amoxil",
                activeIngredient = drug.activeIngredient,
                pharmaceuticalClass = drug.pharmaceuticalClass,
                therapeuticClass = drug.therapeuticClass,
                strengthsCsv = "500 mg",
                dosageFormsCsv = "Capsule",
                manufacturersCsv = "GSK",
                countryOfManufacture = "UK",
                indications = drug.indications,
                indicationsAr = drug.indicationsAr,
                contraindications = drug.contraindications,
                contraindicationsAr = drug.contraindicationsAr,
                adverseEffects = drug.adverseEffects,
                adverseEffectsAr = drug.adverseEffectsAr,
                drugInteractions = drug.drugInteractions,
                drugInteractionsAr = drug.drugInteractionsAr,
                precautions = drug.precautions,
                precautionsAr = drug.precautionsAr,
                storageInfo = drug.storageInfo,
                storageInfoAr = drug.storageInfoAr,
                referencesJson = "[]",
                verifiedDate = drug.verifiedDate,
                yemenCatalog = true,
                savedOffline = false,
                imageUrl = null,
            )
        )

        // 1) Cloud failure preserves local save & marks pending + error
        cloud.failNextSaveMedicine = IllegalStateException("Firestore unavailable")
        val failedOutcome = repo.toggleSaveDrugOffline("user_a", drug, offlineModeEnabled = false).getOrThrow()
        assertTrue(failedOutcome.savedOffline)
        assertFalse(failedOutcome.cloudSynced)
        assertTrue(failedOutcome.cloudSyncPending)
        assertFalse(failedOutcome.isFullSuccess)
        assertEquals("Firestore unavailable", failedOutcome.errorMessage)

        val localAfterFail = repo.getDrugByKey("user_a", "amoxicillin")!!
        assertTrue(localAfterFail.savedOffline)
        assertTrue(localAfterFail.cloudSyncPending)
        assertEquals("Firestore unavailable", localAfterFail.lastSyncError)

        // 2) Retry safely syncs pending save when online
        val retried = repo.retryPendingSavedDrugs("user_a") { false }.getOrThrow()
        assertEquals(1, retried)
        val localAfterRetry = repo.getDrugByKey("user_a", "amoxicillin")!!
        assertFalse(localAfterRetry.cloudSyncPending)
        assertNull(localAfterRetry.lastSyncError)
        assertTrue(cloud.cloudSavedDrugs.containsKey("amoxicillin"))

        // 3) Toggle while forced offline defers cloud removal without error
        val deferredOutcome = repo.toggleSaveDrugOffline("user_a", localAfterRetry, offlineModeEnabled = true).getOrThrow()
        assertFalse(deferredOutcome.savedOffline)
        assertFalse(deferredOutcome.cloudSynced)
        assertTrue(deferredOutcome.cloudSyncPending)
        assertNull(deferredOutcome.errorMessage)
        assertTrue(cloud.cloudSavedDrugs.containsKey("amoxicillin"))

        // 4) Retry after disabling offline removes from cloud and achieves full sync
        val retriedRemove = repo.retryPendingSavedDrugs("user_a") { false }.getOrThrow()
        assertEquals(1, retriedRemove)
        assertFalse(cloud.cloudSavedDrugs.containsKey("amoxicillin"))
        assertFalse(repo.getDrugByKey("user_a", "amoxicillin")!!.cloudSyncPending)

        // 5) Online toggle-on full success
        val onlineSuccess = repo.toggleSaveDrugOffline(
            "user_a",
            repo.getDrugByKey("user_a", "amoxicillin")!!,
            offlineModeEnabled = false,
        ).getOrThrow()
        assertTrue(onlineSuccess.isFullSuccess)
        assertTrue(onlineSuccess.savedOffline)
        assertTrue(onlineSuccess.cloudSynced)
        assertFalse(onlineSuccess.cloudSyncPending)
    }

    // =====================================================================
    // TASK 3 — Force Offline Mode Enforcement
    // =====================================================================

    @Test
    fun `task3 force offline mode prevents all cloud uploads and resumes safely when disabled`() = runTest {
        val dao = FakeAbudRxDao()
        val cloud = FakeCloudSyncGateway(activeUid = "user_a")
        val search = FakeOfficialDrugSearchGateway()
        val repo = PharmaceuticalRepository(dao, cloud, search)

        // Create pending prescription and pending saved drug while offline mode is active
        val savedRx = repo.savePrescription(
            userId = "user_a",
            id = "rx_offline_1",
            title = "Offline Rx",
            sourceType = CaptureSourceType.CAMERA,
            originalImagePaths = emptyList(),
            processedImagePaths = emptyList(),
            pageCount = 1,
            languageDetected = "en",
            clinicalNotes = "Pending upload",
            blurDetected = false,
            verificationStatus = PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW,
            analysisProvider = "gemini",
            medications = listOf(sampleMedication(status = MedicationVerificationStatus.UNCERTAIN_NEEDS_REVIEW)),
            offlineModeEnabled = true,
        ).getOrThrow()
        assertFalse(savedRx.syncedToCloud)
        assertEquals(0, cloud.upsertPrescriptionCalls)

        val drugRes = repo.fetchCompleteDrugInfoOnline("user_a", "amoxicillin", null, offlineModeEnabled = true)
        assertEquals(DrugFetchErrorCode.FORCE_OFFLINE, drugRes.errorCode)
        assertEquals(0, search.calls)

        dao.upsertUserSavedDrug(
            UserSavedDrugEntity(
                userId = "user_a",
                drugKey = "metformin",
                genericName = "Metformin",
                genericNameAr = "ميتفورمين",
                brandNamesCsv = "Glucophage",
                activeIngredient = "Metformin HCl",
                pharmaceuticalClass = "Biguanide",
                therapeuticClass = "Antidiabetic",
                strengthsCsv = "500 mg",
                dosageFormsCsv = "Tablet",
                manufacturersCsv = "Merck",
                countryOfManufacture = "France",
                indications = "Type 2 diabetes",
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
                savedOffline = true,
                imageUrl = null,
                cloudSyncPending = true,
            )
        )

        var offlinePref = true
        var syncCompletedTimestamp: Long? = null

        // Run worker coordinator with network connected BUT Force Offline Mode = true
        val offlineReport = OfflineAwareSyncCoordinator.runSyncCycle(
            userId = "user_a",
            dao = dao,
            cloudGateway = cloud,
            retentionDays = 90,
            preferredLanguage = "ar",
            cloudConsentGranted = true,
            isOfflineModeEnabled = { offlinePref },
            isNetworkConnected = { true },
            retryPendingSavedDrugs = { shouldAbort -> repo.retryPendingSavedDrugs("user_a", shouldAbort).getOrDefault(0) },
            reconcileConflictDown = { repo.syncDownFromCloud("user_a", offlinePref) },
            onSyncCompleted = { ts -> syncCompletedTimestamp = ts },
            retryPendingDeletions = { shouldAbort -> repo.retryPendingPrescriptionDeletions("user_a", shouldAbort).getOrDefault(0) },
        )

        assertTrue(offlineReport.skippedDueToOfflineMode)
        assertEquals(0, offlineReport.syncedPrescriptions)
        assertEquals(0, offlineReport.syncedSavedDrugs)
        assertFalse(offlineReport.profileSynced)
        assertEquals(0, cloud.upsertPrescriptionCalls)
        assertEquals(0, cloud.saveMedicineCalls)
        assertEquals(0, cloud.profileSyncCalls)
        assertNull(syncCompletedTimestamp)
        assertFalse(dao.getPrescriptionById("rx_offline_1")!!.syncedToCloud)
        assertTrue(dao.getUserSavedDrug("user_a", "metformin")!!.cloudSyncPending)

        // Disable Force Offline Mode -> pending work uploads cleanly
        offlinePref = false
        val onlineReport = OfflineAwareSyncCoordinator.runSyncCycle(
            userId = "user_a",
            dao = dao,
            cloudGateway = cloud,
            retentionDays = 90,
            preferredLanguage = "ar",
            cloudConsentGranted = true,
            isOfflineModeEnabled = { offlinePref },
            isNetworkConnected = { true },
            retryPendingSavedDrugs = { shouldAbort -> repo.retryPendingSavedDrugs("user_a", shouldAbort).getOrDefault(0) },
            reconcileConflictDown = { repo.syncDownFromCloud("user_a", offlinePref) },
            onSyncCompleted = { ts -> syncCompletedTimestamp = ts },
            nowMillisProvider = { 555_000L },
            retryPendingDeletions = { shouldAbort -> repo.retryPendingPrescriptionDeletions("user_a", shouldAbort).getOrDefault(0) },
        )

        assertFalse(onlineReport.skippedDueToOfflineMode)
        assertEquals(1, onlineReport.syncedPrescriptions)
        assertEquals(1, onlineReport.syncedSavedDrugs)
        assertTrue(onlineReport.profileSynced)
        assertEquals(555_000L, syncCompletedTimestamp)
        assertTrue(dao.getPrescriptionById("rx_offline_1")!!.syncedToCloud)
        assertFalse(dao.getUserSavedDrug("user_a", "metformin")!!.cloudSyncPending)
    }

    @Test
    fun `task3 mid-queue force offline toggle aborts remaining uploads`() = runTest {
        val dao = FakeAbudRxDao()
        val cloud = FakeCloudSyncGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, FakeOfficialDrugSearchGateway())

        dao.upsertPrescription(
            PrescriptionEntity(
                id = "rx_1", userId = "user_a", title = "Rx 1", sourceType = "CAMERA",
                originalImagePathsJson = "[]", processedImagePathsJson = "[]",
                pageCount = 1, languageDetected = "en", clinicalNotes = "",
                blurDetected = false, verificationStatus = "NEEDS_PHARMACIST_REVIEW",
                analysisProvider = "gemini", medicationsJson = "[]",
                syncedToCloud = false, createdAtMillis = 1000L, updatedAtMillis = 1000L,
            )
        )
        dao.upsertPrescription(
            PrescriptionEntity(
                id = "rx_2", userId = "user_a", title = "Rx 2", sourceType = "CAMERA",
                originalImagePathsJson = "[]", processedImagePathsJson = "[]",
                pageCount = 1, languageDetected = "en", clinicalNotes = "",
                blurDetected = false, verificationStatus = "NEEDS_PHARMACIST_REVIEW",
                analysisProvider = "gemini", medicationsJson = "[]",
                syncedToCloud = false, createdAtMillis = 2000L, updatedAtMillis = 2000L,
            )
        )

        var checkCount = 0
        val report = OfflineAwareSyncCoordinator.runSyncCycle(
            userId = "user_a",
            dao = dao,
            cloudGateway = cloud,
            retentionDays = 90,
            preferredLanguage = "en",
            cloudConsentGranted = true,
            isOfflineModeEnabled = {
                checkCount++
                // 1st check (global gate) & 2nd check (before rx_1) = false; 3rd check (before rx_2) = true
                checkCount >= 3
            },
            isNetworkConnected = { true },
            retryPendingSavedDrugs = { repo.retryPendingSavedDrugs("user_a", it).getOrDefault(0) },
            reconcileConflictDown = {},
            onSyncCompleted = {},
            nowMillisProvider = { 5000L },
        )

        assertTrue(report.skippedDueToOfflineMode)
        assertEquals(1, report.syncedPrescriptions)
        assertFalse(report.profileSynced)
        assertTrue(dao.getPrescriptionById("rx_1")!!.syncedToCloud)
        assertFalse(dao.getPrescriptionById("rx_2")!!.syncedToCloud)
        assertEquals(0, cloud.profileSyncCalls)
    }

    // =====================================================================
    // TASK 4 — Cloud-to-Local Synchronization Reconciliation
    // =====================================================================

    @Test
    fun `task4 syncDownFromCloud reconciles new, updated, stale, conflicting, and duplicate remote records`() = runTest {
        val dao = FakeAbudRxDao()
        val cloud = FakeCloudSyncGateway(activeUid = "user_a")
        val repo = PharmaceuticalRepository(dao, cloud, FakeOfficialDrugSearchGateway())

        // 1) Local synced v1 rx_update -> Remote has v3 -> should update local without duplicating & keep local paths
        dao.upsertPrescription(
            PrescriptionEntity(
                id = "rx_update", userId = "user_a", title = "Old Title", sourceType = "CAMERA",
                originalImagePathsJson = "[\"/device/keep_me.jpg\"]",
                processedImagePathsJson = "[\"/device/keep_proc.jpg\"]",
                pageCount = 1, languageDetected = "en", clinicalNotes = "Old notes",
                blurDetected = false, verificationStatus = PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name,
                analysisProvider = "gemini",
                medicationsJson = PrescriptionJsonParser.encodeMedicationsJson(listOf(sampleMedication(generic = "OldDrug"))),
                syncedToCloud = true, createdAtMillis = 1000L, updatedAtMillis = 1000L, syncVersion = 1L,
            )
        )
        cloud.cloudPrescriptions["rx_update"] = FirestorePrescriptionDoc(
            id = "rx_update", userId = "user_a", localId = "rx_update", title = "Updated Cloud Title",
            sourceType = "CAMERA", pageCount = 1L, languageDetected = "en",
            clinicalNotes = "Cloud pharmacist confirmed",
            verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name,
            analysisProvider = "gemini",
            medications = PrescriptionSyncReconciler.medicationsToFirestoreMaps(
                listOf(sampleMedication(generic = "Cefixime", strength = "400 mg", form = "Capsule"))
            ),
            syncVersion = 3L, clientUpdatedAtMillis = 5000L,
        )

        // 2) Local un-synced v3 rx_keep_local -> Remote is stale v2 -> local edits must win
        dao.upsertPrescription(
            PrescriptionEntity(
                id = "rx_keep_local", userId = "user_a", title = "Newer Local Edit", sourceType = "GALLERY",
                originalImagePathsJson = "[]", processedImagePathsJson = "[]",
                pageCount = 1, languageDetected = "ar", clinicalNotes = "Local unsynced note",
                blurDetected = false, verificationStatus = PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name,
                analysisProvider = "gemini",
                medicationsJson = PrescriptionJsonParser.encodeMedicationsJson(listOf(sampleMedication(generic = "Losartan"))),
                syncedToCloud = false, createdAtMillis = 1000L, updatedAtMillis = 8000L, syncVersion = 3L,
            )
        )
        cloud.cloudPrescriptions["rx_keep_local"] = FirestorePrescriptionDoc(
            id = "rx_keep_local", userId = "user_a", localId = "rx_keep_local", title = "Stale Remote Title",
            sourceType = "GALLERY", pageCount = 1L, languageDetected = "ar",
            clinicalNotes = "Stale remote",
            verificationStatus = PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name,
            analysisProvider = "gemini",
            medications = PrescriptionSyncReconciler.medicationsToFirestoreMaps(listOf(sampleMedication(generic = "OldMed"))),
            syncVersion = 2L, clientUpdatedAtMillis = 2000L,
        )

        // 3) New remote record rx_new (including duplicate key under different doc id) -> inserted once
        cloud.cloudPrescriptions["rx_new_doc_a"] = FirestorePrescriptionDoc(
            id = "rx_new_doc_a", userId = "user_a", localId = "rx_new", title = "Fresh Remote Rx",
            sourceType = "PDF", pageCount = 2L, languageDetected = "en",
            clinicalNotes = "New cloud rx",
            verificationStatus = PrescriptionVerificationStatus.PARTIALLY_CONFIRMED.name,
            analysisProvider = "gemini",
            medications = PrescriptionSyncReconciler.medicationsToFirestoreMaps(listOf(sampleMedication(generic = "Metformin"))),
            syncVersion = 1L, clientUpdatedAtMillis = 4000L,
        )
        cloud.cloudPrescriptions["rx_new_doc_dup"] = cloud.cloudPrescriptions["rx_new_doc_a"]!!.copy(
            id = "rx_new_doc_dup",
            title = "Duplicate Should Be Ignored",
        )

        // 4) Local pending saved drug toggle (savedOffline = false, pending = true) -> cloud saved doc must not overwrite it
        dao.upsertUserSavedDrug(
            UserSavedDrugEntity(
                userId = "user_a",
                drugKey = "omeprazole", genericName = "Omeprazole", genericNameAr = "",
                brandNamesCsv = "Losec", activeIngredient = "Omeprazole", pharmaceuticalClass = "PPI",
                therapeuticClass = "GI", strengthsCsv = "20 mg", dosageFormsCsv = "Capsule",
                manufacturersCsv = "Astra", countryOfManufacture = "UK", indications = "", indicationsAr = "",
                contraindications = "", contraindicationsAr = "", adverseEffects = "", adverseEffectsAr = "",
                drugInteractions = "", drugInteractionsAr = "", precautions = "", precautionsAr = "",
                storageInfo = "", storageInfoAr = "", referencesJson = "[]",
                verifiedDate = "2026-12-01", yemenCatalog = true,
                savedOffline = false, imageUrl = null, cloudSyncPending = true,
            )
        )
        cloud.cloudSavedDrugs["omeprazole"] = FirestoreSavedMedicineDoc(
            userId = "user_a", drugKey = "omeprazole", genericName = "Omeprazole"
        )

        repo.syncDownFromCloud("user_a", offlineModeEnabled = false).getOrThrow()

        // Verify updated local record
        val updatedRx = dao.getPrescriptionById("rx_update")!!
        assertEquals("Updated Cloud Title", updatedRx.title)
        assertEquals(3L, updatedRx.syncVersion)
        assertEquals("[\"/device/keep_me.jpg\"]", updatedRx.originalImagePathsJson)
        assertEquals(
            "Cefixime",
            PrescriptionJsonParser.parseMedicationListJson(updatedRx.medicationsJson).single().genericName
        )

        // Verify un-synced newer local edit preserved & never downgraded
        val keptRx = dao.getPrescriptionById("rx_keep_local")!!
        assertEquals("Newer Local Edit", keptRx.title)
        assertEquals(PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name, keptRx.verificationStatus)
        assertFalse(keptRx.syncedToCloud)

        // Verify deduplicated insert (total prescriptions = 3)
        assertEquals(3, dao.prescriptionCount())
        assertEquals("Fresh Remote Rx", dao.getPrescriptionById("rx_new")?.title)

        // Verify pending saved medicine toggle was not overwritten by cloud
        assertFalse(dao.getUserSavedDrug("user_a", "omeprazole")!!.savedOffline)
    }

    // =====================================================================
    // TASK 5 — Gallery Image EXIF Orientation Transforms (All 8 Orientations)
    // =====================================================================

    @Test
    fun `task5 all 8 EXIF orientations map and transform pixels accurately without distortion`() {
        // Asymmetric 3x2 image:
        // [A, B, C]
        // [D, E, F]
        val w = 3
        val h = 2
        val a = 1; val b = 2; val c = 3
        val d = 4; val e = 5; val f = 6
        val src = intArrayOf(a, b, c, d, e, f)

        // 1) NORMAL (1) -> identity
        val t1 = ImageProcessingCore.exifOrientationToTransform(ImageProcessingCore.EXIF_ORIENTATION_NORMAL)
        assertTrue(t1.isIdentity)
        val r1 = ImageProcessingCore.applyExifTransformArgb(src, w, h, t1)
        assertEquals(3, r1.width)
        assertEquals(2, r1.height)
        assertTrue(intArrayOf(a, b, c, d, e, f).contentEquals(r1.pixels))

        // 2) FLIP_HORIZONTAL (2):
        // [C, B, A]
        // [F, E, D]
        val r2 = ImageProcessingCore.applyExifTransformArgb(
            src, w, h, ImageProcessingCore.exifOrientationToTransform(ImageProcessingCore.EXIF_ORIENTATION_FLIP_HORIZONTAL)
        )
        assertEquals(3, r2.width)
        assertEquals(2, r2.height)
        assertTrue(intArrayOf(c, b, a, f, e, d).contentEquals(r2.pixels))

        // 3) ROTATE_180 (3):
        // [F, E, D]
        // [C, B, A]
        val r3 = ImageProcessingCore.applyExifTransformArgb(
            src, w, h, ImageProcessingCore.exifOrientationToTransform(ImageProcessingCore.EXIF_ORIENTATION_ROTATE_180)
        )
        assertEquals(3, r3.width)
        assertEquals(2, r3.height)
        assertTrue(intArrayOf(f, e, d, c, b, a).contentEquals(r3.pixels))

        // 4) FLIP_VERTICAL (4):
        // [D, E, F]
        // [A, B, C]
        val r4 = ImageProcessingCore.applyExifTransformArgb(
            src, w, h, ImageProcessingCore.exifOrientationToTransform(ImageProcessingCore.EXIF_ORIENTATION_FLIP_VERTICAL)
        )
        assertEquals(3, r4.width)
        assertEquals(2, r4.height)
        assertTrue(intArrayOf(d, e, f, a, b, c).contentEquals(r4.pixels))

        // 5) TRANSPOSE (5 = rotate 90 CW + flip horizontal = main diagonal transpose):
        // [A, D]
        // [B, E]
        // [C, F]
        val r5 = ImageProcessingCore.applyExifTransformArgb(
            src, w, h, ImageProcessingCore.exifOrientationToTransform(ImageProcessingCore.EXIF_ORIENTATION_TRANSPOSE)
        )
        assertEquals(2, r5.width)
        assertEquals(3, r5.height)
        assertTrue(intArrayOf(a, d, b, e, c, f).contentEquals(r5.pixels))

        // 6) ROTATE_90 (6 = rotate 90 CW):
        // [D, A]
        // [E, B]
        // [F, C]
        val r6 = ImageProcessingCore.applyExifTransformArgb(
            src, w, h, ImageProcessingCore.exifOrientationToTransform(ImageProcessingCore.EXIF_ORIENTATION_ROTATE_90)
        )
        assertEquals(2, r6.width)
        assertEquals(3, r6.height)
        assertTrue(intArrayOf(d, a, e, b, f, c).contentEquals(r6.pixels))

        // 7) TRANSVERSE (7 = rotate 270 CW + flip horizontal = anti-diagonal transpose):
        // [F, C]
        // [E, B]
        // [D, A]
        val r7 = ImageProcessingCore.applyExifTransformArgb(
            src, w, h, ImageProcessingCore.exifOrientationToTransform(ImageProcessingCore.EXIF_ORIENTATION_TRANSVERSE)
        )
        assertEquals(2, r7.width)
        assertEquals(3, r7.height)
        assertTrue(intArrayOf(f, c, e, b, d, a).contentEquals(r7.pixels))

        // 8) ROTATE_270 (8 = rotate 270 CW):
        // [C, F]
        // [B, E]
        // [A, D]
        val r8 = ImageProcessingCore.applyExifTransformArgb(
            src, w, h, ImageProcessingCore.exifOrientationToTransform(ImageProcessingCore.EXIF_ORIENTATION_ROTATE_270)
        )
        assertEquals(2, r8.width)
        assertEquals(3, r8.height)
        assertTrue(intArrayOf(c, f, b, e, a, d).contentEquals(r8.pixels))
    }

    // =====================================================================
    // TASK 6 — Arabic & English Error Localization
    // =====================================================================

    @Test
    fun `task6 error and sync localization strings exist in English and Arabic with valid placeholders`() {
        assertEquals(EnglishStrings, appStringsForLanguage("en"))
        assertEquals(ArabicStrings, appStringsForLanguage("ar"))
        assertFalse(EnglishStrings.isArabic)
        assertTrue(ArabicStrings.isArabic)

        val enErrorFields = listOf(
            EnglishStrings.errNoPagesStaged,
            EnglishStrings.errCloudConsentRequired,
            EnglishStrings.errOfflineAiUnavailable,
            EnglishStrings.errOfflineSearchUnavailable,
            EnglishStrings.errAiTimeout,
            EnglishStrings.errAiAnalysisFailed,
            EnglishStrings.errNoDrugRecordFound,
            EnglishStrings.errDrugFetchFailed,
            EnglishStrings.errNoOnlineDrugResultsTemplate,
            EnglishStrings.errDrugQueryFailed,
            EnglishStrings.errNoRegulatoryResults,
            EnglishStrings.errEmptyQuery,
            EnglishStrings.errCameraFrameDecode,
            EnglishStrings.errCorruptImageImport,
            EnglishStrings.errEncryptedPdfImport,
            EnglishStrings.errEmptyPdfImport,
            EnglishStrings.errUnsupportedImportFile,
            EnglishStrings.errPdfRenderFailed,
            EnglishStrings.errPartialImageImportTemplate,
            EnglishStrings.errAuthConfigMissing,
            EnglishStrings.errAuthActivityRequired,
            EnglishStrings.errAuthUnexpectedCredential,
            EnglishStrings.errAuthSignInFailed,
            EnglishStrings.savedSyncedBadge,
            EnglishStrings.savedPendingSyncBadge,
            EnglishStrings.savedSyncFailedBadge,
            EnglishStrings.retrySyncBtn,
            EnglishStrings.dismissLabel,
        )
        val arErrorFields = listOf(
            ArabicStrings.errNoPagesStaged,
            ArabicStrings.errCloudConsentRequired,
            ArabicStrings.errOfflineAiUnavailable,
            ArabicStrings.errOfflineSearchUnavailable,
            ArabicStrings.errAiTimeout,
            ArabicStrings.errAiAnalysisFailed,
            ArabicStrings.errNoDrugRecordFound,
            ArabicStrings.errDrugFetchFailed,
            ArabicStrings.errNoOnlineDrugResultsTemplate,
            ArabicStrings.errDrugQueryFailed,
            ArabicStrings.errNoRegulatoryResults,
            ArabicStrings.errEmptyQuery,
            ArabicStrings.errCameraFrameDecode,
            ArabicStrings.errCorruptImageImport,
            ArabicStrings.errEncryptedPdfImport,
            ArabicStrings.errEmptyPdfImport,
            ArabicStrings.errUnsupportedImportFile,
            ArabicStrings.errPdfRenderFailed,
            ArabicStrings.errPartialImageImportTemplate,
            ArabicStrings.errAuthConfigMissing,
            ArabicStrings.errAuthActivityRequired,
            ArabicStrings.errAuthUnexpectedCredential,
            ArabicStrings.errAuthSignInFailed,
            ArabicStrings.savedSyncedBadge,
            ArabicStrings.savedPendingSyncBadge,
            ArabicStrings.savedSyncFailedBadge,
            ArabicStrings.retrySyncBtn,
            ArabicStrings.dismissLabel,
        )

        enErrorFields.forEach { assertTrue("Blank EN string detected", it.isNotBlank()) }
        arErrorFields.forEach {
            assertTrue("Blank AR string detected", it.isNotBlank())
            assertTrue(
                "Arabic string missing Arabic characters: $it",
                it.any { ch -> ch in '\u0600'..'\u06FF' }
            )
        }

        assertTrue(EnglishStrings.errNoOnlineDrugResultsTemplate.contains("%s"))
        assertTrue(ArabicStrings.errNoOnlineDrugResultsTemplate.contains("%s"))
        assertTrue(EnglishStrings.errPartialImageImportTemplate.contains("%d"))
        assertTrue(ArabicStrings.errPartialImageImportTemplate.contains("%d"))

        // OfficialDrugApiParser populates machine-readable errorCode for localization
        val noRecordResult = OfficialDrugApiParser.mergeOfficialResponses(
            query = "nonexistentdrug",
            verifiedDateIso = "2026-12-05",
            existingSeed = null,
        )
        assertEquals(DrugFetchErrorCode.NO_REGULATORY_RECORD, noRecordResult.errorCode)
    }

    // =====================================================================
    // TASK 7 — Image and PDF Import Error Classification
    // =====================================================================

    @Test
    fun `task7 pdf header, encrypted, empty, corrupt, and mime error classification works accurately`() {
        assertTrue(ImageProcessingCore.hasPdfHeader("%PDF-1.7\n...".toByteArray()))
        assertTrue(ImageProcessingCore.hasPdfHeader("  \r\n%PDF-1.4\n".toByteArray()))
        assertFalse(ImageProcessingCore.hasPdfHeader("<html>not a pdf</html>".toByteArray()))
        assertFalse(ImageProcessingCore.hasPdfHeader(byteArrayOf(0x25, 0x50, 0x44)))

        assertEquals(
            ImportErrorType.EMPTY_PDF,
            ImageProcessingCore.classifyPdfFailure(error = null, pageCount = 0)
        )
        assertEquals(
            ImportErrorType.ENCRYPTED_PDF,
            ImageProcessingCore.classifyPdfFailure(error = SecurityException("Password required"))
        )
        assertEquals(
            ImportErrorType.ENCRYPTED_PDF,
            ImageProcessingCore.classifyPdfFailure(error = IllegalStateException("Document is encrypted"))
        )
        assertEquals(
            ImportErrorType.PDF_RENDER_FAILED,
            ImageProcessingCore.classifyPdfFailure(error = IllegalStateException("Truncated xref table"))
        )

        assertTrue(ImageProcessingCore.isSupportedImageMimeType("image/jpeg"))
        assertTrue(ImageProcessingCore.isSupportedImageMimeType("image/png"))
        assertFalse(ImageProcessingCore.isSupportedImageMimeType("application/pdf"))
        assertFalse(ImageProcessingCore.isSupportedImageMimeType("text/plain"))

        assertTrue(ImageProcessingCore.isSupportedPdfMimeType("application/pdf"))
        assertTrue(ImageProcessingCore.isSupportedPdfMimeType("application/x-pdf"))
        assertFalse(ImageProcessingCore.isSupportedPdfMimeType("image/png"))
        assertFalse(ImageProcessingCore.isSupportedPdfMimeType("video/mp4"))
    }
}
