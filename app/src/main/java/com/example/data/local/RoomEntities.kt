package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "prescriptions")
data class PrescriptionEntity(
    @PrimaryKey val id: String,
    val userId: String,
    val title: String,
    val sourceType: String,
    val originalImagePathsJson: String,
    val processedImagePathsJson: String,
    val pageCount: Int,
    val languageDetected: String,
    val clinicalNotes: String,
    val blurDetected: Boolean,
    val verificationStatus: String,
    val analysisProvider: String,
    val medicationsJson: String,
    val syncedToCloud: Boolean,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val syncVersion: Long = 1L,
    val confirmationAuditHistoryJson: String = "[]",
)

@Entity(
    tableName = "drug_catalog",
    indices = [
        Index(value = ["genericName"]),
        Index(value = ["genericNameAr"]),
        Index(value = ["pharmaceuticalClass"]),
    ]
)
data class DrugCatalogEntity(
    @PrimaryKey val drugKey: String,
    val genericName: String,
    val genericNameAr: String,
    val brandNamesCsv: String,
    val activeIngredient: String,
    val pharmaceuticalClass: String,
    val therapeuticClass: String,
    val strengthsCsv: String,
    val dosageFormsCsv: String,
    val manufacturersCsv: String,
    val countryOfManufacture: String,
    val indications: String,
    val indicationsAr: String,
    val contraindications: String,
    val contraindicationsAr: String,
    val adverseEffects: String,
    val adverseEffectsAr: String,
    val drugInteractions: String,
    val drugInteractionsAr: String,
    val precautions: String,
    val precautionsAr: String,
    val storageInfo: String,
    val storageInfoAr: String,
    val referencesJson: String,
    val verifiedDate: String,
    val yemenCatalog: Boolean,
    val savedOffline: Boolean,
    val imageUrl: String?,
    val cloudSyncPending: Boolean = false,
    val lastSyncError: String? = null,
)

@Entity(
    tableName = "commercial_products",
    foreignKeys = [
        ForeignKey(
            entity = DrugCatalogEntity::class,
            parentColumns = ["drugKey"],
            childColumns = ["drugKey"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["drugKey"])]
)
data class CommercialProductEntity(
    @PrimaryKey val productId: String,
    val drugKey: String,
    val brandName: String,
    val brandNameAr: String,
    val strength: String,
    val dosageForm: String,
    val route: String,
    val manufacturer: String,
    val country: String,
    val yemenRegistered: Boolean,
    val verifiedSource: String,
)

@Entity(tableName = "cached_searches")
data class CachedSearchEntity(
    @PrimaryKey val cacheKey: String,
    val queryText: String,
    val payloadJson: String,
    val sourceLabel: String,
    val cachedAtMillis: Long,
)

@Entity(
    tableName = "prescription_deletion_tombstones",
    indices = [
        Index(value = ["userId"]),
        Index(value = ["syncStatus"]),
    ]
)
data class PrescriptionDeletionTombstoneEntity(
    @PrimaryKey val prescriptionId: String,
    val userId: String,
    val deletedAtMillis: Long,
    val syncStatus: String,
    val syncedAtMillis: Long? = null,
    val lastError: String? = null,
)

@Entity(
    tableName = "user_saved_drugs",
    primaryKeys = ["userId", "drugKey"],
    indices = [
        Index(value = ["userId"]),
        Index(value = ["drugKey"]),
    ]
)
data class UserSavedDrugEntity(
    val userId: String,
    val drugKey: String,
    val genericName: String,
    val genericNameAr: String,
    val brandNamesCsv: String,
    val activeIngredient: String,
    val pharmaceuticalClass: String,
    val therapeuticClass: String,
    val strengthsCsv: String,
    val dosageFormsCsv: String,
    val manufacturersCsv: String,
    val countryOfManufacture: String,
    val indications: String,
    val indicationsAr: String,
    val contraindications: String,
    val contraindicationsAr: String,
    val adverseEffects: String,
    val adverseEffectsAr: String,
    val drugInteractions: String,
    val drugInteractionsAr: String,
    val precautions: String,
    val precautionsAr: String,
    val storageInfo: String,
    val storageInfoAr: String,
    val referencesJson: String,
    val verifiedDate: String,
    val yemenCatalog: Boolean,
    val savedOffline: Boolean,
    val imageUrl: String?,
    val cloudSyncPending: Boolean = false,
    val lastSyncError: String? = null,
    val updatedAtMillis: Long = 0L,
)

@Entity(tableName = "legacy_unowned_saved_drugs")
data class LegacyUnownedSavedDrugEntity(
    @PrimaryKey val drugKey: String,
    val genericName: String,
    val wasSavedOffline: Boolean,
    val wasCloudSyncPending: Boolean,
    val lastSyncError: String?,
    val quarantinedAtMillis: Long,
)
