package com.nexa.app.presentation.chat

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.nexa.app.NexaApplication
import com.nexa.app.core.ghost.GhostMessage
import com.nexa.app.core.ghost.GhostSessionManager
import com.nexa.app.core.ghost.GhostSessionState
import com.nexa.app.core.ghost.GhostTimelineItem
import com.nexa.app.core.security.ScreenshotDetector
import com.nexa.app.presentation.chat.components.ChatDateSeparator
import com.nexa.app.presentation.chat.components.ChatDateSeparatorFormatter
import com.nexa.app.presentation.chat.components.ChatOverflowAction
import com.nexa.app.presentation.chat.components.ForwardRecipientPickerSheet
import com.nexa.app.presentation.chat.components.ForwardTargetItem
import com.nexa.app.presentation.chat.components.GhostChatHeader
import com.nexa.app.presentation.chat.components.GhostChatInput
import com.nexa.app.presentation.chat.components.GhostMessageBubble
import com.nexa.app.presentation.chat.components.GhostScreenshotNotice
import com.nexa.app.presentation.chat.components.LeaveGhostChatDialog
import com.nexa.app.presentation.chat.components.NexaChatOverflowMenu
import com.nexa.app.presentation.chat.components.rememberCurrentLocalDateState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated Ephemeral Ghost Chat Screen.
 * Zero-storage, in-memory isolation, incognito keyboard, and mandatory screenshot detection.
 */
@Composable
fun GhostChatScreen(
    peerNxId: String,
    peerName: String,
    conversationId: String,
    onExitGhostMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    val ghostManager = remember { GhostSessionManager.getInstance() }
    val scope = rememberCoroutineScope()

    // Active session state from GhostSessionManager
    val sessionsMap by ghostManager.sessions.collectAsState()
    val session = sessionsMap[peerNxId] ?: GhostSessionState(peerNxId, peerName, conversationId)

    var inputText by remember { mutableStateOf("") }
    var replyingTo by remember { mutableStateOf<GhostMessage?>(null) }
    var editingMessage by remember { mutableStateOf<GhostMessage?>(null) }
    var messageToForward by remember { mutableStateOf<GhostMessage?>(null) }
    var showLeaveConfirmation by remember { mutableStateOf(false) }
    var isOverflowMenuOpen by remember { mutableStateOf(false) }

    val nexaApp = remember(context) { context.applicationContext as? NexaApplication }
    val allConversations by (
        nexaApp?.chatRepository?.getConversations() ?: kotlinx.coroutines.flow.flowOf(emptyList())
    ).collectAsState(initial = emptyList())
    val forwardTargets = remember(allConversations) {
        allConversations.map { conv ->
            val isGroup = conv.isGroup || conv.conversationId.contains("group", ignoreCase = true)
            ForwardTargetItem(
                conversationId = conv.conversationId,
                targetNxId = conv.participantNxId.ifBlank { conv.conversationId },
                displayName = conv.title?.takeIf { it.isNotBlank() } ?: conv.participantName,
                avatarUrl = conv.avatarUrl,
                isGroup = isGroup,
                isPinned = conv.isPinned,
                lastMessageTimestamp = conv.lastMessageTimestamp
            )
        }
    }

    val listState = rememberLazyListState()
    val currentLocalDate by rememberCurrentLocalDateState()

    // Enter Ghost Chat on launch
    LaunchedEffect(peerNxId) {
        ghostManager.enterGhostChat(peerNxId, peerName, conversationId)
    }

    // Auto-scroll to bottom on new message or screenshot notice
    val timelineItems = remember(session) {
        ghostManager.buildTimeline(session)
    }

    LaunchedEffect(timelineItems.size) {
        if (timelineItems.isNotEmpty()) {
            listState.animateScrollToItem(timelineItems.size - 1)
        }
    }

    // Intercept hardware and gesture back navigation -> trigger Leave Ghost Chat confirmation modal
    BackHandler(enabled = true) {
        showLeaveConfirmation = true
    }

    // Screenshot Detector: Mandatory ON for Ghost Chat!
    DisposableEffect(Unit) {
        val activity = context as? Activity
        val detector = activity?.let {
            ScreenshotDetector(it) {
                ghostManager.handleLocalScreenshotCaptured(peerNxId, peerName, conversationId)
            }
        }
        detector?.startListening()

        onDispose {
            detector?.stopListening()
        }
    }

    // Media Picker launcher: copies into ephemeral cacheDir/ghost_media/<peerNxId> so leaveChat shreds cleanly
    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val copied = withContext(Dispatchers.IO) {
                    val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
                    val mediaType = when {
                        mime.startsWith("image/") -> "IMAGE"
                        mime.startsWith("video/") -> "VIDEO"
                        mime.startsWith("audio/") -> "AUDIO"
                        else -> "DOCUMENT"
                    }
                    val rawName = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                        ?: "ghost_media"
                    val safeName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    val ghostDir = File(context.cacheDir, "ghost_media/$peerNxId").apply { mkdirs() }
                    val destFile = File(ghostDir, "ghost_${System.currentTimeMillis()}_$safeName")
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            destFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                    Triple(
                        if (destFile.exists()) destFile.absolutePath else uri.toString(),
                        mediaType,
                        Pair(rawName, if (destFile.exists()) destFile.length() else 0L)
                    )
                }
                ghostManager.sendGhostMessage(
                    peerNxId = peerNxId,
                    text = null,
                    mediaUri = copied.first,
                    mediaType = copied.second,
                    fileName = copied.third.first,
                    fileSizeBytes = copied.third.second
                )
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = if (isDark) Color(0xFF0F1216) else Color(0xFFF8FAFC),
        topBar = {
            Box(modifier = Modifier.statusBarsPadding()) {
                GhostChatHeader(
                    participantName = peerName,
                    isPeerTyping = session.isPeerTyping,
                    onBack = { showLeaveConfirmation = true },
                    onOverflowClick = { isOverflowMenuOpen = !isOverflowMenuOpen }
                )

                if (isOverflowMenuOpen) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        NexaChatOverflowMenu(
                            isGhostModeActive = true,
                            onActionSelected = { action ->
                                isOverflowMenuOpen = false
                                if (action == ChatOverflowAction.LEAVE_GHOST_CHAT) {
                                    showLeaveConfirmation = true
                                }
                            },
                            onDismiss = { isOverflowMenuOpen = false },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 60.dp, end = 16.dp)
                        )
                    }
                }
            }
        },
        bottomBar = {
            Box(modifier = Modifier.imePadding()) {
                GhostChatInput(
                    text = inputText,
                    replyingTo = replyingTo,
                    editingMessage = editingMessage,
                    onTextChanged = {
                        inputText = it
                        ghostManager.sendGhostTyping(peerNxId, it.isNotBlank())
                    },
                    onSendClicked = {
                        val editing = editingMessage
                        if (editing != null) {
                            val trimmed = inputText.trim()
                            if (trimmed.isNotBlank() && trimmed != editing.text?.trim()) {
                                ghostManager.editGhostMessage(peerNxId, editing.id, trimmed)
                            }
                            editingMessage = null
                            inputText = ""
                        } else if (inputText.isNotBlank()) {
                            ghostManager.sendGhostMessage(
                                peerNxId = peerNxId,
                                text = inputText.trim(),
                                replyTo = replyingTo
                            )
                            inputText = ""
                            replyingTo = null
                        }
                    },
                    onAttachClicked = {
                        mediaPickerLauncher.launch(arrayOf("*/*"))
                    },
                    onCancelReply = { replyingTo = null },
                    onCancelEdit = {
                        editingMessage = null
                        inputText = ""
                    }
                )
            }
        }
    ) { paddingValues ->
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.Bottom,
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            itemsIndexed(timelineItems, key = { _, item ->
                when (item) {
                    is GhostTimelineItem.MessageItem -> item.message.id
                    is GhostTimelineItem.ScreenshotNoticeItem -> item.event.id
                    is GhostTimelineItem.DateSeparatorItem -> item.dateText
                }
            }) { index, item ->
                val prevItem = timelineItems.getOrNull(index - 1)
                val prevTimestamp = when (prevItem) {
                    is GhostTimelineItem.MessageItem -> prevItem.message.timestamp
                    is GhostTimelineItem.ScreenshotNoticeItem -> prevItem.event.timestamp
                    else -> null
                }
                val currentTimestamp = when (item) {
                    is GhostTimelineItem.MessageItem -> item.message.timestamp
                    is GhostTimelineItem.ScreenshotNoticeItem -> item.event.timestamp
                    else -> null
                }
                if (currentTimestamp != null && (prevTimestamp == null || !ChatDateSeparatorFormatter.isSameCalendarDay(prevTimestamp, currentTimestamp))) {
                    ChatDateSeparator(timestamp = currentTimestamp, currentDate = currentLocalDate)
                }

                when (item) {
                    is GhostTimelineItem.MessageItem -> {
                        GhostMessageBubble(
                            message = item.message,
                            onReply = { replyingTo = it },
                            onEdit = { msg ->
                                editingMessage = msg
                                replyingTo = null
                                inputText = msg.text ?: ""
                            },
                            onSaveLocally = { msg ->
                                ghostManager.saveMediaLocally(context, msg) { success, resultMessage ->
                                    Toast.makeText(context, resultMessage ?: if (success) "Saved" else "Failed", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onDownloadMedia = { msg ->
                                ghostManager.setMediaLoading(peerNxId, msg.id, true)
                                scope.launch {
                                    kotlinx.coroutines.delay(800) // Fast download simulation into ephemeral cache
                                    ghostManager.markMediaDownloaded(peerNxId, msg.id)
                                }
                            },
                            onForward = { msg ->
                                messageToForward = msg
                            },
                            onDelete = { msg ->
                                ghostManager.deleteGhostMessage(peerNxId, msg.id, context)
                            }
                        )
                    }
                    is GhostTimelineItem.ScreenshotNoticeItem -> {
                        GhostScreenshotNotice(event = item.event)
                    }
                    is GhostTimelineItem.DateSeparatorItem -> Unit
                }
            }
        }
    }

    // Universal Leave Confirmation Modal
    if (showLeaveConfirmation) {
        LeaveGhostChatDialog(
            onStay = { showLeaveConfirmation = false },
            onLeaveChat = {
                showLeaveConfirmation = false
                ghostManager.leaveGhostChat(context, peerNxId)
                onExitGhostMode()
            }
        )
    }

    // Object-Level Contextual Forward Sheet
    val forwardMsg = messageToForward
    if (forwardMsg != null) {
        ForwardRecipientPickerSheet(
            targets = forwardTargets,
            onDismiss = { messageToForward = null },
            onConfirmForward = { selectedTargets ->
                messageToForward = null
                val payloadText = forwardMsg.text?.takeIf { it.isNotBlank() }
                    ?: forwardMsg.fileName?.let { "Forwarded file: $it" }
                    ?: "Forwarded message"
                scope.launch(Dispatchers.IO) {
                    val repo = nexaApp?.chatRepository
                    var sentCount = 0
                    if (repo != null) {
                        for (target in selectedTargets) {
                            val res = repo.sendMessage(target.targetNxId, payloadText)
                            if (res.isSuccess) sentCount++
                        }
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            if (sentCount > 0) "Forwarded to $sentCount chat(s)" else "Unable to forward right now",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        )
    }
}
