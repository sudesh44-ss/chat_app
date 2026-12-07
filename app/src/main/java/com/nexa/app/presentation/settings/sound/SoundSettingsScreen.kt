package com.nexa.app.presentation.settings.sound

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.core.sound.AudioValidationResult
import com.nexa.app.core.sound.NexaSoundCatalog
import com.nexa.app.core.sound.NexaSoundTone
import com.nexa.app.data.local.preferences.SoundCategory
import com.nexa.app.data.local.preferences.SoundConfig
import com.nexa.app.data.local.preferences.SoundMode
import com.nexa.app.data.local.preferences.SoundPreferences
import com.nexa.app.presentation.settings.components.SettingsHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SoundSection(
    val title: String,
    val icon: ImageVector,
    val accent: Color,
    val categories: List<SoundCategory>
)

@Composable
fun SoundSettingsScreen(
    viewModel: SoundSettingsViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val state by viewModel.preferencesState.collectAsState()
    val previewingCategory by viewModel.previewingCategory.collectAsState()
    val previewingToneId by viewModel.previewingToneId.collectAsState()
    val generalNotifRes by viewModel.generalNotificationToneRes.collectAsState()
    val vibrationCueEnabled by viewModel.vibrationCueEnabled.collectAsState()

    var activePickerCategory by remember { mutableStateOf<SoundCategory?>(null) }
    var isPickingGeneralTone by remember { mutableStateOf(false) }

    val sections = buildSoundSections()

    // Stop any preview when leaving Sound Settings
    DisposableEffect(Unit) {
        onDispose { viewModel.stopPreview() }
    }

    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val cat = activePickerCategory
        if (uri != null && cat != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    viewModel.processSelectedAudioUri(context, uri, cat)
                }
                when (result) {
                    is AudioValidationResult.Success -> {
                        snackbarHostState.showSnackbar("✓ \"${result.displayName}\" set for ${cat.title}")
                    }
                    is AudioValidationResult.Error -> {
                        snackbarHostState.showSnackbar("Error: ${result.reason}")
                    }
                }
            }
        } else if (uri == null) {
            Toast.makeText(context, "No file selected", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            SettingsHeader(title = "Sound Settings", onBack = onBack)
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            sections.forEach { section ->
                item(key = section.title) {
                    SoundSectionCard(
                        section = section,
                        state = state,
                        previewingCategory = previewingCategory,
                        onOpenPicker = { cat -> activePickerCategory = cat },
                        onPreview = { cat ->
                            if (previewingCategory == cat) viewModel.stopPreview()
                            else viewModel.previewSound(cat)
                        }
                    )
                }
            }

            // General Notification & Vibration section (notification/ + New folder/ + vibration_notify)
            item(key = "general_notifications_vibration") {
                GeneralNotificationAndVibrationCard(
                    selectedGeneralTone = NexaSoundCatalog.findByResName(generalNotifRes)
                        ?: NexaSoundCatalog.generalNotificationTones.first(),
                    vibrationCueEnabled = vibrationCueEnabled,
                    previewingToneId = previewingToneId,
                    onOpenGeneralPicker = { isPickingGeneralTone = true },
                    onPreviewTone = { tone ->
                        if (previewingToneId == tone.id) viewModel.stopPreview()
                        else viewModel.previewTone(tone)
                    },
                    onToggleVibrationCue = { viewModel.setVibrationCueEnabled(it) }
                )
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    // Interactive Categorized Sound Picker Sheet
    val pickerCategory = activePickerCategory
    if (pickerCategory != null) {
        val currentConfig = state[pickerCategory] ?: SoundConfig(category = pickerCategory)
        SoundPickerModalSheet(
            title = pickerCategory.title,
            category = pickerCategory,
            currentConfig = currentConfig,
            previewingToneId = previewingToneId,
            onSelectTone = { tone ->
                viewModel.selectBuiltInTone(pickerCategory, tone)
                activePickerCategory = null
                viewModel.stopPreview()
            },
            onSelectSystemDefault = {
                viewModel.selectSystemDefault(pickerCategory)
                activePickerCategory = null
                viewModel.stopPreview()
            },
            onSelectSilent = {
                viewModel.setMode(pickerCategory, SoundMode.SILENT)
                activePickerCategory = null
                viewModel.stopPreview()
            },
            onPreviewTone = { tone ->
                if (previewingToneId == tone.id) viewModel.stopPreview()
                else viewModel.previewTone(tone)
            },
            onPreviewSystemDefault = {
                if (previewingToneId == SoundPreferences.SYSTEM_DEFAULT_SENTINEL) viewModel.stopPreview()
                else viewModel.previewSystemDefault(pickerCategory)
            },
            onChooseCustomFile = {
                fileLauncher.launch(
                    arrayOf("audio/mpeg", "audio/wav", "audio/x-wav", "audio/mp4", "audio/ogg", "audio/*")
                )
            },
            onResetToRecommended = {
                viewModel.resetToDefault(pickerCategory)
                activePickerCategory = null
                viewModel.stopPreview()
            },
            onDismiss = {
                viewModel.stopPreview()
                activePickerCategory = null
            }
        )
    }

    // General Notification Tone Picker Sheet
    if (isPickingGeneralTone) {
        val selectedGeneral = NexaSoundCatalog.findByResName(generalNotifRes)
            ?: NexaSoundCatalog.generalNotificationTones.first()
        GeneralTonePickerSheet(
            selectedTone = selectedGeneral,
            previewingToneId = previewingToneId,
            onSelectTone = { tone ->
                viewModel.selectGeneralNotificationTone(tone)
                isPickingGeneralTone = false
                viewModel.stopPreview()
            },
            onPreviewTone = { tone ->
                if (previewingToneId == tone.id) viewModel.stopPreview()
                else viewModel.previewTone(tone)
            },
            onDismiss = {
                viewModel.stopPreview()
                isPickingGeneralTone = false
            }
        )
    }
}

@Composable
private fun buildSoundSections(): List<SoundSection> {
    return listOf(
        SoundSection(
            title = "Messages",
            icon = Icons.Default.Message,
            accent = MaterialTheme.colorScheme.primary,
            categories = listOf(SoundCategory.MESSAGE, SoundCategory.GROUP_MESSAGE)
        ),
        SoundSection(
            title = "Calls",
            icon = Icons.Default.Call,
            accent = Color(0xFFFF6B35),
            categories = listOf(SoundCategory.CALL_RINGTONE)
        ),
        SoundSection(
            title = "Connection Requests",
            icon = Icons.Default.Link,
            accent = Color(0xFF7C4DFF),
            categories = listOf(SoundCategory.CONNECTION_REQUEST)
        ),
        SoundSection(
            title = "File Transfers",
            icon = Icons.Default.SwapVert,
            accent = MaterialTheme.colorScheme.tertiary,
            categories = listOf(
                SoundCategory.TRANSFER_STARTED,
                SoundCategory.TRANSFER_COMPLETED,
                SoundCategory.TRANSFER_FAILED
            )
        ),
        SoundSection(
            title = "Nearby & Mesh",
            icon = Icons.Default.CellTower,
            accent = Color(0xFF00BCD4),
            categories = listOf(
                SoundCategory.NEARBY_DEVICE,
                SoundCategory.MESH_MESSAGE,
                SoundCategory.MESH_TRANSFER_COMPLETED
            )
        ),
        SoundSection(
            title = "Status",
            icon = Icons.Default.GraphicEq,
            accent = Color(0xFF4CAF50),
            categories = listOf(SoundCategory.NEW_STATUS, SoundCategory.STATUS_INTERACTION)
        )
    )
}

@Composable
private fun SoundSectionCard(
    section: SoundSection,
    state: Map<SoundCategory, SoundConfig>,
    previewingCategory: SoundCategory?,
    onOpenPicker: (SoundCategory) -> Unit,
    onPreview: (SoundCategory) -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                shape = RoundedCornerShape(16.dp)
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(section.accent.copy(alpha = 0.15f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = section.icon,
                        contentDescription = null,
                        tint = section.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = section.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(Modifier.height(10.dp))

            section.categories.forEachIndexed { index, category ->
                val config = state[category] ?: SoundConfig(category = category)
                val isPreviewing = previewingCategory == category

                if (index > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 2.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
                    )
                }

                SoundCategoryRow(
                    config = config,
                    isPreviewing = isPreviewing,
                    sectionAccent = section.accent,
                    onClickRow = { onOpenPicker(category) },
                    onPreviewToggle = { onPreview(category) }
                )
            }
        }
    }
}

@Composable
private fun SoundCategoryRow(
    config: SoundConfig,
    isPreviewing: Boolean,
    sectionAccent: Color,
    onClickRow: () -> Unit,
    onPreviewToggle: () -> Unit
) {
    val activeLabel = remember(config) { resolveActiveBadgeLabel(config) }
    val badgeColor = when (config.mode) {
        SoundMode.SILENT -> MaterialTheme.colorScheme.onSurfaceVariant
        SoundMode.LOCAL -> MaterialTheme.colorScheme.tertiary
        SoundMode.DEFAULT -> MaterialTheme.colorScheme.primary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClickRow() }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.MusicNote,
            contentDescription = config.category.title,
            tint = sectionAccent.copy(alpha = 0.85f),
            modifier = Modifier.size(20.dp)
        )

        Spacer(Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = config.category.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = config.category.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.width(8.dp))

        // Active descriptive sound pill badge (clickable to open tone picker)
        ToneNameBadge(
            label = activeLabel,
            color = badgeColor,
            onClick = onClickRow
        )

        Spacer(Modifier.width(4.dp))

        IconButton(
            onClick = onPreviewToggle,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                imageVector = if (isPreviewing) Icons.Default.Stop else Icons.Default.PlayArrow,
                contentDescription = if (isPreviewing) "Stop preview for ${config.category.title}"
                else "Preview ${config.category.title}",
                tint = if (isPreviewing) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun GeneralNotificationAndVibrationCard(
    selectedGeneralTone: NexaSoundTone,
    vibrationCueEnabled: Boolean,
    previewingToneId: String?,
    onOpenGeneralPicker: () -> Unit,
    onPreviewTone: (NexaSoundTone) -> Unit,
    onToggleVibrationCue: (Boolean) -> Unit
) {
    val vibrationTone = NexaSoundCatalog.vibrationCueTone

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                shape = RoundedCornerShape(16.dp)
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(Color(0xFFEC4899).copy(alpha = 0.15f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.NotificationsActive,
                        contentDescription = null,
                        tint = Color(0xFFEC4899),
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Notifications & Vibration",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(Modifier.height(10.dp))

            // General Notification Tone row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpenGeneralPicker() }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = "General Notification Sound",
                    tint = Color(0xFFEC4899),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "General Notification Sound",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Fallback tone for general system alerts",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                ToneNameBadge(
                    label = selectedGeneralTone.displayName.uppercase(),
                    color = MaterialTheme.colorScheme.primary,
                    onClick = onOpenGeneralPicker
                )
                Spacer(Modifier.width(4.dp))
                val isPlayingGen = previewingToneId == selectedGeneralTone.id
                IconButton(
                    onClick = { onPreviewTone(selectedGeneralTone) },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = if (isPlayingGen) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = "Preview General Tone",
                        tint = if (isPlayingGen) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 2.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
            )

            // Vibration Cue (vibration_notify) row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Vibration,
                    contentDescription = "Vibration Sound Cue",
                    tint = Color(0xFFEC4899),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Vibration Cue (${vibrationTone.displayName})",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = vibrationTone.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val isPlayingVib = previewingToneId == vibrationTone.id
                IconButton(
                    onClick = { onPreviewTone(vibrationTone) },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = if (isPlayingVib) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = "Preview Vibration Cue",
                        tint = if (isPlayingVib) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Switch(
                    checked = vibrationCueEnabled,
                    onCheckedChange = onToggleVibrationCue
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SoundPickerModalSheet(
    title: String,
    category: SoundCategory,
    currentConfig: SoundConfig,
    previewingToneId: String?,
    onSelectTone: (NexaSoundTone) -> Unit,
    onSelectSystemDefault: () -> Unit,
    onSelectSilent: () -> Unit,
    onPreviewTone: (NexaSoundTone) -> Unit,
    onPreviewSystemDefault: () -> Unit,
    onChooseCustomFile: () -> Unit,
    onResetToRecommended: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showAllSounds by remember(category) { mutableStateOf(false) }

    val categorizedTones = remember(category) { NexaSoundCatalog.tonesForCategory(category) }
    val allTones = NexaSoundCatalog.allTones
    val displayedTones = if (showAllSounds) allTones else categorizedTones

    val activeToneResName = remember(currentConfig, category) {
        when {
            currentConfig.mode != SoundMode.DEFAULT -> null
            currentConfig.rawResName == SoundPreferences.SYSTEM_DEFAULT_SENTINEL -> SoundPreferences.SYSTEM_DEFAULT_SENTINEL
            !currentConfig.rawResName.isNullOrBlank() -> currentConfig.rawResName
            currentConfig.rawResId != 0 -> NexaSoundCatalog.findByResId(currentConfig.rawResId)?.rawResName
            else -> NexaSoundCatalog.recommendedDefaultTone(category).rawResName
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF14171D),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                ),
                color = Color.White
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Tap a tone to select it, or press ▶ to preview",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF94A3B8)
            )

            Spacer(Modifier.height(12.dp))

            // Filter Chips: Categorized vs All NEXA Sounds
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !showAllSounds,
                    onClick = { showAllSounds = false },
                    label = { Text("Categorized (${categorizedTones.size})") }
                )
                FilterChip(
                    selected = showAllSounds,
                    onClick = { showAllSounds = true },
                    label = { Text("All NEXA Sounds (${allTones.size})") }
                )
            }

            Spacer(Modifier.height(8.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // System Default option
                item(key = "system_default") {
                    val isSysSelected = currentConfig.mode == SoundMode.DEFAULT &&
                        activeToneResName == SoundPreferences.SYSTEM_DEFAULT_SENTINEL
                    val isSysPlaying = previewingToneId == SoundPreferences.SYSTEM_DEFAULT_SENTINEL
                    PickerToneRow(
                        title = "System Default",
                        subtitle = "Use device default notification tone",
                        isSelected = isSysSelected,
                        isPlaying = isSysPlaying,
                        onSelect = onSelectSystemDefault,
                        onPreview = onPreviewSystemDefault
                    )
                }

                // Silent option
                item(key = "silent") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectSilent() }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (currentConfig.mode == SoundMode.SILENT) {
                                Icons.Default.RadioButtonChecked
                            } else {
                                Icons.Default.RadioButtonUnchecked
                            },
                            contentDescription = "Silent",
                            tint = if (currentConfig.mode == SoundMode.SILENT) Color(0xFF34D399) else Color(0xFF94A3B8),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Silent / None",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (currentConfig.mode == SoundMode.SILENT) FontWeight.Bold else FontWeight.Normal,
                                color = Color.White
                            )
                            Text(
                                text = "Mute sound for this category",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                            contentDescription = null,
                            tint = Color(0xFF64748B),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                item {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 6.dp),
                        color = Color.White.copy(alpha = 0.08f)
                    )
                }

                // Bundled NEXA tones
                items(displayedTones, key = { it.id }) { tone ->
                    val isSelected = currentConfig.mode == SoundMode.DEFAULT &&
                        activeToneResName == tone.rawResName
                    val isPlaying = previewingToneId == tone.id
                    PickerToneRow(
                        title = tone.displayName,
                        subtitle = "${tone.group.label} · ${tone.subtitle}",
                        isSelected = isSelected,
                        isPlaying = isPlaying,
                        onSelect = { onSelectTone(tone) },
                        onPreview = { onPreviewTone(tone) }
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = Color.White.copy(alpha = 0.1f)
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onChooseCustomFile) {
                    Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Custom Audio…")
                }
                TextButton(onClick = onResetToRecommended) {
                    Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reset Default")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GeneralTonePickerSheet(
    selectedTone: NexaSoundTone,
    previewingToneId: String?,
    onSelectTone: (NexaSoundTone) -> Unit,
    onPreviewTone: (NexaSoundTone) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showAll by remember { mutableStateOf(false) }
    val displayed = if (showAll) NexaSoundCatalog.allTones else NexaSoundCatalog.generalNotificationTones

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF14171D),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                text = "General Notification Sound",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                ),
                color = Color.White
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !showAll,
                    onClick = { showAll = false },
                    label = { Text("Notifications (${NexaSoundCatalog.generalNotificationTones.size})") }
                )
                FilterChip(
                    selected = showAll,
                    onClick = { showAll = true },
                    label = { Text("All NEXA Sounds (${NexaSoundCatalog.allTones.size})") }
                )
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(displayed, key = { it.id }) { tone ->
                    PickerToneRow(
                        title = tone.displayName,
                        subtitle = "${tone.group.label} · ${tone.subtitle}",
                        isSelected = tone.id == selectedTone.id,
                        isPlaying = previewingToneId == tone.id,
                        onSelect = { onSelectTone(tone) },
                        onPreview = { onPreviewTone(tone) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerToneRow(
    title: String,
    subtitle: String,
    isSelected: Boolean,
    isPlaying: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) Color(0x1E34D399) else Color.Transparent)
            .clickable { onSelect() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (isSelected) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
            contentDescription = title,
            tint = if (isSelected) Color(0xFF34D399) else Color(0xFF94A3B8),
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                color = if (isSelected) Color(0xFF34D399) else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF94A3B8),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(
            onClick = onPreview,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                contentDescription = if (isPlaying) "Stop $title" else "Preview $title",
                tint = if (isPlaying) Color(0xFFEF4444) else Color(0xFF38BDF8),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun ToneNameBadge(
    label: String,
    color: Color,
    onClick: () -> Unit
) {
    Badge(
        containerColor = color.copy(alpha = 0.15f),
        contentColor = color,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
    ) {
        Text(
            text = label,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

private fun resolveActiveBadgeLabel(config: SoundConfig): String {
    return when (config.mode) {
        SoundMode.SILENT -> "SILENT"
        SoundMode.LOCAL -> config.displayName
            .takeIf { it.isNotBlank() && it != config.category.defaultDisplayName }
            ?.uppercase() ?: "LOCAL"
        SoundMode.DEFAULT -> {
            when {
                config.rawResName == SoundPreferences.SYSTEM_DEFAULT_SENTINEL -> "SYSTEM DEFAULT"
                !config.rawResName.isNullOrBlank() ->
                    (NexaSoundCatalog.findByResName(config.rawResName)?.displayName ?: config.displayName).uppercase()
                config.rawResId != 0 ->
                    (NexaSoundCatalog.findByResId(config.rawResId)?.displayName ?: config.displayName).uppercase()
                config.displayName.isNotBlank() && config.displayName != config.category.defaultDisplayName ->
                    config.displayName.uppercase()
                else -> NexaSoundCatalog.recommendedDefaultTone(config.category).displayName.uppercase()
            }
        }
    }
}
