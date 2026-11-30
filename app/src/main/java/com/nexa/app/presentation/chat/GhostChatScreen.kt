package com.nexa.app.presentation.chat

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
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
import com.nexa.app.core.ghost.GhostMessage
import com.nexa.app.core.ghost.GhostSessionManager
import com.nexa.app.core.ghost.GhostSessionState
import com.nexa.app.core.ghost.GhostTimelineItem
import com.nexa.app.core.security.ScreenshotDetector
import com.nexa.app.presentation.chat.components.ChatDateSeparator
import com.nexa.app.presentation.chat.components.ChatDateSeparatorFormatter
import com.nexa.app.presentation.chat.components.ChatOverflowAction
import com.nexa.app.presentation.chat.components.GhostChatHeader
import com.nexa.app.presentation.chat.components.GhostChatInput
import com.nexa.app.presentation.chat.components.GhostMessageBubble
import com.nexa.app.presentation.chat.components.GhostScreenshotNotice
import com.nexa.app.presentation.chat.components.LeaveGhostChatDialog
import com.nexa.app.presentation.chat.components.NexaChatOverflowMenu
import com.nexa.app.presentation.chat.components.rememberCurrentLocalDateState
import kotlinx.coroutines.launch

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
    var showLeaveConfirmation by remember { mutableStateOf(false) }
    var isOverflowMenuOpen by remember { mutableStateOf(false) }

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

    // Media Picker launcher
    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val fileName = uri.lastPathSegment ?: "ghost_media"
            val type = if (uri.toString().contains("image", ignoreCase = true)) "IMAGE" else "DOCUMENT"
            ghostManager.sendGhostMessage(
                peerNxId = peerNxId,
                text = null,
                mediaUri = uri.toString(),
                mediaType = type,
                fileName = fileName,
                fileSizeBytes = 1024L * 1024L
            )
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
                            onDelete = { msg ->
                                ghostManager.leaveGhostChat(context, peerNxId)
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
}
