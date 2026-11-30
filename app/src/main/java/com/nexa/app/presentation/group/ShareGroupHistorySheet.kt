package com.nexa.app.presentation.group

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nexa.app.core.group.HistoryContentFilters
import com.nexa.app.core.group.HistoryRangeType
import com.nexa.app.core.group.HistorySnapshotOptions

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShareGroupHistorySheet(
    memberName: String,
    onDismiss: () -> Unit,
    onConfirm: (HistorySnapshotOptions) -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val surfaceColor = if (isDark) Color(0xFF181B1F) else Color(0xFFFFFFFF)
    val textColor = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val subTextColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)
    val accentMint = Color(0xFF34D399)

    var shareMode by remember { mutableStateOf<String>("NO_HISTORY") } // NO_HISTORY, SELECTED_HISTORY
    var includeText by remember { mutableStateOf(true) }
    var includeImages by remember { mutableStateOf(true) }
    var includeVideos by remember { mutableStateOf(true) }
    var includeDocs by remember { mutableStateOf(true) }
    var includeGifs by remember { mutableStateOf(true) }
    var includeVoice by remember { mutableStateOf(true) }
    var rangeType by remember { mutableStateOf(HistoryRangeType.ALL_AVAILABLE) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = surfaceColor,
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
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(accentMint.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = null,
                            tint = accentMint,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Share Group History?",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = textColor
                        )
                        Text(
                            text = "Choose history access for $memberName",
                            fontSize = 12.sp,
                            color = subTextColor
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Option 1: No History (Default)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (shareMode == "NO_HISTORY") accentMint.copy(alpha = 0.08f) else Color.Transparent)
                        .border(
                            1.dp,
                            if (shareMode == "NO_HISTORY") accentMint.copy(alpha = 0.4f) else (if (isDark) Color(0x22FFFFFF) else Color(0x11000000)),
                            RoundedCornerShape(14.dp)
                        )
                        .clickable { shareMode = "NO_HISTORY" }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = shareMode == "NO_HISTORY",
                        onClick = { shareMode = "NO_HISTORY" },
                        colors = RadioButtonDefaults.colors(selectedColor = accentMint)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "No History (Start From Joining)",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor
                        )
                        Text(
                            text = "Recommended. $memberName sees only messages sent after joining.",
                            fontSize = 11.sp,
                            color = subTextColor
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Option 2: Selected History
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (shareMode == "SELECTED_HISTORY") accentMint.copy(alpha = 0.08f) else Color.Transparent)
                        .border(
                            1.dp,
                            if (shareMode == "SELECTED_HISTORY") accentMint.copy(alpha = 0.4f) else (if (isDark) Color(0x22FFFFFF) else Color(0x11000000)),
                            RoundedCornerShape(14.dp)
                        )
                        .clickable { shareMode = "SELECTED_HISTORY" }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = shareMode == "SELECTED_HISTORY",
                        onClick = { shareMode = "SELECTED_HISTORY" },
                        colors = RadioButtonDefaults.colors(selectedColor = accentMint)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Selected History (Admin Authorization)",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor
                        )
                        Text(
                            text = "Share pre-approved message history & media.",
                            fontSize = 11.sp,
                            color = subTextColor
                        )
                    }
                }

                // Granular controls if Selected History
                AnimatedVisibility(visible = shareMode == "SELECTED_HISTORY") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                    ) {
                        Text(
                            text = "Content Types to Include:",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            FilterChip(label = "Text", selected = includeText, onToggle = { includeText = it })
                            FilterChip(label = "Images", selected = includeImages, onToggle = { includeImages = it })
                            FilterChip(label = "Videos", selected = includeVideos, onToggle = { includeVideos = it })
                            FilterChip(label = "Documents", selected = includeDocs, onToggle = { includeDocs = it })
                            FilterChip(label = "GIFs", selected = includeGifs, onToggle = { includeGifs = it })
                            FilterChip(label = "Voice", selected = includeVoice, onToggle = { includeVoice = it })
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = "Time Range:",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            RangeChip("All available", rangeType == HistoryRangeType.ALL_AVAILABLE) { rangeType = HistoryRangeType.ALL_AVAILABLE }
                            RangeChip("Last 7 days", rangeType == HistoryRangeType.LAST_7_DAYS) { rangeType = HistoryRangeType.LAST_7_DAYS }
                            RangeChip("Last 30 days", rangeType == HistoryRangeType.LAST_30_DAYS) { rangeType = HistoryRangeType.LAST_30_DAYS }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Security note
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isDark) Color(0x1534D399) else Color(0x1010B981))
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = accentMint,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Deleted messages & tombstones are 100% excluded at data level.",
                                fontSize = 10.sp,
                                color = accentMint
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Cancel", color = subTextColor)
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Button(
                        onClick = {
                            val options = HistorySnapshotOptions(
                                shareHistory = (shareMode == "SELECTED_HISTORY"),
                                contentFilters = HistoryContentFilters(
                                    includeText = includeText,
                                    includeImages = includeImages,
                                    includeVideos = includeVideos,
                                    includeDocuments = includeDocs,
                                    includeGifsMemes = includeGifs,
                                    includeVoice = includeVoice
                                ),
                                rangeType = rangeType
                            )
                            onConfirm(options)
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = accentMint)
                    ) {
                        Text("Confirm & Add", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChip(
    label: String,
    selected: Boolean,
    onToggle: (Boolean) -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val accentMint = Color(0xFF34D399)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accentMint.copy(alpha = 0.2f) else if (isDark) Color(0x15FFFFFF) else Color(0x0A000000))
            .border(
                1.dp,
                if (selected) accentMint else (if (isDark) Color(0x22FFFFFF) else Color(0x15000000)),
                RoundedCornerShape(8.dp)
            )
            .clickable { onToggle(!selected) }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = accentMint,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = label,
                fontSize = 12.sp,
                color = if (selected) accentMint else (if (isDark) Color(0xFFCBD5E1) else Color(0xFF475569)),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            )
        }
    }
}

@Composable
private fun RangeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val accentMint = Color(0xFF34D399)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accentMint.copy(alpha = 0.2f) else if (isDark) Color(0x15FFFFFF) else Color(0x0A000000))
            .border(
                1.dp,
                if (selected) accentMint else (if (isDark) Color(0x22FFFFFF) else Color(0x15000000)),
                RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = if (selected) accentMint else (if (isDark) Color(0xFFCBD5E1) else Color(0xFF475569)),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}
