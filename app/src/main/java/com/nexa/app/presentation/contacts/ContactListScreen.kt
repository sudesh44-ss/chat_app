package com.nexa.app.presentation.contacts

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.nexa.app.core.contacts.ContactsProviderHelper
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.domain.model.DeviceContact
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.viewer.FullScreenProfilePhotoViewerDialog
import com.nexa.app.presentation.common.viewer.ProfileImageViewerDialog
import com.nexa.app.presentation.common.viewer.QuickContactAvatarPopover
import com.nexa.app.presentation.common.viewer.QuickContactPopoverState
import com.nexa.app.presentation.common.viewer.NotOnNexaInviteDialog
import com.nexa.app.presentation.common.viewer.StartCallServiceDialog
import com.nexa.app.presentation.contacts.components.AddContactByPhoneDialog
import com.nexa.app.presentation.contacts.components.AddContactDialog
import com.nexa.app.presentation.contacts.components.EditNicknameDialog
import com.nexa.app.presentation.contacts.components.InviteContactProfileSheet
import com.nexa.app.presentation.contacts.components.PeerProfileDialog
import kotlinx.coroutines.launch

/**
 * Dedicated Contacts screen displaying device address-book contacts,
 * real-time NEXA user discovery, permission management, and contact addition.
 *
 * Strict Privacy: Full address-book entries are never uploaded or stored on any cloud server.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactListScreen(
    viewModel: ContactViewModel,
    onBack: () -> Unit = {},
    onStartChat: (nxId: String, participantName: String) -> Unit,
    onNavigateToPending: () -> Unit,
    onStartCall: ((nxId: String, isVideo: Boolean) -> Unit)? = null,
    onOpenPeerProfile: ((nxId: String, participantName: String) -> Unit)? = null,
    onOpenDeviceContactProfile: ((DeviceContact) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val uiState by viewModel.uiState.collectAsState()
    var showAddPhoneDialog by remember { mutableStateOf(false) }
    var showAddNxIdDialog by remember { mutableStateOf(false) }
    var contactForNicknameEdit by remember { mutableStateOf<ContactEntity?>(null) }
    var contactForProfileView by remember { mutableStateOf<ContactEntity?>(null) }
    var activeViewerPhoto by remember { mutableStateOf<Any?>(null) }
    var popoverState by remember { mutableStateOf<QuickContactPopoverState?>(null) }
    var popoverMutualContact by remember { mutableStateOf<ContactEntity?>(null) }
    var popoverInviteDeviceContact by remember { mutableStateOf<DeviceContact?>(null) }
    var inviteProfileContact by remember { mutableStateOf<DeviceContact?>(null) }
    var callConfirmTarget by remember { mutableStateOf<QuickContactPopoverState?>(null) }
    var invitePromptTarget by remember { mutableStateOf<DeviceContact?>(null) }
    var fullScreenPhotoTarget by remember { mutableStateOf<QuickContactPopoverState?>(null) }
    var pendingCallNxId by remember { mutableStateOf<String?>(null) }
    var pendingCallIsVideo by remember { mutableStateOf(false) }
    var devicePreviewPopup by remember { mutableStateOf<com.nexa.app.presentation.qr.QrScannedProfilePreview?>(null) }
    var isDevicePreviewFollowBusy by remember { mutableStateOf(false) }
    var devicePreviewFollowError by remember { mutableStateOf<String?>(null) }
    var inlineFollowBusyNxIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var locallySentRequestNxIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
    val nexaApp = context.applicationContext as? com.nexa.app.NexaApplication
    val activeFollowingIds by remember(nexaApp) {
        nexaApp?.followRepository?.observeActiveFollowingIds() ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsState(initial = emptyList())
    val activeConversations by remember(nexaApp) {
        nexaApp?.chatRepository?.getConversations() ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsState(initial = emptyList())
    val activeFollowingSet = remember(activeFollowingIds) {
        activeFollowingIds.map { it.trim().uppercase() }.toSet()
    }
    val activeChatParticipantSet = remember(activeConversations) {
        activeConversations
            .filter { chat ->
                if (chat.chatType == "GROUP" || chat.participantNxId.isBlank()) return@filter false
                val preview = chat.lastMessageText.trim()
                preview.isNotBlank() &&
                    preview != "Conversation started" &&
                    preview != "Request sent · Waiting for acceptance" &&
                    preview != "⏳ Request Sent · Waiting for acceptance" &&
                    preview != "Cancelled · Not connected yet"
            }
            .map { it.participantNxId.trim().uppercase() }
            .toSet()
    }
    LaunchedEffect(uiState.mutualFriends, uiState.pendingSent, activeFollowingSet, activeChatParticipantSet) {
        val settledIds = (
            uiState.mutualFriends.map { it.nxId.trim().uppercase() } +
                uiState.pendingSent.map { it.nxId.trim().uppercase() } +
                activeFollowingSet +
                activeChatParticipantSet
            ).toSet()
        if (locallySentRequestNxIds.any { it in settledIds }) {
            locallySentRequestNxIds = locallySentRequestNxIds - settledIds
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current

    val openPeerOrProfilePreviewPopup: (nxId: String, fallbackName: String, localPhone: String?) -> Unit = { nxId, fallbackName, localPhone ->
        coroutineScope.launch {
            val app = context.applicationContext as? com.nexa.app.NexaApplication
            val followRepo = app?.followRepository
            val isMutualFollow = runCatching { followRepo?.isMutualFollow(nxId) ?: false }.getOrDefault(false)
            val isConnected = com.nexa.app.presentation.qr.QrProfilePrivacyEvaluator.isPeerActivelyConnectedInNexa(
                nxId = nxId,
                mutualContacts = uiState.mutualFriends,
                isMutualFollow = isMutualFollow
            )
            if (isConnected) {
                onStartChat(nxId, fallbackName)
            } else {
                val found = (app?.contactRepository?.lookupUserOnNexa(nxId, null)
                    as? com.nexa.app.domain.repository.NexaUserLookupResult.Found)
                    ?: com.nexa.app.domain.repository.NexaUserLookupResult.Found(
                        nxId = nxId,
                        displayName = fallbackName,
                        phoneNumber = localPhone,
                        isPhoneSharedByPeer = false
                    )
                val preview = com.nexa.app.presentation.qr.QrProfilePrivacyEvaluator.resolveFromManualLookup(
                    found = found,
                    enteredDisplayName = null,
                    contactRepository = app?.contactRepository,
                    followRepository = followRepo,
                    isPhoneMatchedInLocalBook = !localPhone.isNullOrBlank()
                )
                devicePreviewFollowError = null
                isDevicePreviewFollowBusy = false
                devicePreviewPopup = preview
            }
        }
    }

    val sendSmsInvite: (DeviceContact) -> Unit = { target ->
        val inviteIntent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("smsto:${target.normalizedNumber}")
            putExtra("sms_body", "Hey! Connect with me on NEXA, the private end-to-end encrypted messenger.")
        }
        runCatching { context.startActivity(inviteIntent) }
            .onFailure {
                val fallbackShare = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Hey! Connect with me on NEXA, the private end-to-end encrypted messenger.")
                }
                runCatching { context.startActivity(Intent.createChooser(fallbackShare, "Invite ${target.displayName} to NEXA")) }
            }
    }

    val openSystemDialer: (String) -> Unit = { phone ->
        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phone)}"))
        runCatching { context.startActivity(dialIntent) }
    }

    val shareInviteLink: (DeviceContact) -> Unit = { target ->
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(
                Intent.EXTRA_TEXT,
                "Hey ${target.displayName}! Let's chat privately with E2EE on NEXA."
            )
        }
        runCatching { context.startActivity(Intent.createChooser(shareIntent, "Invite ${target.displayName} to NEXA")) }
    }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val targetNxId = pendingCallNxId
        val isVideo = pendingCallIsVideo
        val hasAudio = perms[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasCamera = !isVideo ||
            perms[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        pendingCallNxId = null
        if (hasAudio && hasCamera && !targetNxId.isNullOrBlank()) {
            onStartCall?.invoke(targetNxId, isVideo)
        }
    }

    val triggerCall: (String, Boolean) -> Unit = { targetNxId, isVideo ->
        val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasCamera = !isVideo || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (hasAudio && hasCamera) {
            onStartCall?.invoke(targetNxId, isVideo)
        } else {
            pendingCallNxId = targetNxId
            pendingCallIsVideo = isVideo
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (isVideo) perms.add(Manifest.permission.CAMERA)
            callPermissionLauncher.launch(perms.toTypedArray())
        }
    }

    popoverState?.let { state ->
        val capturedMutual = popoverMutualContact
        val capturedDeviceContact = popoverInviteDeviceContact
        QuickContactAvatarPopover(
            contactName = state.contactName,
            avatarUrl = state.avatarUrl,
            deviceContactPhotoUri = state.deviceContactPhotoUri,
            isGroup = state.isGroup,
            isFromChatHeader = false,
            isPeerOnline = state.isPeerOnline,
            isPeerTyping = state.isPeerTyping,
            isNexaUser = state.isNexaUser,
            subtitleTag = state.subtitleTag,
            onDismiss = { popoverState = null },
            onPhotoClick = {
                popoverState = null
                fullScreenPhotoTarget = state
            },
            onOpenChat = if (state.isNexaUser && !state.nxId.isNullOrBlank()) {
                {
                    popoverState = null
                    openPeerOrProfilePreviewPopup(state.nxId, state.contactName, state.phoneNumber)
                }
            } else if (!state.isNexaUser && capturedDeviceContact != null) {
                {
                    popoverState = null
                    invitePromptTarget = capturedDeviceContact
                }
            } else null,
            onVoiceCall = if (state.isNexaUser && !state.isGroup && !state.nxId.isNullOrBlank() && onStartCall != null) {
                {
                    popoverState = null
                    callConfirmTarget = state
                }
            } else if (!state.isNexaUser && !state.phoneNumber.isNullOrBlank()) {
                {
                    popoverState = null
                    openSystemDialer(state.phoneNumber)
                }
            } else null,
            onInviteContact = if (!state.isNexaUser && capturedDeviceContact != null) {
                {
                    popoverState = null
                    invitePromptTarget = capturedDeviceContact
                }
            } else null,
            onViewContact = {
                popoverState = null
                if (!state.isNexaUser && capturedDeviceContact != null) {
                    if (onOpenDeviceContactProfile != null) {
                        onOpenDeviceContactProfile(capturedDeviceContact)
                    } else {
                        inviteProfileContact = capturedDeviceContact
                    }
                } else if (!state.nxId.isNullOrBlank()) {
                    if (onOpenPeerProfile != null) {
                        onOpenPeerProfile(state.nxId, state.contactName)
                    } else if (capturedMutual != null) {
                        contactForProfileView = capturedMutual
                    }
                }
            }
        )
    }

    callConfirmTarget?.let { target ->
        val nxId = target.nxId
        if (!nxId.isNullOrBlank()) {
            StartCallServiceDialog(
                contactName = target.contactName,
                onVoiceCall = { triggerCall(nxId, false) },
                onVideoCall = { triggerCall(nxId, true) },
                onDismiss = { callConfirmTarget = null }
            )
        }
    }

    invitePromptTarget?.let { target ->
        NotOnNexaInviteDialog(
            contactName = target.displayName,
            onSendInvite = { sendSmsInvite(target) },
            onDismiss = { invitePromptTarget = null }
        )
    }

    fullScreenPhotoTarget?.let { target ->
        val viewerModel = target.avatarUrl?.takeIf { it.isNotBlank() }
            ?: target.deviceContactPhotoUri?.takeIf { it.isNotBlank() }
        val capturedDeviceContact = popoverInviteDeviceContact
        val viewerSubtitle = when {
            !target.isNexaUser -> target.phoneNumber?.takeIf { it.isNotBlank() }?.let { "Not on NEXA yet • $it" } ?: "Not on NEXA yet"
            !target.phoneNumber.isNullOrBlank() -> target.phoneNumber
            !target.nxId.isNullOrBlank() -> target.nxId
            else -> null
        }
        FullScreenProfilePhotoViewerDialog(
            imageModel = viewerModel,
            contactName = target.contactName,
            isGroup = target.isGroup,
            subtitleCaption = viewerSubtitle,
            onDismiss = { fullScreenPhotoTarget = null },
            onOpenChat = target.nxId?.takeIf { target.isNexaUser }?.let { nxId ->
                {
                    fullScreenPhotoTarget = null
                    onStartChat(nxId, target.contactName)
                }
            },
            onVoiceCall = target.nxId?.takeIf { target.isNexaUser && onStartCall != null }?.let { nxId ->
                {
                    fullScreenPhotoTarget = null
                    callConfirmTarget = target
                }
            },
            onViewContact = if (target.isNexaUser && !target.nxId.isNullOrBlank()) {
                {
                    fullScreenPhotoTarget = null
                    if (onOpenPeerProfile != null) {
                        onOpenPeerProfile(target.nxId, target.contactName)
                    } else if (popoverMutualContact != null) {
                        contactForProfileView = popoverMutualContact
                    }
                }
            } else if (!target.isNexaUser && capturedDeviceContact != null) {
                {
                    fullScreenPhotoTarget = null
                    if (onOpenDeviceContactProfile != null) {
                        onOpenDeviceContactProfile(capturedDeviceContact)
                    } else {
                        inviteProfileContact = capturedDeviceContact
                    }
                }
            } else null
        )
    }

    inviteProfileContact?.let { inviteTarget ->
        InviteContactProfileSheet(
            contact = inviteTarget,
            onInviteViaSms = { sendSmsInvite(inviteTarget) },
            onShareInviteLink = { shareInviteLink(inviteTarget) },
            onPhotoClick = { photo -> activeViewerPhoto = photo },
            onDismiss = { inviteProfileContact = null }
        )
    }

    val photoToView = activeViewerPhoto
    if (photoToView != null) {
        ProfileImageViewerDialog(
            imageModel = photoToView,
            onDismiss = { activeViewerPhoto = null }
        )
    }

    // 1. Permission Check and Request
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        val permanentlyDenied = !isGranted && if (context is android.app.Activity) {
            !androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(
                context,
                Manifest.permission.READ_CONTACTS
            )
        } else false
        viewModel.setPermissionState(isGranted, permanentlyDenied)
    }

    // Sync permission on Resume (e.g. returning from System Settings)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val hasPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_CONTACTS
                ) == PackageManager.PERMISSION_GRANTED
                viewModel.setPermissionState(hasPermission)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.setPermissionState(hasPermission)
        if (!hasPermission) {
            permissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    // 2. Real-Time Address-Book Synchronization via ContentObserver
    DisposableEffect(Unit) {
        val observer = ContactsProviderHelper.ContactsChangeObserver(coroutineScope) {
            viewModel.refreshContacts()
        }

        try {
            context.contentResolver.registerContentObserver(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                true,
                observer
            )
        } catch (e: Exception) {
            // Ignore if security or system issue
        }

        onDispose {
            try {
                context.contentResolver.unregisterContentObserver(observer)
            } catch (e: Exception) {
                // Ignore
            }
        }
    }

    Scaffold(
        snackbarHost = { androidx.compose.material3.SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Contacts",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "${uiState.deviceContacts.size}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onNavigateToPending) {
                        Icon(Icons.Default.Notifications, contentDescription = "Pending Requests")
                    }
                    IconButton(onClick = { viewModel.refreshContacts() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh Contacts")
                    }
                    IconButton(onClick = { showAddNxIdDialog = true }) {
                        Icon(Icons.Default.Search, contentDescription = "Discover User by NX-ID")
                    }
                    IconButton(onClick = { showAddPhoneDialog = true }) {
                        Icon(Icons.Default.PersonAdd, contentDescription = "Add Contact by Phone")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAddNxIdDialog = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(Icons.Default.PersonAdd, contentDescription = "Add Contact by NX-ID")
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {

            // 1. Interactive Search Field
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = { viewModel.onSearchQueryChanged(it) },
                placeholder = { Text("Search by name or number...") },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                },
                trailingIcon = {
                    if (uiState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.onSearchQueryChanged("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )

            // 2. Network Warning Banner (if offline/lookup failed, but keeping local contacts)
            if (uiState.isNetworkError) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Offline: Showing cached local contacts",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        TextButton(onClick = { viewModel.refreshContacts() }) {
                            Text("Retry", fontSize = 12.sp)
                        }
                    }
                }
            }

            // 4. Content Area: Permission Denied State vs Loading vs Empty vs Contact List
            when {
                !uiState.isPermissionGranted -> {
                    PermissionDeniedCard(
                        isPermanentlyDenied = uiState.isPermissionDeniedPermanently,
                        onRequestPermission = {
                            permissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                        },
                        onOpenSettings = {
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)
                            )
                            context.startActivity(intent)
                        }
                    )
                }

                uiState.isLoading && uiState.deviceContacts.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Reading local address book...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                uiState.deviceContacts.isEmpty() && uiState.mutualFriends.isEmpty() -> {
                    EmptyContactsCard(
                        hasSearch = uiState.searchQuery.isNotEmpty(),
                        onAddContact = { showAddPhoneDialog = true }
                    )
                }

                else -> {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        if (uiState.mutualFriends.isNotEmpty()) {
                            item {
                                Text(
                                    text = "NEXA Contacts (${uiState.mutualFriends.size})",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                            itemsIndexed(
                                items = uiState.mutualFriends,
                                key = { index, contact -> "mutual_${contact.nxId}_$index" }
                            ) { _, contact ->
                                MutualContactItemRow(
                                    contact = contact,
                                    onStartChat = {
                                        onStartChat(contact.nxId, contact.effectiveDisplayName)
                                    },
                                    onEditNickname = {
                                        contactForNicknameEdit = contact
                                    },
                                    onViewProfile = {
                                        if (onOpenPeerProfile != null) {
                                            onOpenPeerProfile(contact.nxId, contact.effectiveDisplayName)
                                        } else {
                                            contactForProfileView = contact
                                        }
                                    },
                                    onAvatarClick = {
                                        popoverInviteDeviceContact = null
                                        popoverMutualContact = contact
                                        popoverState = QuickContactPopoverState(
                                            contactName = contact.effectiveDisplayName,
                                            avatarUrl = contact.effectiveAvatarUrl,
                                            deviceContactPhotoUri = contact.deviceContactPhotoUri,
                                            isGroup = false,
                                            isNexaUser = true,
                                            nxId = contact.nxId
                                        )
                                    }
                                )
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
                                )
                            }
                        }

                        if (uiState.deviceContacts.isNotEmpty()) {
                            if (uiState.mutualFriends.isNotEmpty()) {
                                item {
                                    Text(
                                        text = "Address Book (${uiState.deviceContacts.size})",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                    )
                                }
                            }
                            itemsIndexed(
                                items = uiState.deviceContacts,
                                key = { index, contact -> "device_${contact.id}_${contact.normalizedNumber}_$index" }
                            ) { _, contact ->
                                val nxIdUpper = contact.nexaNxId?.trim()?.uppercase().orEmpty()
                                val rowActionState = if (contact.isNexaUser && nxIdUpper.isNotBlank()) {
                                    NexaContactsActionEvaluator.resolveRowActionState(
                                        nxId = nxIdUpper,
                                        mutualContacts = uiState.mutualFriends,
                                        pendingSentContacts = uiState.pendingSent,
                                        outgoingRequests = uiState.outgoingRequests,
                                        activeFollowingNxIds = activeFollowingSet,
                                        activeChatParticipantNxIds = activeChatParticipantSet,
                                        locallySentRequestNxIds = locallySentRequestNxIds
                                    )
                                } else {
                                    NexaContactRowActionState.FOLLOW
                                }
                                DeviceContactItemRow(
                                    contact = contact,
                                    rowActionState = rowActionState,
                                    isFollowBusy = nxIdUpper.isNotBlank() && inlineFollowBusyNxIds.contains(nxIdUpper),
                                    onStartChat = {
                                        if (contact.nexaNxId != null) {
                                            onStartChat(contact.nexaNxId, contact.displayName)
                                        }
                                    },
                                    onInlineFollow = {
                                        val targetNxId = contact.nexaNxId?.trim().orEmpty()
                                        if (targetNxId.isNotBlank() && !inlineFollowBusyNxIds.contains(nxIdUpper)) {
                                            inlineFollowBusyNxIds = inlineFollowBusyNxIds + nxIdUpper
                                            coroutineScope.launch {
                                                val followRes = NexaContactsActionEvaluator.executeInlineFollowOutcome(
                                                    nxId = targetNxId,
                                                    displayName = contact.displayName,
                                                    avatarUrl = contact.avatarUri,
                                                    followRepository = nexaApp?.followRepository,
                                                    contactRepository = nexaApp?.contactRepository,
                                                    requestManager = nexaApp?.unifiedConnectionRequestManager
                                                )
                                                followRes.onSuccess { (resultingState, outcome) ->
                                                    if (resultingState == NexaContactRowActionState.REQUEST_SENT) {
                                                        locallySentRequestNxIds = locallySentRequestNxIds + nxIdUpper
                                                    }
                                                    viewModel.loadOutgoingRequests()
                                                    snackbarHostState.showSnackbar(outcome.confirmationToast)
                                                }.onFailure { err ->
                                                    snackbarHostState.showSnackbar(
                                                        err.localizedMessage ?: "Failed to send request to ${contact.displayName}"
                                                    )
                                                }
                                                inlineFollowBusyNxIds = inlineFollowBusyNxIds - nxIdUpper
                                            }
                                        }
                                    },
                                    onRequestSentClick = {
                                        android.widget.Toast.makeText(
                                            context,
                                            "Request already sent · Waiting for acceptance",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    onInvite = {
                                        sendSmsInvite(contact)
                                    },
                                    onAvatarClick = {
                                        popoverMutualContact = null
                                        popoverInviteDeviceContact = contact
                                        popoverState = QuickContactPopoverState(
                                            contactName = contact.displayName,
                                            avatarUrl = null,
                                            deviceContactPhotoUri = contact.avatarUri,
                                            isGroup = false,
                                            isNexaUser = contact.isNexaUser,
                                            nxId = contact.nexaNxId,
                                            phoneNumber = contact.phoneNumber,
                                            contactId = contact.contactId ?: contact.id
                                        )
                                    }
                                )
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3-Tier Identity Profile Dialog
        contactForProfileView?.let { contact ->
            PeerProfileDialog(
                nxId = contact.nxId,
                originalRegisteredName = contact.displayName,
                customNickname = contact.customNickname,
                deviceContactName = contact.deviceContactName,
                avatarUrl = contact.effectiveAvatarUrl,
                deviceContactPhotoUri = contact.deviceContactPhotoUri,
                onEditNickname = {
                    contactForNicknameEdit = contact
                    contactForProfileView = null
                },
                onRemoveConnection = {
                    viewModel.removeConnection(contact.nxId)
                },
                onBlockUser = {
                    viewModel.blockUser(contact.nxId)
                },
                onDismiss = { contactForProfileView = null }
            )
        }

        // Edit Nickname Modal Dialog
        contactForNicknameEdit?.let { contact ->
            EditNicknameDialog(
                contactNxId = contact.nxId,
                originalProfileName = contact.displayName,
                currentNickname = contact.customNickname,
                onSaveNickname = { newNick ->
                    viewModel.setContactNickname(contact.nxId, newNick)
                    contactForNicknameEdit = null
                },
                onDismiss = { contactForNicknameEdit = null }
            )
        }

        // Add Contact by Phone Modal Dialog
        if (showAddPhoneDialog) {
            AddContactByPhoneDialog(
                onDismiss = { showAddPhoneDialog = false },
                onLookupPhone = { phone, callback ->
                    viewModel.lookupSinglePhone(phone, callback)
                },
                onStartChat = { nxId, name ->
                    showAddPhoneDialog = false
                    openPeerOrProfilePreviewPopup(nxId, name, null)
                }
            )
        }

        // Phase D: Discover User by NX-ID & Send Connection Request Dialog
        if (showAddNxIdDialog) {
            val context = androidx.compose.ui.platform.LocalContext.current
            val followRepo = (context.applicationContext as? com.nexa.app.NexaApplication)?.followRepository
            val lookupScope = androidx.compose.runtime.rememberCoroutineScope()
            val discoveredNxId = uiState.discoveredUser?.nxId.orEmpty()
            val discoveredFollowSummary by androidx.compose.runtime.remember(discoveredNxId, followRepo) {
                if (followRepo != null && discoveredNxId.isNotBlank()) {
                    followRepo.observeFollowSummary(discoveredNxId)
                } else {
                    kotlinx.coroutines.flow.flowOf(com.nexa.app.domain.repository.PeerFollowSummary(targetNxId = discoveredNxId))
                }
            }.collectAsState(initial = com.nexa.app.domain.repository.PeerFollowSummary(targetNxId = discoveredNxId))
            var isFollowLookupBusy by remember { mutableStateOf(false) }
            var pendingUnfollowLookupUser by remember { mutableStateOf<com.nexa.app.data.remote.dto.DiscoveredUserDto?>(null) }

            LaunchedEffect(discoveredNxId, followRepo) {
                if (followRepo != null && discoveredNxId.isNotBlank()) {
                    followRepo.refreshFollowStats(discoveredNxId)
                }
            }

            AddContactDialog(
                isPoWComputing = uiState.isPoWComputing,
                isSearching = uiState.isSearchingUser,
                discoveredUser = uiState.discoveredUser,
                followState = if (followRepo != null && discoveredNxId.isNotBlank()) discoveredFollowSummary.state else null,
                isFollowBusy = isFollowLookupBusy,
                onFollowClick = { user ->
                    val repo = followRepo ?: return@AddContactDialog
                    if (isFollowLookupBusy) return@AddContactDialog
                    if (discoveredFollowSummary.state == com.nexa.app.domain.repository.FollowRelationshipState.NOT_FOLLOWING) {
                        isFollowLookupBusy = true
                        lookupScope.launch {
                            repo.followUser(user.nxId, user.displayName, user.avatarUrl)
                            isFollowLookupBusy = false
                        }
                    } else {
                        pendingUnfollowLookupUser = user
                    }
                },
                onDismiss = {
                    showAddNxIdDialog = false
                    viewModel.clearDiscoveredUser()
                },
                onSearch = { queryNxId ->
                    viewModel.searchUserByNxId(queryNxId)
                },
                onSendRequest = { targetNxId, introMsg ->
                    viewModel.sendFriendRequest(targetNxId, introMsg) {
                        showAddNxIdDialog = false
                        viewModel.clearDiscoveredUser()
                    }
                }
            )

            pendingUnfollowLookupUser?.let { target ->
                com.nexa.app.presentation.profile.components.UnfollowConfirmationDialog(
                    displayName = target.displayName,
                    isPendingRequest = discoveredFollowSummary.state == com.nexa.app.domain.repository.FollowRelationshipState.PENDING_APPROVAL,
                    onConfirm = {
                        pendingUnfollowLookupUser = null
                        val repo = followRepo ?: return@UnfollowConfirmationDialog
                        isFollowLookupBusy = true
                        lookupScope.launch {
                            val resetManager = (context.applicationContext as? com.nexa.app.NexaApplication)?.unfollowResetManager
                            if (resetManager != null) {
                                resetManager.unfollowAndHardReset(target.nxId)
                            } else {
                                repo.unfollowUser(target.nxId)
                            }
                            isFollowLookupBusy = false
                        }
                    },
                    onDismiss = { pendingUnfollowLookupUser = null }
                )
            }
        }

        devicePreviewPopup?.let { preview ->
            val app = context.applicationContext as? com.nexa.app.NexaApplication
            com.nexa.app.presentation.qr.components.QrScannedProfilePopup(
                profile = preview,
                isLoadingProfile = false,
                isFollowLoading = isDevicePreviewFollowBusy,
                actionError = devicePreviewFollowError,
                onFollowClick = {
                    if (isDevicePreviewFollowBusy) return@QrScannedProfilePopup
                    isDevicePreviewFollowBusy = true
                    devicePreviewFollowError = null
                    coroutineScope.launch {
                        val res = com.nexa.app.presentation.qr.QrProfilePrivacyEvaluator.performPopupFollow(
                            preview = preview,
                            followRepository = app?.followRepository,
                            contactRepository = app?.contactRepository,
                            requestManager = app?.unifiedConnectionRequestManager,
                            source = com.nexa.app.domain.manager.RequestEntrySource.CONTACTS_LIST
                        )
                        isDevicePreviewFollowBusy = false
                        res.onSuccess { updated ->
                            devicePreviewPopup = updated
                        }.onFailure { err ->
                            devicePreviewFollowError = err.localizedMessage ?: "Failed to follow user"
                        }
                    }
                },
                onDone = {
                    devicePreviewFollowError = null
                    isDevicePreviewFollowBusy = false
                    devicePreviewPopup = null
                },
                onCancel = {
                    devicePreviewFollowError = null
                    isDevicePreviewFollowBusy = false
                    devicePreviewPopup = null
                }
            )
        }
    }
}

@Composable
private fun DeviceContactItemRow(
    contact: DeviceContact,
    rowActionState: NexaContactRowActionState = NexaContactRowActionState.CHAT,
    isFollowBusy: Boolean = false,
    onStartChat: () -> Unit,
    onInlineFollow: () -> Unit = {},
    onRequestSentClick: () -> Unit = {},
    onInvite: () -> Unit,
    onAvatarClick: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = {
                if (!contact.isNexaUser) {
                    onInvite()
                } else when (rowActionState) {
                    NexaContactRowActionState.CHAT -> onStartChat()
                    NexaContactRowActionState.FOLLOW -> onInlineFollow()
                    NexaContactRowActionState.REQUEST_SENT -> onRequestSentClick()
                }
            })
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Universal 3-Tier Priority Avatar (Always triggers QuickContactAvatarPopover on tap)
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onAvatarClick)
        ) {
            NexaAvatar(
                nexaAvatarUrl = null,
                deviceContactPhotoUri = contact.avatarUri,
                displayName = contact.displayName,
                size = 46.dp,
                onPhotoClick = null
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        // Name and Phone Info
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = contact.displayName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                if (contact.isNexaUser) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(NexaVerifiedGreen.copy(alpha = 0.15f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "NEXA",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.ExtraBold,
                                color = NexaVerifiedGreen,
                                fontSize = 9.sp
                            )
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Text(
                text = contact.phoneNumber,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Action Trigger Button
        if (contact.isNexaUser) {
            when (rowActionState) {
                NexaContactRowActionState.CHAT -> {
                    Button(
                        onClick = onStartChat,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NexaVerifiedGreen,
                            contentColor = MaterialTheme.colorScheme.surface
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Chat", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                NexaContactRowActionState.FOLLOW -> {
                    OutlinedButton(
                        onClick = onInlineFollow,
                        enabled = !isFollowBusy,
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = NexaVerifiedGreen.copy(alpha = 0.14f),
                            contentColor = NexaVerifiedGreen
                        ),
                        border = androidx.compose.foundation.BorderStroke(1.dp, NexaVerifiedGreen),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        if (isFollowBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = NexaVerifiedGreen
                            )
                        } else {
                            Text("+ Follow", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                NexaContactRowActionState.REQUEST_SENT -> {
                    OutlinedButton(
                        onClick = onRequestSentClick,
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color(0xFF1F2735),
                            contentColor = Color(0xFFD0D7E2)
                        ),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF394559)),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("⏳ Request Sent", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else {
            OutlinedButton(
                onClick = onInvite,
                shape = RoundedCornerShape(10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.height(34.dp)
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Invite", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun PermissionDeniedCard(
    isPermanentlyDenied: Boolean = false,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Text(
                    text = if (isPermanentlyDenied) "Contacts Permission Blocked" else "Contacts Permission Required",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )

                Text(
                    text = if (isPermanentlyDenied) {
                        "NEXA needs access to your contacts to discover which of your friends are on NEXA.\n\nContacts permission has been denied. Please enable it in system settings to see your contacts.\n\nYour address book remains 100% private and is never uploaded."
                    } else {
                        "NEXA needs access to your contacts to discover which of your friends are already using NEXA.\n\nYour address book remains 100% private and is never uploaded or saved to our servers."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (isPermanentlyDenied) {
                        Button(
                            onClick = onOpenSettings,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Open App Settings")
                        }
                    } else {
                        OutlinedButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("App Settings")
                        }

                        Button(
                            onClick = onRequestPermission,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Grant Access")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyContactsCard(
    hasSearch: Boolean,
    onAddContact: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.People,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(52.dp)
            )

            Text(
                text = if (hasSearch) "No Matching Contacts" else "No Contacts Found",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )

            Text(
                text = if (hasSearch) "Try a different search query." else "Add a contact by phone number to start an end-to-end encrypted chat.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!hasSearch) {
                Spacer(modifier = Modifier.height(6.dp))
                Button(onClick = onAddContact) {
                    Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add Contact")
                }
            }
        }
    }
}

@Composable
private fun MutualContactItemRow(
    contact: ContactEntity,
    onStartChat: () -> Unit,
    onEditNickname: () -> Unit,
    onViewProfile: () -> Unit = {},
    onAvatarClick: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onStartChat)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Universal 3-Tier Priority Avatar (Always triggers QuickContactAvatarPopover on tap)
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onAvatarClick)
        ) {
            NexaAvatar(
                nexaAvatarUrl = contact.effectiveAvatarUrl,
                deviceContactPhotoUri = contact.deviceContactPhotoUri,
                displayName = contact.effectiveDisplayName,
                size = 46.dp,
                onPhotoClick = null
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onViewProfile)
        ) {
            // Main Heading: Nickname if present, else device contact, else original registered name
            Text(
                text = contact.effectiveDisplayName,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                maxLines = 1
            )

            // 3-Tier Contextual Subtitle: "Device Name • ~ Original Name" or "~ Original Name"
            contact.resolvedIdentity.topBarSubtitle?.let { sub ->
                Text(
                    text = sub,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = contact.nxId,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                ),
                color = NexaBadgeMonospace
            )
        }

        IconButton(onClick = onEditNickname) {
            Icon(
                imageVector = Icons.Default.Edit,
                contentDescription = "Edit Nickname",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }

        Spacer(modifier = Modifier.width(4.dp))

        Button(
            onClick = onStartChat,
            colors = ButtonDefaults.buttonColors(
                containerColor = NexaVerifiedGreen,
                contentColor = MaterialTheme.colorScheme.surface
            ),
            shape = RoundedCornerShape(10.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier.height(34.dp)
        ) {
            Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Chat", fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}
