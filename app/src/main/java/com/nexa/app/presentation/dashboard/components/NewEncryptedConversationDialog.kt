package com.nexa.app.presentation.dashboard.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

object NewEncryptedConversationValidator {
    private val nxIdRegex = Regex("^[Nn][Xx]-[A-Za-z0-9-]{4,24}$")
    private val allowedPhoneCharsRegex = Regex("^\\+?[0-9\\s\\-()]{7,20}$")

    fun isValidNxId(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.isNotEmpty() && nxIdRegex.matches(trimmed)
    }

    fun isValidPhoneNumber(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !allowedPhoneCharsRegex.matches(trimmed)) return false
        val digits = trimmed.count { it.isDigit() }
        return digits in 7..15
    }

    fun normalizePhoneInput(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val digits = trimmed.filter { it.isDigit() }
        if (trimmed.startsWith("+")) {
            return "+$digits"
        }
        if (digits.length == 10 && digits.first() in '6'..'9') {
            return "+91$digits"
        }
        return if (digits.length >= 11) "+$digits" else trimmed
    }

    /**
     * Strictly Either/Or validation: neither NX-ID nor Phone Number is compulsory together.
     * Filling either a valid NX-ID OR a valid Phone Number enables Find & Connect;
     * Find & Connect stays disabled only when both are empty or the entered value is malformed.
     */
    fun canStartConversation(nxId: String, phone: String): Boolean {
        val hasNx = nxId.trim().isNotEmpty()
        val hasPhone = phone.trim().isNotEmpty()
        if (!hasNx && !hasPhone) return false
        if (hasNx && hasPhone) return isValidNxId(nxId) || isValidPhoneNumber(phone)
        return if (hasNx) isValidNxId(nxId) else isValidPhoneNumber(phone)
    }
}

@Composable
fun NewEncryptedConversationDialog(
    displayNameInput: String,
    nxIdInput: String,
    phoneInput: String,
    isVerifying: Boolean,
    lookupError: String?,
    onDisplayNameChange: (String) -> Unit,
    onNxIdChange: (String) -> Unit,
    onPhoneChange: (String) -> Unit,
    onStartChat: () -> Unit,
    onDismiss: () -> Unit
) {
    val startEnabled = !isVerifying && NewEncryptedConversationValidator.canStartConversation(nxIdInput, phoneInput)

    AlertDialog(
        onDismissRequest = {
            if (!isVerifying) onDismiss()
        },
        title = { Text("Find & Connect", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Display Name is optional. Enter either a Recipient NX-ID or a registered Phone Number.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 1. Display Name (Optional) — Top field
                OutlinedTextField(
                    value = displayNameInput,
                    onValueChange = onDisplayNameChange,
                    label = { Text("Display Name (Optional)") },
                    singleLine = true,
                    enabled = !isVerifying,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                // 2. Recipient NX-ID — Middle field
                OutlinedTextField(
                    value = nxIdInput,
                    onValueChange = { onNxIdChange(it.uppercase()) },
                    label = { Text("Recipient NX-ID (e.g. NX-29AB731Q)") },
                    singleLine = true,
                    enabled = !isVerifying,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                // OR Divider Pill
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(modifier = Modifier.weight(1f))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    ) {
                        Text(
                            text = "OR",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                    HorizontalDivider(modifier = Modifier.weight(1f))
                }

                // 3. Phone Number Fallback — Bottom field
                OutlinedTextField(
                    value = phoneInput,
                    onValueChange = onPhoneChange,
                    label = { Text("Phone Number (if NX-ID is not available)") },
                    placeholder = { Text("e.g. +919876543210") },
                    singleLine = true,
                    enabled = !isVerifying,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                if (isVerifying) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Checking if user exists on NEXA...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                if (!lookupError.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = lookupError,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onStartChat,
                enabled = startEnabled
            ) {
                Text(if (isVerifying) "Checking..." else "Find & Connect")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isVerifying
            ) {
                Text("Cancel")
            }
        }
    )
}
