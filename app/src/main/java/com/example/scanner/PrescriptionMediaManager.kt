package com.example.scanner

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import com.example.worker.PrescriptionSyncWorker
import java.io.File

class PrescriptionMediaManager(private val appContext: Context) {

    suspend fun ingestGalleryUris(uris: List<Uri>): List<ProcessedPrescriptionPage> {
        return uris.mapIndexedNotNull { idx, uri ->
            ImageProcessor.ingestImageUri(appContext, uri, idx)
        }
    }

    suspend fun ingestGalleryUrisDetailed(uris: List<Uri>): MultiPageImportOutcome {
        if (uris.isEmpty()) {
            return MultiPageImportOutcome.Failure(ImportErrorType.UNSUPPORTED_FILE)
        }
        val validPages = mutableListOf<ProcessedPrescriptionPage>()
        val failures = mutableListOf<SinglePageImportOutcome.Failure>()
        uris.forEachIndexed { idx, uri ->
            when (val outcome = ImageProcessor.ingestImageUriDetailed(appContext, uri, idx)) {
                is SinglePageImportOutcome.Success -> validPages.add(outcome.page)
                is SinglePageImportOutcome.Failure -> failures.add(outcome)
            }
        }
        return when {
            validPages.isNotEmpty() && failures.isEmpty() -> MultiPageImportOutcome.Success(validPages)
            validPages.isNotEmpty() && failures.isNotEmpty() -> MultiPageImportOutcome.PartialSuccess(
                pages = validPages,
                failedCount = failures.size,
                primaryError = failures.first().errorType,
            )
            else -> MultiPageImportOutcome.Failure(
                errorType = failures.firstOrNull()?.errorType ?: ImportErrorType.CORRUPT_IMAGE,
                diagnostic = failures.firstOrNull()?.diagnostic,
            )
        }
    }

    suspend fun ingestCameraBitmap(bitmap: Bitmap, index: Int): ProcessedPrescriptionPage {
        return ImageProcessor.ingestBitmap(appContext, bitmap, index)
    }

    suspend fun ingestPdfUri(uri: Uri): List<ProcessedPrescriptionPage> {
        return ImageProcessor.renderPdfPages(appContext, uri)
    }

    suspend fun ingestPdfUriDetailed(uri: Uri): MultiPageImportOutcome {
        return ImageProcessor.renderPdfPagesDetailed(appContext, uri)
    }

    suspend fun reprocessPage(
        page: ProcessedPrescriptionPage,
        rotationDegrees: Int,
        autoCrop: Boolean,
        perspectiveFix: Boolean,
        handwritingBoost: Boolean,
    ): ProcessedPrescriptionPage {
        return ImageProcessor.reprocessPage(
            page = page,
            rotationDegrees = rotationDegrees,
            autoCrop = autoCrop,
            perspectiveFix = perspectiveFix,
            handwritingBoost = handwritingBoost,
        )
    }

    fun loadBitmapsForAi(pages: List<ProcessedPrescriptionPage>): List<Bitmap> {
        return ImageProcessor.loadPagesForAiBudget(pages)
    }

    fun deleteLocalImagesForPaths(paths: List<String>) {
        paths.forEach { path ->
            runCatching { File(path).delete() }
        }
    }

    fun isOnline(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun scheduleBackgroundSync(offlineModeEnabled: Boolean = false) {
        PrescriptionSyncWorker.enqueueSync(appContext, offlineModeEnabled = offlineModeEnabled)
    }
}
