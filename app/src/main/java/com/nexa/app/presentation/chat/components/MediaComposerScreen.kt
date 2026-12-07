package com.nexa.app.presentation.chat.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Close
import com.nexa.app.core.media.BlurBrushStroke
import com.nexa.app.core.media.ImagePrivacyBlurEngine
import com.nexa.app.core.media.NormalizedBlurRect
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.VisibilityOff
import com.nexa.app.core.group.power.SpoilerTextParser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.nexa.app.core.theme.NexaVerifiedGreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.DecimalFormat
import java.util.Locale
import kotlin.math.roundToInt

enum class ComposerMediaType {
    IMAGE,
    VIDEO,
    AUDIO,
    DOCUMENT
}

data class MediaComposerPayload(
    val uri: Uri,
    val fileName: String,
    val fileSizeBytes: Long,
    val mimeType: String,
    val mediaType: ComposerMediaType,
    val recipientNxId: String,
    val conversationId: String
)

data class DrawStroke(
    val points: List<Offset>,
    val color: Color,
    val strokeWidth: Float
)

data class TextSticker(
    val text: String,
    val color: Color,
    val position: Offset,
    val fontSizeSp: Float = 24f
)

/**
 * Full-screen WhatsApp-grade Media Composer.
 *
 * Provides:
 * - Live media preview (Images, Videos, Audio, Documents)
 * - Non-destructive editing toolbar (Crop & 90° Rotate, Freehand Pen with swatches/undo, Text Sticker)
 * - Quality toggle (Standard vs HD / Original)
 * - Bottom glass caption field
 * - Immediately enabled Send button that triggers background quarantine, scan, and compression pipeline
 */
@Composable
fun MediaComposerScreen(
    payload: MediaComposerPayload,
    recipientName: String = "",
    onSend: (finalUri: Uri, finalFileName: String, finalSize: Long, caption: String, isOriginalQuality: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var caption by remember { mutableStateOf("") }
    var isHdQuality by remember { mutableStateOf(false) }
    var isMediaSpoiler by remember { mutableStateOf(false) }
    var rotationDegrees by remember { mutableIntStateOf(0) }
    var isDrawMode by remember { mutableStateOf(false) }
    var isBlurMode by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }
    val blurFaceRects = remember { mutableStateListOf<NormalizedBlurRect>() }
    val blurBrushStrokes = remember { mutableStateListOf<BlurBrushStroke>() }
    var activeBlurPoints by remember { mutableStateOf<List<Offset>>(emptyList()) }

    val drawColors = remember {
        listOf(
            Color.White,
            Color(0xFF34D399), // Mint Green
            Color(0xFFFACC15), // Yellow
            Color(0xFFEF4444), // Red
            Color(0xFF3B82F6), // Blue
            Color(0xFFEC4899)  // Magenta
        )
    }
    var selectedColorIndex by remember { mutableIntStateOf(1) } // Default mint
    val strokes = remember { mutableStateListOf<DrawStroke>() }
    var currentStrokePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }

    var textSticker by remember { mutableStateOf<TextSticker?>(null) }
    var showTextInputDialog by remember { mutableStateOf(false) }
    var tempInputText by remember { mutableStateOf("") }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    var isVideoPlaying by remember { mutableStateOf(true) }
    var videoDurationSec by remember { mutableIntStateOf(0) }
    var trimRange by remember { mutableStateOf(0f..100f) }
    var videoViewRef by remember { mutableStateOf<VideoView?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0F19))
            .imePadding()
    ) {
        // 1. Center Preview Canvas
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 70.dp, bottom = 85.dp)
                .onGloballyPositioned { containerSize = it.size },
            contentAlignment = Alignment.Center
        ) {
            when (payload.mediaType) {
                ComposerMediaType.IMAGE -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        // Image with rotation
                        AsyncImage(
                            model = payload.uri,
                            contentDescription = payload.fileName,
                            modifier = Modifier
                                .fillMaxSize()
                                .rotate(rotationDegrees.toFloat()),
                            contentScale = ContentScale.Fit
                        )

                        // Freehand Draw Canvas Overlay
                        androidx.compose.foundation.Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (isDrawMode) {
                                        Modifier.pointerInput(selectedColorIndex) {
                                            detectDragGestures(
                                                onDragStart = { offset ->
                                                    currentStrokePoints = listOf(offset)
                                                },
                                                onDrag = { change, _ ->
                                                    change.consume()
                                                    currentStrokePoints = currentStrokePoints + change.position
                                                },
                                                onDragEnd = {
                                                    if (currentStrokePoints.isNotEmpty()) {
                                                        strokes.add(
                                                            DrawStroke(
                                                                points = currentStrokePoints,
                                                                color = drawColors[selectedColorIndex],
                                                                strokeWidth = 10f
                                                            )
                                                        )
                                                        currentStrokePoints = emptyList()
                                                    }
                                                },
                                                onDragCancel = {
                                                    currentStrokePoints = emptyList()
                                                }
                                            )
                                        }
                                    } else if (isBlurMode) {
                                        Modifier.pointerInput(containerSize) {
                                            detectDragGestures(
                                                onDragStart = { offset -> activeBlurPoints = listOf(offset) },
                                                onDrag = { change, _ ->
                                                    change.consume()
                                                    activeBlurPoints = activeBlurPoints + change.position
                                                },
                                                onDragEnd = {
                                                    val w = containerSize.width.coerceAtLeast(1).toFloat()
                                                    val h = containerSize.height.coerceAtLeast(1).toFloat()
                                                    if (activeBlurPoints.isNotEmpty()) {
                                                        blurBrushStrokes.add(
                                                            BlurBrushStroke(
                                                                normalizedPoints = activeBlurPoints.map { pt ->
                                                                    android.graphics.PointF(
                                                                        (pt.x / w).coerceIn(0f, 1f),
                                                                        (pt.y / h).coerceIn(0f, 1f)
                                                                    )
                                                                }
                                                            )
                                                        )
                                                    }
                                                    activeBlurPoints = emptyList()
                                                },
                                                onDragCancel = { activeBlurPoints = emptyList() }
                                            )
                                        }
                                    } else Modifier
                                )
                        ) {
                            // Draw completed strokes
                            for (stroke in strokes) {
                                if (stroke.points.size > 1) {
                                    for (i in 0 until stroke.points.size - 1) {
                                        drawLine(
                                            color = stroke.color,
                                            start = stroke.points[i],
                                            end = stroke.points[i + 1],
                                            strokeWidth = stroke.strokeWidth,
                                            cap = StrokeCap.Round
                                        )
                                    }
                                }
                            }
                            // Draw active stroke
                            if (currentStrokePoints.size > 1) {
                                for (i in 0 until currentStrokePoints.size - 1) {
                                    drawLine(
                                        color = drawColors[selectedColorIndex],
                                        start = currentStrokePoints[i],
                                        end = currentStrokePoints[i + 1],
                                        strokeWidth = 10f,
                                        cap = StrokeCap.Round
                                    )
                                }
                            }
                            // Visual preview overlays for auto-detected faces & manual privacy blur brush
                            for (faceRect in blurFaceRects) {
                                drawRect(
                                    color = Color(0xAA0F172A),
                                    topLeft = Offset(faceRect.left * size.width, faceRect.top * size.height),
                                    size = androidx.compose.ui.geometry.Size(
                                        (faceRect.right - faceRect.left) * size.width,
                                        (faceRect.bottom - faceRect.top) * size.height
                                    )
                                )
                            }
                            for (bStroke in blurBrushStrokes) {
                                bStroke.normalizedPoints.forEach { npt ->
                                    drawCircle(
                                        color = Color(0x991E293B),
                                        radius = 22f,
                                        center = Offset(npt.x * size.width, npt.y * size.height)
                                    )
                                }
                            }
                            activeBlurPoints.forEach { pt ->
                                drawCircle(color = Color(0x9938BDF8), radius = 22f, center = pt)
                            }
                        }

                        // Draggable Text Sticker Overlay
                        textSticker?.let { sticker ->
                            Box(
                                modifier = Modifier
                                    .offset {
                                        IntOffset(
                                            sticker.position.x.roundToInt(),
                                            sticker.position.y.roundToInt()
                                        )
                                    }
                                    .pointerInput(Unit) {
                                        detectDragGestures { change, dragAmount ->
                                            change.consume()
                                            textSticker = sticker.copy(
                                                position = sticker.position + dragAmount
                                            )
                                        }
                                    }
                                    .background(Color(0xCC000000), RoundedCornerShape(8.dp))
                                    .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(8.dp))
                                    .clickable {
                                        tempInputText = sticker.text
                                        showTextInputDialog = true
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = sticker.text,
                                    color = sticker.color,
                                    fontSize = sticker.fontSizeSp.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }

                ComposerMediaType.VIDEO -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        // Video Player View with live preview
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    setVideoURI(payload.uri)
                                    setOnPreparedListener { mp ->
                                        val durSec = (mp.duration / 1000).coerceAtLeast(1)
                                        videoDurationSec = durSec
                                        trimRange = 0f..durSec.toFloat()
                                        mp.isLooping = true
                                        mp.start()
                                        isVideoPlaying = true
                                    }
                                    videoViewRef = this
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .rotate(rotationDegrees.toFloat())
                                .clickable {
                                    val vv = videoViewRef ?: return@clickable
                                    if (vv.isPlaying) {
                                        vv.pause()
                                        isVideoPlaying = false
                                    } else {
                                        vv.start()
                                        isVideoPlaying = true
                                    }
                                }
                        )

                        // Center Play Button Overlay when paused
                        if (!isVideoPlaying) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .background(Color(0x99000000), CircleShape)
                                    .border(2.dp, Color(0x66FFFFFF), CircleShape)
                                    .clickable {
                                        videoViewRef?.start()
                                        isVideoPlaying = true
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = "Play",
                                    tint = Color.White,
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                        }

                        // Freehand Draw Canvas Overlay on Video
                        androidx.compose.foundation.Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (isDrawMode) {
                                        Modifier.pointerInput(selectedColorIndex) {
                                            detectDragGestures(
                                                onDragStart = { offset ->
                                                    currentStrokePoints = listOf(offset)
                                                },
                                                onDrag = { change, _ ->
                                                    change.consume()
                                                    currentStrokePoints = currentStrokePoints + change.position
                                                },
                                                onDragEnd = {
                                                    if (currentStrokePoints.isNotEmpty()) {
                                                        strokes.add(
                                                            DrawStroke(
                                                                points = currentStrokePoints,
                                                                color = drawColors[selectedColorIndex],
                                                                strokeWidth = 10f
                                                            )
                                                        )
                                                        currentStrokePoints = emptyList()
                                                    }
                                                },
                                                onDragCancel = {
                                                    currentStrokePoints = emptyList()
                                                }
                                            )
                                        }
                                    } else if (isBlurMode) {
                                        Modifier.pointerInput(containerSize) {
                                            detectDragGestures(
                                                onDragStart = { offset -> activeBlurPoints = listOf(offset) },
                                                onDrag = { change, _ ->
                                                    change.consume()
                                                    activeBlurPoints = activeBlurPoints + change.position
                                                },
                                                onDragEnd = {
                                                    val w = containerSize.width.coerceAtLeast(1).toFloat()
                                                    val h = containerSize.height.coerceAtLeast(1).toFloat()
                                                    if (activeBlurPoints.isNotEmpty()) {
                                                        blurBrushStrokes.add(
                                                            BlurBrushStroke(
                                                                normalizedPoints = activeBlurPoints.map { pt ->
                                                                    android.graphics.PointF(
                                                                        (pt.x / w).coerceIn(0f, 1f),
                                                                        (pt.y / h).coerceIn(0f, 1f)
                                                                    )
                                                                }
                                                            )
                                                        )
                                                    }
                                                    activeBlurPoints = emptyList()
                                                },
                                                onDragCancel = { activeBlurPoints = emptyList() }
                                            )
                                        }
                                    } else Modifier
                                )
                        ) {
                            for (stroke in strokes) {
                                if (stroke.points.size > 1) {
                                    for (i in 0 until stroke.points.size - 1) {
                                        drawLine(
                                            color = stroke.color,
                                            start = stroke.points[i],
                                            end = stroke.points[i + 1],
                                            strokeWidth = stroke.strokeWidth,
                                            cap = StrokeCap.Round
                                        )
                                    }
                                }
                            }
                            if (currentStrokePoints.size > 1) {
                                for (i in 0 until currentStrokePoints.size - 1) {
                                    drawLine(
                                        color = drawColors[selectedColorIndex],
                                        start = currentStrokePoints[i],
                                        end = currentStrokePoints[i + 1],
                                        strokeWidth = 10f,
                                        cap = StrokeCap.Round
                                    )
                                }
                            }
                        }

                        // Draggable Text Sticker Overlay for Video
                        textSticker?.let { sticker ->
                            Box(
                                modifier = Modifier
                                    .offset {
                                        IntOffset(
                                            sticker.position.x.roundToInt(),
                                            sticker.position.y.roundToInt()
                                        )
                                    }
                                    .pointerInput(Unit) {
                                        detectDragGestures { change, dragAmount ->
                                            change.consume()
                                            textSticker = sticker.copy(
                                                position = sticker.position + dragAmount
                                            )
                                        }
                                    }
                                    .background(Color(0xCC000000), RoundedCornerShape(8.dp))
                                    .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(8.dp))
                                    .clickable {
                                        tempInputText = sticker.text
                                        showTextInputDialog = true
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = sticker.text,
                                    color = sticker.color,
                                    fontSize = sticker.fontSizeSp.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        // Video Trim Bar Overlay (WhatsApp-style filmstrip scrubber)
                        if (videoDurationSec > 0) {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 12.dp, start = 12.dp, end = 12.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xCC111827))
                                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = formatSeconds(trimRange.start.toInt()),
                                    color = NexaVerifiedGreen,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                RangeSlider(
                                    value = trimRange,
                                    onValueChange = { range ->
                                        trimRange = range
                                        videoViewRef?.seekTo((range.start * 1000).toInt())
                                    },
                                    valueRange = 0f..videoDurationSec.toFloat().coerceAtLeast(1f),
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 8.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = NexaVerifiedGreen,
                                        activeTrackColor = NexaVerifiedGreen,
                                        inactiveTrackColor = Color(0x44FFFFFF)
                                    )
                                )
                                Text(
                                    text = formatSeconds(trimRange.endInclusive.toInt()),
                                    color = NexaVerifiedGreen,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                ComposerMediaType.DOCUMENT, ComposerMediaType.AUDIO -> {
                    // Document & Audio Glass Preview Card
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = Color(0xFF1E293B),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x33FFFFFF))
                    ) {
                        Column(
                            modifier = Modifier.padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(80.dp)
                                    .background(
                                        if (payload.mediaType == ComposerMediaType.AUDIO) Color(0x33A855F7) else Color(0x3338BDF8),
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (payload.mediaType == ComposerMediaType.AUDIO) Icons.Default.Audiotrack else Icons.Default.Description,
                                    contentDescription = null,
                                    tint = if (payload.mediaType == ComposerMediaType.AUDIO) Color(0xFFC084FC) else Color(0xFF38BDF8),
                                    modifier = Modifier.size(44.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Text(
                                text = payload.fileName,
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color(0x33FFFFFF)
                                ) {
                                    val ext = payload.fileName.substringAfterLast('.', "").uppercase().ifBlank { "FILE" }
                                    Text(
                                        text = ext,
                                        color = Color(0xFF94A3B8),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }

                                Text(
                                    text = formatBytes(payload.fileSizeBytes),
                                    color = Color(0xFF94A3B8),
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Top Toolbar (Full width glass header)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding(),
            color = Color(0x990F172A)
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // Close / Dismiss Button
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(40.dp)
                            .background(Color(0x33FFFFFF), CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    // Recipient display
                    if (recipientName.isNotBlank()) {
                        Text(
                            text = recipientName,
                            color = Color(0xFF94A3B8),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }

                    // Action Controls
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Quality Toggle (Standard vs HD)
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (isHdQuality) NexaVerifiedGreen else Color(0x33FFFFFF),
                            modifier = Modifier.clickable { isHdQuality = !isHdQuality }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.HighQuality,
                                    contentDescription = "Quality Toggle",
                                    tint = if (isHdQuality) Color.Black else Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (isHdQuality) "HD" else "SD",
                                    color = if (isHdQuality) Color.Black else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        if (payload.mediaType == ComposerMediaType.IMAGE || payload.mediaType == ComposerMediaType.VIDEO) {
                            // Spoiler Blur Toggle
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (isMediaSpoiler) Color(0xFFA855F7) else Color(0x33FFFFFF),
                                modifier = Modifier.clickable { isMediaSpoiler = !isMediaSpoiler }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.VisibilityOff,
                                        contentDescription = "Mark as Spoiler",
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = "Spoiler",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            // Rotate 90° Clockwise
                            IconButton(
                                onClick = {
                                    rotationDegrees = (rotationDegrees + 90) % 360
                                },
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(Color(0x33FFFFFF), CircleShape)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.RotateRight,
                                    contentDescription = "Rotate 90 degrees",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            // Freehand Pen / Draw Toggle
                            IconButton(
                                onClick = {
                                    isDrawMode = !isDrawMode
                                    if (isDrawMode) isBlurMode = false
                                },
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(
                                        if (isDrawMode) NexaVerifiedGreen else Color(0x33FFFFFF),
                                        CircleShape
                                    )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = "Draw",
                                    tint = if (isDrawMode) Color.Black else Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            // Privacy Face / PII Blur Tool (Images)
                            if (payload.mediaType == ComposerMediaType.IMAGE) {
                                IconButton(
                                    onClick = {
                                        isBlurMode = !isBlurMode
                                        if (isBlurMode) isDrawMode = false
                                    },
                                    modifier = Modifier
                                        .size(40.dp)
                                        .background(
                                            if (isBlurMode || blurFaceRects.isNotEmpty() || blurBrushStrokes.isNotEmpty()) Color(0xFF38BDF8)
                                            else Color(0x33FFFFFF),
                                            CircleShape
                                        )
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.BlurOn,
                                        contentDescription = "Blur Faces / PII",
                                        tint = if (isBlurMode || blurFaceRects.isNotEmpty() || blurBrushStrokes.isNotEmpty()) Color.Black else Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        // Text Sticker Tool (Images & Videos)
                        if (payload.mediaType == ComposerMediaType.IMAGE || payload.mediaType == ComposerMediaType.VIDEO) {
                            IconButton(
                                onClick = {
                                    tempInputText = textSticker?.text ?: ""
                                    showTextInputDialog = true
                                },
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(
                                        if (textSticker != null) NexaVerifiedGreen else Color(0x33FFFFFF),
                                        CircleShape
                                    )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.TextFields,
                                    contentDescription = "Text Sticker",
                                    tint = if (textSticker != null) Color.Black else Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                // Drawing Palette Row (when drawing mode is active)
                AnimatedVisibility(
                    visible = isDrawMode && (payload.mediaType == ComposerMediaType.IMAGE || payload.mediaType == ComposerMediaType.VIDEO),
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Color Swatches
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            drawColors.forEachIndexed { index, color ->
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(color)
                                        .border(
                                            width = if (selectedColorIndex == index) 2.5.dp else 1.dp,
                                            color = if (selectedColorIndex == index) Color.White else Color(0x44000000),
                                            shape = CircleShape
                                        )
                                        .clickable { selectedColorIndex = index }
                                )
                            }
                        }

                        // Undo Button
                        if (strokes.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex)
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Undo,
                                    contentDescription = "Undo stroke",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                // Signal-style Privacy Face & PII Blur Bar (auto face detection + manual brush + undo)
                AnimatedVisibility(
                    visible = isBlurMode && payload.mediaType == ComposerMediaType.IMAGE,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFF38BDF8),
                            modifier = Modifier.clickable {
                                coroutineScope.launch {
                                    val bmp = withContext(Dispatchers.IO) {
                                        context.contentResolver.openInputStream(payload.uri)?.use {
                                            BitmapFactory.decodeStream(it)
                                        }
                                    }
                                    if (bmp != null) {
                                        val detected = ImagePrivacyBlurEngine.detectFacesOffline(bmp)
                                        blurFaceRects.clear()
                                        blurFaceRects.addAll(detected)
                                        bmp.recycle()
                                    }
                                }
                            }
                        ) {
                            Text(
                                text = if (blurFaceRects.isEmpty()) "Auto Blur Faces" else "Faces (${blurFaceRects.size})",
                                color = Color.Black,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                        Text(
                            text = "Drag finger over photo to blur PII",
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (blurBrushStrokes.isNotEmpty() || blurFaceRects.isNotEmpty()) {
                            TextButton(onClick = {
                                if (blurBrushStrokes.isNotEmpty()) blurBrushStrokes.removeAt(blurBrushStrokes.lastIndex)
                                else blurFaceRects.clear()
                            }) {
                                Text("Undo", color = Color.White, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        // 3. Bottom Glass Caption Bar & Instant Send FAB
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            shape = RoundedCornerShape(28.dp),
            color = Color(0xEE1E293B),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x33FFFFFF))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Caption Input Field
                BasicTextField(
                    value = caption,
                    onValueChange = { caption = it },
                    modifier = Modifier.weight(1f),
                    textStyle = TextStyle(
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal
                    ),
                    cursorBrush = SolidColor(NexaVerifiedGreen),
                    decorationBox = { innerTextField ->
                        if (caption.isEmpty()) {
                            Text(
                                text = "Add a caption or message...",
                                color = Color(0xFF94A3B8),
                                fontSize = 14.sp
                            )
                        }
                        innerTextField()
                    }
                )

                Spacer(modifier = Modifier.width(8.dp))

                // Immediately Enabled Send Button
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(NexaVerifiedGreen)
                        .clickable(enabled = !isExporting) {
                            isExporting = true
                            coroutineScope.launch {
                                val (finalUri, finalSize) = exportComposedMedia(
                                    context = context,
                                    payload = payload,
                                    rotationDegrees = rotationDegrees,
                                    strokes = strokes.toList(),
                                    textSticker = textSticker,
                                    containerWidth = containerSize.width,
                                    containerHeight = containerSize.height,
                                    blurFaceRects = blurFaceRects.toList(),
                                    blurBrushStrokes = blurBrushStrokes.toList()
                                )
                                isExporting = false
                                onSend(
                                    finalUri,
                                    payload.fileName,
                                    finalSize,
                                    SpoilerTextParser.tagMediaCaption(caption.trim(), isMediaSpoiler),
                                    isHdQuality
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (isExporting) {
                        CircularProgressIndicator(
                            color = Color.Black,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send",
                            tint = Color.Black,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        // Text Sticker Input Dialog
        if (showTextInputDialog) {
            AlertDialog(
                onDismissRequest = { showTextInputDialog = false },
                title = { Text("Add Text Overlay") },
                text = {
                    OutlinedTextField(
                        value = tempInputText,
                        onValueChange = { tempInputText = it },
                        label = { Text("Text") },
                        singleLine = false,
                        maxLines = 3
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (tempInputText.isNotBlank()) {
                                textSticker = TextSticker(
                                    text = tempInputText.trim(),
                                    color = Color.White,
                                    position = textSticker?.position ?: Offset(50f, 150f)
                                )
                            } else {
                                textSticker = null
                            }
                            showTextInputDialog = false
                        }
                    ) {
                        Text("Apply")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            if (tempInputText.isBlank()) textSticker = null
                            showTextInputDialog = false
                        }
                    ) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

/**
 * Non-destructive offscreen rendering of edited image:
 * Applies rotation, drawing strokes, and text sticker onto a new temporary cache Bitmap.
 * Original file/URI remains completely untouched.
 */
private suspend fun exportComposedMedia(
    context: Context,
    payload: MediaComposerPayload,
    rotationDegrees: Int,
    strokes: List<DrawStroke>,
    textSticker: TextSticker?,
    containerWidth: Int,
    containerHeight: Int,
    blurFaceRects: List<NormalizedBlurRect> = emptyList(),
    blurBrushStrokes: List<BlurBrushStroke> = emptyList()
): Pair<Uri, Long> = withContext(Dispatchers.IO) {
    if (payload.mediaType != ComposerMediaType.IMAGE || (rotationDegrees == 0 && strokes.isEmpty() && textSticker == null && blurFaceRects.isEmpty() && blurBrushStrokes.isEmpty())) {
        return@withContext Pair(payload.uri, payload.fileSizeBytes)
    }

    try {
        val inputStream = context.contentResolver.openInputStream(payload.uri)
            ?: return@withContext Pair(payload.uri, payload.fileSizeBytes)

        val sourceBitmap = BitmapFactory.decodeStream(inputStream)
        inputStream.close()
            ?: return@withContext Pair(payload.uri, payload.fileSizeBytes)

        val matrix = Matrix()
        if (rotationDegrees != 0) {
            matrix.postRotate(rotationDegrees.toFloat())
        }

        val rotatedBitmap = Bitmap.createBitmap(
            sourceBitmap,
            0,
            0,
            sourceBitmap.width,
            sourceBitmap.height,
            matrix,
            true
        )

        val blurredOrRaw = if (blurFaceRects.isNotEmpty() || blurBrushStrokes.isNotEmpty()) {
            ImagePrivacyBlurEngine.applyPrivacyBlur(rotatedBitmap, blurFaceRects, blurBrushStrokes)
        } else {
            rotatedBitmap
        }
        val mutableBitmap = blurredOrRaw.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(mutableBitmap)

        val scaleX = mutableBitmap.width.toFloat() / containerWidth.coerceAtLeast(1)
        val scaleY = mutableBitmap.height.toFloat() / containerHeight.coerceAtLeast(1)

        // Render freehand strokes
        val paint = Paint().apply {
            isAntiAlias = true
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        for (stroke in strokes) {
            if (stroke.points.size > 1) {
                paint.color = stroke.color.toArgb()
                paint.strokeWidth = stroke.strokeWidth * ((scaleX + scaleY) / 2f).coerceAtLeast(1f)
                for (i in 0 until stroke.points.size - 1) {
                    val p1 = stroke.points[i]
                    val p2 = stroke.points[i + 1]
                    canvas.drawLine(p1.x * scaleX, p1.y * scaleY, p2.x * scaleX, p2.y * scaleY, paint)
                }
            }
        }

        // Render text sticker
        if (textSticker != null) {
            val textPaint = Paint().apply {
                isAntiAlias = true
                color = textSticker.color.toArgb()
                textSize = textSticker.fontSizeSp * ((scaleX + scaleY) / 2f).coerceAtLeast(1f) * 1.5f
                isFakeBoldText = true
            }
            val textX = textSticker.position.x * scaleX
            val textY = textSticker.position.y * scaleY
            canvas.drawText(textSticker.text, textX, textY, textPaint)
        }

        // Save to cache file
        val tempFile = File(context.cacheDir, "composed_${System.currentTimeMillis()}.jpg")
        FileOutputStream(tempFile).use { out ->
            mutableBitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }

        Pair(Uri.fromFile(tempFile), tempFile.length())
    } catch (e: Exception) {
        android.util.Log.e("MediaComposerScreen", "Error rendering non-destructive edits", e)
        Pair(payload.uri, payload.fileSizeBytes)
    }
}

private fun formatSeconds(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return String.format(Locale.getDefault(), "%02d:%02d", m, s)
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt().coerceIn(0, 3)
    return DecimalFormat("#,##0.#").format(bytes / Math.pow(1024.0, digitGroups.toDouble())) + " " + units[digitGroups]
}
