package com.example.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

data class ProcessedPrescriptionPage(
    val pageId: String,
    val originalPath: String,
    val processedPath: String,
    val rotationDegrees: Int = 0,
    val autoCropped: Boolean = false,
    val perspectiveCorrected: Boolean = false,
    val handwritingEnhanced: Boolean = false,
    val blurResult: BlurAnalysisResult,
)

sealed interface SinglePageImportOutcome {
    data class Success(val page: ProcessedPrescriptionPage) : SinglePageImportOutcome
    data class Failure(
        val errorType: ImportErrorType,
        val diagnostic: String? = null,
    ) : SinglePageImportOutcome
}

sealed interface MultiPageImportOutcome {
    data class Success(val pages: List<ProcessedPrescriptionPage>) : MultiPageImportOutcome
    data class PartialSuccess(
        val pages: List<ProcessedPrescriptionPage>,
        val failedCount: Int,
        val primaryError: ImportErrorType,
    ) : MultiPageImportOutcome
    data class Failure(
        val errorType: ImportErrorType,
        val diagnostic: String? = null,
    ) : MultiPageImportOutcome
}

object ImageProcessor {

    private const val MAX_AI_DIMENSION = 1600
    private const val MAX_STORAGE_DIMENSION = 2048
    private const val MAX_AI_TOTAL_BYTES = 16 * 1024 * 1024 // Stay safely below Gemini 20MB inline payload limit

    private fun originalsDir(context: Context): File =
        File(context.filesDir, "prescriptions/originals").apply { mkdirs() }

    private fun processedDir(context: Context): File =
        File(context.filesDir, "prescriptions/processed").apply { mkdirs() }

    suspend fun ingestImageUri(context: Context, uri: Uri, index: Int): ProcessedPrescriptionPage? =
        when (val outcome = ingestImageUriDetailed(context, uri, index)) {
            is SinglePageImportOutcome.Success -> outcome.page
            is SinglePageImportOutcome.Failure -> null
        }

    suspend fun ingestImageUriDetailed(
        context: Context,
        uri: Uri,
        index: Int,
    ): SinglePageImportOutcome = withContext(Dispatchers.IO) {
        try {
            val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            if (!ImageProcessingCore.isSupportedImageMimeType(mimeType)) {
                return@withContext SinglePageImportOutcome.Failure(
                    errorType = ImportErrorType.UNSUPPORTED_FILE,
                    diagnostic = "Unsupported image MIME type: $mimeType",
                )
            }

            val exifOrientation = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                }
            }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val openedBounds = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
                true
            } ?: false
            if (!openedBounds || boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return@withContext SinglePageImportOutcome.Failure(
                    errorType = ImportErrorType.CORRUPT_IMAGE,
                    diagnostic = "Unable to decode image bounds.",
                )
            }

            var sampleSize = 1
            val maxSide = max(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxSide / (sampleSize * 2) >= MAX_STORAGE_DIMENSION) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return@withContext SinglePageImportOutcome.Failure(
                errorType = ImportErrorType.CORRUPT_IMAGE,
                diagnostic = "Bitmap decode returned null.",
            )

            val transform = ImageProcessingCore.exifOrientationToTransform(exifOrientation)
            val normalized = applyOrientationAndStorageScale(decoded, transform, MAX_STORAGE_DIMENSION)
            try {
                val page = saveInitialPage(
                    context = context,
                    rawBitmap = normalized,
                    pageId = "page_${System.currentTimeMillis()}_$index",
                    alreadyScaledForStorage = true,
                )
                SinglePageImportOutcome.Success(page)
            } finally {
                if (normalized !== decoded && !decoded.isRecycled) {
                    decoded.recycle()
                }
                if (!normalized.isRecycled) {
                    normalized.recycle()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            SinglePageImportOutcome.Failure(ImportErrorType.CORRUPT_IMAGE, e.message)
        } catch (e: Exception) {
            SinglePageImportOutcome.Failure(ImportErrorType.CORRUPT_IMAGE, e.localizedMessage)
        }
    }

    private fun applyOrientationAndStorageScale(
        source: Bitmap,
        transform: ExifOrientationTransform,
        maxDimension: Int,
    ): Bitmap {
        val longest = max(source.width, source.height)
        val scaleFactor = if (longest > maxDimension) maxDimension.toFloat() / longest.toFloat() else 1f
        if (transform.isIdentity && scaleFactor >= 1f) {
            return source
        }
        val matrix = Matrix()
        if (transform.rotationDegrees != 0) {
            matrix.postRotate(transform.rotationDegrees.toFloat())
        }
        val sx = (if (transform.flipHorizontal) -1f else 1f) * scaleFactor
        val sy = (if (transform.flipVertical) -1f else 1f) * scaleFactor
        if (sx != 1f || sy != 1f) {
            matrix.postScale(sx, sy)
        }
        val transformed = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (transformed !== source && !source.isRecycled) {
            source.recycle()
        }
        return transformed
    }

    suspend fun ingestBitmap(context: Context, bitmap: Bitmap, index: Int): ProcessedPrescriptionPage =
        withContext(Dispatchers.IO) {
            saveInitialPage(context, bitmap, "cam_${System.currentTimeMillis()}_$index")
        }

    suspend fun renderPdfPages(
        context: Context,
        pdfUri: Uri,
        maxPages: Int = 10,
    ): List<ProcessedPrescriptionPage> = when (val outcome = renderPdfPagesDetailed(context, pdfUri, maxPages)) {
        is MultiPageImportOutcome.Success -> outcome.pages
        is MultiPageImportOutcome.PartialSuccess -> outcome.pages
        is MultiPageImportOutcome.Failure -> emptyList()
    }

    suspend fun renderPdfPagesDetailed(
        context: Context,
        pdfUri: Uri,
        maxPages: Int = 10,
    ): MultiPageImportOutcome = withContext(Dispatchers.IO) {
        val mimeType = runCatching { context.contentResolver.getType(pdfUri) }.getOrNull()
        if (!ImageProcessingCore.isSupportedPdfMimeType(mimeType)) {
            return@withContext MultiPageImportOutcome.Failure(
                errorType = ImportErrorType.UNSUPPORTED_FILE,
                diagnostic = "Unsupported PDF MIME type: $mimeType",
            )
        }

        val pages = mutableListOf<ProcessedPrescriptionPage>()
        val tempPdf = File(context.cacheDir, "import_${System.currentTimeMillis()}.pdf")
        try {
            var totalBytes = 0L
            val headerProbe = ByteArrayOutputStream(1024)
            val copied = context.contentResolver.openInputStream(pdfUri)?.use { input ->
                FileOutputStream(tempPdf).use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        if (headerProbe.size() < 1024) {
                            val toTake = min(read, 1024 - headerProbe.size())
                            headerProbe.write(buffer, 0, toTake)
                        }
                        output.write(buffer, 0, read)
                        totalBytes += read
                    }
                }
                true
            } ?: false

            if (!copied || totalBytes <= 0L) {
                return@withContext MultiPageImportOutcome.Failure(
                    errorType = ImportErrorType.EMPTY_PDF,
                    diagnostic = "Selected PDF file is empty or unreadable.",
                )
            }
            if (!ImageProcessingCore.hasPdfHeader(headerProbe.toByteArray())) {
                return@withContext MultiPageImportOutcome.Failure(
                    errorType = ImportErrorType.UNSUPPORTED_FILE,
                    diagnostic = "Missing %PDF- file header.",
                )
            }

            ParcelFileDescriptor.open(tempPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) {
                        return@withContext MultiPageImportOutcome.Failure(
                            errorType = ImportErrorType.EMPTY_PDF,
                            diagnostic = "PDF document contains 0 pages.",
                        )
                    }
                    val count = min(renderer.pageCount, maxPages)
                    for (i in 0 until count) {
                        renderer.openPage(i).use { page ->
                            val scale = 2
                            val width = (page.width * scale).coerceIn(600, 1800)
                            val height = (page.height * scale).coerceIn(800, 2400)
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            try {
                                val canvas = Canvas(bitmap)
                                canvas.drawColor(android.graphics.Color.WHITE)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                pages.add(
                                    saveInitialPage(context, bitmap, "pdf_${System.currentTimeMillis()}_$i")
                                )
                            } finally {
                                if (!bitmap.isRecycled) {
                                    bitmap.recycle()
                                }
                            }
                        }
                    }
                }
            }
            if (pages.isEmpty()) {
                MultiPageImportOutcome.Failure(
                    errorType = ImportErrorType.PDF_RENDER_FAILED,
                    diagnostic = "No PDF pages could be rendered.",
                )
            } else {
                MultiPageImportOutcome.Success(pages)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MultiPageImportOutcome.Failure(
                errorType = ImageProcessingCore.classifyPdfFailure(e),
                diagnostic = e.localizedMessage ?: e.message,
            )
        } finally {
            tempPdf.delete()
        }
    }

    private fun saveInitialPage(
        context: Context,
        rawBitmap: Bitmap,
        pageId: String,
        alreadyScaledForStorage: Boolean = false,
    ): ProcessedPrescriptionPage {
        val scaled = if (alreadyScaledForStorage) rawBitmap else scaleForStorage(rawBitmap, MAX_STORAGE_DIMENSION)
        val origFile = File(originalsDir(context), "$pageId.jpg")
        val procFile = File(processedDir(context), "$pageId.jpg")
        FileOutputStream(origFile).use { scaled.compress(Bitmap.CompressFormat.JPEG, 94, it) }
        FileOutputStream(procFile).use { scaled.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val blur = computeBlurScore(scaled)
        if (!alreadyScaledForStorage && scaled !== rawBitmap && !scaled.isRecycled) {
            scaled.recycle()
        }
        return ProcessedPrescriptionPage(
            pageId = pageId,
            originalPath = origFile.absolutePath,
            processedPath = procFile.absolutePath,
            blurResult = blur,
        )
    }

    suspend fun reprocessPage(
        page: ProcessedPrescriptionPage,
        rotationDegrees: Int,
        autoCrop: Boolean,
        perspectiveFix: Boolean,
        handwritingBoost: Boolean,
    ): ProcessedPrescriptionPage = withContext(Dispatchers.IO) {
        val original = BitmapFactory.decodeFile(page.originalPath) ?: return@withContext page
        var working = original

        val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
        if (normalizedRotation != 0) {
            val matrix = Matrix().apply { postRotate(normalizedRotation.toFloat()) }
            val rotated = Bitmap.createBitmap(working, 0, 0, working.width, working.height, matrix, true)
            if (working !== original && !working.isRecycled) working.recycle()
            working = rotated
        }

        if (autoCrop) {
            val cropped = autoDetectAndCropDocument(working)
            if (working !== original && !working.isRecycled) working.recycle()
            working = cropped
        }

        if (perspectiveFix) {
            val rectified = applyKeystoneRectification(working)
            if (working !== original && !working.isRecycled) working.recycle()
            working = rectified
        }

        if (handwritingBoost) {
            val boosted = enhanceHandwritingContrast(working)
            if (working !== original && !working.isRecycled) working.recycle()
            working = boosted
        }

        FileOutputStream(File(page.processedPath)).use {
            working.compress(Bitmap.CompressFormat.JPEG, 90, it)
        }

        val blur = computeBlurScore(working)
        if (working !== original && !working.isRecycled) working.recycle()
        if (!original.isRecycled) original.recycle()

        page.copy(
            rotationDegrees = normalizedRotation,
            autoCropped = autoCrop,
            perspectiveCorrected = perspectiveFix,
            handwritingEnhanced = handwritingBoost,
            blurResult = blur,
        )
    }

    fun loadForAi(path: String, maxDim: Int = MAX_AI_DIMENSION): Bitmap? {
        val raw = BitmapFactory.decodeFile(path) ?: return null
        val scaled = scaleForStorage(raw, maxDim)
        if (scaled !== raw && !raw.isRecycled) raw.recycle()
        return scaled
    }

    fun loadPagesForAiBudget(pages: List<ProcessedPrescriptionPage>): List<Bitmap> {
        var dim = MAX_AI_DIMENSION
        var loaded = pages.mapNotNull { loadForAi(it.processedPath, dim) }
        while (loaded.isNotEmpty() && estimateEncodedBytes(loaded) > MAX_AI_TOTAL_BYTES && dim > 720) {
            loaded.forEach { if (!it.isRecycled) it.recycle() }
            dim = (dim * 0.75f).toInt().coerceAtLeast(720)
            loaded = pages.mapNotNull { loadForAi(it.processedPath, dim) }
        }
        return loaded
    }

    private fun estimateEncodedBytes(bitmaps: List<Bitmap>): Int {
        var total = 0
        bitmaps.forEach { bmp ->
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
            total += baos.size()
        }
        return total
    }

    private fun scaleForStorage(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = max(w, h)
        if (longest <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / longest.toFloat()
        return Bitmap.createScaledBitmap(
            bitmap,
            (w * ratio).toInt().coerceAtLeast(1),
            (h * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun autoDetectAndCropDocument(source: Bitmap): Bitmap {
        val sample = scaleForStorage(source, 320)
        val pixels = IntArray(sample.width * sample.height)
        sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
        val bounds = ImageProcessingCore.detectDocumentBounds(pixels, sample.width, sample.height)

        val scaleX = source.width.toFloat() / sample.width.toFloat()
        val scaleY = source.height.toFloat() / sample.height.toFloat()
        if (sample !== source && !sample.isRecycled) sample.recycle()

        val cropLeft = (bounds.left * scaleX).toInt().coerceIn(0, source.width - 1)
        val cropTop = (bounds.top * scaleY).toInt().coerceIn(0, source.height - 1)
        val cropWidth = (bounds.width * scaleX).toInt().coerceIn(1, source.width - cropLeft)
        val cropHeight = (bounds.height * scaleY).toInt().coerceIn(1, source.height - cropTop)

        return Bitmap.createBitmap(source, cropLeft, cropTop, cropWidth, cropHeight)
    }

    private fun applyKeystoneRectification(source: Bitmap): Bitmap {
        val w = source.width.toFloat()
        val h = source.height.toFloat()
        val inset = w * 0.04f
        val src = floatArrayOf(
            inset, 0f,
            w - inset, 0f,
            0f, h,
            w, h,
        )
        val dst = floatArrayOf(
            0f, 0f,
            w, 0f,
            0f, h,
            w, h,
        )
        val matrix = Matrix().apply { setPolyToPoly(src, 0, dst, 0, 4) }
        val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(source, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return result
    }

    private fun enhanceHandwritingContrast(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        val enhanced = ImageProcessingCore.enhanceHandwritingArgb(pixels)
        return Bitmap.createBitmap(enhanced, w, h, Bitmap.Config.ARGB_8888)
    }

    fun computeBlurScore(bitmap: Bitmap): BlurAnalysisResult {
        val sample = scaleForStorage(bitmap, 240)
        val w = sample.width
        val h = sample.height
        if (w < 3 || h < 3) {
            if (sample !== bitmap && !sample.isRecycled) sample.recycle()
            return BlurAnalysisResult(0.0, true)
        }
        val pixels = IntArray(w * h)
        sample.getPixels(pixels, 0, w, 0, 0, w, h)
        if (sample !== bitmap && !sample.isRecycled) sample.recycle()
        return ImageProcessingCore.computeLaplacianBlurVariance(pixels, w, h)
    }
}
