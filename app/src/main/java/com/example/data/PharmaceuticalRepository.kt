package com.example.data

import com.example.core.PureJson
import com.example.data.local.AbudRxDao
import com.example.data.local.CachedSearchEntity
import com.example.data.local.CommercialProductEntity
import com.example.data.local.DrugCatalogEntity
import com.example.data.local.LegacyUnownedSavedDrugEntity
import com.example.data.local.PrescriptionDeletionTombstoneEntity
import com.example.data.local.PrescriptionEntity
import com.example.data.local.SeedCatalog
import com.example.data.local.UserSavedDrugEntity
import com.example.data.model.CaptureSourceType
import com.example.data.model.DrugInteractionWarning
import com.example.data.model.DrugRecord
import com.example.data.model.DrugReference
import com.example.data.model.ExtractedMedication
import com.example.data.model.InteractionSeverity
import com.example.data.model.PrescriptionAuditEntry
import com.example.data.model.PrescriptionAnalysisResult
import com.example.data.model.PrescriptionVerificationStatus
import com.example.data.model.SourceAccessType
import com.example.data.remote.CloudSyncGateway
import com.example.data.remote.OfficialDatasetImportResult
import com.example.data.remote.OfficialDrugSearchGateway
import com.example.data.remote.OfficialRegulatoryDatasetImporter
import com.example.data.remote.OnlineDrugFetchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

data class SavedDrugToggleOutcome(
    val savedOffline: Boolean,
    val cloudSynced: Boolean,
    val cloudSyncPending: Boolean,
    val errorMessage: String? = null,
) {
    val isFullSuccess: Boolean get() = cloudSynced && !cloudSyncPending && errorMessage == null
}

data class PrescriptionRecordDomain(
    val id: String,
    val userId: String,
    val title: String,
    val sourceType: CaptureSourceType,
    val originalImagePaths: List<String>,
    val processedImagePaths: List<String>,
    val pageCount: Int,
    val languageDetected: String,
    val clinicalNotes: String,
    val blurDetected: Boolean,
    val verificationStatus: PrescriptionVerificationStatus,
    val analysisProvider: String,
    val medications: List<ExtractedMedication>,
    val syncedToCloud: Boolean,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val syncVersion: Long = 1L,
    val confirmationAuditHistory: List<PrescriptionAuditEntry> = emptyList(),
)

class PharmaceuticalRepository(
    private val dao: AbudRxDao,
    private val firestoreSync: CloudSyncGateway,
    private val onlineSearch: OfficialDrugSearchGateway,
) {

    suspend fun ensureSeedCatalogLoaded() {
        val existingDrugKeys = dao.getAllDrugKeys().toSet()
        val missingDrugs = SeedCatalog.initialDrugs.filter { it.drugKey !in existingDrugKeys }
        if (missingDrugs.isNotEmpty()) {
            dao.upsertDrugs(missingDrugs)
        }
        val existingProductIds = dao.getAllProductIds().toSet()
        val missingProducts = SeedCatalog.initialCommercialProducts.filter { it.productId !in existingProductIds }
        if (missingProducts.isNotEmpty()) {
            dao.upsertCommercialProducts(missingProducts)
        }
    }

    suspend fun syncDownFromCloud(
        userId: String,
        offlineModeEnabled: Boolean = false,
    ): Result<Unit> {
        if (offlineModeEnabled) return Result.success(Unit)
        return try {
            // 1. Reconcile cloud deletion tombstones first so deleted prescriptions can never reappear
            val cloudTombstones = firestoreSync.fetchCloudPrescriptionTombstones()
            val seenTombstoneIds = HashSet<String>()
            cloudTombstones.forEach { tomb ->
                val targetId = tomb.prescriptionId.ifBlank { tomb.id }
                if (targetId.isBlank() || !seenTombstoneIds.add(targetId)) return@forEach
                if (tomb.userId.isNotBlank() && tomb.userId != userId) return@forEach
                val localRx = dao.getPrescriptionById(targetId)
                if (localRx != null && localRx.userId != userId) return@forEach
                val existingTomb = dao.getDeletionTombstone(targetId)
                if (existingTomb != null && existingTomb.userId != userId) return@forEach
                val deletedAt = maxOf(existingTomb?.deletedAtMillis ?: 0L, tomb.deletedAtMillis.coerceAtLeast(0L))
                val ackTime = tomb.updatedAt?.toDate()?.time ?: System.currentTimeMillis()
                dao.upsertDeletionTombstone(
                    PrescriptionDeletionTombstoneEntity(
                        prescriptionId = targetId,
                        userId = userId,
                        deletedAtMillis = deletedAt,
                        syncStatus = "ACKNOWLEDGED",
                        syncedAtMillis = existingTomb?.syncedAtMillis ?: ackTime,
                        lastError = null,
                    )
                )
                if (localRx != null && localRx.userId == userId) {
                    dao.deletePrescriptionById(targetId)
                }
            }

            val tombstonesById = dao.getAllDeletionTombstonesForUser(userId)
                .associateBy { it.prescriptionId }

            // 2. Reconcile cloud prescriptions while enforcing tombstone and ownership guards
            val cloudPrescriptions = firestoreSync.fetchCloudPrescriptions()
            val seenIds = HashSet<String>()
            cloudPrescriptions.forEach { doc ->
                val targetId = doc.localId.ifBlank { doc.id }
                if (targetId.isBlank() || !seenIds.add(targetId)) return@forEach
                val tombstone = tombstonesById[targetId] ?: dao.getDeletionTombstone(targetId)
                if (tombstone != null) return@forEach
                val local = dao.getPrescriptionById(targetId)
                when (
                    val decision = PrescriptionSyncReconciler.reconcileCloudToLocal(
                        userId = userId,
                        local = local,
                        remote = doc,
                        deletionTombstone = tombstone,
                    )
                ) {
                    is CloudReconcileDecision.KeepLocal -> Unit
                    is CloudReconcileDecision.UpsertMerged -> {
                        if (dao.getDeletionTombstone(decision.entity.id) == null) {
                            dao.upsertPrescription(decision.entity)
                        }
                    }
                }
            }

            // 3. Reconcile user-scoped saved medicines strictly into user_saved_drugs
            val cloudSaved = firestoreSync.fetchCloudSavedMedicines()
            val seenDrugs = HashSet<String>()
            val nowMillis = System.currentTimeMillis()
            cloudSaved.forEach { saved ->
                if (saved.userId.isNotBlank() && saved.userId != userId) return@forEach
                if (saved.drugKey.isNotBlank() && seenDrugs.add(saved.drugKey)) {
                    val existingUserState = dao.getUserSavedDrug(userId, saved.drugKey)
                    if (existingUserState?.cloudSyncPending == true) {
                        // Never clobber an un-synced local toggle decision for this user
                        return@forEach
                    }
                    val catalogBase = dao.getDrugByKey(saved.drugKey)?.toCatalogDomain()
                    val refs = saved.sourceLinks.map { url ->
                        DrugReference(
                            title = saved.genericName,
                            organization = "Official Regulatory",
                            url = url,
                            officialRegulatory = true,
                        )
                    }
                    val mergedRecord = if (catalogBase != null) {
                        catalogBase.copy(
                            savedOffline = true,
                            cloudSyncPending = false,
                            lastSyncError = null,
                        )
                    } else {
                        DrugRecord(
                            drugKey = saved.drugKey,
                            genericName = saved.genericName,
                            genericNameAr = saved.genericNameAr,
                            brandNames = saved.brandNames,
                            activeIngredient = saved.activeIngredient,
                            pharmaceuticalClass = saved.pharmaceuticalClass,
                            therapeuticClass = saved.therapeuticClass,
                            strengths = saved.strengths,
                            dosageForms = saved.dosageForms,
                            manufacturers = saved.manufacturers,
                            countryOfManufacture = saved.countryOfManufacture,
                            indications = saved.indications,
                            indicationsAr = "",
                            contraindications = saved.contraindications,
                            contraindicationsAr = "",
                            adverseEffects = saved.adverseEffects,
                            adverseEffectsAr = "",
                            drugInteractions = saved.drugInteractions,
                            drugInteractionsAr = "",
                            precautions = saved.precautions,
                            precautionsAr = "",
                            storageInfo = saved.storageInfo,
                            storageInfoAr = "",
                            references = refs,
                            verifiedDate = saved.verifiedDate,
                            yemenCatalog = saved.yemenCatalog,
                            savedOffline = true,
                            imageUrl = null,
                            cloudSyncPending = false,
                            lastSyncError = null,
                        )
                    }
                    dao.upsertUserSavedDrug(mergedRecord.toUserSavedEntity(userId, nowMillis))
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun observePrescriptions(userId: String): Flow<List<PrescriptionRecordDomain>> =
        dao.observePrescriptions(userId).map { list -> list.map { it.toDomain() } }

    fun observeAllDrugs(userId: String): Flow<List<DrugRecord>> =
        combine(
            dao.observeAllDrugs(),
            dao.observeAllUserDrugStates(userId),
        ) { catalog, userStates ->
            PrescriptionSyncReconciler.mergeCatalogWithUserSavedStates(
                catalog = catalog.map { it.toCatalogDomain() },
                userStates = userStates.map { it.toDomain() },
            )
        }

    fun observeSavedDrugs(userId: String): Flow<List<DrugRecord>> =
        dao.observeUserSavedDrugs(userId).map { list -> list.map { it.toDomain() } }

    fun observeYemenDrugs(userId: String): Flow<List<DrugRecord>> =
        combine(
            dao.observeYemenDrugs(),
            dao.observeAllUserDrugStates(userId),
        ) { catalog, userStates ->
            val stateMap = userStates.associateBy { it.drugKey }
            catalog.map { entity ->
                val base = entity.toCatalogDomain()
                val userState = stateMap[base.drugKey]
                base.copy(
                    savedOffline = userState?.savedOffline ?: false,
                    cloudSyncPending = userState?.cloudSyncPending ?: false,
                    lastSyncError = userState?.lastSyncError,
                )
            }
        }

    fun observeCachedSearches(): Flow<List<CachedSearchEntity>> =
        dao.observeCachedSearches()

    suspend fun searchDrugsLocal(query: String, userId: String? = null): List<DrugRecord> =
        searchDrugsMatched(query, SearchMatchFilter.ALL, userId).map { it.drug }

    suspend fun searchDrugsMatched(
        query: String,
        filter: SearchMatchFilter = SearchMatchFilter.ALL,
        userId: String? = null,
    ): List<DrugSearchMatch> {
        val catalogDrugs = dao.searchDrugsLocal("").map { it.toCatalogDomain() }
        val allDrugs = if (!userId.isNullOrBlank()) {
            val userStates = dao.getAllUserSavedDrugStates(userId).map { it.toDomain() }
            PrescriptionSyncReconciler.mergeCatalogWithUserSavedStates(catalogDrugs, userStates)
        } else {
            catalogDrugs
        }
        val allProducts = dao.getAllCommercialProducts()
        return DrugCatalogMatcher.searchAndRank(
            rawQuery = query,
            drugs = allDrugs,
            commercialProducts = allProducts,
            filter = filter,
        )
    }

    suspend fun getDrugByKey(userId: String, drugKey: String): DrugRecord? {
        val catalog = dao.getDrugByKey(drugKey)?.toCatalogDomain()
        val userState = dao.getUserSavedDrug(userId, drugKey)?.toDomain()
        return if (catalog != null) {
            catalog.copy(
                savedOffline = userState?.savedOffline ?: false,
                cloudSyncPending = userState?.cloudSyncPending ?: false,
                lastSyncError = userState?.lastSyncError,
            )
        } else {
            userState
        }
    }

    suspend fun getCommercialProducts(drugKey: String): List<CommercialProductEntity> =
        dao.getCommercialProductsForDrug(drugKey)

    suspend fun getLegacyUnownedSavedDrugs(): List<LegacyUnownedSavedDrugEntity> =
        dao.getLegacyUnownedSavedDrugs()

    suspend fun matchExtractedMedicationToCatalog(
        med: ExtractedMedication,
        userId: String? = null,
    ): DrugRecord? {
        val candidates = listOfNotNull(med.genericName, med.commercialName, med.activeIngredient, med.mostLikelyInterpretation)
        for (term in candidates) {
            val clean = term.trim()
            if (clean.isBlank()) continue
            val hits = searchDrugsLocal(clean, userId)
            if (hits.isNotEmpty()) return hits.first()
        }
        return null
    }

    suspend fun fetchCompleteDrugInfoOnline(
        userId: String,
        query: String,
        existing: DrugRecord?,
        offlineModeEnabled: Boolean = false,
    ): OnlineDrugFetchResult {
        if (offlineModeEnabled) {
            return OnlineDrugFetchResult(
                drugRecord = null,
                retrievedProducts = emptyList(),
                retrievedFromApis = emptyList(),
                errorMessage = "Force Offline Mode is active.",
                errorCode = com.example.data.remote.DrugFetchErrorCode.FORCE_OFFLINE,
            )
        }
        val cacheKey = "official_${query.trim().lowercase()}"
        val result = onlineSearch.searchOfficialOnlineDatabases(query, existing)
        val record = result.drugRecord
        if (record != null) {
            val sharedCatalogRecord = record.copy(
                savedOffline = false,
                cloudSyncPending = false,
                lastSyncError = null,
            )
            dao.upsertDrug(sharedCatalogRecord.toEntity())

            val existingUserState = dao.getUserSavedDrug(userId, record.drugKey)
            val resolvedUserRecord = if (existingUserState != null && existingUserState.savedOffline) {
                var syncedPending = existingUserState.cloudSyncPending
                var syncError = existingUserState.lastSyncError
                val userSavedCandidate = sharedCatalogRecord.copy(
                    savedOffline = true,
                    cloudSyncPending = syncedPending,
                    lastSyncError = syncError,
                )
                val cloud = firestoreSync.saveMedicineToCloud(userSavedCandidate)
                if (cloud.isFailure) {
                    syncedPending = true
                    syncError = cloud.exceptionOrNull()?.localizedMessage ?: cloud.exceptionOrNull()?.message
                } else {
                    syncedPending = false
                    syncError = null
                }
                val finalUserRecord = userSavedCandidate.copy(
                    cloudSyncPending = syncedPending,
                    lastSyncError = syncError,
                )
                dao.upsertUserSavedDrug(finalUserRecord.toUserSavedEntity(userId, System.currentTimeMillis()))
                finalUserRecord
            } else {
                sharedCatalogRecord.copy(
                    savedOffline = false,
                    cloudSyncPending = existingUserState?.cloudSyncPending ?: false,
                    lastSyncError = existingUserState?.lastSyncError,
                )
            }

            if (result.retrievedProducts.isNotEmpty()) {
                dao.upsertCommercialProducts(result.retrievedProducts)
            }
            val payloadJson = buildString {
                append("{\"genericName\":").append(PureJson.quote(record.genericName))
                append(",\"apis\":").append(PrescriptionSyncReconciler.encodeStringListJson(result.retrievedFromApis))
                append(",\"productsCount\":").append(result.retrievedProducts.size)
                append(",\"verifiedDate\":").append(PureJson.quote(record.verifiedDate))
                append('}')
            }
            dao.upsertCachedSearch(
                CachedSearchEntity(
                    cacheKey = cacheKey,
                    queryText = query,
                    payloadJson = payloadJson,
                    sourceLabel = result.retrievedFromApis.joinToString(", ").ifBlank { "Local Catalog" },
                    cachedAtMillis = System.currentTimeMillis(),
                )
            )
            return result.copy(drugRecord = resolvedUserRecord)
        }
        return result
    }

    suspend fun importOfficialRegulatoryDatasetBytes(
        rawBytes: ByteArray,
        fileNameHint: String = "",
        importedDateIso: String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date()),
    ): OfficialDatasetImportResult {
        val parsed = OfficialRegulatoryDatasetImporter.parseAutoDetectedDatasetBytes(
            rawBytes = rawBytes,
            fileNameHint = fileNameHint,
            importedDateIso = importedDateIso,
        )
        return applyImportedDatasetResult(parsed, fileNameHint, importedDateIso)
    }

    suspend fun importOfficialRegulatoryDataset(
        rawContent: String,
        fileNameHint: String = "",
        importedDateIso: String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date()),
    ): OfficialDatasetImportResult {
        val parsed = OfficialRegulatoryDatasetImporter.parseAutoDetectedDataset(
            rawContent = rawContent,
            fileNameHint = fileNameHint,
            importedDateIso = importedDateIso,
        )
        return applyImportedDatasetResult(parsed, fileNameHint, importedDateIso)
    }

    private suspend fun applyImportedDatasetResult(
        parsed: OfficialDatasetImportResult,
        fileNameHint: String,
        importedDateIso: String,
    ): OfficialDatasetImportResult {
        if (!parsed.isSuccess) return parsed

        val mergedEntities = parsed.importedDrugs.map { imported ->
            val existing = dao.getDrugByKey(imported.drugKey)?.toCatalogDomain()
            val merged = if (existing == null) {
                imported.copy(savedOffline = false, cloudSyncPending = false, lastSyncError = null)
            } else {
                existing.copy(
                    brandNames = (existing.brandNames + imported.brandNames).distinctBy { it.lowercase() }.take(30),
                    activeIngredient = existing.activeIngredient.ifBlank { imported.activeIngredient },
                    pharmaceuticalClass = existing.pharmaceuticalClass.ifBlank { imported.pharmaceuticalClass },
                    therapeuticClass = existing.therapeuticClass.ifBlank { imported.therapeuticClass },
                    strengths = (existing.strengths + imported.strengths).distinctBy { it.lowercase() }.take(30),
                    dosageForms = (existing.dosageForms + imported.dosageForms).distinctBy { it.lowercase() }.take(25),
                    manufacturers = (existing.manufacturers + imported.manufacturers).distinctBy { it.lowercase() }.take(30),
                    countryOfManufacture = existing.countryOfManufacture.ifBlank { imported.countryOfManufacture },
                    indications = existing.indications.ifBlank { imported.indications },
                    references = (existing.references + imported.references)
                        .distinctBy { "${it.accessType}:${it.url}:${it.title}" }
                        .take(16),
                    verifiedDate = importedDateIso,
                    savedOffline = false,
                    cloudSyncPending = false,
                    lastSyncError = null,
                )
            }
            merged.toEntity()
        }

        if (mergedEntities.isNotEmpty()) {
            dao.upsertDrugs(mergedEntities)
        }
        if (parsed.importedProducts.isNotEmpty()) {
            dao.upsertCommercialProducts(parsed.importedProducts)
        }
        dao.upsertCachedSearch(
            CachedSearchEntity(
                cacheKey = "import_${parsed.datasetKind.name.lowercase()}_${System.currentTimeMillis()}",
                queryText = fileNameHint.ifBlank { parsed.datasetKind.name },
                payloadJson = buildString {
                    append("{\"datasetKind\":").append(PureJson.quote(parsed.datasetKind.name))
                    append(",\"importedDrugs\":").append(parsed.importedDrugs.size)
                    append(",\"importedProducts\":").append(parsed.importedProducts.size)
                    append(",\"skippedRows\":").append(parsed.skippedRows)
                    append(",\"importedDate\":").append(PureJson.quote(importedDateIso))
                    append('}')
                },
                sourceLabel = "${parsed.datasetKind.name} (OFFICIAL_DATA_IMPORT)",
                cachedAtMillis = System.currentTimeMillis(),
            )
        )
        return parsed
    }

    suspend fun toggleSaveDrugOffline(
        userId: String,
        drug: DrugRecord,
        offlineModeEnabled: Boolean = false,
    ): Result<SavedDrugToggleOutcome> {
        val currentUserRow = dao.getUserSavedDrug(userId, drug.drugKey)
        val nextSaved = !(currentUserRow?.savedOffline ?: false)
        val baseCatalog = dao.getDrugByKey(drug.drugKey)?.toCatalogDomain()
            ?: drug.copy(savedOffline = false, cloudSyncPending = false, lastSyncError = null)
        val localUpdated = baseCatalog.copy(
            savedOffline = nextSaved,
            cloudSyncPending = true,
            lastSyncError = null,
        )
        dao.upsertUserSavedDrug(localUpdated.toUserSavedEntity(userId, System.currentTimeMillis()))

        if (offlineModeEnabled) {
            return Result.success(
                SavedDrugToggleOutcome(
                    savedOffline = nextSaved,
                    cloudSynced = false,
                    cloudSyncPending = true,
                    errorMessage = null,
                )
            )
        }

        val cloud = if (nextSaved) {
            firestoreSync.saveMedicineToCloud(localUpdated)
        } else {
            firestoreSync.removeSavedMedicineFromCloud(drug.drugKey)
        }

        return if (cloud.isSuccess) {
            dao.updateUserSavedDrugSyncState(userId, drug.drugKey, pending = false, error = null)
            Result.success(
                SavedDrugToggleOutcome(
                    savedOffline = nextSaved,
                    cloudSynced = true,
                    cloudSyncPending = false,
                    errorMessage = null,
                )
            )
        } else {
            val errMsg = cloud.exceptionOrNull()?.localizedMessage
                ?: cloud.exceptionOrNull()?.message
                ?: "Cloud sync failed"
            dao.updateUserSavedDrugSyncState(userId, drug.drugKey, pending = true, error = errMsg)
            Result.success(
                SavedDrugToggleOutcome(
                    savedOffline = nextSaved,
                    cloudSynced = false,
                    cloudSyncPending = true,
                    errorMessage = errMsg,
                )
            )
        }
    }

    suspend fun retryPendingSavedDrugs(
        userId: String,
        offlineModeCheck: suspend () -> Boolean = { false },
    ): Result<Int> {
        var syncedCount = 0
        var lastError: Throwable? = null
        val pending = dao.getPendingSyncUserSavedDrugs(userId)
        for (entity in pending) {
            if (offlineModeCheck()) {
                return Result.success(syncedCount)
            }
            val domain = entity.toDomain()
            val cloud = if (entity.savedOffline) {
                firestoreSync.saveMedicineToCloud(domain)
            } else {
                firestoreSync.removeSavedMedicineFromCloud(entity.drugKey)
            }
            if (cloud.isSuccess) {
                dao.updateUserSavedDrugSyncState(userId, entity.drugKey, pending = false, error = null)
                syncedCount++
            } else {
                val err = cloud.exceptionOrNull()
                lastError = err
                val msg = err?.localizedMessage ?: err?.message ?: "Cloud sync failed"
                dao.updateUserSavedDrugSyncState(userId, entity.drugKey, pending = true, error = msg)
            }
        }
        return if (lastError != null && syncedCount == 0 && pending.isNotEmpty()) {
            Result.failure(lastError)
        } else {
            Result.success(syncedCount)
        }
    }

    suspend fun savePrescription(
        userId: String,
        id: String,
        title: String,
        sourceType: CaptureSourceType,
        originalImagePaths: List<String>,
        processedImagePaths: List<String>,
        pageCount: Int,
        languageDetected: String,
        clinicalNotes: String,
        blurDetected: Boolean,
        verificationStatus: PrescriptionVerificationStatus,
        analysisProvider: String,
        medications: List<ExtractedMedication>,
        newAuditEntries: List<PrescriptionAuditEntry> = emptyList(),
        offlineModeEnabled: Boolean = false,
    ): Result<PrescriptionRecordDomain> {
        val existingTombstone = dao.getDeletionTombstone(id)
        if (existingTombstone != null) {
            return if (existingTombstone.userId != userId) {
                Result.failure(SecurityException("Refusing cross-user prescription access."))
            } else {
                Result.failure(IllegalStateException("Cannot save prescription $id because it was deleted."))
            }
        }
        val now = System.currentTimeMillis()
        val existing = dao.getPrescriptionById(id)
        if (existing != null && existing.userId != userId) {
            return Result.failure(SecurityException("Refusing cross-user prescription modification."))
        }
        val createdAt = existing?.createdAtMillis ?: now
        val nextVersion = if (existing == null) 1L else existing.syncVersion.coerceAtLeast(1L) + 1L

        val existingAudit = existing?.let {
            PrescriptionSyncReconciler.parseAuditHistoryJson(it.confirmationAuditHistoryJson)
        }.orEmpty()
        val mergedAudit = PrescriptionSyncReconciler.mergeAuditHistories(existingAudit, newAuditEntries)
        val safeStatus = if (
            existing?.verificationStatus == PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name &&
            verificationStatus == PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW
        ) {
            PrescriptionVerificationStatus.PHARMACIST_CONFIRMED
        } else {
            verificationStatus
        }

        val entity = PrescriptionEntity(
            id = id,
            userId = userId,
            title = title,
            sourceType = sourceType.name,
            originalImagePathsJson = PrescriptionSyncReconciler.encodeStringListJson(originalImagePaths),
            processedImagePathsJson = PrescriptionSyncReconciler.encodeStringListJson(processedImagePaths),
            pageCount = pageCount,
            languageDetected = languageDetected,
            clinicalNotes = clinicalNotes,
            blurDetected = blurDetected,
            verificationStatus = safeStatus.name,
            analysisProvider = analysisProvider,
            medicationsJson = encodeMedicationsJson(medications),
            syncedToCloud = false,
            createdAtMillis = createdAt,
            updatedAtMillis = now,
            syncVersion = nextVersion,
            confirmationAuditHistoryJson = PrescriptionSyncReconciler.encodeAuditHistoryJson(mergedAudit),
        )
        dao.upsertPrescription(entity)

        if (offlineModeEnabled) {
            return Result.success(entity.toDomain())
        }

        val cloudRes = firestoreSync.upsertPrescription(entity, medications)
        if (cloudRes.isSuccess) {
            dao.markPrescriptionSynced(id)
            return Result.success(entity.copy(syncedToCloud = true).toDomain())
        }
        val conflict = cloudRes.exceptionOrNull() as? SyncConflictException
        if (conflict != null) {
            // Reconcile deterministically against latest cloud snapshot without losing audit trail
            runCatching { syncDownFromCloud(userId, offlineModeEnabled = false) }
            val reconciled = dao.getPrescriptionById(id)
            if (reconciled != null) {
                return Result.success(reconciled.toDomain())
            }
        }
        return Result.success(entity.toDomain())
    }

    suspend fun deletePrescription(
        userId: String,
        id: String,
        offlineModeEnabled: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
    ): Result<Unit> {
        val existingRx = dao.getPrescriptionById(id)
        if (existingRx != null && existingRx.userId != userId) {
            return Result.failure(SecurityException("Refusing cross-user prescription deletion."))
        }
        val existingTombstone = dao.getDeletionTombstone(id)
        if (existingTombstone != null && existingTombstone.userId != userId) {
            return Result.failure(SecurityException("Refusing cross-user prescription tombstone modification."))
        }

        val effectiveTombstone = existingTombstone ?: PrescriptionDeletionTombstoneEntity(
            prescriptionId = id,
            userId = userId,
            deletedAtMillis = nowMillis,
            syncStatus = "PENDING",
            syncedAtMillis = null,
            lastError = null,
        ).also { dao.upsertDeletionTombstone(it) }

        dao.deletePrescriptionById(id)

        if (effectiveTombstone.syncStatus == "ACKNOWLEDGED") {
            return Result.success(Unit)
        }
        if (offlineModeEnabled) {
            return Result.success(Unit)
        }

        val cloudRes = firestoreSync.deletePrescriptionWithTombstone(
            prescriptionId = id,
            ownerUserId = userId,
            deletedAtMillis = effectiveTombstone.deletedAtMillis,
        )
        return if (cloudRes.isSuccess) {
            dao.markDeletionTombstoneAcknowledged(id, userId, nowMillis)
            Result.success(Unit)
        } else {
            val err = cloudRes.exceptionOrNull()
            if (err is SecurityException) {
                return Result.failure(err)
            }
            val msg = err?.localizedMessage ?: err?.message ?: "Cloud deletion pending"
            dao.updateDeletionTombstoneError(id, userId, msg)
            Result.success(Unit)
        }
    }

    suspend fun retryPendingPrescriptionDeletions(
        userId: String,
        offlineModeCheck: suspend () -> Boolean = { false },
        nowMillisProvider: () -> Long = { System.currentTimeMillis() },
    ): Result<Int> {
        var syncedCount = 0
        var lastError: Throwable? = null
        val pending = dao.getPendingDeletionTombstones(userId)
        for (tombstone in pending) {
            if (offlineModeCheck()) {
                return Result.success(syncedCount)
            }
            if (tombstone.userId != userId) continue
            val cloudRes = firestoreSync.deletePrescriptionWithTombstone(
                prescriptionId = tombstone.prescriptionId,
                ownerUserId = userId,
                deletedAtMillis = tombstone.deletedAtMillis,
            )
            if (cloudRes.isSuccess) {
                dao.deletePrescriptionById(tombstone.prescriptionId)
                dao.markDeletionTombstoneAcknowledged(
                    prescriptionId = tombstone.prescriptionId,
                    userId = userId,
                    syncedAtMillis = nowMillisProvider(),
                )
                syncedCount++
            } else {
                val err = cloudRes.exceptionOrNull()
                lastError = err
                val msg = err?.localizedMessage ?: err?.message ?: "Cloud deletion failed"
                dao.updateDeletionTombstoneError(tombstone.prescriptionId, userId, msg)
            }
        }
        return if (lastError != null && syncedCount == 0 && pending.isNotEmpty()) {
            Result.failure(lastError)
        } else {
            Result.success(syncedCount)
        }
    }

    suspend fun deleteAllPrescriptions(userId: String) {
        dao.deleteAllUserPrescriptions(userId)
    }

    suspend fun applyRetentionPolicy(userId: String, retentionDays: Int) {
        val cutoff = System.currentTimeMillis() - (retentionDays.toLong() * 86_400_000L)
        dao.deletePrescriptionsOlderThan(userId, cutoff)
    }

    suspend fun cachePrescriptionAnalysis(
        cacheKey: String,
        result: PrescriptionAnalysisResult,
    ) {
        val payload = buildString {
            append("{\"languageDetected\":").append(PureJson.quote(result.languageDetected))
            append(",\"clinicalNotes\":").append(PureJson.quote(result.clinicalNotes))
            append(",\"pageCount\":").append(result.pageCount)
            append(",\"analysisProvider\":").append(PureJson.quote(result.analysisProvider))
            append(",\"medications\":").append(encodeMedicationsJson(result.medications))
            append('}')
        }
        dao.upsertCachedSearch(
            CachedSearchEntity(
                cacheKey = cacheKey,
                queryText = "Prescription Analysis (${result.pageCount} page)",
                payloadJson = payload,
                sourceLabel = result.analysisProvider,
                cachedAtMillis = System.currentTimeMillis(),
            )
        )
    }

    fun checkLocalKnownInteractions(drugNames: List<String>): List<DrugInteractionWarning> {
        val normalized = drugNames.map { it.trim().lowercase() }.distinct()
        val warnings = mutableListOf<DrugInteractionWarning>()

        fun has(vararg terms: String): Boolean =
            normalized.any { name -> terms.any { t -> name.contains(t) } }

        if (has("ciprofloxacin", "ciprobay") && has("tizanidine")) {
            warnings.add(
                DrugInteractionWarning(
                    drugA = "Ciprofloxacin",
                    drugB = "Tizanidine",
                    severity = InteractionSeverity.CONTRAINDICATED,
                    summaryEn = "Strong CYP1A2 inhibition drastically increases tizanidine serum concentration causing severe hypotension and sedation.",
                    summaryAr = "تثبيط CYP1A2 يرفع تركيز تيزانيدين بشكل خطير مما يسبب هبوط ضغط شديد وخمول.",
                    managementEn = "Contraindicated combination. Select an alternative antibiotic or muscle relaxant.",
                    managementAr = "الجمع ممنوع تماماً. يجب اختيار بديل علاجي.",
                    source = "FDA Label Contraindication",
                )
            )
        }
        if (has("omeprazole", "losec") && has("clopidogrel", "plavix")) {
            warnings.add(
                DrugInteractionWarning(
                    drugA = "Omeprazole",
                    drugB = "Clopidogrel",
                    severity = InteractionSeverity.MAJOR,
                    summaryEn = "Omeprazole inhibits CYP2C19 conversion of clopidogrel to its active antiplatelet metabolite.",
                    summaryAr = "أوميبرازول يثبط إنزيم CYP2C19 مما يقلل فعالية كلوبيدوغريل المضادة للصفيحات.",
                    managementEn = "Switch PPI to Pantoprazole if gastric protection is required.",
                    managementAr = "يُوصى بالتحويل إلى بانتوبرازول إذا لزم مثبط مضخة البروتون.",
                    source = "FDA Drug Safety Communication",
                )
            )
        }
        if (has("ibuprofen", "diclofenac", "voltaren", "brufen") && has("lisinopril", "zestril", "enalapril")) {
            warnings.add(
                DrugInteractionWarning(
                    drugA = "NSAID (Ibuprofen/Diclofenac)",
                    drugB = "ACE Inhibitor (Lisinopril)",
                    severity = InteractionSeverity.MAJOR,
                    summaryEn = "NSAIDs attenuate antihypertensive effect and increase risk of acute kidney injury (especially with diuretics).",
                    summaryAr = "مضادات الالتهاب غير الستيرويدية تقلل فعالية خافضات الضغط وتزيد خطر القصور الكلوي الحاد.",
                    managementEn = "Consider Paracetamol for analgesia or monitor renal function and blood pressure closely.",
                    managementAr = "يفضل استخدام الباراسيتامول أو مراقبة وظائف الكلى وضغط الدم بدقة.",
                    source = "FDA / BNF Clinical Guidelines",
                )
            )
        }
        if (has("ibuprofen", "brufen") && has("diclofenac", "voltaren")) {
            warnings.add(
                DrugInteractionWarning(
                    drugA = "Ibuprofen",
                    drugB = "Diclofenac",
                    severity = InteractionSeverity.MAJOR,
                    summaryEn = "Duplicate systemic NSAID therapy increases gastrointestinal bleeding, ulceration, and renal toxicity without added benefit.",
                    summaryAr = "تكرار مضادات الالتهاب غير الستيرويدية يضاعف خطر النزيف الهضمي والتسمم الكلوي دون فائدة إضافية.",
                    managementEn = "Avoid concurrent systemic NSAIDs; retain single agent only.",
                    managementAr = "تجنب الجمع بين مضادين للالتهاب والاكتفاء بدواء واحد فقط.",
                    source = "WHO / Clinical Pharmacology Standard",
                )
            )
        }
        if (has("metronidazole", "flagyl") && has("warfarin")) {
            warnings.add(
                DrugInteractionWarning(
                    drugA = "Metronidazole",
                    drugB = "Warfarin",
                    severity = InteractionSeverity.MAJOR,
                    summaryEn = "Metronidazole inhibits warfarin S-enantiomer metabolism via CYP2C9, elevating INR and bleeding risk.",
                    summaryAr = "ميترونيدازول يثبط استقلاب الوارفارين مما يرفع سيولة الدم (INR) وخطر النزيف.",
                    managementEn = "Monitor INR closely within 2-3 days and adjust warfarin dose.",
                    managementAr = "مراقبة فحص السيولة INR خلال ٢-٣ أيام وتعديل الجرعة عند اللزوم.",
                    source = "DailyMed / Stockley",
                )
            )
        }
        if (has("amlodipine", "norvasc") && has("simvastatin")) {
            warnings.add(
                DrugInteractionWarning(
                    drugA = "Amlodipine",
                    drugB = "Simvastatin",
                    severity = InteractionSeverity.MODERATE,
                    summaryEn = "Amlodipine increases simvastatin exposure via CYP3A4, raising myopathy/rhabdomyolysis risk.",
                    summaryAr = "أملوديبين يرفع تركيز سيمفاستاتين مما يزيد خطر آلام واعتلال العضلات.",
                    managementEn = "Do not exceed Simvastatin 20 mg daily or consider Atorvastatin/Rosuvastatin.",
                    managementAr = "عدم تجاوز ٢٠ ملغ يومياً من سيمفاستاتين أو التحويل إلى أتورفاستاتين.",
                    source = "FDA Statin Safety Label",
                )
            )
        }
        if (has("azithromycin", "ciprofloxacin") && has("ondansetron")) {
            warnings.add(
                DrugInteractionWarning(
                    drugA = "Macrolide / Fluoroquinolone",
                    drugB = "Ondansetron",
                    severity = InteractionSeverity.MODERATE,
                    summaryEn = "Additive QTc interval prolongation risk; caution in bradycardia or electrolyte abnormalities.",
                    summaryAr = "تداخل إضافي لإطالة فترة QT القلبية؛ يلزم الحذر في اضطرابات الشوارد أو بطء القلب.",
                    managementEn = "Check baseline ECG/electrolytes in high-risk cardiac patients.",
                    managementAr = "تقييم تخطيط القلب والشوارد لدى المرضى ذوي الخطورة القلبية.",
                    source = "CredibleMeds / FDA",
                )
            )
        }
        return warnings
    }

    private fun PrescriptionEntity.toDomain(): PrescriptionRecordDomain {
        val orig = PrescriptionSyncReconciler.parseStringListJson(originalImagePathsJson)
        val proc = PrescriptionSyncReconciler.parseStringListJson(processedImagePathsJson)
        val meds = com.example.ai.PrescriptionJsonParser.parseMedicationListJson(medicationsJson)
        val audit = PrescriptionSyncReconciler.parseAuditHistoryJson(confirmationAuditHistoryJson)
        val src = enumValues<CaptureSourceType>().firstOrNull { it.name == sourceType } ?: CaptureSourceType.CAMERA
        val st = enumValues<PrescriptionVerificationStatus>().firstOrNull { it.name == verificationStatus }
            ?: PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW
        return PrescriptionRecordDomain(
            id = id,
            userId = userId,
            title = title,
            sourceType = src,
            originalImagePaths = orig,
            processedImagePaths = proc,
            pageCount = pageCount,
            languageDetected = languageDetected,
            clinicalNotes = clinicalNotes,
            blurDetected = blurDetected,
            verificationStatus = st,
            analysisProvider = analysisProvider,
            medications = meds,
            syncedToCloud = syncedToCloud,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis,
            syncVersion = syncVersion,
            confirmationAuditHistory = audit,
        )
    }

    private fun parseReferencesJson(referencesJson: String): List<DrugReference> =
        (PureJson.parseArray(referencesJson) ?: emptyList<Any?>()).mapNotNull { item ->
            val o = item as? Map<*, *> ?: return@mapNotNull null
            val rawAccess = o["accessType"]?.toString()?.trim().orEmpty()
            val accessType = enumValues<SourceAccessType>().firstOrNull { it.name == rawAccess }
                ?: SourceAccessType.REFERENCE_LINK
            DrugReference(
                title = o["title"]?.toString().orEmpty(),
                organization = o["organization"]?.toString().orEmpty(),
                url = o["url"]?.toString().orEmpty(),
                officialRegulatory = o["officialRegulatory"] as? Boolean ?: true,
                accessType = accessType,
            )
        }

    private fun encodeReferencesJson(references: List<DrugReference>): String = buildString {
        append('[')
        references.forEachIndexed { idx, r ->
            if (idx > 0) append(',')
            append('{')
            append("\"title\":").append(PureJson.quote(r.title)).append(',')
            append("\"organization\":").append(PureJson.quote(r.organization)).append(',')
            append("\"url\":").append(PureJson.quote(r.url)).append(',')
            append("\"officialRegulatory\":").append(r.officialRegulatory).append(',')
            append("\"accessType\":").append(PureJson.quote(r.accessType.name))
            append('}')
        }
        append(']')
    }

    private fun DrugCatalogEntity.toCatalogDomain(): DrugRecord {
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
            references = parseReferencesJson(referencesJson),
            verifiedDate = verifiedDate,
            yemenCatalog = yemenCatalog,
            // Shared catalog must never project legacy or cross-user saved/sync flags
            savedOffline = false,
            imageUrl = imageUrl,
            cloudSyncPending = false,
            lastSyncError = null,
        )
    }

    private fun UserSavedDrugEntity.toDomain(): DrugRecord {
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
            references = parseReferencesJson(referencesJson),
            verifiedDate = verifiedDate,
            yemenCatalog = yemenCatalog,
            savedOffline = savedOffline,
            imageUrl = imageUrl,
            cloudSyncPending = cloudSyncPending,
            lastSyncError = lastSyncError,
        )
    }

    private fun DrugRecord.toEntity(): DrugCatalogEntity {
        return DrugCatalogEntity(
            drugKey = drugKey,
            genericName = genericName,
            genericNameAr = genericNameAr,
            brandNamesCsv = brandNames.joinToString("; "),
            activeIngredient = activeIngredient,
            pharmaceuticalClass = pharmaceuticalClass,
            therapeuticClass = therapeuticClass,
            strengthsCsv = strengths.joinToString("; "),
            dosageFormsCsv = dosageForms.joinToString("; "),
            manufacturersCsv = manufacturers.joinToString("; "),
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
            referencesJson = encodeReferencesJson(references),
            verifiedDate = verifiedDate,
            yemenCatalog = yemenCatalog,
            savedOffline = false,
            imageUrl = imageUrl,
            cloudSyncPending = false,
            lastSyncError = null,
        )
    }

    private fun DrugRecord.toUserSavedEntity(
        userId: String,
        updatedAtMillis: Long,
    ): UserSavedDrugEntity {
        return UserSavedDrugEntity(
            userId = userId,
            drugKey = drugKey,
            genericName = genericName,
            genericNameAr = genericNameAr,
            brandNamesCsv = brandNames.joinToString("; "),
            activeIngredient = activeIngredient,
            pharmaceuticalClass = pharmaceuticalClass,
            therapeuticClass = therapeuticClass,
            strengthsCsv = strengths.joinToString("; "),
            dosageFormsCsv = dosageForms.joinToString("; "),
            manufacturersCsv = manufacturers.joinToString("; "),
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
            referencesJson = encodeReferencesJson(references),
            verifiedDate = verifiedDate,
            yemenCatalog = yemenCatalog,
            savedOffline = savedOffline,
            imageUrl = imageUrl,
            cloudSyncPending = cloudSyncPending,
            lastSyncError = lastSyncError,
            updatedAtMillis = updatedAtMillis,
        )
    }

    companion object {
        fun encodeMedicationsJson(medications: List<ExtractedMedication>): String =
            com.example.ai.PrescriptionJsonParser.encodeMedicationsJson(medications)
    }
}
