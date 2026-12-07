package com.example.data

import com.example.ai.PrescriptionJsonParser
import com.example.core.PureJson
import com.example.data.local.PrescriptionDeletionTombstoneEntity
import com.example.data.local.PrescriptionEntity
import com.example.data.model.CaptureSourceType
import com.example.data.model.DrugRecord
import com.example.data.model.ExtractedMedication
import com.example.data.model.FirestorePrescriptionDoc
import com.example.data.model.MedicationVerificationStatus
import com.example.data.model.PrescriptionAuditEntry
import com.example.data.model.PrescriptionVerificationStatus

class SyncConflictException(
    val localVersion: Long,
    val remoteVersion: Long,
    message: String,
) : IllegalStateException(message)

sealed interface CloudReconcileDecision {
    data object KeepLocal : CloudReconcileDecision
    data class UpsertMerged(
        val entity: PrescriptionEntity,
        val hadConflict: Boolean,
    ) : CloudReconcileDecision
}

/**
 * Pure-Kotlin deterministic prescription sync reconciliation & audit history codec.
 * Shared across Firestore sync, local Room reconciliation, and JVM regression tests.
 */
object PrescriptionSyncReconciler {

    private const val MAX_AUDIT_ENTRIES = 50

    /**
     * Combines the shared global drug catalog (which must never expose per-user flags)
     * with user-scoped saved drug states from `user_saved_drugs`.
     */
    fun mergeCatalogWithUserSavedStates(
        catalog: List<DrugRecord>,
        userStates: List<DrugRecord>,
    ): List<DrugRecord> {
        val stateByKey = userStates.associateBy { it.drugKey }
        val seenKeys = HashSet<String>(catalog.size + userStates.size)
        val merged = ArrayList<DrugRecord>(catalog.size + userStates.size)
        catalog.forEach { base ->
            seenKeys.add(base.drugKey)
            val userState = stateByKey[base.drugKey]
            merged.add(
                base.copy(
                    savedOffline = userState?.savedOffline ?: false,
                    cloudSyncPending = userState?.cloudSyncPending ?: false,
                    lastSyncError = userState?.lastSyncError,
                )
            )
        }
        userStates.forEach { extra ->
            if (extra.savedOffline && seenKeys.add(extra.drugKey)) {
                merged.add(extra)
            }
        }
        return merged.sortedBy { it.genericName.lowercase() }
    }

    fun encodeStringListJson(items: List<String>): String {
        val sb = StringBuilder("[")
        items.forEachIndexed { index, value ->
            if (index > 0) sb.append(',')
            sb.append(PureJson.quote(value))
        }
        sb.append(']')
        return sb.toString()
    }

    fun parseStringListJson(rawJson: String): List<String> {
        val parsed = PureJson.parseArray(rawJson) ?: return emptyList()
        return parsed.mapNotNull { PureJson.cleanNullableString(it) }
    }

    fun encodeAuditHistoryJson(entries: List<PrescriptionAuditEntry>): String {
        val bounded = entries.takeLast(MAX_AUDIT_ENTRIES)
        val sb = StringBuilder("[")
        bounded.forEachIndexed { index, entry ->
            if (index > 0) sb.append(',')
            sb.append('{')
            sb.append("\"timestampMillis\":").append(entry.timestampMillis).append(',')
            sb.append("\"actorUid\":").append(PureJson.quote(entry.actorUid)).append(',')
            sb.append("\"action\":").append(PureJson.quote(entry.action)).append(',')
            sb.append("\"medicationId\":").append(PureJson.quote(entry.medicationId)).append(',')
            sb.append("\"previousGenericName\":").append(PureJson.stringOrNull(entry.previousGenericName)).append(',')
            sb.append("\"newGenericName\":").append(PureJson.stringOrNull(entry.newGenericName)).append(',')
            sb.append("\"previousStrength\":").append(PureJson.stringOrNull(entry.previousStrength)).append(',')
            sb.append("\"newStrength\":").append(PureJson.stringOrNull(entry.newStrength)).append(',')
            sb.append("\"previousDosageForm\":").append(PureJson.stringOrNull(entry.previousDosageForm)).append(',')
            sb.append("\"newDosageForm\":").append(PureJson.stringOrNull(entry.newDosageForm)).append(',')
            sb.append("\"previousStatus\":").append(PureJson.quote(entry.previousStatus)).append(',')
            sb.append("\"newStatus\":").append(PureJson.quote(entry.newStatus)).append(',')
            sb.append("\"notes\":").append(PureJson.quote(entry.notes))
            sb.append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    fun parseAuditHistoryJson(rawJson: String): List<PrescriptionAuditEntry> {
        val arr = PureJson.parseArray(rawJson) ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            mapToAuditEntry(obj)
        }
    }

    fun auditEntriesToFirestoreMaps(entries: List<PrescriptionAuditEntry>): List<Map<String, Any>> {
        return entries.takeLast(MAX_AUDIT_ENTRIES).map { e ->
            buildMap {
                put("timestampMillis", e.timestampMillis)
                put("actorUid", e.actorUid.take(128))
                put("action", e.action.take(64))
                put("medicationId", e.medicationId.take(128))
                e.previousGenericName?.let { put("previousGenericName", it.take(200)) }
                e.newGenericName?.let { put("newGenericName", it.take(200)) }
                e.previousStrength?.let { put("previousStrength", it.take(120)) }
                e.newStrength?.let { put("newStrength", it.take(120)) }
                e.previousDosageForm?.let { put("previousDosageForm", it.take(120)) }
                e.newDosageForm?.let { put("newDosageForm", it.take(120)) }
                put("previousStatus", e.previousStatus.take(64))
                put("newStatus", e.newStatus.take(64))
                if (e.notes.isNotBlank()) put("notes", e.notes.take(500))
            }
        }
    }

    fun firestoreMapsToAuditEntries(maps: List<Map<*, *>>): List<PrescriptionAuditEntry> {
        return maps.mapNotNull { mapToAuditEntry(it) }
    }

    private fun mapToAuditEntry(map: Map<*, *>): PrescriptionAuditEntry? {
        val action = PureJson.cleanNullableString(map["action"]) ?: return null
        val actorUid = PureJson.cleanNullableString(map["actorUid"]).orEmpty()
        val ts = (map["timestampMillis"] as? Number)?.toLong() ?: 0L
        return PrescriptionAuditEntry(
            timestampMillis = ts,
            actorUid = actorUid,
            action = action,
            medicationId = PureJson.cleanNullableString(map["medicationId"]).orEmpty(),
            previousGenericName = PureJson.cleanNullableString(map["previousGenericName"]),
            newGenericName = PureJson.cleanNullableString(map["newGenericName"]),
            previousStrength = PureJson.cleanNullableString(map["previousStrength"]),
            newStrength = PureJson.cleanNullableString(map["newStrength"]),
            previousDosageForm = PureJson.cleanNullableString(map["previousDosageForm"]),
            newDosageForm = PureJson.cleanNullableString(map["newDosageForm"]),
            previousStatus = PureJson.cleanNullableString(map["previousStatus"]).orEmpty(),
            newStatus = PureJson.cleanNullableString(map["newStatus"]).orEmpty(),
            notes = PureJson.cleanNullableString(map["notes"]).orEmpty(),
        )
    }

    fun mergeAuditHistories(
        local: List<PrescriptionAuditEntry>,
        remote: List<PrescriptionAuditEntry>,
    ): List<PrescriptionAuditEntry> {
        val combined = LinkedHashMap<String, PrescriptionAuditEntry>()
        (local + remote).sortedBy { it.timestampMillis }.forEach { entry ->
            val key = "${entry.timestampMillis}|${entry.actorUid}|${entry.action}|${entry.medicationId}|${entry.newGenericName.orEmpty()}|${entry.newStrength.orEmpty()}"
            combined[key] = entry
        }
        return combined.values.toList().takeLast(MAX_AUDIT_ENTRIES)
    }

    fun medicationsToFirestoreMaps(medications: List<ExtractedMedication>): List<Map<String, Any>> {
        return medications.take(25).map { med ->
            mapOf(
                "id" to med.id,
                "originalHandwrittenText" to med.originalHandwrittenText.orEmpty(),
                "mostLikelyInterpretation" to med.mostLikelyInterpretation.orEmpty(),
                "alternativeInterpretations" to med.alternativeInterpretations.take(5),
                "genericName" to med.genericName.orEmpty(),
                "commercialName" to med.commercialName.orEmpty(),
                "activeIngredient" to med.activeIngredient.orEmpty(),
                "strength" to med.strength.orEmpty(),
                "dosageForm" to med.dosageForm.orEmpty(),
                "routeOfAdministration" to med.routeOfAdministration.orEmpty(),
                "writtenDosageInstructions" to med.writtenDosageInstructions.orEmpty(),
                "frequency" to med.frequency.orEmpty(),
                "duration" to med.duration.orEmpty(),
                "confidenceScore" to med.confidenceScore,
                "verificationStatus" to med.verificationStatus.name,
            )
        }
    }

    fun medicationsFromFirestoreMaps(maps: List<Map<String, Any>>): List<ExtractedMedication> {
        return maps.mapIndexed { idx, map ->
            val alts = (map["alternativeInterpretations"] as? List<*>)
                ?.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() && s != "null" } }
                ?: emptyList()
            val st = enumValues<MedicationVerificationStatus>()
                .firstOrNull { it.name == map["verificationStatus"]?.toString() }
                ?: MedicationVerificationStatus.UNCERTAIN_NEEDS_REVIEW
            fun optStr(k: String): String? =
                map[k]?.toString()?.takeIf { it.isNotBlank() && it != "null" }
            ExtractedMedication(
                id = map["id"]?.toString()?.ifBlank { "med_$idx" } ?: "med_$idx",
                originalHandwrittenText = optStr("originalHandwrittenText"),
                mostLikelyInterpretation = optStr("mostLikelyInterpretation"),
                alternativeInterpretations = alts,
                genericName = optStr("genericName"),
                commercialName = optStr("commercialName"),
                activeIngredient = optStr("activeIngredient"),
                strength = optStr("strength"),
                dosageForm = optStr("dosageForm"),
                routeOfAdministration = optStr("routeOfAdministration"),
                writtenDosageInstructions = optStr("writtenDosageInstructions"),
                frequency = optStr("frequency"),
                duration = optStr("duration"),
                confidenceScore = (map["confidenceScore"] as? Number)?.toDouble()?.coerceIn(0.0, 1.0) ?: 0.5,
                verificationStatus = st,
            )
        }
    }

    fun buildConfirmationAuditEntry(
        actorUid: String,
        previousMed: ExtractedMedication?,
        updatedMed: ExtractedMedication,
        targetStatus: MedicationVerificationStatus,
        notes: String,
        timestampMillis: Long = System.currentTimeMillis(),
    ): PrescriptionAuditEntry {
        val isConfirmedEdit = previousMed?.verificationStatus == MedicationVerificationStatus.PHARMACIST_CONFIRMED &&
            targetStatus == MedicationVerificationStatus.PHARMACIST_CONFIRMED
        val action = when {
            targetStatus == MedicationVerificationStatus.UNREADABLE -> "MARKED_UNREADABLE"
            isConfirmedEdit -> "EDITED_CONFIRMED"
            else -> "PHARMACIST_CONFIRMED"
        }
        return PrescriptionAuditEntry(
            timestampMillis = timestampMillis,
            actorUid = actorUid,
            action = action,
            medicationId = updatedMed.id,
            previousGenericName = previousMed?.genericName,
            newGenericName = updatedMed.genericName,
            previousStrength = previousMed?.strength,
            newStrength = updatedMed.strength,
            previousDosageForm = previousMed?.dosageForm,
            newDosageForm = updatedMed.dosageForm,
            previousStatus = previousMed?.verificationStatus?.name.orEmpty(),
            newStatus = targetStatus.name,
            notes = notes.take(500),
        )
    }

    /**
     * Deterministic cloud-to-local reconciliation protecting:
     * - User ownership isolation (rejects mismatched userId).
     * - Newer un-synced local edits.
     * - Append-only pharmacist confirmation audit history.
     * - Local device image file paths and original createdAtMillis.
     * - Never downgrading PHARMACIST_CONFIRMED -> NEEDS_PHARMACIST_REVIEW from a stale remote doc.
     */
    fun reconcileCloudToLocal(
        userId: String,
        local: PrescriptionEntity?,
        remote: FirestorePrescriptionDoc,
        fallbackNowMillis: Long = System.currentTimeMillis(),
        deletionTombstone: PrescriptionDeletionTombstoneEntity? = null,
    ): CloudReconcileDecision {
        val targetId = remote.localId.ifBlank { remote.id }
        if (targetId.isBlank()) return CloudReconcileDecision.KeepLocal
        if (deletionTombstone != null &&
            deletionTombstone.prescriptionId == targetId &&
            deletionTombstone.userId == userId
        ) {
            return CloudReconcileDecision.KeepLocal
        }
        if (remote.userId.isNotBlank() && remote.userId != userId) {
            return CloudReconcileDecision.KeepLocal
        }
        if (local != null && local.userId != userId) {
            return CloudReconcileDecision.KeepLocal
        }

        val remoteMeds = medicationsFromFirestoreMaps(remote.medications)
        val remoteAudit = firestoreMapsToAuditEntries(remote.confirmationAuditHistory)
        val remoteVersion = remote.syncVersion.coerceAtLeast(1L)
        val remoteTs = when {
            remote.clientUpdatedAtMillis > 0L -> remote.clientUpdatedAtMillis
            remote.updatedAt != null -> remote.updatedAt.toDate().time
            remote.createdAt != null -> remote.createdAt.toDate().time
            else -> 0L
        }
        val remoteCreatedTs = remote.createdAt?.toDate()?.time
            ?: remoteTs.takeIf { it > 0L }
            ?: fallbackNowMillis
        val normalizedSourceType = when (remote.sourceType) {
            CaptureSourceType.CAMERA.name, CaptureSourceType.GALLERY.name, CaptureSourceType.PDF.name -> remote.sourceType
            else -> CaptureSourceType.CAMERA.name
        }
        val normalizedRemoteStatus = when (remote.verificationStatus) {
            PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name,
            PrescriptionVerificationStatus.PARTIALLY_CONFIRMED.name,
            PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name,
            -> remote.verificationStatus
            else -> PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name
        }

        if (local == null) {
            return CloudReconcileDecision.UpsertMerged(
                entity = PrescriptionEntity(
                    id = targetId,
                    userId = userId,
                    title = remote.title.ifBlank { "Prescription" },
                    sourceType = normalizedSourceType,
                    originalImagePathsJson = "[]",
                    processedImagePathsJson = "[]",
                    pageCount = remote.pageCount.toInt().coerceAtLeast(1),
                    languageDetected = remote.languageDetected.ifBlank { "en" },
                    clinicalNotes = remote.clinicalNotes,
                    blurDetected = remote.blurDetected,
                    verificationStatus = normalizedRemoteStatus,
                    analysisProvider = remote.analysisProvider,
                    medicationsJson = PrescriptionJsonParser.encodeMedicationsJson(remoteMeds),
                    syncedToCloud = true,
                    createdAtMillis = remoteCreatedTs,
                    updatedAtMillis = remoteTs.takeIf { it > 0L } ?: fallbackNowMillis,
                    syncVersion = remoteVersion,
                    confirmationAuditHistoryJson = encodeAuditHistoryJson(remoteAudit),
                ),
                hadConflict = false,
            )
        }

        val localAudit = parseAuditHistoryJson(local.confirmationAuditHistoryJson)
        val mergedAudit = mergeAuditHistories(localAudit, remoteAudit)
        val mergedAuditJson = encodeAuditHistoryJson(mergedAudit)

        val remoteStrictlyNewer = when {
            remoteVersion > local.syncVersion -> true
            remoteVersion < local.syncVersion -> false
            else -> remoteTs > local.updatedAtMillis
        }

        // Preserve un-synced local edits whenever local version >= remoteVersion (unless remote has strictly higher version/timestamp)
        if (!local.syncedToCloud && !remoteStrictlyNewer) {
            val localStatus = if (local.verificationStatus == PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name &&
                normalizedRemoteStatus == PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name
            ) {
                PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name
            } else {
                local.verificationStatus
            }
            if (mergedAuditJson == local.confirmationAuditHistoryJson && localStatus == local.verificationStatus) {
                return CloudReconcileDecision.KeepLocal
            }
            return CloudReconcileDecision.UpsertMerged(
                entity = local.copy(
                    verificationStatus = localStatus,
                    confirmationAuditHistoryJson = mergedAuditJson,
                    syncedToCloud = false,
                ),
                hadConflict = true,
            )
        }

        if (!remoteStrictlyNewer) {
            // Remote is stale or same version/timestamp as synced local state
            return if (mergedAudit.size > localAudit.size) {
                CloudReconcileDecision.UpsertMerged(
                    entity = local.copy(
                        confirmationAuditHistoryJson = mergedAuditJson,
                        syncedToCloud = false,
                    ),
                    hadConflict = false,
                )
            } else {
                CloudReconcileDecision.KeepLocal
            }
        }

        // Remote is strictly newer (either local is synced, or remote has higher version/newer concurrent edit)
        val safeStatus = if (
            local.verificationStatus == PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name &&
            normalizedRemoteStatus == PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name
        ) {
            PrescriptionVerificationStatus.PHARMACIST_CONFIRMED.name
        } else {
            normalizedRemoteStatus
        }

        val hadLocalUnsyncedConflict = !local.syncedToCloud
        val hasExtraLocalAudit = mergedAudit.size > remoteAudit.size

        return CloudReconcileDecision.UpsertMerged(
            entity = local.copy(
                userId = userId,
                title = remote.title.ifBlank { local.title },
                sourceType = normalizedSourceType,
                originalImagePathsJson = local.originalImagePathsJson,
                processedImagePathsJson = local.processedImagePathsJson,
                pageCount = remote.pageCount.toInt().coerceAtLeast(local.pageCount).coerceAtLeast(1),
                languageDetected = remote.languageDetected.ifBlank { local.languageDetected },
                clinicalNotes = remote.clinicalNotes,
                blurDetected = remote.blurDetected,
                verificationStatus = safeStatus,
                analysisProvider = remote.analysisProvider.ifBlank { local.analysisProvider },
                medicationsJson = if (remoteMeds.isNotEmpty()) {
                    PrescriptionJsonParser.encodeMedicationsJson(remoteMeds)
                } else {
                    local.medicationsJson
                },
                syncedToCloud = !hasExtraLocalAudit,
                createdAtMillis = local.createdAtMillis,
                updatedAtMillis = maxOf(remoteTs, local.updatedAtMillis),
                syncVersion = maxOf(remoteVersion, local.syncVersion),
                confirmationAuditHistoryJson = mergedAuditJson,
            ),
            hadConflict = hadLocalUnsyncedConflict,
        )
    }
}
