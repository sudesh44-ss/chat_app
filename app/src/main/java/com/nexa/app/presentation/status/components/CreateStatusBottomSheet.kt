package com.nexa.app.presentation.status.components

import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.nexa.app.core.media.MediaCompressionMode
import com.nexa.app.core.media.OnDeviceMediaCompressor
import com.nexa.app.core.security.OnDeviceMediaSecurityScanner
import com.nexa.app.core.theme.NexaCyan80
import com.nexa.app.core.util.FileShredder
import com.nexa.app.presentation.camera.CollageGridLayout
import com.nexa.app.presentation.camera.NexaCollageCameraScreen
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateStatusBottomSheet(
    onDismiss: () -> Unit,
    onCreateTextStatus: (text: String) -> Unit,
    onCreateMediaStatus: (uri: String, caption: String, type: String) -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var showOptionPicker by remember { mutableStateOf(true) }
    var showTextComposer by remember { mutableStateOf(false) }
    var textInput by remember { mutableStateOf("") }
    var textBackground by remember { mutableStateOf("Classic") }
    var textColor by remember { mutableStateOf("White") }

    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }
    var selectedVideoUri by remember { mutableStateOf<Uri?>(null) }
    var showCollageCamera by remember { mutableStateOf(false) }
    var mediaCaption by remember { mutableStateOf("") }
    var showMusicUnavailable by remember { mutableStateOf(false) }
    var videoFormatErrorMessage by remember { mutableStateOf<String?>(null) }
    var isOptimizingVideo by remember { mutableStateOf(false) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            selectedImageUri = uri
            showOptionPicker = false
        } else {
            onDismiss()
        }
    }

    // Strict validation for .mp4 and .mkv video formats
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val mimeType = context.contentResolver.getType(uri) ?: ""
            val fileName = getFileName(context, uri) ?: uri.lastPathSegment ?: ""
            val extension = fileName.substringAfterLast('.', "").lowercase()

            val isMp4 = mimeType.equals("video/mp4", ignoreCase = true) || extension == "mp4"
            val isMkv = mimeType.equals("video/x-matroska", ignoreCase = true) ||
                    mimeType.equals("video/mkv", ignoreCase = true) ||
                    extension == "mkv"

            if (!isMp4 && !isMkv) {
                videoFormatErrorMessage = "Only MP4 and MKV videos are supported for Status."
                showOptionPicker = false
            } else {
                selectedVideoUri = uri
                showOptionPicker = false
            }
        } else {
            onDismiss()
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap: Bitmap? ->
        if (bitmap != null) {
            val uri = bitmapToCacheUri(bitmap, context)
            if (uri != null) {
                selectedImageUri = uri
                showOptionPicker = false
            } else {
                onDismiss()
            }
        } else {
            onDismiss()
        }
    }

    // 1. Initial Selection Sheet: "Create a status"
    if (showCollageCamera) {
        Dialog(
            onDismissRequest = {
                showCollageCamera = false
                onDismiss()
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            NexaCollageCameraScreen(
                initialLayout = CollageGridLayout.GRID_OFF,
                onImageCaptured = { uri ->
                    showCollageCamera = false
                    selectedImageUri = uri
                },
                onVideoCaptured = { uri ->
                    showCollageCamera = false
                    selectedVideoUri = uri
                },
                onDismiss = {
                    showCollageCamera = false
                    onDismiss()
                }
            )
        }
    }

    if (showOptionPicker) {
        ModalBottomSheet(onDismissRequest = onDismiss) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Create a status",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(bottom = 6.dp)
                )

                StatusOptionRow("Camera", Icons.Default.CameraAlt) {
                    showOptionPicker = false
                    showCollageCamera = true
                }

                StatusOptionRow("Gallery", Icons.Default.Image) {
                    showOptionPicker = false
                    imagePicker.launch("image/*")
                }

                StatusOptionRow("Text", Icons.Default.TextFields) {
                    showOptionPicker = false
                    showTextComposer = true
                }

                StatusOptionRow("Music", Icons.Default.MusicNote) {
                    showOptionPicker = false
                    showMusicUnavailable = true
                }

                StatusOptionRow("Video", Icons.Default.VideoLibrary) {
                    showOptionPicker = false
                    videoPicker.launch("video/*")
                }
            }
        }
    }

    // 2. Text Status Composer Sheet
    if (showTextComposer) {
        ModalBottomSheet(
            onDismissRequest = {
                showTextComposer = false
                onDismiss()
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Text Status",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )

                OutlinedTextField(
                    value = textInput,
                    onValueChange = { textInput = it },
                    placeholder = { Text("What's on your mind?") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    maxLines = 6,
                    shape = RoundedCornerShape(12.dp)
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Classic", "Soft", "Dark").forEach { option ->
                        TextButton(
                            onClick = { textBackground = option },
                            modifier = Modifier.background(
                                if (textBackground == option) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                else Color.Transparent,
                                RoundedCornerShape(12.dp)
                            )
                        ) {
                            Text(option)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("White", "Black", "Cyan").forEach { option ->
                        TextButton(
                            onClick = { textColor = option },
                            modifier = Modifier.background(
                                if (textColor == option) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                else Color.Transparent,
                                RoundedCornerShape(12.dp)
                            )
                        ) {
                            Text(option)
                        }
                    }
                }

                Button(
                    onClick = {
                        val text = textInput.trim()
                        if (text.isNotBlank()) {
                            onCreateTextStatus(text)
                            showTextComposer = false
                            onDismiss()
                        }
                    },
                    enabled = textInput.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Post status")
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // 3. Image Media Preview Sheet
    selectedImageUri?.let { uri ->
        ModalBottomSheet(
            onDismissRequest = {
                selectedImageUri = null
                onDismiss()
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Image Preview",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = uri,
                        contentDescription = "Selected Image",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                OutlinedTextField(
                    value = mediaCaption,
                    onValueChange = { mediaCaption = it },
                    placeholder = { Text("Add a caption...") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                Button(
                    onClick = {
                        onCreateMediaStatus(uri.toString(), mediaCaption.trim(), "IMAGE")
                        selectedImageUri = null
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Post status")
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // 4. Video Media Preview Sheet (with Post-Tap Compression Pipeline)
    selectedVideoUri?.let { uri ->
        ModalBottomSheet(
            onDismissRequest = {
                if (!isOptimizingVideo) {
                    selectedVideoUri = null
                    onDismiss()
                }
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Video Preview",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = uri,
                        contentDescription = "Selected Video",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                OutlinedTextField(
                    value = mediaCaption,
                    onValueChange = { mediaCaption = it },
                    placeholder = { Text("Add a caption...") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !isOptimizingVideo,
                    shape = RoundedCornerShape(12.dp)
                )

                Button(
                    onClick = {
                        isOptimizingVideo = true
                        coroutineScope.launch {
                            try {
                                val statusMediaDir = File(context.filesDir, "status_media").apply { if (!exists()) mkdirs() }
                                val mime = context.contentResolver.getType(uri) ?: ""
                                val isMkv = mime.contains("matroska", ignoreCase = true) ||
                                        uri.lastPathSegment?.endsWith(".mkv", ignoreCase = true) == true
                                val extension = if (isMkv) "mkv" else "mp4"
                                val rawFile = File(statusMediaDir, "STATUS_RAW_${System.currentTimeMillis()}.$extension")

                                withContext(Dispatchers.IO) {
                                    context.contentResolver.openInputStream(uri)?.use { input ->
                                        FileOutputStream(rawFile).use { output ->
                                            input.copyTo(output)
                                        }
                                    }
                                }

                                // Gate 1: Security scan
                                val scanner = OnDeviceMediaSecurityScanner(context)
                                val scanReport = scanner.scanFile(rawFile, rawFile.name)
                                if (!scanReport.isSafe) {
                                    FileShredder.shred(rawFile)
                                    isOptimizingVideo = false
                                    videoFormatErrorMessage = "Video security scan failed: ${scanReport.reason ?: "Unsafe media file"}"
                                    return@launch
                                }

                                // Gate 2: Media compressor
                                val compressor = OnDeviceMediaCompressor(context)
                                val compressionResult = compressor.processMedia(
                                    sourceFile = rawFile,
                                    fileName = rawFile.name,
                                    mode = MediaCompressionMode.SMART_DEFAULT
                                )
                                val finalFile = compressionResult.getOrNull()?.processedFile ?: rawFile

                                val finalUriString = Uri.fromFile(finalFile).toString()
                                onCreateMediaStatus(finalUriString, mediaCaption.trim(), "VIDEO")
                                isOptimizingVideo = false
                                selectedVideoUri = null
                                onDismiss()
                            } catch (e: Exception) {
                                android.util.Log.e("CreateStatus", "Error processing video status", e)
                                isOptimizingVideo = false
                                videoFormatErrorMessage = "Failed to process video: ${e.message}"
                            }
                        }
                    },
                    enabled = !isOptimizingVideo,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isOptimizingVideo) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Optimizing & compressing video...")
                        }
                    } else {
                        Text("Post status")
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // 5. Video Optimization & Compression Modal Progress Dialog
    if (isOptimizingVideo) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
        ) {
            NexaGlassSurface(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.padding(24.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    CircularProgressIndicator(
                        color = NexaCyan80,
                        modifier = Modifier.size(40.dp),
                        strokeWidth = 3.dp
                    )
                    Text(
                        text = "Optimizing & compressing video...",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    // 6. Unsupported Format Alert Dialog
    if (videoFormatErrorMessage != null) {
        AlertDialog(
            onDismissRequest = {
                videoFormatErrorMessage = null
                onDismiss()
            },
            title = { Text("Unsupported Format") },
            text = { Text(videoFormatErrorMessage ?: "") },
            confirmButton = {
                TextButton(
                    onClick = {
                        videoFormatErrorMessage = null
                        onDismiss()
                    }
                ) {
                    Text("OK")
                }
            }
        )
    }

    // 7. Music Status Notice Dialog
    if (showMusicUnavailable) {
        AlertDialog(
            onDismissRequest = {
                showMusicUnavailable = false
                onDismiss()
            },
            title = { Text("Music status unavailable") },
            text = {
                Text("This build does not support posting music as a status item yet. The status engine supports text, image, and video status updates.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showMusicUnavailable = false
                        onDismiss()
                    }
                ) {
                    Text("OK")
                }
            }
        )
    }
}

@Composable
private fun StatusOptionRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(vertical = 12.dp, horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun getFileName(context: android.content.Context, uri: Uri): String? {
    if (uri.scheme == "content") {
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    return cursor.getString(nameIndex)
                }
            }
        } catch (_: Exception) {}
    }
    return uri.lastPathSegment
}

private fun bitmapToCacheUri(bitmap: Bitmap, context: android.content.Context): Uri? {
    return try {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        val file = File.createTempFile("nexa_status_", ".png", context.cacheDir)
        FileOutputStream(file).use { output ->
            output.write(stream.toByteArray())
        }
        FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    } catch (_: Exception) {
        null
    }
}
