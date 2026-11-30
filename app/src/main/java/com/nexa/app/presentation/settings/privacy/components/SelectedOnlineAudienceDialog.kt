package com.nexa.app.presentation.settings.privacy.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nexa.app.R
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.data.local.entity.ContactEntity

/**
 * Audience selector modal dialog for "Only selected people".
 *
 * Allows users to choose specific contacts or add custom NX-IDs
 * who are permitted to view their online status.
 */
@Composable
fun SelectedOnlineAudienceDialog(
    availableContacts: List<ContactEntity>,
    initialSelectedNxIds: Set<String>,
    onSaveSelected: (Set<String>) -> Unit,
    onDismissRequest: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val dialogBg = if (isDark) Color(0xFF1E2124) else Color(0xFFF8F9FA)
    val textPrimary = if (isDark) Color.White else Color(0xFF111111)
    val textSecondary = if (isDark) Color(0xFFA0A7B5) else Color(0xFF666666)
    val borderColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.10f)

    var selectedNxIds by remember { mutableStateOf(initialSelectedNxIds.toSet()) }
    var customNxIdInput by remember { mutableStateOf("") }
    var isAddingCustom by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismissRequest) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = dialogBg,
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Only Selected People",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            ),
                            color = textPrimary
                        )
                        Text(
                            text = "Choose who can see when you are online",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = textSecondary
                        )
                    }
                    IconButton(onClick = onDismissRequest) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_close),
                            contentDescription = "Close",
                            tint = textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // + Add people button / input row
                if (isAddingCustom) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = customNxIdInput,
                            onValueChange = { customNxIdInput = it },
                            placeholder = { Text("Enter NX-ID (e.g. NX-123456)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = NexaVerifiedGreen,
                                unfocusedBorderColor = borderColor
                            )
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        TextButton(
                            onClick = {
                                val trimmed = customNxIdInput.trim()
                                if (trimmed.isNotEmpty()) {
                                    selectedNxIds = selectedNxIds + trimmed
                                    customNxIdInput = ""
                                    isAddingCustom = false
                                }
                            }
                        ) {
                            Text("Add", color = NexaVerifiedGreen, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { isAddingCustom = true }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_plus),
                            contentDescription = "Add Person",
                            tint = NexaVerifiedGreen,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "+ Add people by NX-ID",
                            color = NexaVerifiedGreen,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = borderColor,
                    thickness = 0.8.dp
                )

                // Contact list with selection checkboxes
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                ) {
                    if (availableContacts.isEmpty() && selectedNxIds.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No contacts found. Use '+ Add people' to add by NX-ID.",
                                    color = textSecondary,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }

                    // Pre-selected custom NX-IDs that might not be in contacts
                    val customSelectedList = selectedNxIds.filter { nxId ->
                        availableContacts.none { it.nxId.equals(nxId, ignoreCase = true) }
                    }
                    items(customSelectedList, key = { "custom_$it" }) { nxId ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedNxIds = selectedNxIds - nxId
                                }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = true,
                                onCheckedChange = { checked ->
                                    selectedNxIds = if (checked) selectedNxIds + nxId else selectedNxIds - nxId
                                },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = NexaVerifiedGreen,
                                    checkmarkColor = Color.Black
                                )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = nxId,
                                    color = textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Custom Allowed Peer",
                                    color = textSecondary,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    // Available address book contacts
                    items(availableContacts, key = { it.nxId }) { contact ->
                        val isChecked = selectedNxIds.contains(contact.nxId)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedNxIds = if (isChecked) {
                                        selectedNxIds - contact.nxId
                                    } else {
                                        selectedNxIds + contact.nxId
                                    }
                                }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = { checked ->
                                    selectedNxIds = if (checked) {
                                        selectedNxIds + contact.nxId
                                    } else {
                                        selectedNxIds - contact.nxId
                                    }
                                },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = NexaVerifiedGreen,
                                    checkmarkColor = Color.Black
                                )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = contact.effectiveDisplayName,
                                    color = textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = contact.nxId,
                                    color = textSecondary,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = borderColor,
                    thickness = 0.8.dp
                )

                // Footer Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismissRequest) {
                        Text("Cancel", color = textSecondary)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    TextButton(
                        onClick = {
                            onSaveSelected(selectedNxIds)
                            onDismissRequest()
                        }
                    ) {
                        Text(
                            text = "Save (${selectedNxIds.size})",
                            color = NexaVerifiedGreen,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
