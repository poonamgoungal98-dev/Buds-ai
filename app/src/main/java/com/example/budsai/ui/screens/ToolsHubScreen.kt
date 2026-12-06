package com.example.budsai.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.budsai.core.permissions.PermissionSnapshot
import com.example.budsai.data.database.FavoriteAppEntity
import com.example.budsai.data.database.NotificationRecordEntity
import com.example.budsai.data.preferences.UserSettings
import com.example.budsai.features.applications.InstalledAppInfo
import com.example.budsai.features.notifications.LiveNotificationItem
import com.example.budsai.features.notifications.NotificationTtsState
import com.example.budsai.features.notifications.PreparedNotificationSpeech
import com.example.budsai.ui.components.GlassSurfaceCard
import com.example.budsai.ui.components.LimitationBanner
import com.example.ui.theme.AmberNotice
import com.example.ui.theme.EmeraldPulse

enum class HubTab(val label: String) {
    APPS("Apps"),
    MESSAGES("Notifications"),
    KEYBOARD("Voice Keyboard")
}

@Composable
fun ToolsHubScreen(
    selectedTab: HubTab,
    onSelectTab: (HubTab) -> Unit,
    installedApps: List<InstalledAppInfo>,
    favoriteApps: List<FavoriteAppEntity>,
    liveNotifications: List<LiveNotificationItem>,
    storedNotifications: List<NotificationRecordEntity>,
    listenerConnected: Boolean,
    permissions: PermissionSnapshot,
    settings: UserSettings,
    onLaunchApp: (InstalledAppInfo) -> Unit,
    onToggleFavoriteApp: (InstalledAppInfo) -> Unit,
    onReadNotification: (String, String, String) -> Unit,
    onSendDirectReply: (LiveNotificationItem, String) -> Unit,
    onClearNotifications: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenKeyboardSettings: () -> Unit,
    onShowKeyboardPicker: () -> Unit,
    ttsQueue: List<PreparedNotificationSpeech> = emptyList(),
    onSpeakTtsQueue: () -> Unit = {},
    onClearTtsQueue: () -> Unit = {},
    notificationTtsState: NotificationTtsState = NotificationTtsState(),
    onSkipNotificationSpeech: () -> Unit = {},
    onStopNotificationSpeech: () -> Unit = {}
) {
    val cs = MaterialTheme.colorScheme
    var appQuery by rememberSaveable { mutableStateOf("") }
    var keyboardScratchpad by rememberSaveable { mutableStateOf("") }
    val favoritePackages = remember(favoriteApps) { favoriteApps.map { it.packageName }.toSet() }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("tools_hub_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Assistant Hub",
                    style = MaterialTheme.typography.headlineMedium,
                    color = cs.onBackground
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HubTab.entries.forEach { tab ->
                        FilterChip(
                            selected = selectedTab == tab,
                            onClick = { onSelectTab(tab) },
                            label = { Text(tab.label) },
                            modifier = Modifier.testTag("hub_tab_${tab.name.lowercase()}")
                        )
                    }
                }
            }
        }

        when (selectedTab) {
            HubTab.APPS -> {
                item {
                    OutlinedTextField(
                        value = appQuery,
                        onValueChange = { appQuery = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("app_search_input"),
                        shape = RoundedCornerShape(18.dp),
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        placeholder = { Text("Search installed apps (${installedApps.size} discovered)...") }
                    )
                }

                val filteredApps = installedApps.filter {
                    appQuery.isBlank() || it.normalizedLabel.contains(appQuery.trim().lowercase())
                }.sortedByDescending { it.packageName in favoritePackages }

                if (filteredApps.isEmpty()) {
                    item {
                        GlassSurfaceCard {
                            Text(
                                text = "No matching launchable apps found on this device.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    items(filteredApps.take(60), key = { it.packageName }) { app ->
                        val isFav = app.packageName in favoritePackages
                        GlassSurfaceCard(modifier = Modifier.clickable { onLaunchApp(app) }) {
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
                                        imageVector = Icons.Rounded.Apps,
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = app.label,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Say \"${app.label} kholo\"",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant
                                        )
                                    }
                                }
                                Row {
                                    IconButton(onClick = { onToggleFavoriteApp(app) }) {
                                        Icon(
                                            imageVector = if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                            contentDescription = "Toggle favorite app",
                                            tint = if (isFav) AmberNotice else cs.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { onLaunchApp(app) }) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = "Open ${app.label}",
                                            tint = cs.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HubTab.MESSAGES -> {
                if (!permissions.notificationAccessEnabled) {
                    item {
                        GlassSurfaceCard {
                            Text(
                                text = "Enable Notification Access",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Android requires explicit user opt-in so BUDS AI can read WhatsApp, SMS, and messaging notifications aloud and execute official RemoteInput replies. BUDS AI never reads full chat history or bypasses encryption.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Button(
                                onClick = onOpenNotificationSettings,
                                modifier = Modifier.testTag("grant_notification_access_btn")
                            ) {
                                Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Open Notification Access Settings")
                            }
                        }
                    }
                }

                if (settings.features.privacyMode) {
                    item {
                        LimitationBanner(text = "Privacy Mode is active — incoming notifications are hidden and will not be logged or read aloud.")
                    }
                }

                item {
                    val pendingCount = ttsQueue.count { !it.isSpoken }
                    GlassSurfaceCard(highlightAccent = notificationTtsState.isSpeaking || pendingCount > 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Notification TTS Engine",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = cs.onSurface
                                )
                                Text(
                                    text = if (notificationTtsState.isSpeaking && notificationTtsState.activeSpeech != null) {
                                        "Now speaking (${notificationTtsState.activeLocaleTag}): ${notificationTtsState.activeSpeech.appName} • ${notificationTtsState.activeSpeech.sender}"
                                    } else if (ttsQueue.isEmpty()) {
                                        if (listenerConnected) {
                                            notificationTtsState.statusMessage
                                        } else {
                                            "Grant Notification Access to capture incoming messages for TTS."
                                        }
                                    } else {
                                        "$pendingCount unread • ${ttsQueue.size} prepared • ${notificationTtsState.statusMessage}"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (notificationTtsState.isSpeaking) cs.primary else cs.onSurfaceVariant
                                )
                            }
                            if (notificationTtsState.isSpeaking) {
                                Text(
                                    text = "SPEAKING",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.primary
                                )
                            } else if (listenerConnected) {
                                Text(
                                    text = "LIVE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EmeraldPulse
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (notificationTtsState.isSpeaking) {
                                Button(
                                    onClick = onStopNotificationSpeech,
                                    modifier = Modifier.testTag("stop_tts_btn")
                                ) {
                                    Icon(
                                        Icons.Rounded.Stop,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Stop")
                                }
                                if (notificationTtsState.pendingQueueSize > 0) {
                                    OutlinedButton(
                                        onClick = onSkipNotificationSpeech,
                                        modifier = Modifier.testTag("skip_tts_btn")
                                    ) {
                                        Icon(
                                            Icons.Rounded.SkipNext,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Skip (${notificationTtsState.pendingQueueSize})")
                                    }
                                }
                            } else {
                                Button(
                                    onClick = onSpeakTtsQueue,
                                    enabled = ttsQueue.isNotEmpty() && !settings.features.privacyMode,
                                    modifier = Modifier.testTag("read_tts_queue_btn")
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (pendingCount > 0) "Read Unread ($pendingCount)" else "Replay Queue")
                                }
                                if (ttsQueue.isNotEmpty()) {
                                    OutlinedButton(
                                        onClick = onClearTtsQueue,
                                        modifier = Modifier.testTag("clear_tts_queue_btn")
                                    ) {
                                        Text("Clear Queue")
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (listenerConnected) "Live Notifications (${liveNotifications.size})" else "Recent Local Log (${storedNotifications.size})",
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (storedNotifications.isNotEmpty()) {
                            OutlinedButton(onClick = onClearNotifications) {
                                Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Clear")
                            }
                        }
                    }
                }

                if (liveNotifications.isNotEmpty()) {
                    items(liveNotifications, key = { it.key }) { item ->
                        var replyDraft by remember(item.key) { mutableStateOf("") }
                        GlassSurfaceCard(highlightAccent = item.canDirectReply) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${item.sender} • ${item.appName}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = cs.primary
                                    )
                                    Text(
                                        text = item.messageText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onSurface
                                    )
                                    if (item.preparedTtsText.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "TTS Ready (${item.languageMode.name.lowercase().replaceFirstChar { it.uppercase() }}): ${item.preparedTtsText}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (item.isSensitiveOtp) {
                                        Text(
                                            text = "Sensitive OTP/code detected",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AmberNotice
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onReadNotification(item.sender, item.appName, item.messageText) }
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = "Read message aloud")
                                }
                            }
                            if (item.canDirectReply) {
                                Spacer(modifier = Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = replyDraft,
                                    onValueChange = { replyDraft = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                    placeholder = { Text("Direct reply via ${item.appName}...") },
                                    trailingIcon = {
                                        IconButton(
                                            onClick = {
                                                if (replyDraft.isNotBlank()) {
                                                    onSendDirectReply(item, replyDraft)
                                                    replyDraft = ""
                                                }
                                            }
                                        ) {
                                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send direct reply")
                                        }
                                    }
                                )
                            }
                        }
                    }
                } else if (storedNotifications.isNotEmpty()) {
                    items(storedNotifications, key = { it.id }) { item ->
                        GlassSurfaceCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${item.sender} • ${item.appName}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = cs.primary
                                    )
                                    Text(
                                        text = item.messageText,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                                IconButton(
                                    onClick = { onReadNotification(item.sender, item.appName, item.messageText) }
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = "Read aloud")
                                }
                            }
                        }
                    }
                } else {
                    item {
                        GlassSurfaceCard {
                            Text(
                                text = "No readable notifications captured yet. Incoming WhatsApp, SMS, and Telegram messages will appear here once Notification Access is granted.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            HubTab.KEYBOARD -> {
                item {
                    GlassSurfaceCard(highlightAccent = permissions.voiceKeyboardEnabled) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Keyboard,
                                contentDescription = null,
                                tint = if (permissions.voiceKeyboardEnabled) EmeraldPulse else cs.primary,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Built-in BUDS AI Voice Keyboard",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = when {
                                        permissions.voiceKeyboardSelected -> "Enabled & Currently Active"
                                        permissions.voiceKeyboardEnabled -> "Enabled in Android Settings (Ready to switch)"
                                        else -> "Bundled inside APK — Enable in Android Keyboard Settings"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (permissions.voiceKeyboardEnabled) EmeraldPulse else AmberNotice
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Type by voice in Hindi, English, or Hinglish inside WhatsApp, Chrome, Notes, and any supported text box using Android's official InputMethodService (zero Accessibility hacks).",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = onOpenKeyboardSettings,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("enable_ime_settings_btn")
                            ) {
                                Text("1. Enable Keyboard")
                            }
                            OutlinedButton(
                                onClick = onShowKeyboardPicker,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("switch_ime_picker_btn")
                            ) {
                                Text("2. Switch Keyboard")
                            }
                        }
                    }
                }

                item {
                    GlassSurfaceCard {
                        Text(
                            text = "Live Voice Typing Test Pad",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Tap below and switch to BUDS AI Voice Keyboard to test Hindi, English, and Hinglish dictation, punctuation, space, delete, and enter.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = keyboardScratchpad,
                            onValueChange = { keyboardScratchpad = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp)
                                .testTag("keyboard_test_scratchpad"),
                            shape = RoundedCornerShape(16.dp),
                            placeholder = { Text("Tap here and test BUDS AI Voice Keyboard...") }
                        )
                    }
                }
            }
        }
    }
}
