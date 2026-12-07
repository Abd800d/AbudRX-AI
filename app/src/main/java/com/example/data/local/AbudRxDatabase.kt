package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        PrescriptionEntity::class,
        DrugCatalogEntity::class,
        CommercialProductEntity::class,
        CachedSearchEntity::class,
        PrescriptionDeletionTombstoneEntity::class,
        UserSavedDrugEntity::class,
        LegacyUnownedSavedDrugEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class AbudRxDatabase : RoomDatabase() {
    abstract fun abudRxDao(): AbudRxDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE prescriptions ADD COLUMN syncVersion INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE prescriptions ADD COLUMN confirmationAuditHistoryJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE drug_catalog ADD COLUMN cloudSyncPending INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE drug_catalog ADD COLUMN lastSyncError TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `prescription_deletion_tombstones` (
                        `prescriptionId` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `deletedAtMillis` INTEGER NOT NULL,
                        `syncStatus` TEXT NOT NULL,
                        `syncedAtMillis` INTEGER,
                        `lastError` TEXT,
                        PRIMARY KEY(`prescriptionId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_prescription_deletion_tombstones_userId` ON `prescription_deletion_tombstones` (`userId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_prescription_deletion_tombstones_syncStatus` ON `prescription_deletion_tombstones` (`syncStatus`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_saved_drugs` (
                        `userId` TEXT NOT NULL,
                        `drugKey` TEXT NOT NULL,
                        `genericName` TEXT NOT NULL,
                        `genericNameAr` TEXT NOT NULL,
                        `brandNamesCsv` TEXT NOT NULL,
                        `activeIngredient` TEXT NOT NULL,
                        `pharmaceuticalClass` TEXT NOT NULL,
                        `therapeuticClass` TEXT NOT NULL,
                        `strengthsCsv` TEXT NOT NULL,
                        `dosageFormsCsv` TEXT NOT NULL,
                        `manufacturersCsv` TEXT NOT NULL,
                        `countryOfManufacture` TEXT NOT NULL,
                        `indications` TEXT NOT NULL,
                        `indicationsAr` TEXT NOT NULL,
                        `contraindications` TEXT NOT NULL,
                        `contraindicationsAr` TEXT NOT NULL,
                        `adverseEffects` TEXT NOT NULL,
                        `adverseEffectsAr` TEXT NOT NULL,
                        `drugInteractions` TEXT NOT NULL,
                        `drugInteractionsAr` TEXT NOT NULL,
                        `precautions` TEXT NOT NULL,
                        `precautionsAr` TEXT NOT NULL,
                        `storageInfo` TEXT NOT NULL,
                        `storageInfoAr` TEXT NOT NULL,
                        `referencesJson` TEXT NOT NULL,
                        `verifiedDate` TEXT NOT NULL,
                        `yemenCatalog` INTEGER NOT NULL,
                        `savedOffline` INTEGER NOT NULL,
                        `imageUrl` TEXT,
                        `cloudSyncPending` INTEGER NOT NULL,
                        `lastSyncError` TEXT,
                        `updatedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`userId`, `drugKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_saved_drugs_userId` ON `user_saved_drugs` (`userId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_saved_drugs_drugKey` ON `user_saved_drugs` (`drugKey`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `legacy_unowned_saved_drugs` (
                        `drugKey` TEXT NOT NULL,
                        `genericName` TEXT NOT NULL,
                        `wasSavedOffline` INTEGER NOT NULL,
                        `wasCloudSyncPending` INTEGER NOT NULL,
                        `lastSyncError` TEXT,
                        `quarantinedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`drugKey`)
                    )
                    """.trimIndent()
                )

                // Safely quarantine legacy unowned saved/pending states from shared drug_catalog without
                // assigning them to any user account, while preserving all global drug_catalog rows intact.
                db.execSQL(
                    """
                    INSERT OR REPLACE INTO `legacy_unowned_saved_drugs`
                        (`drugKey`, `genericName`, `wasSavedOffline`, `wasCloudSyncPending`, `lastSyncError`, `quarantinedAtMillis`)
                    SELECT `drugKey`, `genericName`, `savedOffline`, `cloudSyncPending`, `lastSyncError`,
                           CAST(strftime('%s','now') AS INTEGER) * 1000
                    FROM `drug_catalog`
                    WHERE `savedOffline` = 1 OR `cloudSyncPending` = 1
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE `drug_catalog`
                    SET `savedOffline` = 0, `cloudSyncPending` = 0, `lastSyncError` = NULL
                    WHERE `savedOffline` != 0 OR `cloudSyncPending` != 0 OR `lastSyncError` IS NOT NULL
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var INSTANCE: AbudRxDatabase? = null

        fun getInstance(context: Context): AbudRxDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AbudRxDatabase::class.java,
                    "abudrx_pharmaceutical.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
