package com.example.worker

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.core.SettingsDataStore
import com.example.data.PharmaceuticalRepository
import com.example.data.SyncConflictException
import com.example.data.local.AbudRxDao
import com.example.data.local.AbudRxDatabase
import com.example.data.remote.CloudSyncGateway
import com.example.data.remote.FirestoreSyncRepository
import com.example.data.remote.PharmaceuticalSearchService
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

data class SyncExecutionReport(
    val skippedDueToOfflineMode: Boolean,
    val syncedPrescriptions: Int,
    val syncedSavedDrugs: Int,
    val profileSynced: Boolean,
    val deletedPrescriptions: Int = 0,
)

/**
 * Pure-Kotlin coordinator that enforces Force Offline Mode before every cloud upload
 * and preserves pending local work when offline mode is active.
 */
object OfflineAwareSyncCoordinator {

    suspend fun runSyncCycle(
        userId: String,
        dao: AbudRxDao,
        cloudGateway: CloudSyncGateway,
        retentionDays: Int,
        preferredLanguage: String,
        cloudConsentGranted: Boolean,
        isOfflineModeEnabled: suspend () -> Boolean,
        isNetworkConnected: () -> Boolean,
        retryPendingSavedDrugs: suspend (suspend () -> Boolean) -> Int,
        reconcileConflictDown: suspend () -> Unit,
        onSyncCompleted: suspend (Long) -> Unit,
        nowMillisProvider: () -> Long = { System.currentTimeMillis() },
        retryPendingDeletions: suspend (suspend () -> Boolean) -> Int = { 0 },
    ): SyncExecutionReport {
        val now = nowMillisProvider()
        val cutoffMillis = now - (retentionDays.toLong() * 86_400_000L)
        dao.deletePrescriptionsOlderThan(userId, cutoffMillis)

        if (isOfflineModeEnabled() || !isNetworkConnected()) {
            return SyncExecutionReport(
                skippedDueToOfflineMode = isOfflineModeEnabled(),
                syncedPrescriptions = 0,
                syncedSavedDrugs = 0,
                profileSynced = false,
                deletedPrescriptions = 0,
            )
        }

        // Process pending deletion tombstones before any prescription uploads so deleted items never resurrect
        val deletedCount = retryPendingDeletions {
            isOfflineModeEnabled() || !isNetworkConnected()
        }

        var rxSynced = 0
        val pendingPrescriptions = dao.getPendingSyncPrescriptions(userId)
        for (entity in pendingPrescriptions) {
            if (isOfflineModeEnabled() || !isNetworkConnected()) {
                return SyncExecutionReport(
                    skippedDueToOfflineMode = isOfflineModeEnabled(),
                    syncedPrescriptions = rxSynced,
                    syncedSavedDrugs = 0,
                    profileSynced = false,
                    deletedPrescriptions = deletedCount,
                )
            }
            if (dao.getDeletionTombstone(entity.id) != null) {
                dao.deletePrescriptionById(entity.id)
                continue
            }
            val meds = FirestoreSyncRepository.parseMedicationsFromJson(entity.medicationsJson)
            val res = cloudGateway.upsertPrescription(entity, meds)
            if (res.isSuccess) {
                dao.markPrescriptionSynced(entity.id)
                rxSynced++
            } else if (res.exceptionOrNull() is SyncConflictException) {
                reconcileConflictDown()
            }
        }

        if (isOfflineModeEnabled() || !isNetworkConnected()) {
            return SyncExecutionReport(
                skippedDueToOfflineMode = isOfflineModeEnabled(),
                syncedPrescriptions = rxSynced,
                syncedSavedDrugs = 0,
                profileSynced = false,
                deletedPrescriptions = deletedCount,
            )
        }

        val drugSynced = retryPendingSavedDrugs {
            isOfflineModeEnabled() || !isNetworkConnected()
        }

        if (isOfflineModeEnabled() || !isNetworkConnected()) {
            return SyncExecutionReport(
                skippedDueToOfflineMode = isOfflineModeEnabled(),
                syncedPrescriptions = rxSynced,
                syncedSavedDrugs = drugSynced,
                profileSynced = false,
                deletedPrescriptions = deletedCount,
            )
        }

        val profileRes = cloudGateway.syncUserProfile(
            preferredLanguage = preferredLanguage,
            cloudConsent = cloudConsentGranted,
            retentionDays = retentionDays,
        )
        val profileOk = profileRes.isSuccess
        onSyncCompleted(nowMillisProvider())

        return SyncExecutionReport(
            skippedDueToOfflineMode = false,
            syncedPrescriptions = rxSynced,
            syncedSavedDrugs = drugSynced,
            profileSynced = profileOk,
            deletedPrescriptions = deletedCount,
        )
    }
}

class PrescriptionSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val uid = Firebase.auth.currentUser?.uid ?: return Result.success()
        val dao = AbudRxDatabase.getInstance(applicationContext).abudRxDao()
        val syncRepo = FirestoreSyncRepository(applicationContext)
        val repository = PharmaceuticalRepository(
            dao = dao,
            firestoreSync = syncRepo,
            onlineSearch = PharmaceuticalSearchService(),
        )
        val settings = SettingsDataStore(applicationContext)

        return try {
            val prefs = settings.preferencesFlow.first()
            OfflineAwareSyncCoordinator.runSyncCycle(
                userId = uid,
                dao = dao,
                cloudGateway = syncRepo,
                retentionDays = prefs.retentionDays,
                preferredLanguage = prefs.languageCode,
                cloudConsentGranted = prefs.cloudConsentGranted,
                isOfflineModeEnabled = { settings.preferencesFlow.first().offlineModeEnabled },
                isNetworkConnected = { isDeviceNetworkConnected(applicationContext) },
                retryPendingSavedDrugs = { shouldAbort ->
                    repository.retryPendingSavedDrugs(uid, offlineModeCheck = shouldAbort).getOrDefault(0)
                },
                reconcileConflictDown = {
                    val offline = settings.preferencesFlow.first().offlineModeEnabled
                    repository.syncDownFromCloud(uid, offlineModeEnabled = offline)
                },
                onSyncCompleted = { ts -> settings.updateLastSync(ts) },
                retryPendingDeletions = { shouldAbort ->
                    repository.retryPendingPrescriptionDeletions(uid, offlineModeCheck = shouldAbort).getOrDefault(0)
                },
            )
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PrescriptionSyncWorker", "Background sync failed, will retry", e)
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "abudrx_prescription_sync"

        fun isDeviceNetworkConnected(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }

        fun enqueueSync(context: Context, offlineModeEnabled: Boolean = false) {
            if (offlineModeEnabled) return
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<PrescriptionSyncWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
