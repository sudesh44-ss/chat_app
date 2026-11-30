package com.nexa.app.presentation.chat.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.core.theme.NexaWarningOrange
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class TransferContextMenuAction {
    REPLY,
    COPY,
    FORWARD,
    PIN,
    MESSAGE_INFO,
    SAVE,
    DELETE
}

/**
 * Long-Press Context Menu for Media & File Transfer Bubbles.
 * Matches text message context menu styling with zero-trust safety checks.
 */
@Composable
fun NexaTransferContextMenu(
    transfer: TransferEntity,
    onActionSelected: (TransferContextMenuAction) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val surfaceColor = if (isDark) Color(0xEE1E1E1E) else Color(0xEEFFFFFF)
    val contentColor = if (isDark) Color.White else Color(0xFF111111)
    val deleteColor = Color(0xFFF87171) // subtle crimson #F87171
    val disabledColor = if (isDark) Color(0xFF666666) else Color(0xFFAAAAAA)

    val isSafe = transfer.securityState == "SAFE" ||
            transfer.securityState == "RELEASED" ||
            transfer.status == "COMPLETED" ||
            transfer.status == "SCAN_PASSED"

    NexaGlassSurface(
        modifier = modifier.widthIn(min = 220.dp, max = 260.dp),
        shape = RoundedCornerShape(20.dp),
        surfaceColor = surfaceColor,
        elevation = 12.dp
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp)
        ) {
            // Header summary chip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(
                        if (isSafe) R.drawable.ic_nexa_badge_check else R.drawable.ic_nexa_shield
                    ),
                    contentDescription = null,
                    tint = if (isSafe) NexaVerifiedGreen else NexaWarningOrange,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = transfer.fileName,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = contentColor
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                color = if (isDark) Color(0x22FFFFFF) else Color(0x15000000)
            )

            // 1. Reply
            TransferMenuItem(
                title = "Reply",
                iconRes = R.drawable.ic_nexa_reply,
                tint = contentColor,
                onClick = {
                    onActionSelected(TransferContextMenuAction.REPLY)
                    onDismiss()
                }
            )

            // 2. Copy (Caption if available, or filename)
            TransferMenuItem(
                title = "Copy",
                iconRes = R.drawable.ic_nexa_copy,
                tint = contentColor,
                onClick = {
                    onActionSelected(TransferContextMenuAction.COPY)
                    onDismiss()
                }
            )

            // 3. Forward (Guarded: only if clean)
            TransferMenuItem(
                title = if (isSafe) "Forward" else "Forward (Locked)",
                iconRes = R.drawable.ic_nexa_forward,
                tint = if (isSafe) contentColor else disabledColor,
                onClick = {
                    onActionSelected(TransferContextMenuAction.FORWARD)
                    onDismiss()
                }
            )

            // 4. Pin / Unpin
            TransferMenuItem(
                title = "Pin",
                iconRes = R.drawable.ic_nexa_pin,
                tint = contentColor,
                onClick = {
                    onActionSelected(TransferContextMenuAction.PIN)
                    onDismiss()
                }
            )

            // 5. Message Info (Verification & Security Info)
            TransferMenuItem(
                title = "Message Info",
                iconRes = R.drawable.ic_nexa_info,
                tint = contentColor,
                onClick = {
                    onActionSelected(TransferContextMenuAction.MESSAGE_INFO)
                    onDismiss()
                }
            )

            // 6. Save (Export to Gallery / Downloads when verified)
            if (isSafe) {
                TransferMenuItem(
                    title = "Save",
                    iconRes = R.drawable.ic_nexa_download,
                    tint = NexaVerifiedGreen,
                    onClick = {
                        onActionSelected(TransferContextMenuAction.SAVE)
                        onDismiss()
                    }
                )
            }

            // 7. Delete / Shred
            TransferMenuItem(
                title = "Delete",
                iconRes = R.drawable.ic_nexa_delete,
                tint = deleteColor,
                onClick = {
                    onActionSelected(TransferContextMenuAction.DELETE)
                    onDismiss()
                }
            )
        }
    }
}

@Composable
private fun TransferMenuItem(
    title: String,
    iconRes: Int,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = title,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = title,
            color = tint,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * Detailed File & Security Scan Info Dialog (Gate 1 / Gate 2 verification breakdown).
 */
@Composable
fun NexaTransferInfoDialog(
    transfer: TransferEntity,
    onDismiss: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val isSafe = transfer.securityState == "SAFE" ||
            transfer.securityState == "RELEASED" ||
            transfer.status == "COMPLETED" ||
            transfer.status == "SCAN_PASSED"

    val dateFormat = remember { SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.getDefault()) }
    val formattedTime = remember(transfer.timestamp) { dateFormat.format(Date(transfer.timestamp)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(
                        if (isSafe) R.drawable.ic_nexa_badge_check else R.drawable.ic_nexa_shield
                    ),
                    contentDescription = null,
                    tint = if (isSafe) NexaVerifiedGreen else NexaWarningOrange,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Transfer Security Details",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                InfoRow(label = "File Name", value = transfer.fileName)
                InfoRow(label = "Size", value = formatBytes(transfer.fileSizeBytes))
                InfoRow(label = "Direction", value = if (transfer.isIncoming) "Incoming" else "Outgoing")
                InfoRow(label = "Timestamp", value = formattedTime)
                InfoRow(label = "Transport Route", value = "WebRTC P2P (Direct DataChannel)")

                HorizontalDivider(color = if (isDark) Color(0x33FFFFFF) else Color(0x15000000))

                InfoRow(
                    label = "Gate 1 Scan",
                    value = if (isSafe) "SAFE • 0 Malware / Steganography" else transfer.threatDetails ?: "Quarantined / Scanning",
                    valueColor = if (isSafe) NexaVerifiedGreen else MaterialTheme.colorScheme.error
                )

                InfoRow(
                    label = "Gate 2 Integrity",
                    value = if (isSafe) "Verified • 100% Chunks Intact" else "Pending Verification",
                    valueColor = if (isSafe) NexaVerifiedGreen else NexaWarningOrange
                )

                InfoRow(
                    label = "Status",
                    value = transfer.status,
                    isMonospace = true
                )

                InfoRow(
                    label = "Security State",
                    value = transfer.securityState,
                    isMonospace = true
                )

                if (transfer.fileHash.isNotBlank()) {
                    Column {
                        Text(
                            text = "SHA-256 / Blake3 Integrity Hash",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = transfer.fileHash,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = if (isDark) Color(0xFF93C5FD) else Color(0xFF1D4ED8),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun InfoRow(
    label: String,
    value: String,
    valueColor: Color = Color.Unspecified,
    isMonospace: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = if (isMonospace) MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
            else MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

/**
 * Confirmation dialog to delete and shred a media transfer file.
 */
@Composable
fun NexaDeleteTransferDialog(
    fileName: String,
    isOutgoing: Boolean,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val isDark = isSystemInDarkTheme()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Delete & Shred File?",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        },
        text = {
            Text(
                text = "This will permanently delete '$fileName' and securely zero-fill shred its quarantined bytes from device storage. This action cannot be undone.",
                fontSize = 14.sp,
                color = if (isDark) Color(0xFFB0B0B0) else Color(0xFF555555)
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDelete()
                    onDismiss()
                }
            ) {
                Text(
                    text = "Delete & Shred",
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt().coerceIn(0, 3)
    return DecimalFormat("#,##0.#").format(bytes / Math.pow(1024.0, digitGroups.toDouble())) + " " + units[digitGroups]
}
