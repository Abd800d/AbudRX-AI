package com.example.data.remote

import android.content.Context
import com.example.R
import com.example.ai.PrescriptionJsonParser
import com.example.data.PrescriptionSyncReconciler
import com.example.data.SyncConflictException
import com.example.data.local.PrescriptionEntity
import com.example.data.model.DrugRecord
import com.example.data.model.ExtractedMedication
import com.example.data.model.FirestorePrescriptionDoc
import com.example.data.model.FirestorePrescriptionTombstoneDoc
import com.example.data.model.FirestoreSavedMedicineDoc
import com.example.data.model.FirestoreUserProfileDoc
import com.example.data.model.PrescriptionVerificationStatus
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

interface CloudSyncGateway {
    suspend fun fetchCloudPrescriptions(): List<FirestorePrescriptionDoc>
    suspend fun fetchCloudPrescriptionTombstones(): List<FirestorePrescriptionTombstoneDoc>
    suspend fun fetchCloudSavedMedicines(): List<FirestoreSavedMedicineDoc>
    suspend fun upsertPrescription(
        entity: PrescriptionEntity,
        medications: List<ExtractedMedication>,
    ): Result<Unit>
    suspend fun deletePrescription(prescriptionId: String): Result<Unit>
    suspend fun deletePrescriptionWithTombstone(
        prescriptionId: String,
        ownerUserId: String,
        deletedAtMillis: Long,
    ): Result<Unit>
    suspend fun saveMedicineToCloud(drug: DrugRecord): Result<Unit>
    suspend fun removeSavedMedicineFromCloud(drugKey: String): Result<Unit>
    suspend fun syncUserProfile(
        preferredLanguage: String,
        cloudConsent: Boolean,
        retentionDays: Int,
    ): Result<Unit>
}

class FirestoreSyncRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
) : CloudSyncGateway {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    private fun sanitizeId(raw: String): String {
        val cleaned = raw.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(120)
        return cleaned.ifBlank { "doc_${System.currentTimeMillis()}" }
    }

    fun observeCloudPrescriptions(): Flow<List<FirestorePrescriptionDoc>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/prescriptions"
        emitAll(
            db.collection("users").document(uid).collection("prescriptions")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        FirestorePrescriptionDoc::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeCloudSavedMedicines(): Flow<List<FirestoreSavedMedicineDoc>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/saved_medicines"
        emitAll(
            db.collection("users").document(uid).collection("saved_medicines")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        FirestoreSavedMedicineDoc::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    override suspend fun fetchCloudPrescriptions(): List<FirestorePrescriptionDoc> {
        val uid = requireUserId()
        val path = "users/$uid/prescriptions"
        return try {
            db.collection("users").document(uid).collection("prescriptions")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .get()
                .await()
                .toObjects(
                    FirestorePrescriptionDoc::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            throw e
        }
    }

    override suspend fun fetchCloudPrescriptionTombstones(): List<FirestorePrescriptionTombstoneDoc> {
        val uid = requireUserId()
        val path = "users/$uid/prescription_tombstones"
        return try {
            db.collection("users").document(uid).collection("prescription_tombstones")
                .get()
                .await()
                .toObjects(
                    FirestorePrescriptionTombstoneDoc::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            throw e
        }
    }

    override suspend fun fetchCloudSavedMedicines(): List<FirestoreSavedMedicineDoc> {
        val uid = requireUserId()
        val path = "users/$uid/saved_medicines"
        return try {
            db.collection("users").document(uid).collection("saved_medicines")
                .get()
                .await()
                .toObjects(
                    FirestoreSavedMedicineDoc::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            throw e
        }
    }

    override suspend fun syncUserProfile(
        preferredLanguage: String,
        cloudConsent: Boolean,
        retentionDays: Int,
    ): Result<Unit> {
        var docPath = "users/unauthenticated/profile/settings"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("profile").document("settings")
            docPath = docRef.path
            val existing = docRef.get().await()
            val safeLang = if (preferredLanguage == "ar") "ar" else "en"
            val safeRetention = retentionDays.coerceIn(7, 365).toLong()
            if (existing.exists()) {
                docRef.update(
                    mapOf(
                        "preferredLanguage" to safeLang,
                        "cloudConsent" to cloudConsent,
                        "retentionDays" to safeRetention,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "preferredLanguage" to safeLang,
                        "cloudConsent" to cloudConsent,
                        "retentionDays" to safeRetention,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun fetchUserProfile(): Result<FirestoreUserProfileDoc?> {
        var docPath = "users/unauthenticated/profile/settings"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("profile").document("settings")
            docPath = docRef.path
            val snap = docRef.get().await()
            Result.success(
                snap.toObject(
                    FirestoreUserProfileDoc::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, docPath)
            Result.failure(e)
        }
    }

    override suspend fun upsertPrescription(
        entity: PrescriptionEntity,
        medications: List<ExtractedMedication>,
    ): Result<Unit> {
        val docId = sanitizeId(entity.id)
        var docPath = "users/unauthenticated/prescriptions/$docId"
        return try {
            val uid = requireUserId()
            check(uid == entity.userId) { "Refusing cross-user prescription sync." }
            val tombstoneRef = db.collection("users").document(uid)
                .collection("prescription_tombstones").document(docId)
            val docRef = db.collection("users").document(uid).collection("prescriptions").document(docId)
            docPath = docRef.path

            val tombstoneSnap = tombstoneRef.get().await()
            if (tombstoneSnap.exists()) {
                return Result.failure(
                    IllegalStateException("Prescription $docId has a deletion tombstone and cannot be resurrected.")
                )
            }

            val medMaps = PrescriptionSyncReconciler.medicationsToFirestoreMaps(medications)
            val localAudit = PrescriptionSyncReconciler.parseAuditHistoryJson(entity.confirmationAuditHistoryJson)

            val existing = docRef.get().await()
            val safeSourceType = when (entity.sourceType) {
                "CAMERA", "GALLERY", "PDF" -> entity.sourceType
                else -> "CAMERA"
            }
            val safeVerificationStatus = when (entity.verificationStatus) {
                PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name,
                PrescriptionVerificationStatus.PARTIALLY_CONFIRMED.name,
                PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name,
                -> entity.verificationStatus
                else -> PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name
            }
            if (existing.exists()) {
                val remoteUserId = existing.getString("userId").orEmpty()
                check(remoteUserId.isBlank() || remoteUserId == uid) {
                    "Refusing cross-user prescription overwrite."
                }
                val remoteVersion = (existing.getLong("syncVersion") ?: 1L).coerceAtLeast(1L)
                val remoteClientTs = existing.getLong("clientUpdatedAtMillis")
                    ?: existing.getTimestamp("updatedAt")?.toDate()?.time
                    ?: 0L
                val existingStatus = existing.getString("verificationStatus").orEmpty()

                if (entity.syncVersion < remoteVersion ||
                    (entity.syncVersion == remoteVersion && entity.updatedAtMillis < remoteClientTs)
                ) {
                    return Result.failure(
                        SyncConflictException(
                            localVersion = entity.syncVersion,
                            remoteVersion = remoteVersion,
                            message = "Remote prescription version ($remoteVersion) is newer than local (${entity.syncVersion}).",
                        )
                    )
                }

                @Suppress("UNCHECKED_CAST")
                val remoteAuditMaps = (existing.get("confirmationAuditHistory") as? List<Map<*, *>>).orEmpty()
                val remoteAudit = PrescriptionSyncReconciler.firestoreMapsToAuditEntries(remoteAuditMaps)
                val mergedAudit = PrescriptionSyncReconciler.mergeAuditHistories(localAudit, remoteAudit)
                val mergedAuditMaps = PrescriptionSyncReconciler.auditEntriesToFirestoreMaps(mergedAudit)

                val resolvedStatus = if (
                    existingStatus == PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name &&
                    safeVerificationStatus == PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name
                ) {
                    PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name
                } else {
                    safeVerificationStatus
                }

                docRef.update(
                    mapOf(
                        "title" to entity.title.ifBlank { "Prescription" }.take(200),
                        "clinicalNotes" to entity.clinicalNotes.take(2000),
                        "verificationStatus" to resolvedStatus,
                        "medications" to medMaps,
                        "syncVersion" to maxOf(entity.syncVersion, remoteVersion),
                        "clientUpdatedAtMillis" to entity.updatedAtMillis.coerceAtLeast(0L),
                        "confirmationAuditHistory" to mergedAuditMaps,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            } else {
                val auditMaps = PrescriptionSyncReconciler.auditEntriesToFirestoreMaps(localAudit)
                val payload = mapOf(
                    "userId" to uid,
                    "localId" to entity.id.take(128),
                    "title" to entity.title.ifBlank { "Prescription" }.take(200),
                    "sourceType" to safeSourceType,
                    "pageCount" to entity.pageCount.coerceIn(1, 50).toLong(),
                    "languageDetected" to entity.languageDetected.ifBlank { "en" }.take(40),
                    "clinicalNotes" to entity.clinicalNotes.take(2000),
                    "blurDetected" to entity.blurDetected,
                    "verificationStatus" to safeVerificationStatus,
                    "analysisProvider" to entity.analysisProvider.ifBlank { "gemini-4-hydrogen" }.take(120),
                    "medications" to medMaps,
                    "syncVersion" to entity.syncVersion.coerceAtLeast(1L),
                    "clientUpdatedAtMillis" to entity.updatedAtMillis.coerceAtLeast(0L),
                    "confirmationAuditHistory" to auditMaps,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                docRef.set(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun deletePrescription(prescriptionId: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            deletePrescriptionWithTombstone(prescriptionId, uid, System.currentTimeMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun deletePrescriptionWithTombstone(
        prescriptionId: String,
        ownerUserId: String,
        deletedAtMillis: Long,
    ): Result<Unit> {
        val docId = sanitizeId(prescriptionId)
        var docPath = "users/unauthenticated/prescription_tombstones/$docId"
        return try {
            val uid = requireUserId()
            if (uid != ownerUserId) {
                return Result.failure(SecurityException("Refusing cross-user prescription deletion."))
            }
            val tombstoneRef = db.collection("users").document(uid)
                .collection("prescription_tombstones").document(docId)
            val rxRef = db.collection("users").document(uid)
                .collection("prescriptions").document(docId)

            docPath = rxRef.path
            val rxSnap = rxRef.get().await()
            if (rxSnap.exists()) {
                val rxOwner = rxSnap.getString("userId").orEmpty()
                if (rxOwner.isNotBlank() && rxOwner != uid) {
                    return Result.failure(SecurityException("Refusing cross-user prescription deletion."))
                }
            }

            docPath = tombstoneRef.path
            val existingTomb = tombstoneRef.get().await()
            val safeDeletedAt = maxOf(0L, deletedAtMillis)
            if (existingTomb.exists()) {
                val tombOwner = existingTomb.getString("userId").orEmpty()
                if (tombOwner.isNotBlank() && tombOwner != uid) {
                    return Result.failure(SecurityException("Refusing cross-user tombstone update."))
                }
                val prevTs = existingTomb.getLong("deletedAtMillis") ?: 0L
                tombstoneRef.update(
                    mapOf(
                        "deletedAtMillis" to maxOf(prevTs, safeDeletedAt),
                        "syncStatus" to "ACKNOWLEDGED",
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            } else {
                tombstoneRef.set(
                    mapOf(
                        "userId" to uid,
                        "prescriptionId" to prescriptionId.ifBlank { docId }.take(128),
                        "deletedByUid" to uid,
                        "deletedAtMillis" to safeDeletedAt,
                        "syncStatus" to "ACKNOWLEDGED",
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            }

            if (rxSnap.exists()) {
                docPath = rxRef.path
                rxRef.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun saveMedicineToCloud(drug: DrugRecord): Result<Unit> {
        val docId = sanitizeId(drug.drugKey)
        var docPath = "users/unauthenticated/saved_medicines/$docId"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("saved_medicines").document(docId)
            docPath = docRef.path
            val existing = docRef.get().await()
            val links = drug.references.map { it.url }.take(10)
            if (existing.exists()) {
                docRef.update(
                    mapOf(
                        "brandNames" to drug.brandNames.take(20),
                        "strengths" to drug.strengths.take(20),
                        "dosageForms" to drug.dosageForms.take(20),
                        "manufacturers" to drug.manufacturers.take(20),
                        "indications" to drug.indications.take(4000),
                        "contraindications" to drug.contraindications.take(4000),
                        "adverseEffects" to drug.adverseEffects.take(4000),
                        "drugInteractions" to drug.drugInteractions.take(4000),
                        "precautions" to drug.precautions.take(4000),
                        "storageInfo" to drug.storageInfo.take(1000),
                        "sourceLinks" to links,
                        "verifiedDate" to drug.verifiedDate.ifBlank { "2026-12-04" }.take(64),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "drugKey" to drug.drugKey.take(128),
                        "genericName" to drug.genericName.ifBlank { drug.drugKey }.take(200),
                        "genericNameAr" to drug.genericNameAr.take(200),
                        "brandNames" to drug.brandNames.take(20),
                        "activeIngredient" to drug.activeIngredient.take(400),
                        "pharmaceuticalClass" to drug.pharmaceuticalClass.take(200),
                        "therapeuticClass" to drug.therapeuticClass.take(200),
                        "strengths" to drug.strengths.take(20),
                        "dosageForms" to drug.dosageForms.take(20),
                        "manufacturers" to drug.manufacturers.take(20),
                        "countryOfManufacture" to drug.countryOfManufacture.take(200),
                        "indications" to drug.indications.take(4000),
                        "contraindications" to drug.contraindications.take(4000),
                        "adverseEffects" to drug.adverseEffects.take(4000),
                        "drugInteractions" to drug.drugInteractions.take(4000),
                        "precautions" to drug.precautions.take(4000),
                        "storageInfo" to drug.storageInfo.take(1000),
                        "sourceLinks" to links,
                        "verifiedDate" to drug.verifiedDate.ifBlank { "2026-12-04" }.take(64),
                        "yemenCatalog" to drug.yemenCatalog,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun removeSavedMedicineFromCloud(drugKey: String): Result<Unit> {
        val docId = sanitizeId(drugKey)
        var docPath = "users/unauthenticated/saved_medicines/$docId"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("saved_medicines").document(docId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    companion object {
        fun parseMedicationsFromJson(json: String): List<ExtractedMedication> =
            PrescriptionJsonParser.parseMedicationListJson(json)
    }
}
