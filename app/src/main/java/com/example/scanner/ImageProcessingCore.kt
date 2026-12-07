package com.example.scanner

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class BlurAnalysisResult(
    val laplacianVariance: Double,
    val isBlurry: Boolean,
)

data class CropBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

data class ExifOrientationTransform(
    val rotationDegrees: Int,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
) {
    val isIdentity: Boolean
        get() = ((rotationDegrees % 360) + 360) % 360 == 0 && !flipHorizontal && !flipVertical
}

data class TransformedArgbImage(
    val pixels: IntArray,
    val width: Int,
    val height: Int,
)

enum class ImportErrorType {
    CORRUPT_IMAGE,
    ENCRYPTED_PDF,
    EMPTY_PDF,
    UNSUPPORTED_FILE,
    PDF_RENDER_FAILED,
}

/**
 * Pure Kotlin pixel-math & media validation core shared between Android [ImageProcessor] and JVM/unit tests.
 */
object ImageProcessingCore {

    const val DEFAULT_BLUR_VARIANCE_THRESHOLD = 45.0

    // Android ExifInterface.ORIENTATION_* integer tag values
    const val EXIF_ORIENTATION_UNDEFINED = 0
    const val EXIF_ORIENTATION_NORMAL = 1
    const val EXIF_ORIENTATION_FLIP_HORIZONTAL = 2
    const val EXIF_ORIENTATION_ROTATE_180 = 3
    const val EXIF_ORIENTATION_FLIP_VERTICAL = 4
    const val EXIF_ORIENTATION_TRANSPOSE = 5
    const val EXIF_ORIENTATION_ROTATE_90 = 6
    const val EXIF_ORIENTATION_TRANSVERSE = 7
    const val EXIF_ORIENTATION_ROTATE_270 = 8

    fun exifOrientationToTransform(exifOrientation: Int): ExifOrientationTransform =
        when (exifOrientation) {
            EXIF_ORIENTATION_FLIP_HORIZONTAL -> ExifOrientationTransform(0, flipHorizontal = true)
            EXIF_ORIENTATION_ROTATE_180 -> ExifOrientationTransform(180)
            EXIF_ORIENTATION_FLIP_VERTICAL -> ExifOrientationTransform(0, flipVertical = true)
            EXIF_ORIENTATION_TRANSPOSE -> ExifOrientationTransform(90, flipHorizontal = true)
            EXIF_ORIENTATION_ROTATE_90 -> ExifOrientationTransform(90)
            EXIF_ORIENTATION_TRANSVERSE -> ExifOrientationTransform(270, flipHorizontal = true)
            EXIF_ORIENTATION_ROTATE_270 -> ExifOrientationTransform(270)
            else -> ExifOrientationTransform(0)
        }

    /**
     * Pure-Kotlin pixel orientation transform matching Android Matrix order:
     * rotate CW by [transform.rotationDegrees], then flipHorizontal, then flipVertical.
     */
    fun applyExifTransformArgb(
        pixels: IntArray,
        width: Int,
        height: Int,
        transform: ExifOrientationTransform,
    ): TransformedArgbImage {
        if (width <= 0 || height <= 0 || pixels.size < width * height || transform.isIdentity) {
            return TransformedArgbImage(pixels.copyOf(), width, height)
        }
        val rot = ((transform.rotationDegrees % 360) + 360) % 360
        val outW = if (rot == 90 || rot == 270) height else width
        val outH = if (rot == 90 || rot == 270) width else height
        val out = IntArray(outW * outH)

        for (y in 0 until height) {
            for (x in 0 until width) {
                val pixel = pixels[y * width + x]
                var dx: Int
                var dy: Int
                when (rot) {
                    90 -> {
                        dx = height - 1 - y
                        dy = x
                    }
                    180 -> {
                        dx = width - 1 - x
                        dy = height - 1 - y
                    }
                    270 -> {
                        dx = y
                        dy = width - 1 - x
                    }
                    else -> {
                        dx = x
                        dy = y
                    }
                }
                if (transform.flipHorizontal) {
                    dx = outW - 1 - dx
                }
                if (transform.flipVertical) {
                    dy = outH - 1 - dy
                }
                out[dy * outW + dx] = pixel
            }
        }
        return TransformedArgbImage(out, outW, outH)
    }

    fun hasPdfHeader(headerBytes: ByteArray): Boolean {
        if (headerBytes.size < 5) return false
        val limit = (headerBytes.size - 5).coerceAtMost(1024)
        for (i in 0..limit) {
            if (headerBytes[i] == '%'.code.toByte() &&
                headerBytes[i + 1] == 'P'.code.toByte() &&
                headerBytes[i + 2] == 'D'.code.toByte() &&
                headerBytes[i + 3] == 'F'.code.toByte() &&
                headerBytes[i + 4] == '-'.code.toByte()
            ) {
                return true
            }
        }
        return false
    }

    fun classifyPdfFailure(error: Throwable?, pageCount: Int? = null): ImportErrorType {
        if (pageCount != null && pageCount <= 0) return ImportErrorType.EMPTY_PDF
        if (error is SecurityException) return ImportErrorType.ENCRYPTED_PDF
        val msg = error?.message?.lowercase().orEmpty()
        if ("password" in msg || "encrypt" in msg || "security" in msg) {
            return ImportErrorType.ENCRYPTED_PDF
        }
        return ImportErrorType.PDF_RENDER_FAILED
    }

    fun isSupportedImageMimeType(mimeType: String?): Boolean {
        if (mimeType.isNullOrBlank()) return true
        return mimeType.lowercase().startsWith("image/")
    }

    fun isSupportedPdfMimeType(mimeType: String?): Boolean {
        if (mimeType.isNullOrBlank()) return true
        val lower = mimeType.lowercase()
        return lower == "application/pdf" || lower == "application/x-pdf" || lower == "application/octet-stream"
    }

    fun computeLaplacianBlurVariance(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        threshold: Double = DEFAULT_BLUR_VARIANCE_THRESHOLD,
    ): BlurAnalysisResult {
        if (width < 3 || height < 3 || argbPixels.size < width * height) {
            return BlurAnalysisResult(0.0, true)
        }
        val luma = DoubleArray(width * height) { i ->
            val p = argbPixels[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            0.299 * r + 0.587 * g + 0.114 * b
        }
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (y in 1 until height - 1) {
            val rowOffset = y * width
            for (x in 1 until width - 1) {
                val idx = rowOffset + x
                val lap = luma[idx - width] + luma[idx + width] + luma[idx - 1] + luma[idx + 1] - 4.0 * luma[idx]
                sum += lap
                sumSq += lap * lap
                count++
            }
        }
        val mean = if (count > 0) sum / count else 0.0
        val variance = if (count > 0) (sumSq / count) - (mean * mean) else 0.0
        return BlurAnalysisResult(
            laplacianVariance = variance,
            isBlurry = variance < threshold,
        )
    }

    /**
     * Detects bright prescription paper bounds against a darker desk/table background.
     * Falls back safely to full frame or minimal margin if paper fills the viewport.
     */
    fun detectDocumentBounds(
        argbPixels: IntArray,
        width: Int,
        height: Int,
    ): CropBounds {
        if (width < 20 || height < 20 || argbPixels.size < width * height) {
            return CropBounds(0, 0, width, height)
        }

        val luma = IntArray(width * height) { i ->
            val p = argbPixels[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            ((299 * r + 587 * g + 114 * b) / 1000)
        }

        // Compute global histogram to estimate bright paper vs darker surround threshold
        val hist = IntArray(256)
        for (v in luma) hist[v.coerceIn(0, 255)]++
        val total = luma.size
        var acc = 0
        var p75 = 180
        for (i in 255 downTo 0) {
            acc += hist[i]
            if (acc >= total * 0.30) {
                p75 = i
                break
            }
        }
        val paperThreshold = max(135, (p75 * 0.85).toInt())

        val rowBrightRatio = DoubleArray(height)
        for (y in 0 until height) {
            var bright = 0
            val off = y * width
            for (x in 0 until width) {
                if (luma[off + x] >= paperThreshold) bright++
            }
            rowBrightRatio[y] = bright.toDouble() / width.toDouble()
        }

        val colBrightRatio = DoubleArray(width)
        for (x in 0 until width) {
            var bright = 0
            for (y in 0 until height) {
                if (luma[y * width + x] >= paperThreshold) bright++
            }
            colBrightRatio[x] = bright.toDouble() / height.toDouble()
        }

        val minRatio = 0.28
        val top = (0 until height).firstOrNull { rowBrightRatio[it] >= minRatio } ?: 0
        val bottom = ((height - 1) downTo 0).firstOrNull { rowBrightRatio[it] >= minRatio }?.plus(1) ?: height
        val left = (0 until width).firstOrNull { colBrightRatio[it] >= minRatio } ?: 0
        val right = ((width - 1) downTo 0).firstOrNull { colBrightRatio[it] >= minRatio }?.plus(1) ?: width

        val padX = (width * 0.015).toInt()
        val padY = (height * 0.015).toInt()
        val finalLeft = max(0, left - padX)
        val finalTop = max(0, top - padY)
        val finalRight = min(width, right + padX)
        val finalBottom = min(height, bottom + padY)

        val candidateW = finalRight - finalLeft
        val candidateH = finalBottom - finalTop
        if (candidateW < width * 0.35 || candidateH < height * 0.35) {
            val mx = (width * 0.04).toInt()
            val my = (height * 0.04).toInt()
            return CropBounds(mx, my, width - mx, height - my)
        }
        return CropBounds(finalLeft, finalTop, finalRight, finalBottom)
    }

    /**
     * Enhances faint pen handwriting against white/cream prescription paper using paper white-point
     * normalization and S-curve contrast boosting.
     */
    fun enhanceHandwritingArgb(argbPixels: IntArray): IntArray {
        if (argbPixels.isEmpty()) return argbPixels
        val luma = IntArray(argbPixels.size)
        val hist = IntArray(256)
        for (i in argbPixels.indices) {
            val p = argbPixels[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            val y = ((299 * r + 587 * g + 114 * b) / 1000).coerceIn(0, 255)
            luma[i] = y
            hist[y]++
        }

        // Estimate paper white (~85th percentile) and ink black (~3rd percentile)
        var accHigh = 0
        var whitePoint = 235
        for (v in 255 downTo 0) {
            accHigh += hist[v]
            if (accHigh >= luma.size * 0.15) {
                whitePoint = max(160, v)
                break
            }
        }
        var accLow = 0
        var blackPoint = 35
        for (v in 0..255) {
            accLow += hist[v]
            if (accLow >= luma.size * 0.03) {
                blackPoint = min(110, v)
                break
            }
        }
        val span = max(40, whitePoint - blackPoint).toDouble()

        val out = IntArray(argbPixels.size)
        for (i in luma.indices) {
            val norm = ((luma[i] - blackPoint) / span).coerceIn(0.0, 1.0)
            // Mild S-curve push: darkens pen strokes, whitens paper background
            val boosted = if (norm < 0.55) {
                (norm / 0.55).pow(1.45) * 0.50
            } else {
                0.50 + ((norm - 0.55) / 0.45).pow(0.70) * 0.50
            }
            val gray = (boosted * 255.0).toInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
        }
        return out
    }
}
