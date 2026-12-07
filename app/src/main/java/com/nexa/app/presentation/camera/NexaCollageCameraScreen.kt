package com.nexa.app.presentation.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.FlipCameraAndroid
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

private const val TAG_COLLAGE_CAMERA = "NexaCollageCamera"

/**
 * Instagram Layout / Boomerang style Multi-Grid Collage Camera.
 * Supports 11 grid presets, sequential CameraX capture, per-slot gallery fill,
 * retake/clear controls, Live rapid burst sequence, Video capture, and JPEG export.
 */
@Composable
fun NexaCollageCameraScreen(
    initialLayout: CollageGridLayout = CollageGridLayout.GRID_OFF,
    onImageCaptured: (Uri) -> Unit,
    onVideoCaptured: (Uri) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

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

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var session by remember {
        mutableStateOf(CollageSessionState(layout = initialLayout))
    }
    var useFrontCamera by remember { mutableStateOf(false) }
    var flashEnabled by remember { mutableStateOf(false) }
    var selectedMenuSlot by remember { mutableIntStateOf(-1) }
    var isCompositing by remember { mutableStateOf(false) }
    var isLiveBurstRunning by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }

    // Per-slot Gallery Picker
    val slotGalleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            if (session.layout.isSingleFrame && session.mode == CollageCaptureMode.PHOTO) {
                onImageCaptured(uri)
            } else {
                session = session.captureNext(uri.toString())
            }
        }
    }

    // Video capture into FileProvider URI
    var pendingVideoFile by remember { mutableStateOf<File?>(null) }
    val videoCaptureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CaptureVideo()
    ) { success ->
        val file = pendingVideoFile
        pendingVideoFile = null
        if (success && file != null && file.exists() && file.length() > 0L) {
            onVideoCaptured(Uri.fromFile(file))
        }
    }

    fun finalizeCollageExport() {
        if (isCompositing || session.filledSlotUris.isEmpty()) return
        isCompositing = true
        errorMessage = null
        coroutineScope.launch {
            try {
                val loadedBitmaps = mutableMapOf<Int, Bitmap>()
                session.filledSlotUris.forEach { (idx, uriStr) ->
                    val bmp = CollageBitmapCompositor.loadSampledOrientedBitmap(
                        context = context,
                        uri = Uri.parse(uriStr)
                    )
                    if (bmp != null) loadedBitmaps[idx] = bmp
                }
                if (loadedBitmaps.isEmpty()) {
                    errorMessage = "Could not load captured slots"
                    isCompositing = false
                    return@launch
                }
                val result = CollageBitmapCompositor.composeToJpegFile(
                    context = context,
                    layout = session.layout,
                    slotBitmaps = loadedBitmaps
                )
                loadedBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
                isCompositing = false
                onImageCaptured(Uri.fromFile(result.file))
            } catch (e: Exception) {
                Log.e(TAG_COLLAGE_CAMERA, "Failed to composite collage", e)
                errorMessage = "Failed to export collage"
                isCompositing = false
            }
        }
    }

    suspend fun takeSinglePhotoToCache(): Uri? = suspendCancellableCoroutine { cont ->
        val slotDir = File(context.cacheDir, "collage_slots").apply { mkdirs() }
        val photoFile = File(slotDir, "slot_${System.nanoTime()}.jpg")
        imageCapture.flashMode = if (flashEnabled) {
            ImageCapture.FLASH_MODE_ON
        } else {
            ImageCapture.FLASH_MODE_OFF
        }
        val outputOpts = ImageCapture.OutputFileOptions.Builder(photoFile).build()
        imageCapture.takePicture(
            outputOpts,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (cont.isActive) cont.resume(Uri.fromFile(photoFile))
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.e(TAG_COLLAGE_CAMERA, "Capture failed", exception)
                    if (cont.isActive) cont.resume(null)
                }
            }
        )
    }

    fun triggerShutter() {
        if (isCompositing || isLiveBurstRunning) return
        when (session.mode) {
            CollageCaptureMode.VIDEO -> {
                val exportDir = File(context.filesDir, "camera_exports").apply { mkdirs() }
                val videoFile = File(exportDir, "NEXA_VID_${System.currentTimeMillis()}.mp4")
                pendingVideoFile = videoFile
                val authority = "${context.packageName}.fileprovider"
                val contentUri = runCatching {
                    FileProvider.getUriForFile(context, authority, videoFile)
                }.getOrNull()
                if (contentUri != null) {
                    videoCaptureLauncher.launch(contentUri)
                } else {
                    errorMessage = "Unable to start video recorder"
                }
            }

            CollageCaptureMode.LIVE -> {
                if (session.layout.isSingleFrame) {
                    session = session.switchLayout(CollageGridLayout.FOUR_GRID_2X2)
                }
                isLiveBurstRunning = true
                coroutineScope.launch {
                    val remaining = (0 until session.layout.slotCount).count {
                        !session.filledSlotUris.containsKey(it)
                    }.coerceAtLeast(1)
                    repeat(remaining) {
                        val uri = takeSinglePhotoToCache()
                        if (uri != null) {
                            session = session.captureNext(uri.toString())
                        }
                        if (session.isComplete) return@repeat
                        delay(260L)
                    }
                    isLiveBurstRunning = false
                }
            }

            CollageCaptureMode.PHOTO -> {
                coroutineScope.launch {
                    val uri = takeSinglePhotoToCache()
                    if (uri == null) {
                        errorMessage = "Photo capture failed"
                        return@launch
                    }
                    if (session.layout.isSingleFrame) {
                        onImageCaptured(uri)
                    } else {
                        session = session.captureNext(uri.toString())
                    }
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar: Close, 11-layout horizontal selector strip, Flash
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close Camera", tint = Color.White)
                }

                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(CollageGridLayout.entries) { layoutOption ->
                        CollageLayoutChip(
                            layout = layoutOption,
                            selected = session.layout == layoutOption,
                            onClick = {
                                selectedMenuSlot = -1
                                session = session.switchLayout(layoutOption)
                            }
                        )
                    }
                }

                IconButton(onClick = { flashEnabled = !flashEnabled }) {
                    Icon(
                        imageVector = if (flashEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff,
                        contentDescription = "Toggle Flash",
                        tint = if (flashEnabled) Color(0xFFFACC15) else Color.White
                    )
                }
            }

            // Center CameraX Preview + Multi-Grid Overlay
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                if (!hasCameraPermission) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Camera permission is required for Multi-Grid Camera",
                            color = Color.White,
                            fontSize = 14.sp
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text("Allow Camera")
                        }
                    }
                } else {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(3f / 4f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xFF0E1117))
                    ) {
                        val previewView = remember { PreviewView(context) }

                        DisposableEffect(lifecycleOwner, useFrontCamera) {
                            val providerFuture = ProcessCameraProvider.getInstance(context)
                            val executor = ContextCompat.getMainExecutor(context)
                            var cameraProvider: ProcessCameraProvider? = null
                            providerFuture.addListener({
                                runCatching {
                                    cameraProvider = providerFuture.get()
                                    val preview = Preview.Builder().build().also {
                                        it.surfaceProvider = previewView.surfaceProvider
                                    }
                                    val selector = if (useFrontCamera) {
                                        CameraSelector.DEFAULT_FRONT_CAMERA
                                    } else {
                                        CameraSelector.DEFAULT_BACK_CAMERA
                                    }
                                    cameraProvider?.unbindAll()
                                    cameraProvider?.bindToLifecycle(
                                        lifecycleOwner,
                                        selector,
                                        preview,
                                        imageCapture
                                    )
                                }.onFailure { err ->
                                    Log.e(TAG_COLLAGE_CAMERA, "Camera bind failed", err)
                                    errorMessage = "Camera preview unavailable"
                                }
                            }, executor)

                            onDispose {
                                runCatching { cameraProvider?.unbindAll() }
                            }
                        }

                        AndroidView(
                            factory = { previewView },
                            modifier = Modifier.fillMaxSize()
                        )

                        // Multi-grid slots rendered over live CameraX preview
                        val frameW = maxWidth
                        val frameH = maxHeight
                        session.layout.slots.forEachIndexed { idx, slot ->
                            val filledUri = session.filledSlotUris[idx]
                            val isActive = idx == session.activeSlotIndex
                            val cellWidth = frameW * slot.widthFraction
                            val cellHeight = frameH * slot.heightFraction
                            val offsetX = frameW * slot.left
                            val offsetY = frameH * slot.top

                            Box(
                                modifier = Modifier
                                    .offset(x = offsetX, y = offsetY)
                                    .size(width = cellWidth, height = cellHeight)
                                    .border(
                                        width = if (!session.layout.isSingleFrame) {
                                            if (isActive && filledUri == null) 2.5.dp else 1.dp
                                        } else {
                                            0.dp
                                        },
                                        color = when {
                                            session.layout.isSingleFrame -> Color.Transparent
                                            isActive && filledUri == null -> Color(0xFF38BDF8)
                                            else -> Color.White.copy(alpha = 0.85f)
                                        }
                                    )
                                    .clickable {
                                        if (filledUri != null) {
                                            selectedMenuSlot = if (selectedMenuSlot == idx) -1 else idx
                                        } else {
                                            selectedMenuSlot = -1
                                            session = session.copy(activeSlotIndex = idx)
                                        }
                                    }
                            ) {
                                if (filledUri != null) {
                                    AsyncImage(
                                        model = Uri.parse(filledUri),
                                        contentDescription = "Slot ${idx + 1}",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    if (selectedMenuSlot == idx) {
                                        Row(
                                            modifier = Modifier
                                                .align(Alignment.Center)
                                                .clip(RoundedCornerShape(20.dp))
                                                .background(Color.Black.copy(alpha = 0.78f))
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            IconButton(
                                                onClick = {
                                                    selectedMenuSlot = -1
                                                    session = session.clearSlot(idx)
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Refresh,
                                                    contentDescription = "Retake Slot",
                                                    tint = Color.White,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    selectedMenuSlot = -1
                                                    session = session.clearSlot(idx)
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Delete,
                                                    contentDescription = "Clear Slot",
                                                    tint = Color(0xFFEF4444),
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                } else if (!session.layout.isSingleFrame && !isActive) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(Color.Black.copy(alpha = 0.52f))
                                    )
                                }
                            }
                        }

                        // Slot progress & Done pill when multi-grid is active
                        if (!session.layout.isSingleFrame) {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color.Black.copy(alpha = 0.65f))
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = "${session.filledCount}/${session.layout.slotCount}",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                if (session.filledCount > 0) {
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(
                                                if (session.isComplete) Color(0xFF10B981)
                                                else Color(0xFF38BDF8)
                                            )
                                            .clickable { finalizeCollageExport() }
                                            .padding(horizontal = 12.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = "Done",
                                            tint = Color.Black,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Done",
                                            color = Color.Black,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        if (isCompositing) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.6f)),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = Color.White)
                            }
                        }
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage!!,
                    color = Color(0xFFEF4444),
                    fontSize = 12.sp,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(bottom = 4.dp)
                )
            }

            // Bottom Control Deck: Gallery + Double-Ring Shutter + Flip Camera
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0x33FFFFFF))
                        .border(1.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                        .clickable { slotGalleryLauncher.launch("image/*") },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PhotoLibrary,
                        contentDescription = "Gallery",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // Double-ring Shutter
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .border(4.dp, Color.White, CircleShape)
                        .clickable(enabled = hasCameraPermission && !isCompositing) {
                            triggerShutter()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val innerColor = when {
                        isLiveBurstRunning -> Color(0xFF38BDF8)
                        session.mode == CollageCaptureMode.VIDEO -> Color(0xFFEF4444)
                        else -> Color.White
                    }
                    Box(
                        modifier = Modifier
                            .size(58.dp)
                            .clip(CircleShape)
                            .background(innerColor)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(Color(0x33FFFFFF))
                        .clickable { useFrontCamera = !useFrontCamera },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.FlipCameraAndroid,
                        contentDescription = "Flip Camera",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            // Bottom Mode Selector Strip: Live | Photo | Video
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CollageCaptureMode.entries.forEach { modeOption ->
                    val active = session.mode == modeOption
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 10.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (active) Color.White else Color.Transparent)
                            .clickable { session = session.copy(mode = modeOption) }
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = modeOption.label,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) Color.Black else Color.White.copy(alpha = 0.78f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CollageLayoutChip(
    layout: CollageGridLayout,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bgColor = if (selected) Color.White else Color(0x44222222)
    val inkColor = if (selected) Color.Black else Color.White

    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(bgColor)
            .border(
                width = 1.dp,
                color = if (selected) Color.White else Color.White.copy(alpha = 0.35f),
                shape = CircleShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (layout == CollageGridLayout.GRID_OFF) {
            Icon(
                imageVector = Icons.Default.Block,
                contentDescription = layout.displayName,
                tint = inkColor,
                modifier = Modifier.size(18.dp)
            )
        } else {
            Canvas(modifier = Modifier.size(18.dp)) {
                val stroke = Stroke(width = 1.5.dp.toPx())
                layout.slots.forEach { slot ->
                    drawRect(
                        color = inkColor,
                        topLeft = Offset(slot.left * size.width, slot.top * size.height),
                        size = Size(slot.widthFraction * size.width, slot.heightFraction * size.height),
                        style = stroke
                    )
                }
            }
        }
    }
}
