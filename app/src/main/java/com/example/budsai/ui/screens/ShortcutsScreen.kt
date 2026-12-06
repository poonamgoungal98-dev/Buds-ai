package com.example.budsai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.budsai.core.command.CustomVoiceShortcutEngine
import com.example.budsai.core.command.ShortcutTargetType
import com.example.budsai.data.database.RecordedMacroEntity
import com.example.budsai.data.database.SmartRoutineEntity
import com.example.budsai.data.database.VoiceShortcutEntity
import com.example.budsai.features.applications.InstalledAppInfo
import com.example.budsai.ui.components.GlassSurfaceCard
import com.example.budsai.ui.components.StatusPill
import com.example.ui.theme.AmberNotice
import com.example.ui.theme.EmeraldPulse

private val SystemSettingPresets = listOf(
    "dnd_on" to "Do Not Disturb ON",
    "dnd_off" to "Do Not Disturb OFF",
    "wifi_toggle" to "Toggle Wi-Fi",
    "bt_toggle" to "Toggle Bluetooth",
    "flashlight" to "Toggle Torch",
    "dark_mode_on" to "Dark Mode ON",
    "hotspot" to "Hotspot Settings",
    "location" to "Location Settings",
    "split_screen" to "Split Screen",
    "screen_off" to "Lock Screen"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortcutsScreen(
    shortcuts: List<VoiceShortcutEntity>,
    installedApps: List<InstalledAppInfo>,
    recordedMacros: List<RecordedMacroEntity>,
    smartRoutines: List<SmartRoutineEntity>,
    isTeachingShortcut: Boolean,
    pickedShortcutFileName: String?,
    pickedShortcutFileUri: String?,
    onClearPickedFile: () -> Unit,
    onPickLocalFileForShortcut: () -> Unit,
    onStartSpeakToTeach: (onCaptured: (List<String>) -> Unit) -> Unit,
    onSaveShortcut: (VoiceShortcutEntity) -> Unit,
    onDeleteShortcut: (Long) -> Unit,
    onExportJson: () -> String,
    onImportJson: (String, (Int) -> Unit) -> Unit,
    onBack: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current

    var editingId by rememberSaveable { mutableLongStateOf(0L) }
    var triggerPhrase by rememberSaveable { mutableStateOf("") }
    var learnedAliasesCsv by rememberSaveable { mutableStateOf("") }
    var targetTypeName by rememberSaveable { mutableStateOf(ShortcutTargetType.APP_LAUNCH.name) }
    var targetValue by rememberSaveable { mutableStateOf("") }
    var targetLabel by rememberSaveable { mutableStateOf("") }
    var extraPayload by rememberSaveable { mutableStateOf("") }
    var requireConfirmation by rememberSaveable { mutableStateOf(false) }
    var allowInHandsFree by rememberSaveable { mutableStateOf(true) }
    var teachStatus by rememberSaveable { mutableStateOf<String?>(null) }

    var showBackupDialog by rememberSaveable { mutableStateOf(false) }
    var backupJsonText by rememberSaveable { mutableStateOf("") }
    var backupStatus by rememberSaveable { mutableStateOf<String?>(null) }

    val selectedType = ShortcutTargetType.fromString(targetTypeName)

    // Consume SAF picked file when user returns from picker
    if (!pickedShortcutFileUri.isNullOrBlank() && selectedType == ShortcutTargetType.LOCAL_FILE) {
        targetValue = pickedShortcutFileUri
        targetLabel = pickedShortcutFileName ?: "Local File"
        onClearPickedFile()
    }

    val liveConflicts = remember(triggerPhrase, learnedAliasesCsv, shortcuts, editingId) {
        CustomVoiceShortcutEngine.detectConflicts(
            candidateTrigger = triggerPhrase,
            learnedAliasesCsv = learnedAliasesCsv,
            existingShortcuts = shortcuts,
            ignoreShortcutId = if (editingId == 0L) -1L else editingId
        )
    }

    val isShortProtected = CustomVoiceShortcutEngine.isShortProtectedTrigger(triggerPhrase)

    fun resetForm() {
        editingId = 0L
        triggerPhrase = ""
        learnedAliasesCsv = ""
        targetTypeName = ShortcutTargetType.APP_LAUNCH.name
        targetValue = ""
        targetLabel = ""
        extraPayload = ""
        requireConfirmation = false
        allowInHandsFree = true
        teachStatus = null
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("shortcuts_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .defaultMinSize(48.dp, 48.dp)
                            .testTag("shortcuts_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    Column {
                        Text("My Shortcuts", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "Priority #0 • A–Z, 0–9 & Custom Words (Offline)",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        backupJsonText = onExportJson()
                        backupStatus = null
                        showBackupDialog = true
                    },
                    modifier = Modifier.testTag("shortcuts_backup_button")
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("JSON")
                }
            }
        }

        // Shortcut Builder Card
        item {
            GlassSurfaceCard(highlightAccent = true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (editingId == 0L) "Create Voice Shortcut" else "Edit Voice Shortcut",
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (editingId != 0L) {
                        TextButton(onClick = { resetForm() }) { Text("Cancel Edit") }
                    }
                }
                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = triggerPhrase,
                    onValueChange = { triggerPhrase = it },
                    label = { Text("Trigger (e.g., W, Z, 1, Bio, Study)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("shortcut_trigger_input")
                )

                if (triggerPhrase.isNotBlank() && isShortProtected) {
                    Spacer(Modifier.height(6.dp))
                    val expanded = CustomVoiceShortcutEngine.PHONETIC_EXPANSIONS[
                        CustomVoiceShortcutEngine.normalizeTrigger(triggerPhrase)
                    ].orEmpty().take(6).joinToString(", ")
                    Text(
                        text = "Isolated Utterance Guard ON (<=2 chars): Fires ONLY when spoken alone or as \"${triggerPhrase.trim()} kholo/open\" — never mid-sentence." +
                            if (expanded.isNotEmpty()) "\nAuto phonetics: $expanded" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = EmeraldPulse
                    )
                }

                Spacer(Modifier.height(8.dp))

                // Speak-to-Teach Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            teachStatus = "Listening... Say your shortcut word clearly now."
                            onStartSpeakToTeach { captured ->
                                if (captured.isNotEmpty()) {
                                    learnedAliasesCsv = CustomVoiceShortcutEngine.mergeLearnedAliases(
                                        existingCsv = learnedAliasesCsv,
                                        spokenCandidates = captured
                                    )
                                    teachStatus = "Learned: ${captured.take(3).joinToString(", ")}"
                                } else {
                                    teachStatus = "No speech captured. Try again."
                                }
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("speak_to_teach_button")
                    ) {
                        Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isTeachingShortcut) "Listening..." else "Speak to Teach")
                    }
                    if (learnedAliasesCsv.isNotBlank()) {
                        Text(
                            text = "Aliases: $learnedAliasesCsv",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (!teachStatus.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(teachStatus.orEmpty(), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                }

                // Live Conflict Warnings
                if (liveConflicts.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        color = AmberNotice.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = AmberNotice, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                liveConflicts.take(2).forEach { c ->
                                    Text(c.reason, style = MaterialTheme.typography.bodySmall, color = cs.onSurface)
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("Action Target Type", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ShortcutTargetType.entries.forEach { type ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = { targetTypeName = type.name },
                            label = { Text(type.label) },
                            modifier = Modifier.testTag("shortcut_type_${type.name.lowercase()}")
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                // Quick Target Helpers by Type
                when (selectedType) {
                    ShortcutTargetType.APP_LAUNCH,
                    ShortcutTargetType.APP_SEARCH,
                    ShortcutTargetType.APP_FORCE_STOP -> {
                        if (installedApps.isNotEmpty()) {
                            Text("Quick Pick App", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                            Spacer(Modifier.height(4.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                installedApps.take(8).forEach { appInfo ->
                                    AssistChip(
                                        onClick = {
                                            targetValue = appInfo.packageName
                                            targetLabel = appInfo.label
                                        },
                                        label = { Text(appInfo.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                    ShortcutTargetType.LOCAL_FILE -> {
                        OutlinedButton(
                            onClick = onPickLocalFileForShortcut,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("shortcut_pick_file_button")
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (targetLabel.isBlank()) "Pick PDF / File via Android Picker" else "Selected: $targetLabel")
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    ShortcutTargetType.SYSTEM_SETTING -> {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SystemSettingPresets.forEach { (key, label) ->
                                AssistChip(
                                    onClick = {
                                        targetValue = key
                                        targetLabel = label
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    ShortcutTargetType.MACRO -> {
                        if (recordedMacros.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                recordedMacros.forEach { macro ->
                                    AssistChip(
                                        onClick = {
                                            targetValue = macro.name
                                            targetLabel = macro.name
                                        },
                                        label = { Text(macro.name) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                    ShortcutTargetType.ROUTINE -> {
                        if (smartRoutines.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                smartRoutines.forEach { routine ->
                                    AssistChip(
                                        onClick = {
                                            targetValue = routine.id
                                            targetLabel = routine.name
                                        },
                                        label = { Text(routine.name) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                    else -> Unit
                }

                OutlinedTextField(
                    value = targetValue,
                    onValueChange = { targetValue = it },
                    label = {
                        Text(
                            when (selectedType) {
                                ShortcutTargetType.APP_LAUNCH,
                                ShortcutTargetType.APP_SEARCH,
                                ShortcutTargetType.APP_FORCE_STOP -> "App Package or Name (e.g. com.whatsapp)"
                                ShortcutTargetType.LOCAL_FILE -> "File URI or File Name (e.g. Zoology.pdf)"
                                ShortcutTargetType.YOUTUBE_PLAY -> "Song or Video Query"
                                ShortcutTargetType.CONTACT_CALL,
                                ShortcutTargetType.CONTACT_SMS -> "Contact Name or Phone Number"
                                ShortcutTargetType.SYSTEM_SETTING -> "System Setting Key"
                                ShortcutTargetType.MACRO -> "Recorded Macro Name"
                                ShortcutTargetType.ROUTINE -> "Smart Routine ID or Name"
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("shortcut_target_value_input")
                )

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = targetLabel,
                    onValueChange = { targetLabel = it },
                    label = { Text("Display Label (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (selectedType == ShortcutTargetType.APP_SEARCH || selectedType == ShortcutTargetType.CONTACT_SMS) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = extraPayload,
                        onValueChange = { extraPayload = it },
                        label = {
                            Text(
                                if (selectedType == ShortcutTargetType.APP_SEARCH) "Search Query Inside App"
                                else "Message Body (Optional)"
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Ask Haan/Nahi Before Running", style = MaterialTheme.typography.titleSmall)
                        Text("OFF = Instant 0-tap execution", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    Switch(checked = requireConfirmation, onCheckedChange = { requireConfirmation = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Allow in Mode 2 Hands-Free", style = MaterialTheme.typography.titleSmall)
                        Text("Disable for sensitive shortcuts", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    Switch(checked = allowInHandsFree, onCheckedChange = { allowInHandsFree = it })
                }

                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        if (triggerPhrase.isNotBlank() && targetValue.isNotBlank()) {
                            onSaveShortcut(
                                VoiceShortcutEntity(
                                    id = editingId,
                                    triggerPhrase = triggerPhrase.trim(),
                                    normalizedTrigger = CustomVoiceShortcutEngine.normalizeTrigger(triggerPhrase),
                                    learnedAliasesCsv = learnedAliasesCsv.trim(),
                                    targetType = selectedType.name,
                                    targetValue = targetValue.trim(),
                                    targetLabel = targetLabel.trim().ifBlank { targetValue.trim() },
                                    extraPayload = extraPayload.trim(),
                                    requireConfirmation = requireConfirmation,
                                    allowInHandsFreeMode = allowInHandsFree
                                )
                            )
                            resetForm()
                        }
                    },
                    enabled = triggerPhrase.isNotBlank() && targetValue.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("save_shortcut_button")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (editingId == 0L) "Save Priority #0 Shortcut" else "Update Shortcut")
                }
            }
        }

        // Saved Shortcuts List Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Saved Shortcuts (${shortcuts.size})", style = MaterialTheme.typography.titleMedium)
                StatusPill(
                    label = "Priority #0 Active",
                    icon = Icons.Rounded.Bolt,
                    tint = EmeraldPulse
                )
            }
        }

        if (shortcuts.isEmpty()) {
            item {
                GlassSurfaceCard {
                    Text(
                        "No custom voice shortcuts yet. Try creating \"W\" → WhatsApp, \"Z\" → Zoology PDF, or \"1\" → Study Mode.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                }
            }
        } else {
            items(shortcuts, key = { it.id }) { item ->
                GlassSurfaceCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(
                                    color = cs.primaryContainer,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = "\"${item.triggerPhrase}\"",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = cs.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                                Text(
                                    text = ShortcutTargetType.fromString(item.targetType).label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.primary
                                )
                            }
                            Text(
                                text = "→ ${item.targetLabel}" + if (item.extraPayload.isNotBlank()) " (${item.extraPayload})" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    append("Used ${item.usageCount}x")
                                    append(if (item.requireConfirmation) " • Confirm ON" else " • Instant")
                                    append(if (item.allowInHandsFreeMode) " • Hands-Free OK" else " • On-Demand Only")
                                    if (item.learnedAliasesCsv.isNotBlank()) append(" • Taught: ${item.learnedAliasesCsv}")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant
                            )
                        }
                        Row {
                            IconButton(
                                onClick = {
                                    editingId = item.id
                                    triggerPhrase = item.triggerPhrase
                                    learnedAliasesCsv = item.learnedAliasesCsv
                                    targetTypeName = item.targetType
                                    targetValue = item.targetValue
                                    targetLabel = item.targetLabel
                                    extraPayload = item.extraPayload
                                    requireConfirmation = item.requireConfirmation
                                    allowInHandsFree = item.allowInHandsFreeMode
                                }
                            ) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Edit shortcut")
                            }
                            IconButton(onClick = { onDeleteShortcut(item.id) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete shortcut")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showBackupDialog) {
        AlertDialog(
            onDismissRequest = { showBackupDialog = false },
            title = { Text("Offline Shortcuts Backup / Restore") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Copy JSON to back up your shortcuts, or paste a backup JSON below to restore.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = backupJsonText,
                        onValueChange = { backupJsonText = it },
                        minLines = 5,
                        maxLines = 8,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("shortcuts_backup_json_input")
                    )
                    if (!backupStatus.isNullOrBlank()) {
                        Text(backupStatus.orEmpty(), style = MaterialTheme.typography.labelMedium, color = EmeraldPulse)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(backupJsonText))
                                backupStatus = "Copied JSON to clipboard."
                            }
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy")
                        }
                        Button(
                            onClick = {
                                onImportJson(backupJsonText) { count ->
                                    backupStatus = if (count > 0) "Imported $count shortcut(s)!" else "Invalid or empty JSON."
                                }
                            }
                        ) {
                            Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBackupDialog = false }) { Text("Close") }
            }
        )
    }
}
