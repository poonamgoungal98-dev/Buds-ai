package com.example.budsai.ui.screens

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Shield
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
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import com.example.budsai.core.audio.TtsState
import com.example.budsai.core.permissions.PermissionSnapshot
import com.example.budsai.core.security.PrivacyGuard
import com.example.budsai.core.system.OemAutoStartHelper
import com.example.budsai.core.system.ShizukuAutoUnlockReport
import com.example.budsai.core.system.ShizukuState
import com.example.budsai.data.database.CustomAliasEntity
import com.example.budsai.data.preferences.AppThemeMode
import com.example.budsai.data.preferences.PreferredVideoPlayer
import com.example.budsai.data.preferences.UserSettings
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.services.AssistantIntegrationState
import com.example.budsai.ui.components.AllPermissionsSetupWizardCard
import com.example.budsai.ui.components.GlassSurfaceCard
import com.example.budsai.ui.components.LimitationBanner
import com.example.ui.theme.AmberNotice
import com.example.ui.theme.EmeraldPulse

enum class SettingsTab(val label: String) {
    SETTINGS("Settings"),
    PERMISSIONS("Permissions"),
    PRIVACY("Privacy")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsAndPermissionsScreen(
    selectedTab: SettingsTab,
    onSelectTab: (SettingsTab) -> Unit,
    settings: UserSettings,
    permissions: PermissionSnapshot,
    ttsState: TtsState,
    customAliases: List<CustomAliasEntity>,
    lastCrashReport: String?,
    onThemeChange: (AppThemeMode) -> Unit,
    onLanguageChange: (VoiceLanguageMode) -> Unit,
    onSpeechSpeedChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onRequireConfirmationChange: (Boolean) -> Unit,
    onPreferBtMicChange: (Boolean) -> Unit,
    onAutoReadNotifChange: (Boolean) -> Unit,
    onLowPowerMotionChange: (Boolean) -> Unit,
    onTestTts: () -> Unit,
    onAddAlias: (String, String) -> Unit,
    onDeleteAlias: (Long) -> Unit,
    onRequestCorePermissions: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestNotificationsPermission: () -> Unit = {},
    onRequestBluetoothPermission: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenMediaAudioSettings: () -> Unit = {},
    onRequestBatteryOptimizationExempt: () -> Unit = {},
    onOpenKeyboardSettings: () -> Unit,
    onOpenAssistantSettings: () -> Unit,
    onLaunchAssistantOverlay: () -> Unit = {},
    shizukuState: ShizukuState = ShizukuState(),
    shizukuUnlockReport: ShizukuAutoUnlockReport? = null,
    assistantState: AssistantIntegrationState = AssistantIntegrationState(),
    onAuthorizeShizuku: () -> Unit = {},
    onOpenShizukuApp: () -> Unit = {},
    onRunShizukuAutoUnlock: () -> Unit = {},
    onOpenAppSettings: () -> Unit,
    onTogglePrivacyMode: (Boolean) -> Unit,
    onClearAllData: () -> Unit,
    onDismissCrashReport: () -> Unit,
    indexedLocalFilesCount: Int = 0,
    onAlwaysAskBeforeOpeningChange: (Boolean) -> Unit = {},
    onPreferredVideoPlayerChange: (PreferredVideoPlayer) -> Unit = {},
    onOpenPdfInBuiltInReaderChange: (Boolean) -> Unit = {},
    onGrantStudyFolder: () -> Unit = {},
    onReindexLocalFiles: () -> Unit = {},
    onToggleHeadlessDaemonArmed: (Boolean) -> Unit = {},
    onToggleExcludeFromRecents: (Boolean) -> Unit = {},
    onToggleVolumeKeyTrigger: (Boolean) -> Unit = {},
    onToggleShakeTrigger: (Boolean) -> Unit = {},
    onToggleProximityWaveTrigger: (Boolean) -> Unit = {},
    onTogglePocketGuard: (Boolean) -> Unit = {},
    onToggleLowBatteryGuard: (Boolean) -> Unit = {},
    onToggleFloatingHud: (Boolean) -> Unit = {},
    onToggleSmartVerify: (Boolean) -> Unit = {},
    onToggleSkipVerifyForInstantMedia: (Boolean) -> Unit = {},
    onOpenOemAutoStartSettings: () -> Unit = {}
) {
    val cs = MaterialTheme.colorScheme
    var newAliasPhrase by rememberSaveable { mutableStateOf("") }
    var newAliasTarget by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_permissions_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = when (selectedTab) {
                        SettingsTab.SETTINGS -> "Settings"
                        SettingsTab.PERMISSIONS -> "Permission Manager"
                        SettingsTab.PRIVACY -> "Privacy & Security Center"
                    },
                    style = MaterialTheme.typography.headlineMedium,
                    color = cs.onBackground
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsTab.entries.forEach { tab ->
                        FilterChip(
                            selected = selectedTab == tab,
                            onClick = { onSelectTab(tab) },
                            label = { Text(tab.label) },
                            modifier = Modifier.testTag("settings_tab_${tab.name.lowercase()}")
                        )
                    }
                }
            }
        }

        when (selectedTab) {
            SettingsTab.SETTINGS -> {
                // Appearance Theme
                item {
                    GlassSurfaceCard {
                        Text("Theme Mode", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppThemeMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = settings.themeMode == mode,
                                    onClick = { onThemeChange(mode) },
                                    label = {
                                        Text(
                                            when (mode) {
                                                AppThemeMode.AMOLED_DARK -> "AMOLED Dark"
                                                AppThemeMode.LIGHT -> "Light"
                                                AppThemeMode.SYSTEM -> "System"
                                            }
                                        )
                                    },
                                    modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
                                )
                            }
                        }
                    }
                }

                // Voice, TTS & Speech Controls
                item {
                    GlassSurfaceCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Voice & Text-to-Speech", style = MaterialTheme.typography.titleMedium)
                            OutlinedButton(onClick = onTestTts, modifier = Modifier.testTag("test_tts_button")) {
                                Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Test Voice")
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(ttsState.statusNote, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VoiceLanguageMode.entries.forEach { lang ->
                                FilterChip(
                                    selected = settings.voiceLanguage == lang,
                                    onClick = { onLanguageChange(lang) },
                                    label = { Text(lang.displayName) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Speech Speed", style = MaterialTheme.typography.labelLarge)
                            Text("${"%.2f".format(settings.speechSpeed)}x", style = MaterialTheme.typography.labelMedium, color = cs.primary)
                        }
                        Slider(
                            value = settings.speechSpeed,
                            onValueChange = onSpeechSpeedChange,
                            valueRange = 0.6f..2.0f
                        )

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Assistant Volume", style = MaterialTheme.typography.labelLarge)
                            Text("${(settings.assistantVolume * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, color = cs.primary)
                        }
                        Slider(
                            value = settings.assistantVolume,
                            onValueChange = onVolumeChange,
                            valueRange = 0.1f..1.0f
                        )
                    }
                }

                // Behavior & Battery Switches
                item {
                    GlassSurfaceCard {
                        Text("Assistant Behavior & Performance", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(8.dp))
                        SettingSwitchRow(
                            title = "Confirm Low-Confidence & Send Actions",
                            subtitle = "Asks Haan/Nahi before sending replies or uncertain actions",
                            checked = settings.requireConfirmationForActions,
                            onCheckedChange = onRequireConfirmationChange
                        )
                        SettingSwitchRow(
                            title = "Prefer Earbuds Microphone",
                            subtitle = "Routes voice capture to Bluetooth SCO/BLE mic when exposed by Android",
                            checked = settings.preferBluetoothMic,
                            onCheckedChange = onPreferBtMicChange
                        )
                        SettingSwitchRow(
                            title = "Auto-Read Incoming Notifications",
                            subtitle = "Speaks allowed messages automatically when Notification Access is ON",
                            checked = settings.autoReadIncomingNotifications,
                            onCheckedChange = onAutoReadNotifChange
                        )
                        SettingSwitchRow(
                            title = "Battery Saver Minimal Animations",
                            subtitle = "Disables continuous waveform animations for 2GB/3GB RAM devices",
                            checked = settings.lowPowerMinimalMotion,
                            onCheckedChange = onLowPowerMotionChange
                        )
                    }
                }

                // Smart Discovery, Confirmation Gate & Study Storage (SAF)
                item {
                    GlassSurfaceCard(highlightAccent = true) {
                        Text(
                            text = "Smart Discovery, Confirmation & Study Storage",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        SettingSwitchRow(
                            title = "3-Stage Smart Verify (\"Kya Aap Yeh Kahna Chahte Hain?\")",
                            subtitle = "Fixes ASR spelling, completes broken commands, checks scope/safety, and asks OK/Haan before running",
                            checked = settings.smartVerifyEnabled,
                            onCheckedChange = onToggleSmartVerify,
                            switchTestTag = "smart_verify_toggle"
                        )
                        SettingSwitchRow(
                            title = "Skip OK for Instant Media Controls",
                            subtitle = "Runs Play, Pause, Next, Previous, and Volume immediately without asking OK",
                            checked = settings.skipVerifyForInstantMedia,
                            onCheckedChange = onToggleSkipVerifyForInstantMedia,
                            switchTestTag = "skip_media_verify_toggle"
                        )
                        SettingSwitchRow(
                            title = "Always Ask Before Opening / Playing",
                            subtitle = "Speaks the best YouTube, PDF, or app match and waits for Haan / Next / Cancel before opening",
                            checked = settings.alwaysAskBeforeOpening,
                            onCheckedChange = onAlwaysAskBeforeOpeningChange
                        )
                        SettingSwitchRow(
                            title = "Open PDFs in Built-in Smart Reader",
                            subtitle = "ON opens matched PDFs inside BUDS AI Reader with voice read-aloud; OFF uses Android's external PDF viewer",
                            checked = settings.openPdfInBuiltInReader,
                            onCheckedChange = onOpenPdfInBuiltInReaderChange
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Preferred Video Player", style = MaterialTheme.typography.labelLarge)
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            PreferredVideoPlayer.entries.forEach { player ->
                                FilterChip(
                                    selected = settings.preferredVideoPlayer == player,
                                    onClick = { onPreferredVideoPlayerChange(player) },
                                    label = { Text(player.label) },
                                    modifier = Modifier.testTag("settings_video_player_${player.name.lowercase()}")
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Smart Storage Access (SAF): ${settings.studyFolderUris.size} study folder(s) • $indexedLocalFilesCount local files indexed",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onGrantStudyFolder,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_grant_study_folder_btn"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Grant Study Folder")
                            }
                            OutlinedButton(
                                onClick = onReindexLocalFiles,
                                modifier = Modifier.testTag("settings_reindex_files_btn"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Re-Index")
                            }
                        }
                    }
                }

                // Custom Hindi / Hinglish / English Command Aliases
                item {
                    GlassSurfaceCard {
                        Text("Custom Voice Command Aliases", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Map your own phrase (e.g. \"Ghar chalo\") to any built-in command (e.g. \"Maps kholo\").",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = newAliasPhrase,
                            onValueChange = { newAliasPhrase = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            placeholder = { Text("When I say... (e.g. Study mode)") }
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newAliasTarget,
                            onValueChange = { newAliasTarget = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            placeholder = { Text("Run command... (e.g. Meri PDF files ke naam batao)") }
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = {
                                if (newAliasPhrase.isNotBlank() && newAliasTarget.isNotBlank()) {
                                    onAddAlias(newAliasPhrase, newAliasTarget)
                                    newAliasPhrase = ""
                                    newAliasTarget = ""
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save Custom Alias")
                        }

                        if (customAliases.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            customAliases.forEach { alias ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("\"${alias.spokenAlias}\"", style = MaterialTheme.typography.titleSmall)
                                        Text("→ ${alias.targetCommand}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                    }
                                    IconButton(onClick = { onDeleteAlias(alias.id) }) {
                                        Icon(Icons.Rounded.Delete, contentDescription = "Delete alias")
                                    }
                                }
                            }
                        }
                    }
                }

                // Headless Omni-Agent Daemon & Zero-Mic Hardware Triggers
                item {
                    GlassSurfaceCard(highlightAccent = true) {
                        Text("Headless Daemon & Hardware Triggers", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(6.dp))
                        SettingSwitchRow(
                            title = "Headless Background Daemon Armed",
                            subtitle = "Executes commands & shortcuts without ever opening BUDS AI UI",
                            checked = settings.headlessDaemonArmed,
                            onCheckedChange = onToggleHeadlessDaemonArmed
                        )
                        SettingSwitchRow(
                            title = "Volume Key Trigger (Long-Press / Double-Press)",
                            subtitle = "Works via Accessibility Co-Host even when BUDS AI is closed",
                            checked = settings.volumeKeyTriggerEnabled,
                            onCheckedChange = onToggleVolumeKeyTrigger
                        )
                        SettingSwitchRow(
                            title = "Floating Robotic HUD Pill",
                            subtitle = "Compact TYPE_ACCESSIBILITY_OVERLAY confirmation & STOP pill when screen is ON",
                            checked = settings.floatingHudEnabled,
                            onCheckedChange = onToggleFloatingHud
                        )
                        SettingSwitchRow(
                            title = "Pocket Guard (Proximity Sensor)",
                            subtitle = "Pauses Mode 2 hands-free mic inside pocket unless earbuds connected",
                            checked = settings.pocketGuardEnabled,
                            onCheckedChange = onTogglePocketGuard
                        )
                        SettingSwitchRow(
                            title = "Low Battery Guard (<= 15%)",
                            subtitle = "Automatically drops to 0% idle mic when battery <= 15% and not charging",
                            checked = settings.lowBatteryGuardEnabled,
                            onCheckedChange = onToggleLowBatteryGuard
                        )
                        SettingSwitchRow(
                            title = "Gentle Shake Trigger (Optional)",
                            subtitle = "OFF by default — shake phone gently to start 5s headless capture",
                            checked = settings.shakeTriggerEnabled,
                            onCheckedChange = onToggleShakeTrigger
                        )
                        SettingSwitchRow(
                            title = "Desk Proximity Double-Wave Trigger (Optional)",
                            subtitle = "OFF by default — wave twice over top sensor on desk",
                            checked = settings.proximityWaveTriggerEnabled,
                            onCheckedChange = onToggleProximityWaveTrigger
                        )
                        SettingSwitchRow(
                            title = "Exclude BUDS AI From Recent Apps",
                            subtitle = "OFF by default — hides UI window from Recents while daemon stays armed",
                            checked = settings.excludeFromRecents,
                            onCheckedChange = onToggleExcludeFromRecents
                        )
                    }
                }

                // Activation Options Card
                item {
                    GlassSurfaceCard {
                        Text("Activation Methods", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "• Earbuds Button / Volume Key / Quick Settings Tile / Home Widget (Zero-Activity Headless)\n• Main Dashboard Microphone Orb\n• Optional Default Digital Assistant Role",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onOpenAssistantSettings,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Configure Default Digital Assistant Role")
                        }
                    }
                }
            }

            SettingsTab.PERMISSIONS -> {
                item {
                    AllPermissionsSetupWizardCard(
                        permissions = permissions,
                        shizukuState = shizukuState,
                        shizukuUnlockReport = shizukuUnlockReport,
                        assistantState = assistantState,
                        onRequestCorePermissions = onRequestCorePermissions,
                        onRequestMicPermission = onRequestMicPermission,
                        onRequestNotificationsPermission = onRequestNotificationsPermission,
                        onOpenNotificationListenerSettings = onOpenNotificationSettings,
                        onRequestBluetoothPermission = onRequestBluetoothPermission,
                        onOpenMediaAudioSettings = onOpenMediaAudioSettings,
                        onRequestBatteryOptimizationExempt = onRequestBatteryOptimizationExempt,
                        onRequestDefaultAssistantRole = onOpenAssistantSettings,
                        onLaunchAssistantOverlay = onLaunchAssistantOverlay,
                        onAuthorizeShizuku = onAuthorizeShizuku,
                        onOpenShizukuApp = onOpenShizukuApp,
                        onRunShizukuAutoUnlock = onRunShizukuAutoUnlock,
                        onOpenAppSettings = onOpenAppSettings
                    )
                }

                item {
                    PermissionRowCard(
                        title = "BUDS AI Voice Keyboard (Optional IME)",
                        purpose = "Enables Hindi, English, and Hinglish voice typing in any text box.",
                        granted = permissions.voiceKeyboardEnabled,
                        actionLabel = "Enable IME",
                        onAction = onOpenKeyboardSettings
                    )
                }

                item {
                    val oemInfo = OemAutoStartHelper.detectDeviceKeepAliveInfo()
                    GlassSurfaceCard(highlightAccent = true) {
                        Text(
                            text = "OEM Background Keep-Alive (${oemInfo.manufacturerDisplay})",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = oemInfo.autoStartStepGuide,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = oemInfo.restrictedSettingsGuide,
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberNotice
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onOpenOemAutoStartSettings,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("open_oem_autostart_btn")
                            ) {
                                Text("Open OEM Auto-Start")
                            }
                            OutlinedButton(
                                onClick = onOpenAppSettings,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("App Info (⋮ Unlock)")
                            }
                        }
                    }
                }
            }

            SettingsTab.PRIVACY -> {
                val posture = PrivacyGuard.securityPosture()
                item {
                    GlassSurfaceCard(highlightAccent = true) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Shield, contentDescription = null, tint = EmeraldPulse, modifier = Modifier.size(28.dp))
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text("Security & Privacy Architecture", style = MaterialTheme.typography.titleMedium)
                                Text(posture.storageModel, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "✓ Accessibility Service: 100% Opt-In with Hard Safety Guardrails (blocks Pay/UPI/Delete/Banking)\n" +
                                "✓ Root Access: Not Used\n" +
                                "✓ Cloud AI Brain: OFF by default (100% offline engine; auto-redacts OTPs & passwords if enabled)\n" +
                                "✓ Advertising / Tracking SDKs: Zero\n" +
                                "✓ PDF Files: Read 100% locally via SAF (never uploaded)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurface
                        )
                    }
                }

                item {
                    GlassSurfaceCard {
                        SettingSwitchRow(
                            title = "Privacy Mode",
                            subtitle = "Stops saving command history & blocks reading/storing incoming notifications",
                            checked = settings.features.privacyMode,
                            onCheckedChange = onTogglePrivacyMode
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = onClearAllData,
                            colors = ButtonDefaults.buttonColors(containerColor = cs.error),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("erase_all_local_data_btn")
                        ) {
                            Icon(Icons.Rounded.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Erase Local History, Logs & Aliases")
                        }
                    }
                }

                if (!lastCrashReport.isNullOrBlank()) {
                    item {
                        LimitationBanner(text = "Last captured local crash diagnostic:\n${lastCrashReport.take(450)}")
                        Spacer(modifier = Modifier.height(6.dp))
                        OutlinedButton(onClick = onDismissCrashReport) {
                            Text("Clear Crash Report")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTestTag: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (switchTestTag != null) Modifier.testTag(switchTestTag) else Modifier
        )
    }
}

@Composable
private fun PermissionRowCard(
    title: String,
    purpose: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    GlassSurfaceCard {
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
                    imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                    contentDescription = if (granted) "Granted" else "Not granted",
                    tint = if (granted) EmeraldPulse else AmberNotice,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(purpose, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            if (!granted) {
                OutlinedButton(onClick = onAction) {
                    Text(actionLabel)
                }
            } else {
                Text("Granted", style = MaterialTheme.typography.labelMedium, color = EmeraldPulse)
            }
        }
    }
}
