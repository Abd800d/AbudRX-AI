package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.core.LocalAppStrings
import com.example.scanner.ProcessedPrescriptionPage
import com.example.ui.components.BadgeTone
import com.example.ui.components.ClinicalPillBadge
import com.example.ui.theme.ClinicalWhite
import com.example.ui.theme.Navy800
import com.example.ui.theme.Navy900
import com.example.ui.theme.Navy950
import com.example.ui.theme.Turquoise300
import com.example.ui.theme.Turquoise500
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

@Composable
fun PrescriptionScannerScreen(
    stagedPages: List<ProcessedPrescriptionPage>,
    onCaptureBitmap: (Bitmap) -> Unit,
    onOpenEditor: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenPdf: () -> Unit,
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    var flashEnabled by remember { mutableStateOf(false) }
    var captureError by remember { mutableStateOf<String?>(null) }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .build()
    }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose { cameraExecutor.shutdown() }
    }

    if (!hasCameraPermission) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Filled.CameraAlt, contentDescription = null, tint = Turquoise500, modifier = Modifier.size(64.dp))
            Spacer(Modifier.height(16.dp))
            Text(
                text = strings.cameraPermissionRequired,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                modifier = Modifier.testTag("grant_camera_permission_button"),
            ) {
                Text(strings.grantCameraPermission)
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onOpenGallery) {
                    Icon(Icons.Filled.PhotoLibrary, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(strings.galleryUploadCta)
                }
                OutlinedButton(onClick = onOpenPdf) {
                    Icon(Icons.Filled.PictureAsPdf, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(strings.pdfImportCta)
                }
            }
        }
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Navy950),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val previewView = PreviewView(ctx)
                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                cameraProviderFuture.addListener({
                    runCatching {
                        val cameraProvider = cameraProviderFuture.get()
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        cameraProvider.unbindAll()
                        cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            imageCapture,
                        )
                    }.onFailure {
                        captureError = it.localizedMessage
                    }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            },
        )

        // Document alignment guide frame
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(0.86f)
                .height(340.dp)
                .border(2.dp, Turquoise300.copy(alpha = 0.75f), RoundedCornerShape(18.dp))
        )

        // Top controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ClinicalPillBadge(
                text = "${strings.capturedPages}: ${stagedPages.size}",
                tone = BadgeTone.INFO,
            )
            IconButton(
                onClick = {
                    flashEnabled = !flashEnabled
                    imageCapture.flashMode = if (flashEnabled) {
                        ImageCapture.FLASH_MODE_ON
                    } else {
                        ImageCapture.FLASH_MODE_OFF
                    }
                },
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Navy900.copy(alpha = 0.8f))
                    .testTag("camera_flash_button"),
            ) {
                Icon(
                    imageVector = if (flashEnabled) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                    contentDescription = strings.flashToggle,
                    tint = ClinicalWhite,
                )
            }
        }

        if (captureError != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp, start = 16.dp, end = 16.dp),
            ) {
                Text(
                    text = captureError.orEmpty(),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        // Bottom capture bar
        Surface(
            color = Navy900.copy(alpha = 0.92f),
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onOpenGallery,
                    modifier = Modifier.testTag("scanner_gallery_button"),
                ) {
                    Icon(Icons.Filled.PhotoLibrary, contentDescription = null, tint = Turquoise300)
                }

                Button(
                    onClick = {
                        imageCapture.takePicture(
                            cameraExecutor,
                            object : ImageCapture.OnImageCapturedCallback() {
                                override fun onCaptureSuccess(image: ImageProxy) {
                                    val bmp = try {
                                        imageProxyToBitmap(image)
                                    } finally {
                                        image.close()
                                    }
                                    ContextCompat.getMainExecutor(context).execute {
                                        if (bmp != null) {
                                            captureError = null
                                            onCaptureBitmap(bmp)
                                        } else {
                                            captureError = strings.errCameraFrameDecode
                                        }
                                    }
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    ContextCompat.getMainExecutor(context).execute {
                                        captureError = exception.localizedMessage
                                    }
                                }
                            },
                        )
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Turquoise500,
                        contentColor = Navy950,
                    ),
                    modifier = Modifier
                        .size(72.dp)
                        .testTag("camera_capture_button"),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Icon(Icons.Filled.CameraAlt, contentDescription = strings.capturePage, modifier = Modifier.size(32.dp))
                }

                Button(
                    onClick = onOpenEditor,
                    enabled = stagedPages.isNotEmpty(),
                    modifier = Modifier.testTag("scanner_continue_editor_button"),
                ) {
                    Text("${strings.nextBtn} (${stagedPages.size})")
                }
            }
        }
    }
}

private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
    val raw = if (image.planes.size == 1) {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } else {
        runCatching { image.toBitmap() }.getOrNull()
    } ?: return null
    val rotation = image.imageInfo.rotationDegrees
    if (rotation == 0) return raw
    val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
    return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
}

@Composable
fun GalleryUploadScreen(
    stagedPages: List<ProcessedPrescriptionPage>,
    importError: String? = null,
    onDismissError: () -> Unit = {},
    onPickImages: (List<android.net.Uri>) -> Unit,
    onContinueToEditor: () -> Unit,
) {
    val strings = LocalAppStrings.current
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10)
    ) { uris ->
        if (uris.isNotEmpty()) {
            onPickImages(uris)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Navy900),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Icon(Icons.Filled.PhotoLibrary, contentDescription = null, tint = Turquoise300, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(12.dp))
                Text(strings.galleryTitle, style = MaterialTheme.typography.titleLarge, color = ClinicalWhite)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("gallery_pick_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = Turquoise500, contentColor = Navy950),
                ) {
                    Text(strings.pickImagesBtn, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (!importError.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("gallery_import_error"),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = importError,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismissError) {
                        Text(strings.dismissLabel, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
        }

        if (stagedPages.isNotEmpty()) {
            Text(
                text = "${strings.capturedPages}: ${stagedPages.size}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(stagedPages) { idx, page ->
                    StagedPageThumb(page = page, index = idx, selected = false, onClick = {})
                }
            }
            Button(
                onClick = onContinueToEditor,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("gallery_to_editor_button"),
            ) {
                Text(strings.editorTitle)
            }
        }
    }
}

@Composable
fun PdfImportScreen(
    stagedPages: List<ProcessedPrescriptionPage>,
    importError: String? = null,
    onDismissError: () -> Unit = {},
    onPickPdf: (android.net.Uri) -> Unit,
    onContinueToEditor: () -> Unit,
) {
    val strings = LocalAppStrings.current
    val pdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onPickPdf(uri)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Navy900),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Icon(Icons.Filled.PictureAsPdf, contentDescription = null, tint = Turquoise300, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(12.dp))
                Text(strings.pdfTitle, style = MaterialTheme.typography.titleLarge, color = ClinicalWhite)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { pdfLauncher.launch(arrayOf("application/pdf")) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("pdf_pick_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = Turquoise500, contentColor = Navy950),
                ) {
                    Text(strings.pickPdfBtn, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (!importError.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pdf_import_error"),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = importError,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismissError) {
                        Text(strings.dismissLabel, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
        }

        if (stagedPages.isNotEmpty()) {
            Text(
                text = "${strings.capturedPages}: ${stagedPages.size}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(stagedPages) { idx, page ->
                    StagedPageThumb(page = page, index = idx, selected = false, onClick = {})
                }
            }
            Button(
                onClick = onContinueToEditor,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("pdf_to_editor_button"),
            ) {
                Text(strings.editorTitle)
            }
        }
    }
}

@Composable
fun ImageEditorScreen(
    stagedPages: List<ProcessedPrescriptionPage>,
    onEditPage: (Int, Int, Boolean?, Boolean?, Boolean?) -> Unit,
    onAnalyzeWithAi: () -> Unit,
    onOfflineCatalogFallback: () -> Unit,
) {
    val strings = LocalAppStrings.current
    var selectedIdx by remember { mutableIntStateOf(0) }
    val safeIndex = selectedIdx.coerceIn(0, (stagedPages.size - 1).coerceAtLeast(0))
    val currentPage = stagedPages.getOrNull(safeIndex)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (currentPage == null) {
            Text(strings.noPrescriptionsYet, style = MaterialTheme.typography.bodyLarge)
            return@Column
        }

        if (stagedPages.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(stagedPages) { idx, p ->
                    StagedPageThumb(
                        page = p,
                        index = idx,
                        selected = idx == safeIndex,
                        onClick = { selectedIdx = idx },
                    )
                }
            }
        }

        var showOriginal by remember { mutableStateOf(false) }
        val activeDisplayPath = if (showOriginal) currentPage.originalPath else currentPage.processedPath
        val bitmap = remember(
            activeDisplayPath,
            currentPage.rotationDegrees,
            currentPage.autoCropped,
            currentPage.perspectiveCorrected,
            currentPage.handwritingEnhanced,
            showOriginal,
        ) {
            BitmapFactory.decodeFile(activeDisplayPath)
        }

        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = Navy800),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(290.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "${strings.pageLabel} ${safeIndex + 1}",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
                ClinicalPillBadge(
                    text = if (showOriginal) strings.keepOriginal else "${strings.keepOriginal} • ${strings.editorTitle}",
                    tone = if (showOriginal) BadgeTone.INFO else BadgeTone.VERIFIED,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .clickable { showOriginal = !showOriginal }
                        .testTag("editor_toggle_original_badge"),
                )
            }
        }

        ClinicalPillBadge(
            text = if (currentPage.blurResult.isBlurry) {
                "${strings.blurWarningTitle} (${String.format(Locale.US, "%.1f", currentPage.blurResult.laplacianVariance)})"
            } else {
                "${strings.blurWarningOk} (${String.format(Locale.US, "%.1f", currentPage.blurResult.laplacianVariance)})"
            },
            tone = if (currentPage.blurResult.isBlurry) BadgeTone.CAUTION else BadgeTone.VERIFIED,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = false,
                onClick = { onEditPage(safeIndex, 90, null, null, null) },
                label = { Text(strings.rotate90) },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag("editor_rotate_button"),
            )
            FilterChip(
                selected = currentPage.autoCropped,
                onClick = { onEditPage(safeIndex, 0, !currentPage.autoCropped, null, null) },
                label = { Text(strings.autoCrop) },
                leadingIcon = { Icon(Icons.Filled.Crop, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag("editor_crop_button"),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = currentPage.perspectiveCorrected,
                onClick = { onEditPage(safeIndex, 0, null, !currentPage.perspectiveCorrected, null) },
                label = { Text(strings.perspectiveFix) },
                leadingIcon = { Icon(Icons.Filled.Transform, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag("editor_perspective_button"),
            )
            FilterChip(
                selected = currentPage.handwritingEnhanced,
                onClick = { onEditPage(safeIndex, 0, null, null, !currentPage.handwritingEnhanced) },
                label = { Text(strings.enhanceHandwriting) },
                leadingIcon = { Icon(Icons.Filled.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag("editor_enhance_button"),
            )
        }

        Button(
            onClick = onAnalyzeWithAi,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .testTag("editor_analyze_ai_button"),
            colors = ButtonDefaults.buttonColors(containerColor = Navy900, contentColor = ClinicalWhite),
            shape = RoundedCornerShape(16.dp),
        ) {
            Text(strings.analyzeWithAiBtn, fontWeight = FontWeight.Bold)
        }

        OutlinedButton(
            onClick = onOfflineCatalogFallback,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("editor_offline_search_button"),
            shape = RoundedCornerShape(16.dp),
        ) {
            Text(strings.analyzeOfflineBtn)
        }
    }
}

@Composable
private fun StagedPageThumb(
    page: ProcessedPrescriptionPage,
    index: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bmp = remember(page.processedPath) {
        val file = File(page.processedPath)
        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) Turquoise500 else Color.Gray.copy(alpha = 0.3f),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(6.dp),
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(8.dp)),
                contentScale = ContentScale.Crop,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text("#${index + 1}", style = MaterialTheme.typography.labelSmall)
    }
}
