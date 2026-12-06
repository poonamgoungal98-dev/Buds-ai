package com.example.budsai.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SpeakerPhone
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.budsai.core.agent.HeadlessDaemonState
import com.example.budsai.core.agent.MicHardwareBadgeStatus
import com.example.budsai.core.audio.TtsState
import com.example.budsai.core.bluetooth.AudioOutputRoute
import com.example.budsai.core.bluetooth.BluetoothAudioState
import com.example.budsai.core.bluetooth.EarbudBondStatus
import com.example.budsai.core.bluetooth.EarbudsBluetoothState
import com.example.budsai.core.command.PendingDialogState
import com.example.budsai.core.command.PreActionConfirmationUiState
import com.example.budsai.core.permissions.PermissionSnapshot
import com.example.budsai.core.voice.SpeechRecognitionMode
import com.example.budsai.core.voice.SpeechRecognitionState
import com.example.budsai.core.voice.WakeWordEngineState
import com.example.budsai.data.database.CommandHistoryEntity
import com.example.budsai.data.preferences.ActivationMode
import com.example.budsai.data.preferences.UserSettings
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.ui.components.AcousticMicOrb
import com.example.budsai.ui.components.DynamicVoiceWaveform
import com.example.budsai.ui.components.GlassSurfaceCard
import com.example.budsai.ui.components.LimitationBanner
import com.example.budsai.ui.components.PreActionConfirmationCard
import com.example.budsai.ui.components.SmartStorageAccessBanner
import com.example.budsai.ui.components.StatusPill
import com.example.budsai.viewmodel.AssistantUiState
import com.example.budsai.viewmodel.WakeActivationStage
import com.example.ui.theme.AmberNotice
import com.example.ui.theme.EmeraldPulse
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.ButtonDefaults

private val SampleQuickCommands = listOf(
    "Tamma Tamma song YouTube par chalaye",
    "Zoology PDF open karo",
    "Wahi PDF dobara kholo",
    "Last song phir se chalao",
    "Hey Gamma, open YouTube",
    "WhatsApp kholo",
    "Agla song chalao",
    "Volume kam karo",
    "What time is it?",
    "Meri PDF files ke naam batao",
    "Bluetooth status"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    assistantState: AssistantUiState,
    speechState: SpeechRecognitionState,
    wakeWordState: WakeWordEngineState,
    bluetoothState: BluetoothAudioState,
    earbudsBluetoothState: EarbudsBluetoothState,
    ttsState: TtsState,
    settings: UserSettings,
    permissions: PermissionSnapshot,
    recentCommands: List<CommandHistoryEntity>,
    onToggleMic: () -> Unit,
    onStopAllListening: () -> Unit,
    onStopSpeaking: () -> Unit,
    onSubmitTextCommand: (String) -> Unit,
    onSelectLanguage: (VoiceLanguageMode) -> Unit,
    onConfirmDialog: () -> Unit,
    onCancelDialog: () -> Unit,
    onRefreshStatus: () -> Unit,
    onToggleEarbudsScan: () -> Unit,
    onPairEarbud: (String) -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onNavigateTo: (String) -> Unit,
    pendingConfirmation: PreActionConfirmationUiState? = null,
    missingFileQuery: String? = null,
    indexedLocalFilesCount: Int = 0,
    onApprovePendingAction: () -> Unit = {},
    onNextPendingAction: () -> Unit = {},
    onCancelPendingAction: () -> Unit = {},
    onGrantStudyFolder: () -> Unit = {},
    onReindexLocalFiles: () -> Unit = {},
    onDismissMissingFileBanner: () -> Unit = {},
    headlessState: HeadlessDaemonState = HeadlessDaemonState(),
    shortcutsCount: Int = 0,
    routinesCount: Int = 0,
    onSelectActivationMode: (ActivationMode) -> Unit = {},
    onInstantStopOmniAgent: () -> Unit = {},
    onTriggerHeadlessCapture: () -> Unit = {}
) {
    val cs = MaterialTheme.colorScheme
    var typedCommand by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("dashboard_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Brand Header + Status Indicators
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(id = R.drawable.buds_ai_icon_1796537334857),
                        contentDescription = "BUDS AI Logo",
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "BUDS AI",
                            style = MaterialTheme.typography.headlineSmall,
                            color = cs.onBackground
                        )
                        Text(
                            text = "Universal Earbuds Assistant",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = onRefreshStatus,
                        modifier = Modifier.testTag("refresh_status_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Bluetooth and audio status")
                    }
                    IconButton(
                        onClick = { onNavigateTo("permissions") },
                        modifier = Modifier.testTag("open_permissions_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = "Open Permissions Manager",
                            tint = if (permissions.recordAudioGranted) EmeraldPulse else AmberNotice
                        )
                    }
                }
            }
        }

        // Headless Omni-Agent Daemon & Zero-Idle-Mic Hardware Status Card
        item {
            GlassSurfaceCard(highlightAccent = true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(
                        label = headlessState.micBadgeStatus.label,
                        icon = if (headlessState.isMicHardwareOpen) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                        tint = when (headlessState.micBadgeStatus) {
                            MicHardwareBadgeStatus.MIC_OFF_ZERO_PERCENT -> EmeraldPulse
                            MicHardwareBadgeStatus.MIC_ACTIVE_CAPTURE,
                            MicHardwareBadgeStatus.MIC_FOLLOW_UP_WINDOW -> cs.primary
                            MicHardwareBadgeStatus.SUPPRESSED_BY_GUARD -> AmberNotice
                            else -> cs.secondary
                        },
                        modifier = Modifier.testTag("headless_mic_badge")
                    )
                    if (headlessState.isMicHardwareOpen || headlessState.pendingConfirmation != null || ttsState.isSpeaking) {
                        Button(
                            onClick = onInstantStopOmniAgent,
                            colors = ButtonDefaults.buttonColors(containerColor = cs.error),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("instant_barge_in_stop_btn")
                        ) {
                            Icon(Icons.Rounded.StopCircle, contentDescription = "Instant Stop", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("STOP")
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Headless Omni-Agent runs in background even with screen OFF or app closed — never opens BUDS AI UI on triggers.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )

                if (!headlessState.guardReason.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = headlessState.guardReason.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberNotice
                    )
                }

                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ActivationMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.activationMode == mode,
                            onClick = { onSelectActivationMode(mode) },
                            label = {
                                Text(
                                    when (mode) {
                                        ActivationMode.ON_DEMAND_ZERO_MIC -> "Mode 1: On-Demand (0% Mic)"
                                        ActivationMode.DIRECT_HANDS_FREE -> "Mode 2: Direct Hands-Free"
                                        ActivationMode.WAKE_WORD_OPTIONAL -> "Mode 3: Wake Word"
                                    }
                                )
                            },
                            modifier = Modifier.testTag("activation_mode_${mode.name.lowercase()}")
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onNavigateTo("shortcuts") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("open_my_shortcuts_btn")
                    ) {
                        Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Shortcuts ($shortcutsCount)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { onNavigateTo("automation_hub") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("open_automation_hub_btn")
                    ) {
                        Icon(Icons.Rounded.SmartToy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Routines ($routinesCount)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        // Live Connectivity, Wake Word & Privacy Status Strip
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    StatusPill(
                        label = when {
                            wakeWordState.isMonitoring ->
                                "${settings.wakeWord.wakePhrase}: Armed (${wakeWordState.activeVadSampleRateHz / 1000}kHz)"
                            wakeWordState.isPausedByUser ->
                                "${settings.wakeWord.wakePhrase}: Paused"
                            settings.wakeWord.enabled ->
                                "${settings.wakeWord.wakePhrase}: Standby"
                            else -> "Hey Gamma: OFF"
                        },
                        icon = if (wakeWordState.isMonitoring) Icons.Rounded.Hearing else Icons.Rounded.MicOff,
                        tint = if (wakeWordState.isMonitoring) EmeraldPulse else cs.primary,
                        modifier = Modifier
                            .clickable { onNavigateTo("wake_word") }
                            .testTag("dashboard_wake_word_pill")
                    )
                }
                item {
                    StatusPill(
                        label = if (bluetoothState.isConnected) bluetoothState.connectedDeviceName else bluetoothState.activeOutputRoute.label,
                        icon = when (bluetoothState.activeOutputRoute) {
                            AudioOutputRoute.BLUETOOTH_EARBUDS -> Icons.Rounded.BluetoothAudio
                            AudioOutputRoute.WIRED_HEADSET -> Icons.Rounded.Headphones
                            AudioOutputRoute.PHONE_SPEAKER -> Icons.Rounded.SpeakerPhone
                        },
                        tint = if (bluetoothState.isConnected) EmeraldPulse else cs.onSurfaceVariant,
                        modifier = Modifier
                            .clickable { onNavigateTo("bluetooth") }
                            .testTag("dashboard_bluetooth_pill")
                    )
                }
                item {
                    val modeLabel = when (speechState.recognitionMode) {
                        SpeechRecognitionMode.ON_DEVICE -> "On-Device STT"
                        SpeechRecognitionMode.ONLINE_FALLBACK -> if (speechState.isNetworkAvailable) "Online STT Ready" else "Offline (Text Ready)"
                        SpeechRecognitionMode.UNAVAILABLE -> "Text Mode Active"
                    }
                    StatusPill(
                        label = modeLabel,
                        icon = if (speechState.isNetworkAvailable) Icons.Rounded.Wifi else Icons.Rounded.CloudOff,
                        tint = if (speechState.recognitionMode != SpeechRecognitionMode.UNAVAILABLE) cs.primary else AmberNotice
                    )
                }
                if (settings.features.privacyMode) {
                    item {
                        StatusPill(
                            label = "Privacy Mode ON",
                            icon = Icons.Rounded.Lock,
                            tint = AmberNotice
                        )
                    }
                }
            }
        }

        // Flagship Acoustic Voice Control Hero Card
        item {
            val showWave = speechState.isListening ||
                (wakeWordState.isMonitoring && settings.wakeWord.showListeningIndicator)
            val realAudioRms = when {
                speechState.isListening -> speechState.rmsNormalized
                wakeWordState.isMonitoring && settings.wakeWord.showListeningIndicator -> wakeWordState.liveMicRms
                else -> 0f
            }

            GlassSurfaceCard(
                highlightAccent = speechState.isListening || ttsState.isSpeaking || wakeWordState.isMonitoring
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Language selector chips
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VoiceLanguageMode.entries.forEach { lang ->
                            FilterChip(
                                selected = settings.voiceLanguage == lang,
                                onClick = { onSelectLanguage(lang) },
                                label = { Text(lang.displayName, style = MaterialTheme.typography.labelLarge) },
                                modifier = Modifier.testTag("lang_chip_${lang.name.lowercase()}")
                            )
                        }
                    }

                    if (assistantState.activationStage != WakeActivationStage.IDLE) {
                        Spacer(modifier = Modifier.height(6.dp))
                        val (stageText, stageColor) = when (assistantState.activationStage) {
                            WakeActivationStage.WAKE_DETECTED -> "Wake Word Detected" to EmeraldPulse
                            WakeActivationStage.CONFIRMING_VOICE -> "Yes, I'm listening..." to cs.secondary
                            WakeActivationStage.LISTENING_COMMAND -> "Listening for Command" to cs.primary
                            WakeActivationStage.PROCESSING_COMMAND -> "Processing Command..." to cs.secondary
                            WakeActivationStage.SUCCEEDED -> "Action Completed" to EmeraldPulse
                            WakeActivationStage.FAILED -> "Action Could Not Complete" to AmberNotice
                            WakeActivationStage.IDLE -> "" to cs.primary
                        }
                        StatusPill(
                            label = stageText,
                            icon = Icons.Rounded.AutoAwesome,
                            tint = stageColor
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    AcousticMicOrb(
                        isListening = speechState.isListening,
                        isSpeaking = ttsState.isSpeaking,
                        rmsNormalized = realAudioRms,
                        lowPowerMotion = settings.lowPowerMinimalMotion,
                        isWakeArmed = wakeWordState.isMonitoring,
                        activationStage = assistantState.activationStage,
                        onClick = {
                            if (ttsState.isSpeaking && !speechState.isListening) {
                                onStopSpeaking()
                            } else {
                                onToggleMic()
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    DynamicVoiceWaveform(
                        isActive = showWave,
                        rmsNormalized = realAudioRms,
                        lowPowerMotion = settings.lowPowerMinimalMotion
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = if (speechState.isListening || speechState.lastError != null) {
                            speechState.statusMessage
                        } else if (wakeWordState.isMonitoring) {
                            wakeWordState.statusDetail
                        } else {
                            speechState.statusMessage
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (speechState.lastError != null) cs.error else cs.primary
                    )

                    val liveTranscript = speechState.partialTranscript.ifBlank { assistantState.lastSpokenText }
                    if (liveTranscript.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "\"$liveTranscript\"",
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.onSurface
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = assistantState.assistantReply,
                        style = MaterialTheme.typography.bodyLarge,
                        color = cs.onSurface.copy(alpha = 0.92f)
                    )

                    if (ttsState.isSpeaking || wakeWordState.isMonitoring) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (ttsState.isSpeaking) {
                                OutlinedButton(
                                    onClick = onStopSpeaking,
                                    modifier = Modifier.testTag("stop_tts_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.VolumeOff, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Stop Voice")
                                }
                            }
                            if (wakeWordState.isMonitoring) {
                                OutlinedButton(
                                    onClick = onStopAllListening,
                                    modifier = Modifier.testTag("dashboard_stop_listening_button")
                                ) {
                                    Icon(Icons.Rounded.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Stop Listening")
                                }
                            }
                        }
                    }

                    // Multi-turn confirmation actions (e.g. Message Reply confirmation)
                    if (assistantState.dialogState != PendingDialogState.Idle) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (assistantState.dialogState is PendingDialogState.AwaitingMessageConfirmation ||
                                assistantState.dialogState is PendingDialogState.AwaitingCommandConfirmation
                            ) {
                                Button(
                                    onClick = onConfirmDialog,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("confirm_dialog_button")
                                ) {
                                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Confirm (Haan)")
                                }
                            }
                            OutlinedButton(
                                onClick = onCancelDialog,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("cancel_dialog_button")
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Cancel (Nahi)")
                            }
                        }
                    }

                    assistantState.limitationNotice?.let { note ->
                        Spacer(modifier = Modifier.height(10.dp))
                        LimitationBanner(text = note)
                    }
                }
            }
        }

        // Mandatory Pre-Action Permission & Confirmation Gate Card
        if (pendingConfirmation != null) {
            item {
                PreActionConfirmationCard(
                    confirmation = pendingConfirmation,
                    onApprove = onApprovePendingAction,
                    onNextMatch = onNextPendingAction,
                    onCancel = onCancelPendingAction
                )
            }
        }

        // Smart Storage Access SAF Wizard Banner (when a requested local PDF isn't found)
        if (!missingFileQuery.isNullOrBlank()) {
            item {
                SmartStorageAccessBanner(
                    missingQuery = missingFileQuery,
                    indexedFilesCount = indexedLocalFilesCount,
                    onGrantStudyFolder = onGrantStudyFolder,
                    onReindexNow = onReindexLocalFiles,
                    onDismiss = onDismissMissingFileBanner
                )
            }
        }

        // Offline-Capable Direct Text Command Bar (always works without mic/internet)
        item {
            OutlinedTextField(
                value = typedCommand,
                onValueChange = { typedCommand = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("command_text_input"),
                shape = RoundedCornerShape(20.dp),
                singleLine = true,
                placeholder = { Text("Type command offline (e.g. WhatsApp kholo, Agla song chalao)") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (typedCommand.isNotBlank()) {
                            onSubmitTextCommand(typedCommand)
                            typedCommand = ""
                        }
                    }
                ),
                trailingIcon = {
                    IconButton(
                        onClick = {
                            if (typedCommand.isNotBlank()) {
                                onSubmitTextCommand(typedCommand)
                                typedCommand = ""
                            }
                        },
                        modifier = Modifier.testTag("send_text_command_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Execute text command",
                            tint = cs.primary
                        )
                    }
                }
            )
        }

        // Bluetooth Earbuds, Discovery & Audio Routing Card
        item {
            GlassSurfaceCard(highlightAccent = earbudsBluetoothState.isDiscovering || bluetoothState.isConnected) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (bluetoothState.isConnected) Icons.Rounded.BluetoothAudio else Icons.Rounded.BluetoothDisabled,
                            contentDescription = "Bluetooth status",
                            tint = if (bluetoothState.isConnected) EmeraldPulse else cs.onSurfaceVariant,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            val headerDevice = earbudsBluetoothState.connectedEarbuds.firstOrNull()?.name
                                ?: bluetoothState.connectedDeviceName
                            Text(
                                text = headerDevice,
                                style = MaterialTheme.typography.titleMedium,
                                color = cs.onSurface
                            )
                            Text(
                                text = "Output: ${bluetoothState.activeOutputRoute.label}  •  Mic: ${bluetoothState.activeInputLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = earbudsBluetoothState.lastError ?: earbudsBluetoothState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (earbudsBluetoothState.lastError != null) cs.error else cs.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onToggleEarbudsScan,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("bt_scan_earbuds_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(if (earbudsBluetoothState.isDiscovering) "Stop Scan" else "Scan Earbuds")
                    }
                    OutlinedButton(
                        onClick = { onNavigateTo("bluetooth") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("open_bluetooth_screen_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("All Devices")
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onNavigateTo("wake_word") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("open_wake_word_screen_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Hearing, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Hey Gamma")
                    }
                    OutlinedButton(
                        onClick = onOpenBluetoothSettings,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("bt_system_settings_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("BT Settings")
                    }
                }

                if (earbudsBluetoothState.discoveredDevices.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Nearby Discovered Devices",
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.primary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    earbudsBluetoothState.discoveredDevices.take(5).forEach { device ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = device.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val tag = if (device.isLikelyAudioDevice) "Audio / Earbuds" else "Bluetooth Device"
                                val rssiText = device.rssi?.let { " • ${it} dBm" } ?: ""
                                Text(
                                    text = "$tag$rssiText",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                onClick = { onPairEarbud(device.address) },
                                modifier = Modifier.testTag("bt_pair_${device.address}")
                            ) {
                                Text(
                                    when (device.bondStatus) {
                                        EarbudBondStatus.BONDED -> "Paired"
                                        EarbudBondStatus.BONDING -> "Pairing..."
                                        EarbudBondStatus.NONE -> "Pair"
                                    }
                                )
                            }
                        }
                    }
                }

                if (earbudsBluetoothState.pairedEarbuds.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Paired Earbuds & Audio (${earbudsBluetoothState.pairedEarbuds.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    earbudsBluetoothState.pairedEarbuds.take(4).forEach { device ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = device.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurface,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (device.isConnected) "Connected" else "Paired",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (device.isConnected) EmeraldPulse else cs.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // AI Intelligence Lab Card (Smart Search & Match + Analyze Docs & Files — Zero API Key)
        item {
            GlassSurfaceCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = cs.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "AI Intelligence Lab",
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.onSurface
                        )
                        Text(
                            text = "Smart Search & Match • Analyze PDF, DOCX, XLSX, PPTX (No API key)",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onNavigateTo("ai_search") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("dashboard_smart_search_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Hub, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Smart Search", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { onNavigateTo("ai_docs") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("dashboard_analyze_docs_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Analyze Docs", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        // Quick Voice Command Chips
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Quick Commands (Hindi • English • Hinglish)",
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurfaceVariant
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(SampleQuickCommands) { sample ->
                        AssistChip(
                            onClick = { onSubmitTextCommand(sample) },
                            label = { Text(sample, style = MaterialTheme.typography.labelLarge) }
                        )
                    }
                }
            }
        }

        // Module Quick Shortcuts
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { onNavigateTo("pdf") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_pdf_button"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("PDF Reader", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { onNavigateTo("hub_messages") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_messages_button"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Messages", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { onNavigateTo("hub_keyboard") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_keyboard_button"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Rounded.Keyboard, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Keyboard", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        // Recent Commands History
        item {
            Text(
                text = "Recent Commands",
                style = MaterialTheme.typography.titleMedium,
                color = cs.onBackground
            )
        }

        if (recentCommands.isEmpty()) {
            item {
                GlassSurfaceCard {
                    Text(
                        text = when {
                            settings.features.privacyMode ->
                                "Command history is paused because Privacy Mode is enabled."
                            !settings.wakeWord.saveVoiceHistory ->
                                "Voice history saving is OFF by default for privacy (opt-in inside Hey Gamma Control Center)."
                            else ->
                                "No commands recorded yet. Tap the microphone orb or pick a quick command above."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                }
            }
        } else {
            items(recentCommands.take(8), key = { it.id }) { item ->
                GlassSurfaceCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = item.rawTranscript,
                            style = MaterialTheme.typography.titleSmall,
                            color = cs.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = item.commandCategory,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (item.succeeded) cs.primary else AmberNotice
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.assistantResponse,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant
                    )
                }
            }
        }
    }
}
