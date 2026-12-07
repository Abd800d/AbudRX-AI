package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AbudRxDao {

    // --- Prescriptions ---
    @Query("SELECT * FROM prescriptions WHERE userId = :userId ORDER BY updatedAtMillis DESC")
    fun observePrescriptions(userId: String): Flow<List<PrescriptionEntity>>

    @Query("SELECT * FROM prescriptions WHERE id = :id LIMIT 1")
    suspend fun getPrescriptionById(id: String): PrescriptionEntity?

    @Query("SELECT * FROM prescriptions WHERE userId = :userId AND syncedToCloud = 0")
    suspend fun getPendingSyncPrescriptions(userId: String): List<PrescriptionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPrescription(entity: PrescriptionEntity)

    @Query("UPDATE prescriptions SET syncedToCloud = 1 WHERE id = :id")
    suspend fun markPrescriptionSynced(id: String)

    @Query("DELETE FROM prescriptions WHERE id = :id")
    suspend fun deletePrescriptionById(id: String)

    @Query("DELETE FROM prescriptions WHERE userId = :userId")
    suspend fun deleteAllUserPrescriptions(userId: String)

    @Query("DELETE FROM prescriptions WHERE userId = :userId AND createdAtMillis < :cutoffMillis")
    suspend fun deletePrescriptionsOlderThan(userId: String, cutoffMillis: Long)

    // --- Drug Catalog & Relational Commercial Products ---
    @Query("SELECT * FROM drug_catalog ORDER BY genericName ASC")
    fun observeAllDrugs(): Flow<List<DrugCatalogEntity>>

    @Query("SELECT * FROM drug_catalog WHERE savedOffline = 1 ORDER BY genericName ASC")
    fun observeSavedDrugs(): Flow<List<DrugCatalogEntity>>

    @Query("SELECT * FROM drug_catalog WHERE yemenCatalog = 1 ORDER BY genericName ASC")
    fun observeYemenDrugs(): Flow<List<DrugCatalogEntity>>

    @Query(
        """
        SELECT * FROM drug_catalog
        WHERE genericName LIKE '%' || :query || '%'
           OR genericNameAr LIKE '%' || :query || '%'
           OR brandNamesCsv LIKE '%' || :query || '%'
           OR activeIngredient LIKE '%' || :query || '%'
           OR manufacturersCsv LIKE '%' || :query || '%'
           OR strengthsCsv LIKE '%' || :query || '%'
           OR dosageFormsCsv LIKE '%' || :query || '%'
           OR countryOfManufacture LIKE '%' || :query || '%'
           OR pharmaceuticalClass LIKE '%' || :query || '%'
           OR therapeuticClass LIKE '%' || :query || '%'
        ORDER BY genericName ASC
        """
    )
    suspend fun searchDrugsLocal(query: String): List<DrugCatalogEntity>

    @Query("SELECT * FROM drug_catalog WHERE drugKey = :drugKey LIMIT 1")
    suspend fun getDrugByKey(drugKey: String): DrugCatalogEntity?

    @Query("SELECT drugKey FROM drug_catalog")
    suspend fun getAllDrugKeys(): List<String>

    @Query("SELECT COUNT(*) FROM drug_catalog")
    suspend fun countDrugs(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDrugs(drugs: List<DrugCatalogEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDrug(drug: DrugCatalogEntity)

    @Query("UPDATE drug_catalog SET savedOffline = :saved WHERE drugKey = :drugKey")
    suspend fun setDrugSavedOffline(drugKey: String, saved: Boolean)

    @Query("SELECT * FROM drug_catalog WHERE cloudSyncPending = 1")
    suspend fun getPendingSyncDrugs(): List<DrugCatalogEntity>

    @Query("UPDATE drug_catalog SET cloudSyncPending = :pending, lastSyncError = :error WHERE drugKey = :drugKey")
    suspend fun updateDrugSyncState(drugKey: String, pending: Boolean, error: String?)

    @Query("SELECT * FROM commercial_products ORDER BY brandName ASC")
    fun observeAllCommercialProducts(): Flow<List<CommercialProductEntity>>

    @Query("SELECT * FROM commercial_products ORDER BY brandName ASC")
    suspend fun getAllCommercialProducts(): List<CommercialProductEntity>

    @Query("SELECT productId FROM commercial_products")
    suspend fun getAllProductIds(): List<String>

    @Query("SELECT * FROM commercial_products WHERE drugKey = :drugKey ORDER BY brandName ASC")
    suspend fun getCommercialProductsForDrug(drugKey: String): List<CommercialProductEntity>

    @Query(
        """
        SELECT * FROM commercial_products
        WHERE brandName LIKE '%' || :query || '%'
           OR brandNameAr LIKE '%' || :query || '%'
           OR manufacturer LIKE '%' || :query || '%'
           OR strength LIKE '%' || :query || '%'
           OR dosageForm LIKE '%' || :query || '%'
           OR route LIKE '%' || :query || '%'
           OR country LIKE '%' || :query || '%'
           OR verifiedSource LIKE '%' || :query || '%'
        ORDER BY brandName ASC
        """
    )
    suspend fun searchCommercialProducts(query: String): List<CommercialProductEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCommercialProducts(products: List<CommercialProductEntity>)

    // --- Cached Online Searches / AI Cache ---
    @Query("SELECT * FROM cached_searches WHERE cacheKey = :key LIMIT 1")
    suspend fun getCachedSearch(key: String): CachedSearchEntity?

    @Query("SELECT * FROM cached_searches ORDER BY cachedAtMillis DESC")
    fun observeCachedSearches(): Flow<List<CachedSearchEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCachedSearch(entity: CachedSearchEntity)

    // --- Prescription Deletion Tombstones ---
    @Query("SELECT * FROM prescription_deletion_tombstones WHERE prescriptionId = :prescriptionId LIMIT 1")
    suspend fun getDeletionTombstone(prescriptionId: String): PrescriptionDeletionTombstoneEntity?

    @Query("SELECT * FROM prescription_deletion_tombstones WHERE userId = :userId")
    suspend fun getAllDeletionTombstonesForUser(userId: String): List<PrescriptionDeletionTombstoneEntity>

    @Query("SELECT * FROM prescription_deletion_tombstones WHERE userId = :userId AND syncStatus != 'ACKNOWLEDGED'")
    suspend fun getPendingDeletionTombstones(userId: String): List<PrescriptionDeletionTombstoneEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDeletionTombstone(tombstone: PrescriptionDeletionTombstoneEntity)

    @Query("UPDATE prescription_deletion_tombstones SET syncStatus = 'ACKNOWLEDGED', syncedAtMillis = :syncedAtMillis, lastError = NULL WHERE prescriptionId = :prescriptionId AND userId = :userId")
    suspend fun markDeletionTombstoneAcknowledged(prescriptionId: String, userId: String, syncedAtMillis: Long)

    @Query("UPDATE prescription_deletion_tombstones SET lastError = :error WHERE prescriptionId = :prescriptionId AND userId = :userId")
    suspend fun updateDeletionTombstoneError(prescriptionId: String, userId: String, error: String?)

    // --- User-Scoped Saved Drugs (Account Isolated) ---
    @Query("SELECT * FROM user_saved_drugs WHERE userId = :userId ORDER BY genericName ASC")
    fun observeAllUserDrugStates(userId: String): Flow<List<UserSavedDrugEntity>>

    @Query("SELECT * FROM user_saved_drugs WHERE userId = :userId AND savedOffline = 1 ORDER BY genericName ASC")
    fun observeUserSavedDrugs(userId: String): Flow<List<UserSavedDrugEntity>>

    @Query("SELECT * FROM user_saved_drugs WHERE userId = :userId AND drugKey = :drugKey LIMIT 1")
    suspend fun getUserSavedDrug(userId: String, drugKey: String): UserSavedDrugEntity?

    @Query("SELECT * FROM user_saved_drugs WHERE userId = :userId")
    suspend fun getAllUserSavedDrugStates(userId: String): List<UserSavedDrugEntity>

    @Query("SELECT * FROM user_saved_drugs WHERE userId = :userId AND cloudSyncPending = 1")
    suspend fun getPendingSyncUserSavedDrugs(userId: String): List<UserSavedDrugEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUserSavedDrug(entity: UserSavedDrugEntity)

    @Query("UPDATE user_saved_drugs SET cloudSyncPending = :pending, lastSyncError = :error WHERE userId = :userId AND drugKey = :drugKey")
    suspend fun updateUserSavedDrugSyncState(userId: String, drugKey: String, pending: Boolean, error: String?)

    // --- Legacy Unowned Quarantine ---
    @Query("SELECT * FROM legacy_unowned_saved_drugs")
    suspend fun getLegacyUnownedSavedDrugs(): List<LegacyUnownedSavedDrugEntity>
}
