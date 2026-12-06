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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.budsai.core.command.WorkingMemorySnapshot
import com.example.budsai.data.database.QuickNoteEntity
import com.example.budsai.data.database.RecordedMacroEntity
import com.example.budsai.data.database.SmartRoutineEntity
import com.example.budsai.data.preferences.UserSettings
import com.example.budsai.features.automation.MacroAndRoutineEngine
import com.example.budsai.features.automation.MacroRecorderState
import com.example.budsai.features.automation.RoutineActionSpec
import com.example.budsai.features.automation.RoutineActionType
import com.example.budsai.features.automation.RoutineTriggerType
import com.example.budsai.ui.components.GlassSurfaceCard
import com.example.budsai.ui.components.StatusPill
import com.example.ui.theme.AmberNotice
import com.example.ui.theme.EmeraldPulse
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutomationHubScreen(
    settings: UserSettings,
    macroRecorderState: MacroRecorderState,
    recordedMacros: List<RecordedMacroEntity>,
    smartRoutines: List<SmartRoutineEntity>,
    quickNotes: List<QuickNoteEntity>,
    workingMemory: WorkingMemorySnapshot,
    isAccessibilityConnected: Boolean,
    onStartMacroRecording: (String) -> Unit,
    onStopAndSaveMacro: (String) -> Unit,
    onCancelMacroRecording: () -> Unit,
    onReplayMacro: (RecordedMacroEntity) -> Unit,
    onDeleteMacro: (Long) -> Unit,
    onRunRoutine: (String) -> Unit,
    onToggleRoutine: (String, Boolean) -> Unit,
    onSaveCustomRoutine: (SmartRoutineEntity) -> Unit,
    onDeleteCustomRoutine: (String) -> Unit,
    onAddQuickNote: (String, String) -> Unit,
    onDeleteQuickNote: (Long) -> Unit,
    onCopyOtp: () -> Boolean,
    onFollowUpSecondsChange: (Int) -> Unit,
    onToggleHybridAiBrain: (Boolean) -> Unit,
    onSaveHybridApiKey: (String) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onBack: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    var macroDraftName by rememberSaveable { mutableStateOf("") }
    var routineName by rememberSaveable { mutableStateOf("") }
    var routineTriggerName by rememberSaveable { mutableStateOf(RoutineTriggerType.EARBUDS_CONNECT.name) }
    var routineTriggerValue by rememberSaveable { mutableStateOf("") }
    var routineActionName by rememberSaveable { mutableStateOf(RoutineActionType.DND_ON.name) }
    var routineActionPayload by rememberSaveable { mutableStateOf("") }

    var noteTitle by rememberSaveable { mutableStateOf("") }
    var noteBody by rememberSaveable { mutableStateOf("") }
    var apiKeyDraft by rememberSaveable(settings.hybridAiUserApiKey) { mutableStateOf(settings.hybridAiUserApiKey) }
    var otpCopiedNotice by rememberSaveable { mutableStateOf(false) }

    val selectedTrigger = RoutineTriggerType.fromString(routineTriggerName)
    val selectedAction = RoutineActionType.fromString(routineActionName)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("automation_hub_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .defaultMinSize(48.dp, 48.dp)
                        .testTag("automation_hub_back_button")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
                Column {
                    Text("Routines & Macros Hub", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Seekho Recorder • Event Routines • Working Memory",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant
                    )
                }
            }
        }

        // 1. "Seekho" Teach-By-Demonstration Macro Recorder
        item {
            GlassSurfaceCard(highlightAccent = macroRecorderState.isRecording) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("\"Seekho\" Macro Recorder", style = MaterialTheme.typography.titleMedium)
                    StatusPill(
                        label = if (macroRecorderState.isRecording) "Recording (${macroRecorderState.capturedSteps.size})" else "Ready",
                        icon = Icons.Rounded.FiberManualRecord,
                        tint = if (macroRecorderState.isRecording) cs.error else EmeraldPulse
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = macroRecorderState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )

                if (!isAccessibilityConnected) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onOpenAccessibilitySettings,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Enable BUDS AI Accessibility Agent to Record & Replay")
                    }
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = macroDraftName,
                    onValueChange = { macroDraftName = it },
                    label = { Text("Macro Name (e.g., Open Biology Notes)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("macro_name_input")
                )

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!macroRecorderState.isRecording) {
                        Button(
                            onClick = { onStartMacroRecording(macroDraftName.ifBlank { "Custom Macro" }) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("start_macro_record_button")
                        ) {
                            Icon(Icons.Rounded.FiberManualRecord, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Start Seekho")
                        }
                    } else {
                        Button(
                            onClick = {
                                onStopAndSaveMacro(macroDraftName.ifBlank { "Custom Macro" })
                                macroDraftName = ""
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("save_macro_record_button")
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Stop & Save")
                        }
                        OutlinedButton(
                            onClick = onCancelMacroRecording,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Cancel")
                        }
                    }
                }

                if (recordedMacros.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    recordedMacros.forEach { macro ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(macro.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${macro.stepCount} step(s) • ${macro.targetPackage.ifBlank { "Any App" }}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant
                                )
                            }
                            Row {
                                IconButton(onClick = { onReplayMacro(macro) }) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Replay macro", tint = EmeraldPulse)
                                }
                                IconButton(onClick = { onDeleteMacro(macro.id) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete macro")
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Smart Routines List
        item {
            Text("Proactive Smart Routines (${smartRoutines.size})", style = MaterialTheme.typography.titleMedium)
        }

        items(smartRoutines, key = { it.id }) { routine ->
            GlassSurfaceCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(routine.name, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "${RoutineTriggerType.fromString(routine.triggerType).label}" +
                                if (routine.triggerValue.isNotBlank()) " (${routine.triggerValue})" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.primary
                        )
                        if (routine.description.isNotBlank()) {
                            Text(
                                routine.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { onRunRoutine(routine.id) },
                            modifier = Modifier.testTag("run_routine_${routine.id}")
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Run routine", tint = EmeraldPulse)
                        }
                        Switch(
                            checked = routine.isEnabled,
                            onCheckedChange = { onToggleRoutine(routine.id, it) }
                        )
                        if (!routine.isBuiltIn) {
                            IconButton(onClick = { onDeleteCustomRoutine(routine.id) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete routine")
                            }
                        }
                    }
                }
            }
        }

        // Create Custom Routine Card
        item {
            GlassSurfaceCard {
                Text("Add Event-Driven Routine", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = routineName,
                    onValueChange = { routineName = it },
                    label = { Text("Routine Name (e.g., Gym Focus)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Text("Trigger Event", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RoutineTriggerType.entries.forEach { trig ->
                        FilterChip(
                            selected = selectedTrigger == trig,
                            onClick = { routineTriggerName = trig.name },
                            label = { Text(trig.label) }
                        )
                    }
                }
                if (selectedTrigger == RoutineTriggerType.APP_OPEN || selectedTrigger == RoutineTriggerType.SCHEDULED_TIME) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = routineTriggerValue,
                        onValueChange = { routineTriggerValue = it },
                        label = {
                            Text(
                                if (selectedTrigger == RoutineTriggerType.APP_OPEN) "App Package (e.g., com.whatsapp)"
                                else "Time (HH:mm)"
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text("Primary Action", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RoutineActionType.entries.take(8).forEach { act ->
                        FilterChip(
                            selected = selectedAction == act,
                            onClick = { routineActionName = act.name },
                            label = { Text(act.label) }
                        )
                    }
                }
                if (selectedAction == RoutineActionType.BRIGHTNESS_SET ||
                    selectedAction == RoutineActionType.VOLUME_SET ||
                    selectedAction == RoutineActionType.OPEN_APP ||
                    selectedAction == RoutineActionType.SPEAK_MESSAGE
                ) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = routineActionPayload,
                        onValueChange = { routineActionPayload = it },
                        label = { Text("Action Value (e.g., 40 or App Name)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        if (routineName.isNotBlank()) {
                            val entity = SmartRoutineEntity(
                                id = "custom_${UUID.randomUUID().toString().take(8)}",
                                name = routineName.trim(),
                                description = "${selectedTrigger.label} → ${selectedAction.label}",
                                triggerType = selectedTrigger.name,
                                triggerValue = routineTriggerValue.trim(),
                                actionsJson = MacroAndRoutineEngine.serializeRoutineActions(
                                    listOf(RoutineActionSpec(selectedAction, routineActionPayload.trim()))
                                ),
                                isEnabled = true,
                                isBuiltIn = false
                            )
                            onSaveCustomRoutine(entity)
                            routineName = ""
                            routineTriggerValue = ""
                            routineActionPayload = ""
                        }
                    },
                    enabled = routineName.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("save_custom_routine_button")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save Smart Routine")
                }
            }
        }

        // 3. Working Context Memory & Follow-Up Window
        item {
            GlassSurfaceCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Memory, contentDescription = null, tint = cs.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Working Context Memory & Follow-Up", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = buildString {
                        append("Last App: ${workingMemory.lastAppLabel.ifBlank { "None" }}\n")
                        append("Last File: ${workingMemory.lastFileName.ifBlank { "None" }}\n")
                        append("Last Command: ${workingMemory.lastSpokenCommand.ifBlank { "None" }}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )

                if (workingMemory.lastOtpCode.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Latest OTP (${workingMemory.lastOtpSource}): ${workingMemory.lastOtpCode}",
                            style = MaterialTheme.typography.titleSmall,
                            color = EmeraldPulse
                        )
                        OutlinedButton(
                            onClick = { otpCopiedNotice = onCopyOtp() },
                            modifier = Modifier.testTag("copy_memory_otp_button")
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (otpCopiedNotice) "Copied" else "Copy")
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Headless Follow-Up Window", style = MaterialTheme.typography.labelLarge)
                    Text("${settings.followUpWindowSeconds}s", style = MaterialTheme.typography.labelMedium, color = cs.primary)
                }
                Text(
                    "Keeps mic briefly open after an action for follow-ups like \"wahi\", \"dobara\", or \"volume kam karo\" (4–8s).",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )
                Slider(
                    value = settings.followUpWindowSeconds.toFloat(),
                    onValueChange = { onFollowUpSecondsChange(it.toInt().coerceIn(4, 8)) },
                    valueRange = 4f..8f,
                    steps = 3
                )
            }
        }

        // 4. Quick Voice Notes (Daily OS Toolkit)
        item {
            GlassSurfaceCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.NoteAdd, contentDescription = null, tint = cs.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Quick Notes (${quickNotes.size})", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = noteTitle,
                    onValueChange = { noteTitle = it },
                    label = { Text("Note Title (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = noteBody,
                    onValueChange = { noteBody = it },
                    label = { Text("Note content (or say \"Note likho ...\")") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        if (noteBody.isNotBlank()) {
                            onAddQuickNote(noteTitle, noteBody)
                            noteTitle = ""
                            noteBody = ""
                        }
                    },
                    enabled = noteBody.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Save Quick Note")
                }

                if (quickNotes.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    quickNotes.take(6).forEach { note ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(note.title, style = MaterialTheme.typography.titleSmall)
                                Text(note.body, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            }
                            IconButton(onClick = { onDeleteQuickNote(note.id) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete note")
                            }
                        }
                    }
                }
            }
        }

        // 5. Optional Hybrid AI Brain (OFF by default, User API Key, PII Redacted)
        item {
            GlassSurfaceCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Psychology, contentDescription = null, tint = cs.primary)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text("Optional Hybrid AI Brain", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "OFF by default • Used ONLY if offline confidence < 0.50",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = settings.hybridAiBrainEnabled,
                        onCheckedChange = onToggleHybridAiBrain,
                        modifier = Modifier.testTag("hybrid_ai_toggle")
                    )
                }

                Spacer(Modifier.height(8.dp))
                StatusPill(
                    label = "Auto-Redacts OTPs, Passwords, Cards & Banking Info",
                    icon = Icons.Rounded.Shield,
                    tint = EmeraldPulse
                )

                if (settings.hybridAiBrainEnabled) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = apiKeyDraft,
                        onValueChange = { apiKeyDraft = it },
                        label = { Text("Your Gemini API Key (stored locally)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("hybrid_ai_key_input")
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { onSaveHybridApiKey(apiKeyDraft.trim()) },
                        colors = ButtonDefaults.buttonColors(containerColor = cs.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save Local API Key")
                    }
                    if (apiKeyDraft.isBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "No API key configured — BUDS AI remains 100% offline with zero network calls.",
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberNotice
                        )
                    }
                }
            }
        }
    }
}
