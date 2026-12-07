package com.nexa.app.presentation.contacts.details

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Notes
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.nexa.app.R
import com.nexa.app.core.contacts.SystemContactDetails
import com.nexa.app.core.contacts.SystemContactEditor
import com.nexa.app.core.contacts.SystemContactUpdateRequest
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.viewer.FullScreenProfilePhotoViewerDialog
import kotlinx.coroutines.launch

/**
 * Dedicated Non-NEXA Local Device Contact Profile Screen.
 * Displays native Android `ContactsContract` details (never NEXA-only E2EE/NX-ID status)
 * and supports real persistent editing of Android system Contacts via `WRITE_CONTACTS`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceContactProfileScreen(
    contactKey: String,
    initialDisplayName: String,
    initialPhoneNumber: String,
    initialPhotoUri: String? = null,
    onBack: () -> Unit,
    onContactUpdated: suspend () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var details by remember {
        mutableStateOf(
            SystemContactDetails(
                contactId = null,
                lookupKey = contactKey,
                rawContactId = null,
                displayName = initialDisplayName.ifBlank { "Unknown Contact" },
                phoneNumbers = listOfNotNull(initialPhoneNumber.takeIf { it.isNotBlank() }),
                emails = emptyList(),
                company = "",
                notes = "",
                photoUri = initialPhotoUri?.takeIf { it.isNotBlank() }
            )
        )
    }
    var isLoading by remember { mutableStateOf(true) }
    var isEditing by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var showFullscreenPhoto by remember { mutableStateOf(false) }

    var editName by remember { mutableStateOf(initialDisplayName) }
    var editPhone by remember { mutableStateOf(initialPhoneNumber) }
    var editEmail by remember { mutableStateOf("") }
    var editCompany by remember { mutableStateOf("") }
    var editNotes by remember { mutableStateOf("") }

    fun populateEditFields(loaded: SystemContactDetails) {
        editName = loaded.displayName
        editPhone = loaded.phoneNumbers.firstOrNull().orEmpty()
        editEmail = loaded.emails.firstOrNull().orEmpty()
        editCompany = loaded.company
        editNotes = loaded.notes
    }

    LaunchedEffect(contactKey, initialPhoneNumber) {
        isLoading = true
        val loaded = SystemContactEditor.loadContactDetails(
            context = context,
            contactKey = contactKey,
            fallbackName = initialDisplayName,
            fallbackPhone = initialPhoneNumber,
            fallbackPhotoUri = initialPhotoUri
        )
        details = loaded
        populateEditFields(loaded)
        isLoading = false
    }

    val performSave: () -> Unit = {
        val rawId = details.rawContactId
        if (rawId == null) {
            Toast.makeText(context, "System contact record cannot be edited on this account.", Toast.LENGTH_SHORT).show()
        } else {
            scope.launch {
                isSaving = true
                val result = SystemContactEditor.saveSystemContactEdits(
                    context = context,
                    request = SystemContactUpdateRequest(
                        rawContactId = rawId,
                        displayName = editName,
                        primaryPhone = editPhone,
                        email = editEmail,
                        company = editCompany,
                        notes = editNotes
                    )
                )
                isSaving = false
                if (result.isSuccess) {
                    val refreshed = SystemContactEditor.loadContactDetails(
                        context = context,
                        contactKey = details.lookupKey.ifBlank { details.contactId?.toString().orEmpty() },
                        fallbackName = editName,
                        fallbackPhone = editPhone,
                        fallbackPhotoUri = details.photoUri
                    )
                    details = refreshed
                    populateEditFields(refreshed)
                    isEditing = false
                    runCatching { onContactUpdated() }
                    Toast.makeText(context, "Saved to device Contacts", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(
                        context,
                        result.exceptionOrNull()?.localizedMessage ?: "Failed to update system contact",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    val writePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            performSave()
        } else {
            Toast.makeText(context, "Contacts write permission is required to save edits.", Toast.LENGTH_SHORT).show()
        }
    }

    if (showFullscreenPhoto) {
        FullScreenProfilePhotoViewerDialog(
            imageModel = details.photoUri,
            contactName = details.displayName,
            subtitleCaption = "Device Contact • ${details.phoneNumbers.firstOrNull().orEmpty()}".trimEnd(' ', '•'),
            onDismiss = { showFullscreenPhoto = false }
        )
    }

    val dialNumber: (String) -> Unit = { number ->
        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(number)}"))
        runCatching { context.startActivity(dialIntent) }
    }

    val sendInvite: () -> Unit = {
        val primaryPhone = details.phoneNumbers.firstOrNull().orEmpty()
        val inviteIntent = if (primaryPhone.isNotBlank()) {
            Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("smsto:${primaryPhone.filter { it.isDigit() || it == '+' }}")
                putExtra("sms_body", "Hey ${details.displayName}! Connect with me on NEXA, the private end-to-end encrypted messenger.")
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "Hey ${details.displayName}! Let's connect on NEXA.")
            }
        }
        runCatching { context.startActivity(inviteIntent) }
            .onFailure {
                val fallback = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Hey ${details.displayName}! Let's connect on NEXA.")
                }
                runCatching { context.startActivity(Intent.createChooser(fallback, "Invite to NEXA")) }
            }
    }

    Scaffold(
        containerColor = Color(0xFF0A0D12),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (isEditing) "Edit Device Contact" else "Device Contact",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 18.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (isEditing) {
                            populateEditFields(details)
                            isEditing = false
                        } else {
                            onBack()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                actions = {
                    if (isEditing) {
                        TextButton(
                            enabled = !isSaving && editName.isNotBlank(),
                            onClick = {
                                val hasWrite = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.WRITE_CONTACTS
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasWrite) {
                                    performSave()
                                } else {
                                    writePermissionLauncher.launch(Manifest.permission.WRITE_CONTACTS)
                                }
                            }
                        ) {
                            if (isSaving) {
                                CircularProgressIndicator(
                                    color = NexaVerifiedGreen,
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text("Save", color = NexaVerifiedGreen, fontWeight = FontWeight.Bold)
                            }
                        }
                    } else if (details.rawContactId != null) {
                        IconButton(onClick = { isEditing = true }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit Contact", tint = Color.White)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0A0D12))
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            NexaAvatar(
                nexaAvatarUrl = null,
                deviceContactPhotoUri = details.photoUri,
                displayName = details.displayName,
                size = 96.dp,
                onPhotoClick = { showFullscreenPhoto = true }
            )

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = details.displayName,
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(6.dp))

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Local Address Book • Not on NEXA yet",
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            if (isLoading) {
                CircularProgressIndicator(color = NexaVerifiedGreen, modifier = Modifier.size(28.dp))
                Spacer(modifier = Modifier.height(18.dp))
            }

            if (isEditing) {
                GlassEditField(label = "Full Name", value = editName, onValueChange = { editName = it })
                Spacer(modifier = Modifier.height(12.dp))
                GlassEditField(label = "Phone Number", value = editPhone, onValueChange = { editPhone = it })
                Spacer(modifier = Modifier.height(12.dp))
                GlassEditField(label = "Email", value = editEmail, onValueChange = { editEmail = it })
                Spacer(modifier = Modifier.height(12.dp))
                GlassEditField(label = "Company / Organization", value = editCompany, onValueChange = { editCompany = it })
                Spacer(modifier = Modifier.height(12.dp))
                GlassEditField(label = "Notes", value = editNotes, onValueChange = { editNotes = it }, singleLine = false)
                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    enabled = !isSaving && editName.isNotBlank(),
                    onClick = {
                        val hasWrite = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.WRITE_CONTACTS
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasWrite) {
                            performSave()
                        } else {
                            writePermissionLauncher.launch(Manifest.permission.WRITE_CONTACTS)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NexaVerifiedGreen,
                        contentColor = Color(0xFF0A0F14)
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text("Save to System Contacts", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            } else {
                // Quick Actions Row: Dial + Invite + Edit
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            details.phoneNumbers.firstOrNull()?.let(dialNumber)
                        },
                        enabled = details.phoneNumbers.isNotEmpty(),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                    ) {
                        Icon(Icons.Default.Phone, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Call", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }

                    Button(
                        onClick = sendInvite,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NexaVerifiedGreen,
                            contentColor = Color(0xFF0A0F14)
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_send),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Invite", fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Details Card (Phone, Email, Organization, Notes)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF14181F))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(20.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    details.phoneNumbers.forEachIndexed { idx, phone ->
                        DeviceDetailRow(
                            icon = Icons.Default.Phone,
                            label = if (idx == 0) "Mobile" else "Phone ${idx + 1}",
                            value = phone,
                            isMonospace = true
                        )
                    }
                    if (details.emails.isNotEmpty()) {
                        details.emails.forEachIndexed { idx, email ->
                            DeviceDetailRow(
                                icon = Icons.Default.Email,
                                label = if (idx == 0) "Email" else "Email ${idx + 1}",
                                value = email
                            )
                        }
                    }
                    if (details.company.isNotBlank()) {
                        DeviceDetailRow(
                            icon = Icons.Default.Business,
                            label = "Company",
                            value = details.company
                        )
                    }
                    if (details.notes.isNotBlank()) {
                        DeviceDetailRow(
                            icon = Icons.Default.Notes,
                            label = "Notes",
                            value = details.notes
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Prominent Invite Card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF121C22))
                        .border(1.dp, NexaVerifiedGreen.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = "Invite ${details.displayName} to NEXA",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Share an invite so you can exchange encrypted chats, voice notes, and calls directly inside NEXA.",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = sendInvite,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NexaVerifiedGreen,
                            contentColor = Color(0xFF0A0F14)
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Invite to NEXA", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceDetailRow(
    icon: ImageVector,
    label: String,
    value: String,
    isMonospace: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color(0xFF94A3B8),
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = Color(0xFF94A3B8),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = value,
                color = Color.White,
                fontSize = 14.sp,
                fontFamily = if (isMonospace) FontFamily.Monospace else FontFamily.Default
            )
        }
    }
}

@Composable
private fun GlassEditField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    singleLine: Boolean = true
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, color = Color(0xFF94A3B8)) },
        singleLine = singleLine,
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedBorderColor = NexaVerifiedGreen,
            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
            focusedContainerColor = Color(0xFF14181F),
            unfocusedContainerColor = Color(0xFF14181F)
        ),
        modifier = Modifier.fillMaxWidth()
    )
}
