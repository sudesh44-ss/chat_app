package com.nexa.app.presentation.settings.network

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Router
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.core.storage.NexaStorageManager
import com.nexa.app.core.storage.SelectiveCacheBreakdown
import com.nexa.app.core.storage.SelectiveCacheCategory
import com.nexa.app.core.storage.StorageCategoryBreakdown
import com.nexa.app.core.theme.isNexaDarkTheme
import com.nexa.app.data.local.preferences.CacheRetentionPeriod
import com.nexa.app.data.local.preferences.CacheRetentionScope
import com.nexa.app.data.local.preferences.CallsLowDataMode
import com.nexa.app.data.local.preferences.DataUsageCategory
import com.nexa.app.data.local.preferences.DataUsageNetworkTab
import com.nexa.app.data.local.preferences.MaxCacheSizeOption
import com.nexa.app.data.local.preferences.MediaAutoReceivePreferences
import com.nexa.app.data.local.preferences.ProxyProtocol
import com.nexa.app.data.local.preferences.ProxySettingsConfig
import com.nexa.app.data.local.preferences.StorageAndDataPreferences
import com.nexa.app.data.local.preferences.StorageAndDataState
import com.nexa.app.data.local.preferences.StorageUsageBottomTab
import com.nexa.app.presentation.settings.components.SettingsCard
import com.nexa.app.presentation.settings.components.SettingsDetailPage
import com.nexa.app.presentation.settings.components.SettingsDivider
import com.nexa.app.presentation.settings.components.SettingsInfoBanner
import com.nexa.app.presentation.settings.components.SettingsRadioRow
import com.nexa.app.presentation.settings.components.SettingsSectionLabel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class StorageDataSubRoute {
    MAIN,
    STORAGE_USAGE,
    DATA_USAGE
}

@Composable
fun GranularStorageAndDataSection(
    storageAndDataPreferences: StorageAndDataPreferences,
    mediaAutoReceivePreferences: MediaAutoReceivePreferences,
    onOpenStorageUsage: () -> Unit,
    onOpenDataUsage: () -> Unit,
    onDeleteAllDrafts: (suspend () -> Int)?,
    onStatusMessage: (String) -> Unit
) {
    val state by storageAndDataPreferences.state.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val isDark = isNexaDarkTheme()
    val primaryText = if (isDark) Color.White else Color(0xFF111111)
    val secondaryText = if (isDark) Color(0xFFA0A7B5) else Color(0xFF555B66)
    val dialogBg = if (isDark) Color(0xFF1E222B) else Color.White

    var showCallsLowDataDialog by remember { mutableStateOf(false) }
    var showProxyDialog by remember { mutableStateOf(false) }
    var showResetAutoDownloadDialog by remember { mutableStateOf(false) }
    var showDeleteDraftsDialog by remember { mutableStateOf(false) }

    SettingsSectionLabel("Detailed Usage & Controls")
    SettingsCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenStorageUsage)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.PieChart,
                contentDescription = null,
                tint = Color(0xFF38BDF8),
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Storage Usage", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = primaryText)
                Text(
                    "Selective category cache, auto-remove & SQLCipher compact",
                    fontSize = 12.sp,
                    color = secondaryText
                )
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = secondaryText)
        }

        SettingsDivider()

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenDataUsage)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.DataUsage,
                contentDescription = null,
                tint = Color(0xFF10B981),
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Data Usage", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = primaryText)
                Text(
                    "Total: ${NexaStorageManager.formatBytes(state.totalBytesForTab(DataUsageNetworkTab.ALL))} (Mobile, Wi-Fi, Roaming)",
                    fontSize = 12.sp,
                    color = secondaryText
                )
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = secondaryText)
        }

        SettingsDivider()

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showResetAutoDownloadDialog = true }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.RestartAlt,
                contentDescription = null,
                tint = Color(0xFFEF4444),
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = "Reset Auto-Download Settings",
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFFEF4444),
                modifier = Modifier.weight(1f)
            )
        }
    }

    SettingsSectionLabel("Calls & Proxy")
    SettingsCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showCallsLowDataDialog = true }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Call,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Use Less Data for Calls", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = primaryText)
                Text(state.callsLowDataMode.label, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = secondaryText)
        }

        SettingsDivider()

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showProxyDialog = true }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Router,
                contentDescription = null,
                tint = Color(0xFFA855F7),
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Proxy Settings", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = primaryText)
                Text(state.proxySettings.summaryText(), fontSize = 12.sp, color = secondaryText)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = secondaryText)
        }

        SettingsDivider()

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showDeleteDraftsDialog = true }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.DeleteForever,
                contentDescription = null,
                tint = Color(0xFFEF4444),
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Delete All Drafts", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color(0xFFEF4444))
                Text("Remove unsent typed message drafts from all chats", fontSize = 12.sp, color = secondaryText)
            }
        }
    }

    if (showCallsLowDataDialog) {
        AlertDialog(
            onDismissRequest = { showCallsLowDataDialog = false },
            containerColor = dialogBg,
            title = { Text("Use Less Data for Calls", color = primaryText, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    CallsLowDataMode.entries.forEachIndexed { idx, mode ->
                        SettingsRadioRow(
                            title = mode.label,
                            subtitle = when (mode) {
                                CallsLowDataMode.NEVER -> "Full 32 kbps Opus voice quality"
                                CallsLowDataMode.ONLY_WHILE_ROAMING -> "Reduce Opus bitrate to 16 kbps while roaming"
                                CallsLowDataMode.ONLY_ON_MOBILE_DATA -> "Reduce Opus bitrate to 16 kbps on cellular networks"
                                CallsLowDataMode.ALWAYS -> "Always cap WebRTC voice bitrate to 14 kbps"
                            },
                            selected = state.callsLowDataMode == mode,
                            onClick = {
                                storageAndDataPreferences.setCallsLowDataMode(mode)
                                onStatusMessage("Calls low-data mode set to: ${mode.label}")
                                showCallsLowDataDialog = false
                            }
                        )
                        if (idx < CallsLowDataMode.entries.lastIndex) SettingsDivider()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCallsLowDataDialog = false }) { Text("Close") }
            }
        )
    }

    if (showProxyDialog) {
        var enabled by remember(state.proxySettings) { mutableStateOf(state.proxySettings.enabled) }
        var protocol by remember(state.proxySettings) { mutableStateOf(state.proxySettings.protocol) }
        var host by remember(state.proxySettings) { mutableStateOf(state.proxySettings.host) }
        var portText by remember(state.proxySettings) { mutableStateOf(state.proxySettings.port.toString()) }
        var username by remember(state.proxySettings) { mutableStateOf(state.proxySettings.username) }
        var password by remember(state.proxySettings) { mutableStateOf(state.proxySettings.password) }

        AlertDialog(
            onDismissRequest = { showProxyDialog = false },
            containerColor = dialogBg,
            title = { Text("Proxy Settings", color = primaryText, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Use Proxy", color = primaryText, fontWeight = FontWeight.Medium)
                        Switch(checked = enabled, onCheckedChange = { enabled = it })
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProxyProtocol.entries.forEach { p ->
                            val selected = protocol == p
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                        else Color(0x18888888)
                                    )
                                    .border(
                                        1.dp,
                                        if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { protocol = p }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = p.label,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) MaterialTheme.colorScheme.primary else secondaryText
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text("Server Host / IP") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Port (e.g. 1080)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Username (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Password (optional)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                ElevatedButton(onClick = {
                    val port = portText.toIntOrNull()?.coerceIn(1, 65535) ?: 1080
                    storageAndDataPreferences.updateProxySettings(
                        ProxySettingsConfig(
                            enabled = enabled,
                            protocol = protocol,
                            host = host,
                            port = port,
                            username = username,
                            password = password
                        )
                    )
                    onStatusMessage(
                        if (enabled) "Proxy saved (${protocol.label} ${host.trim()}:$port)"
                        else "Proxy disabled"
                    )
                    showProxyDialog = false
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showProxyDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showResetAutoDownloadDialog) {
        AlertDialog(
            onDismissRequest = { showResetAutoDownloadDialog = false },
            containerColor = dialogBg,
            title = { Text("Reset Auto-Download Settings?", color = primaryText, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "All media auto-download preferences will revert to default (Wi-Fi Only).",
                    color = secondaryText,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                ElevatedButton(
                    onClick = {
                        storageAndDataPreferences.resetAutoDownloadSettings(mediaAutoReceivePreferences)
                        showResetAutoDownloadDialog = false
                        onStatusMessage("Auto-download settings reset to default (Wi-Fi Only)")
                    },
                    colors = ButtonDefaults.elevatedButtonColors(containerColor = Color(0xFFEF4444), contentColor = Color.White)
                ) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { showResetAutoDownloadDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showDeleteDraftsDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDraftsDialog = false },
            containerColor = dialogBg,
            title = { Text("Delete All Drafts?", color = primaryText, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "All unsent typed message drafts across every conversation will be permanently removed.",
                    color = secondaryText,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                ElevatedButton(
                    onClick = {
                        showDeleteDraftsDialog = false
                        coroutineScope.launch {
                            val deleted = onDeleteAllDrafts?.invoke() ?: 0
                            onStatusMessage("Deleted $deleted local chat draft(s)")
                        }
                    },
                    colors = ButtonDefaults.elevatedButtonColors(containerColor = Color(0xFFEF4444), contentColor = Color.White)
                ) { Text("Delete All") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDraftsDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun StorageUsageDetailView(
    storageManager: NexaStorageManager,
    storageAndDataPreferences: StorageAndDataPreferences,
    overallBreakdown: StorageCategoryBreakdown,
    onClearLocalDatabase: (suspend () -> Unit)?,
    onNavigateBack: () -> Unit,
    onStorageChanged: () -> Unit
) {
    val state by storageAndDataPreferences.state.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val isDark = isNexaDarkTheme()
    val primaryText = if (isDark) Color.White else Color(0xFF111111)
    val secondaryText = if (isDark) Color(0xFFA0A7B5) else Color(0xFF555B66)
    val dialogBg = if (isDark) Color(0xFF1E222B) else Color.White

    var selectiveBreakdown by remember { mutableStateOf(SelectiveCacheBreakdown()) }
    var checkedCategories by remember { mutableStateOf(SelectiveCacheCategory.entries.toSet()) }
    var selectedBottomTab by remember { mutableStateOf(StorageUsageBottomTab.CHATS) }
    var overflowExpanded by remember { mutableStateOf(false) }
    var showClearDbDialog by remember { mutableStateOf(false) }
    var editingRetentionScope by remember { mutableStateOf<CacheRetentionScope?>(null) }
    var actionFeedback by remember { mutableStateOf<String?>(null) }

    fun refreshSelective() {
        coroutineScope.launch {
            selectiveBreakdown = storageManager.calculateSelectiveCacheBreakdown()
        }
    }

    LaunchedEffect(Unit) { refreshSelective() }

    val selectedBytes = selectiveBreakdown.selectedTotalBytes(checkedCategories)

    SettingsDetailPage(title = "Storage Usage", onBack = onNavigateBack) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Cached Categories & Retention",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = secondaryText
            )
            Box {
                IconButton(onClick = { overflowExpanded = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More options", tint = primaryText)
                }
                DropdownMenu(expanded = overflowExpanded, onDismissRequest = { overflowExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text("Clear Local Database") },
                        onClick = {
                            overflowExpanded = false
                            showClearDbDialog = true
                        }
                    )
                }
            }
        }

        // Donut ring + selected category total
        SettingsCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(modifier = Modifier.size(148.dp), contentAlignment = Alignment.Center) {
                    Canvas(modifier = Modifier.size(132.dp)) {
                        val activeTotal = selectedBytes.coerceAtLeast(1L).toFloat()
                        if (selectedBytes <= 0L) {
                            drawArc(
                                color = Color(0x33888888),
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = Stroke(width = 16.dp.toPx(), cap = StrokeCap.Round)
                            )
                        } else {
                            var startAngle = -90f
                            SelectiveCacheCategory.entries.filter { it in checkedCategories }.forEach { category ->
                                val bytes = selectiveBreakdown.bytesFor(category)
                                if (bytes > 0L) {
                                    val sweep = (bytes / activeTotal) * 360f
                                    drawArc(
                                        color = Color(category.colorHex),
                                        startAngle = startAngle,
                                        sweepAngle = sweep.coerceAtLeast(2f),
                                        useCenter = false,
                                        style = Stroke(width = 16.dp.toPx(), cap = StrokeCap.Butt)
                                    )
                                    startAngle += sweep
                                }
                            }
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = NexaStorageManager.formatBytes(selectedBytes),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = primaryText
                        )
                        Text(
                            text = "Selected",
                            fontSize = 11.sp,
                            color = secondaryText
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                SelectiveCacheCategory.entries.forEachIndexed { idx, category ->
                    val checked = category in checkedCategories
                    val catBytes = selectiveBreakdown.bytesFor(category)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                checkedCategories = if (checked) checkedCategories - category else checkedCategories + category
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                checkedCategories = if (isChecked) checkedCategories + category else checkedCategories - category
                            }
                        )
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(Color(category.colorHex))
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(category.displayName, fontSize = 14.sp, color = primaryText, modifier = Modifier.weight(1f))
                        Text(NexaStorageManager.formatBytes(catBytes), fontSize = 13.sp, color = secondaryText)
                    }
                    if (idx < SelectiveCacheCategory.entries.lastIndex) SettingsDivider()
                }

                Spacer(modifier = Modifier.height(12.dp))

                ElevatedButton(
                    onClick = {
                        coroutineScope.launch {
                            val result = storageManager.clearSelectedCacheCategories(checkedCategories)
                            actionFeedback = "Cleared ${NexaStorageManager.formatBytes(result.bytesCleared)} across ${checkedCategories.size} checked categories"
                            refreshSelective()
                            onStorageChanged()
                        }
                    },
                    enabled = checkedCategories.isNotEmpty() && selectedBytes > 0L,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Clear Cache (${NexaStorageManager.formatBytes(selectedBytes)})",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (!actionFeedback.isNullOrBlank()) {
            Text(actionFeedback!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }

        SettingsSectionLabel("Auto-remove cached media")
        SettingsCard {
            CacheRetentionScope.entries.forEachIndexed { idx, scope ->
                val period = state.retentionByScope[scope] ?: CacheRetentionPeriod.ONE_MONTH
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { editingRetentionScope = scope }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(scope.label, fontSize = 14.sp, color = primaryText)
                    Text(period.label, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
                if (idx < CacheRetentionScope.entries.lastIndex) SettingsDivider()
            }
        }

        SettingsSectionLabel("Maximum cache size")
        SettingsCard {
            val options = MaxCacheSizeOption.entries
            val currentIdx = options.indexOf(state.maxCacheSize).coerceAtLeast(0)
            Column(modifier = Modifier.padding(16.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Cache Limit", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = primaryText)
                    Text(state.maxCacheSize.label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = currentIdx.toFloat(),
                    onValueChange = { raw ->
                        val next = options[raw.roundToInt().coerceIn(0, options.lastIndex)]
                        storageAndDataPreferences.setMaxCacheSize(next)
                    },
                    onValueChangeFinished = {
                        coroutineScope.launch {
                            val trimmed = storageManager.trimCacheToMaxSize(state.maxCacheSize.maxBytes)
                            if (trimmed.bytesCleared > 0L) {
                                actionFeedback = "Trimmed ${NexaStorageManager.formatBytes(trimmed.bytesCleared)} to stay under ${state.maxCacheSize.label}"
                                refreshSelective()
                                onStorageChanged()
                            }
                        }
                    },
                    valueRange = 0f..(options.lastIndex.toFloat()),
                    steps = (options.size - 2).coerceAtLeast(0)
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    options.forEach { opt ->
                        Text(opt.label, fontSize = 11.sp, color = secondaryText)
                    }
                }
            }
        }

        // Bottom 4-tab filter (Chats, Media, Files, Music)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(if (isDark) Color(0xFF1A202C) else Color(0xFFF1F5F9))
                .padding(4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            StorageUsageBottomTab.entries.forEach { tab ->
                val active = selectedBottomTab == tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent)
                        .clickable { selectedBottomTab = tab }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = tab.label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) (if (isDark) Color.Black else Color.White) else secondaryText
                    )
                }
            }
        }

        SettingsCard {
            val summaryText = when (selectedBottomTab) {
                StorageUsageBottomTab.CHATS ->
                    "Encrypted database: ${NexaStorageManager.formatBytes(overallBreakdown.encryptedDatabaseBytes)} · Backups: ${NexaStorageManager.formatBytes(overallBreakdown.encryptedBackupsBytes)}"
                StorageUsageBottomTab.MEDIA ->
                    "Images (${overallBreakdown.imagesCount}): ${NexaStorageManager.formatBytes(overallBreakdown.imagesBytes)} · Videos (${overallBreakdown.videosCount}): ${NexaStorageManager.formatBytes(overallBreakdown.videosBytes)}"
                StorageUsageBottomTab.FILES ->
                    "Documents (${overallBreakdown.documentsCount}): ${NexaStorageManager.formatBytes(overallBreakdown.documentsBytes)} · Downloads: ${NexaStorageManager.formatBytes(overallBreakdown.downloadsBytes)}"
                StorageUsageBottomTab.MUSIC ->
                    "Audio & Voice Notes (${overallBreakdown.audioCount}): ${NexaStorageManager.formatBytes(overallBreakdown.audioBytes)}"
            }
            Text(
                text = summaryText,
                fontSize = 13.sp,
                color = primaryText,
                modifier = Modifier.padding(16.dp)
            )
        }
    }

    if (editingRetentionScope != null) {
        val scope = editingRetentionScope!!
        val selected = state.retentionByScope[scope] ?: CacheRetentionPeriod.ONE_MONTH
        AlertDialog(
            onDismissRequest = { editingRetentionScope = null },
            containerColor = dialogBg,
            title = { Text("Auto-remove · ${scope.label}", color = primaryText, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    CacheRetentionPeriod.entries.forEachIndexed { idx, period ->
                        SettingsRadioRow(
                            title = period.label,
                            subtitle = if (period == CacheRetentionPeriod.NEVER) "Keep cached media until cleared manually" else "Delete untouched cache older than ${period.label}",
                            selected = selected == period,
                            onClick = {
                                storageAndDataPreferences.setRetentionPeriod(scope, period)
                                editingRetentionScope = null
                            }
                        )
                        if (idx < CacheRetentionPeriod.entries.lastIndex) SettingsDivider()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { editingRetentionScope = null }) { Text("Close") }
            }
        )
    }

    if (showClearDbDialog) {
        AlertDialog(
            onDismissRequest = { showClearDbDialog = false },
            containerColor = dialogBg,
            title = { Text("Clear Local Database?", color = primaryText, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Compacts SQLCipher local search/media index cache via VACUUM to reclaim space. Your E2EE keys, messages, and contacts will remain 100% intact.",
                    color = secondaryText,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                ElevatedButton(onClick = {
                    showClearDbDialog = false
                    coroutineScope.launch {
                        val vacuumRes = storageManager.clearLocalDatabaseCache {
                            // Synchronous hook only when DB executor does not suspend; async hook invoked below
                        }
                        onClearLocalDatabase?.invoke()
                        actionFeedback = if (vacuumRes.success) {
                            "Local database compacted (reclaimed ${NexaStorageManager.formatBytes(vacuumRes.bytesReclaimed)})"
                        } else {
                            "Local database compaction skipped"
                        }
                        onStorageChanged()
                    }
                }) {
                    Text("Compact & Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDbDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun DataUsageDetailView(
    storageAndDataPreferences: StorageAndDataPreferences,
    onOpenAutoDownloadSettings: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val state by storageAndDataPreferences.state.collectAsState()
    val isDark = isNexaDarkTheme()
    val primaryText = if (isDark) Color.White else Color(0xFF111111)
    val secondaryText = if (isDark) Color(0xFFA0A7B5) else Color(0xFF555B66)
    val dialogBg = if (isDark) Color(0xFF1E222B) else Color.White

    var selectedTab by remember { mutableStateOf(DataUsageNetworkTab.ALL) }
    var expandedCategories by remember { mutableStateOf<Set<DataUsageCategory>>(emptySet()) }
    var showResetDialog by remember { mutableStateOf(false) }

    val categoryMap = state.usageByNetworkAndCategory[selectedTab].orEmpty()
    val totalBytes = categoryMap.values.sumOf { it.totalBytes }

    SettingsDetailPage(title = "Data Usage", onBack = onNavigateBack) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(if (isDark) Color(0xFF1A202C) else Color(0xFFF1F5F9))
                .padding(4.dp)
        ) {
            DataUsageNetworkTab.entries.forEach { tab ->
                val active = selectedTab == tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent)
                        .clickable { selectedTab = tab }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = tab.label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) (if (isDark) Color.Black else Color.White) else secondaryText
                    )
                }
            }
        }

        SettingsCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(modifier = Modifier.size(144.dp), contentAlignment = Alignment.Center) {
                    Canvas(modifier = Modifier.size(128.dp)) {
                        if (totalBytes <= 0L) {
                            drawArc(
                                color = Color(0x33888888),
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = Stroke(width = 16.dp.toPx(), cap = StrokeCap.Round)
                            )
                        } else {
                            val totalF = totalBytes.toFloat()
                            var startAngle = -90f
                            DataUsageCategory.entries.forEach { cat ->
                                val bytes = categoryMap[cat]?.totalBytes ?: 0L
                                if (bytes > 0L) {
                                    val sweep = (bytes / totalF) * 360f
                                    drawArc(
                                        color = Color(cat.colorHex),
                                        startAngle = startAngle,
                                        sweepAngle = sweep.coerceAtLeast(2f),
                                        useCenter = false,
                                        style = Stroke(width = 16.dp.toPx(), cap = StrokeCap.Butt)
                                    )
                                    startAngle += sweep
                                }
                            }
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (totalBytes <= 0L) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = secondaryText,
                                modifier = Modifier.size(18.dp)
                            )
                            Text("0 KB", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText)
                        } else {
                            Text(
                                text = NexaStorageManager.formatBytes(totalBytes),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = primaryText
                            )
                            Text(selectedTab.label, fontSize = 11.sp, color = secondaryText)
                        }
                    }
                }
            }
        }

        SettingsCard {
            DataUsageCategory.entries.forEachIndexed { idx, category ->
                val counter = categoryMap[category]
                val expanded = category in expandedCategories
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            expandedCategories = if (expanded) expandedCategories - category else expandedCategories + category
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(Color(category.colorHex))
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(category.label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = primaryText, modifier = Modifier.weight(1f))
                        Text(NexaStorageManager.formatBytes(counter?.totalBytes ?: 0L), fontSize = 13.sp, color = secondaryText)
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = secondaryText,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    AnimatedVisibility(visible = expanded) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, start = 20.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Sent: ${NexaStorageManager.formatBytes(counter?.sentBytes ?: 0L)}",
                                fontSize = 12.sp,
                                color = secondaryText
                            )
                            Text(
                                text = "Received: ${NexaStorageManager.formatBytes(counter?.receivedBytes ?: 0L)}",
                                fontSize = 12.sp,
                                color = secondaryText
                            )
                        }
                    }
                }
                if (idx < DataUsageCategory.entries.lastIndex) SettingsDivider()
            }
        }

        SettingsCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenAutoDownloadSettings)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Auto-Download Settings", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = primaryText)
                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = secondaryText)
            }
            SettingsDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showResetDialog = true }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Reset Statistics", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFEF4444))
            }
        }

        SettingsInfoBanner("Sent and received byte counters track encrypted media, messages, and call traffic per network interface.")
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            containerColor = dialogBg,
            title = { Text("Reset Statistics?", color = primaryText, fontWeight = FontWeight.Bold) },
            text = { Text("All Mobile, Wi-Fi, and Roaming byte counters will be zeroed.", color = secondaryText, fontSize = 13.sp) },
            confirmButton = {
                ElevatedButton(
                    onClick = {
                        storageAndDataPreferences.resetDataStatistics()
                        showResetDialog = false
                    },
                    colors = ButtonDefaults.elevatedButtonColors(containerColor = Color(0xFFEF4444), contentColor = Color.White)
                ) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) { Text("Cancel") }
            }
        )
    }
}
