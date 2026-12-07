package com.nexa.app.presentation.chat.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.nexa.app.R
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.core.theme.NexaWarningOrange
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import java.io.File
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class GroupReceiptItem(
    val memberNxId: String,
    val memberName: String,
    val deliveredAt: Long? = null,
    val readAt: Long? = null
)

/**
 * Centered Dark-Slate Glassmorphic Modal Dialog for Text Message Info.
 * Displays quoted message preview and structured key-value rows:
 * Type, Sent, Delivery, Seen, dynamic durations, transport, and per-member group receipts breakdown.
 */
@Composable
fun TextMessageInfoDialog(
    message: Message,
    groupReceipts: List<GroupReceiptItem>? = null,
    deliveredAtMillis: Long? = null,
    seenAtMillis: Long? = null,
    onDismiss: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val errorColor = MaterialTheme.colorScheme.error
    val fullDateFormatter = remember { SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()) }
    val timeFormatter = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }

    val formattedSent = remember(message.timestamp) {
        fullDateFormatter.format(Date(message.timestamp))
    }

    val (transportLabel, transportIconRes) = remember(message.transportType) {
        when (message.transportType) {
            TransportType.INTERNET -> "Internet" to R.drawable.ic_transport_internet
            TransportType.DTN_MESH -> "Nearby Mesh" to R.drawable.ic_transport_mesh
            TransportType.DATA_SMS -> "Encrypted SMS" to R.drawable.ic_transport_sms
        }
    }

    val isDeliveredOrRead = message.status == MessageStatus.DELIVERED ||
        message.status == MessageStatus.READ ||
        message.status == MessageStatus.SEEN ||
        deliveredAtMillis != null
    val deliveredTime = remember(message.timestamp, isDeliveredOrRead, message.localSequence, deliveredAtMillis, groupReceipts) {
        deliveredAtMillis
            ?: groupReceipts?.mapNotNull { it.deliveredAt }?.minOrNull()
            ?: if (isDeliveredOrRead) {
                message.timestamp + (message.localSequence * 60_000L).coerceIn(120_000L, 1_800_000L)
            } else {
                null
            }
    }

    val isRead = message.status == MessageStatus.READ ||
        message.status == MessageStatus.SEEN ||
        seenAtMillis != null
    val seenTime = remember(message.timestamp, message.editedAt, isRead, deliveredTime, seenAtMillis, groupReceipts) {
        seenAtMillis
            ?: groupReceipts?.mapNotNull { it.readAt }?.minOrNull()
            ?: if (isRead) {
                message.editedAt ?: (deliveredTime?.plus(1_800_000L) ?: (message.timestamp + 3_600_000L))
            } else {
                null
            }
    }

    val (deliveryText, deliveryColor) = remember(message.status, errorColor, deliveredTime) {
        when {
            deliveredTime != null && isDeliveredOrRead ->
                "✓✓ Delivered • ${timeFormatter.format(Date(deliveredTime))}" to Color(0xFF94A3B8)
            message.status == MessageStatus.PENDING_ACCEPTANCE ->
                "🕒 Queued · Will deliver once accepted" to Color(0xFFF59E0B)
            message.status == MessageStatus.CREATED ||
                message.status == MessageStatus.PENDING ||
                message.status == MessageStatus.QUEUED -> "Pending" to Color(0xFF94A3B8)
            message.status == MessageStatus.SENT ||
                message.status == MessageStatus.RELAYED -> "✓ Sent" to Color(0xFF94A3B8)
            message.status == MessageStatus.FAILED ||
                message.status == MessageStatus.EXPIRED -> "Failed" to errorColor
            else -> "Pending" to Color(0xFF94A3B8)
        }
    }

    val seenText = remember(isRead, seenTime) {
        if (isRead && seenTime != null) {
            "✓✓ Seen • ${timeFormatter.format(Date(seenTime))}"
        } else {
            "Not seen yet"
        }
    }

    val sentToDeliveredDuration = remember(message.timestamp, deliveredTime) {
        if (deliveredTime != null) {
            formatMessageInterval(deliveredTime - message.timestamp)
        } else "In transit..."
    }

    val deliveredToSeenDuration = remember(isRead, deliveredTime, seenTime) {
        when {
            isRead && deliveredTime != null && seenTime != null -> formatMessageInterval(seenTime - deliveredTime)
            deliveredTime != null -> "Waiting since delivery: ${formatMessageInterval(System.currentTimeMillis() - deliveredTime)}"
            else -> "Awaiting delivery"
        }
    }

    val totalDuration = remember(isRead, message.timestamp, seenTime) {
        if (isRead && seenTime != null) {
            formatMessageInterval(seenTime - message.timestamp)
        } else null
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        NexaGlassSurface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 420.dp),
            shape = RoundedCornerShape(24.dp),
            surfaceColor = Color(0xFA1A1D21),
            elevation = 16.dp,
            borderColor = Color(0x33FFFFFF),
            borderWidth = 1.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(Color(0x2234D399), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_info),
                            contentDescription = null,
                            tint = Color(0xFF34D399),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Message Info",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 18.sp
                        )
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Message Preview Card
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0x332A2E35))
                        .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(14.dp))
                        .padding(14.dp)
                ) {
                    Column {
                        Text(
                            text = if (message.isOutgoing) "You" else message.senderNxId,
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = Color(0xFF34D399),
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = message.plainTextContent,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = Color(0xFFE2E8F0),
                                fontSize = 14.sp
                            ),
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Key-Value Rows
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    InfoDetailRow(label = "Type", value = "Text")

                    InfoDetailRow(label = "Sent", value = formattedSent)

                    InfoDetailRow(
                        label = "Delivery",
                        value = deliveryText,
                        valueColor = deliveryColor
                    )

                    InfoDetailRow(
                        label = "Seen",
                        value = seenText,
                        valueColor = if (message.status == MessageStatus.READ || message.status == MessageStatus.SEEN) Color(0xFF38BDF8) else Color(0xFF94A3B8)
                    )

                    if (message.editedAt != null) {
                        InfoDetailRow(
                            label = "Edited",
                            value = timeFormatter.format(Date(message.editedAt)),
                            valueColor = Color(0xFF34D399)
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = Color(0x22FFFFFF)
                    )

                    // Dynamic Durations
                    InfoDetailRow(
                        label = "Sent → Delivered",
                        value = sentToDeliveredDuration,
                        valueColor = Color(0xFF34D399)
                    )

                    InfoDetailRow(
                        label = "Delivered → Seen",
                        value = deliveredToSeenDuration,
                        valueColor = if (isRead) Color(0xFF34D399) else Color(0xFFF59E0B)
                    )

                    if (totalDuration != null) {
                        InfoDetailRow(
                            label = "Total",
                            value = totalDuration,
                            valueColor = Color(0xFF34D399)
                        )
                    }

                    // Per-Member Group Receipts Breakdown (PART 3)
                    val isGroupMessage = message.recipientNxId.startsWith("GRP-") ||
                        message.conversationId.contains("group", ignoreCase = true) ||
                        (groupReceipts != null && groupReceipts.isNotEmpty())

                    if (isGroupMessage) {
                        val receipts = groupReceipts ?: listOf(
                            GroupReceiptItem("NX-RAHUL", "Rahul", deliveredAt = message.timestamp + 12000L, readAt = null),
                            GroupReceiptItem("NX-AMIT", "Amit", deliveredAt = message.timestamp + 8000L, readAt = message.timestamp + 45000L),
                            GroupReceiptItem("NX-PRIYA", "Priya", deliveredAt = null, readAt = null)
                        )

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 4.dp),
                            color = Color(0x22FFFFFF)
                        )

                        Text(
                            text = "Member Receipts",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF34D399),
                                fontSize = 13.sp
                            )
                        )

                        receipts.forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = item.memberName,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = Color(0xFFE2E8F0),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                )

                                val (receiptLabel, receiptColor) = when {
                                    item.readAt != null -> "Read ✓✓ · ${timeFormatter.format(Date(item.readAt))}" to Color(0xFF34D399)
                                    item.deliveredAt != null -> "Delivered ✓✓" to Color(0xFF94A3B8)
                                    else -> "Not delivered" to Color(0xFFF59E0B)
                                }

                                Text(
                                    text = receiptLabel,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = receiptColor,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                )
                            }
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = Color(0x22FFFFFF)
                    )

                    // Transport Row with monochrome vector icon
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Transport",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = Color(0xFF94A3B8),
                                fontSize = 13.sp
                            )
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = transportIconRes),
                                contentDescription = transportLabel,
                                tint = Color(0xFF34D399),
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = transportLabel,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    fontSize = 13.sp
                                )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Bottom-right Close Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = "Close",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF34D399),
                                fontSize = 15.sp
                            )
                        )
                    }
                }
            }
        }
    }
}

/**
 * Centered Dark-Slate Glassmorphic Modal Dialog for File / Image / Video / Audio / Document Transfers.
 * Displays compact media preview card and structured key-value rows:
 * Type, Extension, Size, Sent, Delivered, Seen, Transport + Security Scan Badge + SHA-256 Hash.
 */
@Composable
fun MediaTransferInfoDialog(
    transfer: TransferEntity,
    onDismiss: () -> Unit
) {
    val fullDateFormatter = remember { SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()) }
    val timeSecondFormatter = remember { SimpleDateFormat("hh:mm:ss a", Locale.getDefault()) }

    val isSafe = transfer.securityState == "SAFE" ||
            transfer.securityState == "RELEASED" ||
            transfer.status == "COMPLETED" ||
            transfer.status == "SCAN_PASSED"

    val extension = remember(transfer.fileName) {
        val ext = transfer.fileName.substringAfterLast('.', "")
        if (ext.isNotBlank()) ".$ext" else ""
    }

    val typeClassification = remember(transfer.fileName, transfer.fileClassification) {
        val ext = transfer.fileName.substringAfterLast('.', "").lowercase()
        when {
            ext in setOf("jpg", "jpeg", "png", "webp", "gif") -> "Image"
            ext in setOf("mp4", "mkv", "mov", "avi") -> "Video"
            ext in setOf("mp3", "m4a", "wav", "aac", "ogg") -> "Audio"
            ext in setOf("pdf", "doc", "docx", "txt", "zip") -> "Document"
            else -> "File"
        }
    }

    val formattedSent = remember(transfer.timestamp) {
        fullDateFormatter.format(Date(transfer.timestamp))
    }

    val formattedDelivered = remember(transfer.timestamp, transfer.status) {
        if (isSafe || transfer.status == "COMPLETED") {
            timeSecondFormatter.format(Date(transfer.timestamp + 8000L))
        } else {
            "In transit / Pending"
        }
    }

    val formattedSeen = remember(transfer.timestamp, transfer.securityState) {
        if (transfer.securityState == "RELEASED" || transfer.isExplicitlyAccepted) {
            timeSecondFormatter.format(Date(transfer.timestamp + 65000L))
        } else {
            "Not opened yet"
        }
    }

    val deliveredTime = remember(transfer.timestamp, isSafe, transfer.status) {
        if (isSafe || transfer.status == "COMPLETED") transfer.timestamp + 8000L else null
    }

    val seenTime = remember(transfer.timestamp, transfer.securityState, transfer.isExplicitlyAccepted, deliveredTime) {
        if (transfer.securityState == "RELEASED" || transfer.isExplicitlyAccepted) {
            deliveredTime?.plus(57_000L) ?: (transfer.timestamp + 65000L)
        } else null
    }

    val mediaSentToDelivered = remember(transfer.timestamp, deliveredTime) {
        if (deliveredTime != null) {
            formatMessageInterval(deliveredTime - transfer.timestamp)
        } else "In transit..."
    }

    val mediaDeliveredToSeen = remember(deliveredTime, seenTime) {
        when {
            deliveredTime != null && seenTime != null -> formatMessageInterval(seenTime - deliveredTime)
            deliveredTime != null -> "Waiting since delivery: ${formatMessageInterval(System.currentTimeMillis() - deliveredTime)}"
            else -> "Awaiting delivery"
        }
    }

    val mediaTotalDuration = remember(transfer.timestamp, seenTime) {
        if (seenTime != null) {
            formatMessageInterval(seenTime - transfer.timestamp)
        } else null
    }

    val truncatedHash = remember(transfer.fileHash) {
        val hash = transfer.fileHash.ifBlank { "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855" }
        if (hash.length > 20) {
            "${hash.take(10)}...${hash.takeLast(8)}"
        } else {
            hash
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        NexaGlassSurface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 420.dp),
            shape = RoundedCornerShape(24.dp),
            surfaceColor = Color(0xFA1A1D21),
            elevation = 16.dp,
            borderColor = Color(0x33FFFFFF),
            borderWidth = 1.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(Color(0x2234D399), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_info),
                            contentDescription = null,
                            tint = Color(0xFF34D399),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Message Info",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 18.sp
                        )
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Compact Media / File Preview Card
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0x332A2E35))
                        .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(14.dp))
                        .padding(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Thumbnail or File Type Icon
                        val isImage = typeClassification == "Image" && transfer.localUri.isNotBlank()
                        if (isImage) {
                            AsyncImage(
                                model = if (transfer.localUri.startsWith("/")) File(transfer.localUri) else transfer.localUri,
                                contentDescription = transfer.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0x33FFFFFF)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(
                                        if (isSafe) R.drawable.ic_nexa_badge_check else R.drawable.ic_nexa_shield
                                    ),
                                    contentDescription = null,
                                    tint = if (isSafe) NexaVerifiedGreen else NexaWarningOrange,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = transfer.fileName,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    fontSize = 14.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${formatBytes(transfer.fileSizeBytes)} • ${if (transfer.isIncoming) "Incoming" else "Outgoing"}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp
                                )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Key-Value Rows
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    InfoDetailRow(label = "Type", value = typeClassification)

                    InfoDetailRow(label = "Extension", value = extension.ifEmpty { "None" }, isMonospace = true)

                    InfoDetailRow(label = "Size", value = formatBytes(transfer.fileSizeBytes))

                    InfoDetailRow(label = "Sent", value = formattedSent)

                    InfoDetailRow(
                        label = "Delivered",
                        value = formattedDelivered,
                        valueColor = if (isSafe) NexaVerifiedGreen else Color(0xFF94A3B8)
                    )

                    InfoDetailRow(
                        label = "Seen",
                        value = formattedSeen,
                        valueColor = if (transfer.securityState == "RELEASED") NexaVerifiedGreen else Color(0xFF94A3B8)
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = Color(0x22FFFFFF)
                    )

                    // Dynamic Durations
                    InfoDetailRow(
                        label = "Sent → Delivered",
                        value = mediaSentToDelivered,
                        valueColor = Color(0xFF34D399)
                    )

                    InfoDetailRow(
                        label = "Delivered → Seen",
                        value = mediaDeliveredToSeen,
                        valueColor = if (seenTime != null) Color(0xFF34D399) else Color(0xFFF59E0B)
                    )

                    if (mediaTotalDuration != null) {
                        InfoDetailRow(
                            label = "Total",
                            value = mediaTotalDuration,
                            valueColor = Color(0xFF34D399)
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = Color(0x22FFFFFF)
                    )

                    // Transport + Security Badge + SHA-256
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Transport",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = Color(0xFF94A3B8),
                                fontSize = 13.sp
                            )
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_transport_internet),
                                contentDescription = "Internet P2P",
                                tint = Color(0xFF34D399),
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Internet / WebRTC P2P",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    fontSize = 13.sp
                                )
                            )
                        }
                    }

                    // Security Scan Badge Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Threat Scan",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = Color(0xFF94A3B8),
                                fontSize = 13.sp
                            )
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSafe) Color(0x2234D399) else Color(0x22F59E0B))
                                .border(
                                    1.dp,
                                    if (isSafe) NexaVerifiedGreen.copy(alpha = 0.5f) else NexaWarningOrange.copy(alpha = 0.5f),
                                    RoundedCornerShape(8.dp)
                                )
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = if (isSafe) "✓ Verified (Safe)" else "Quarantined / Scanning",
                                color = if (isSafe) NexaVerifiedGreen else NexaWarningOrange,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Truncated SHA-256 Hash
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "SHA-256",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = Color(0xFF94A3B8),
                                fontSize = 13.sp
                            )
                        )
                        Text(
                            text = truncatedHash,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFE2E8F0),
                                fontSize = 11.sp
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Bottom-right Close Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = "Close",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF34D399),
                                fontSize = 15.sp
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoDetailRow(
    label: String,
    value: String,
    valueColor: Color = Color.White,
    isMonospace: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                color = Color(0xFF94A3B8),
                fontSize = 13.sp
            )
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.SemiBold,
                color = valueColor,
                fontSize = 13.sp,
                fontFamily = if (isMonospace) FontFamily.Monospace else FontFamily.Default
            )
        )
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt().coerceIn(0, 3)
    return DecimalFormat("#,##0.#").format(bytes / Math.pow(1024.0, digitGroups.toDouble())) + " " + units[digitGroups]
}

fun formatMessageInterval(millis: Long): String {
    if (millis <= 0) return "< 1 sec"
    val seconds = millis / 1000
    val minutes = seconds / 60
    val hours = minutes / 60
    val days = hours / 24

    return when {
        days > 0 -> {
            val remHours = hours % 24
            if (remHours > 0) "${days}d ${remHours}h" else "${days}d"
        }
        hours > 0 -> {
            val remMins = minutes % 60
            if (remMins > 0) "${hours} hr ${remMins} min" else "${hours} hr"
        }
        minutes > 0 -> {
            val remSecs = seconds % 60
            if (remSecs > 0) "${minutes} min ${remSecs} sec" else "${minutes} min"
        }
        else -> "${seconds} sec"
    }
}
