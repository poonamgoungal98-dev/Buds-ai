package com.example.budsai.services

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.budsai.BudsAiApplication
import com.example.budsai.core.bluetooth.AudioOutputRoute
import com.example.budsai.core.language.LanguageManager
import com.example.budsai.data.database.NotificationRecordEntity
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.features.notifications.LiveNotificationItem
import com.example.budsai.features.notifications.NotificationBridge
import com.example.budsai.features.notifications.NotificationTtsPreparer
import com.example.budsai.features.notifications.PreparedNotificationSpeech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Official opt-in Android [NotificationListenerService] that intercepts allowed incoming
 * notifications across all Android notification styles, preserves official
 * [android.app.RemoteInput] direct-reply handles in RAM, prepares TTS-safe multilingual speech
 * payloads in [NotificationBridge.ttsQueue], and announces messages through connected earbuds.
 */
class BudsAiNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recentAnnouncementTimestamps = ConcurrentHashMap<String, Long>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationBridge.setListenerConnected(true)
        runCatching {
            activeNotifications?.forEach { processIncoming(it, persist = false) }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationBridge.setListenerConnected(false)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn != null) {
            processIncoming(sbn, persist = true)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        if (sbn != null) {
            NotificationBridge.remove(sbn.key)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        NotificationBridge.setListenerConnected(false)
        recentAnnouncementTimestamps.clear()
        serviceScope.cancel()
    }

    private fun processIncoming(sbn: StatusBarNotification, persist: Boolean) {
        if (sbn.packageName == packageName) return
        val notification = sbn.notification ?: return
        if (NotificationTtsPreparer.shouldSkipForTtsCapture(notification)) return

        val isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val appName = resolveAppLabel(sbn.packageName)
        val extracted = NotificationTtsPreparer.extractContent(notification, appName) ?: return

        val replyPair = extractReplyAction(notification)

        serviceScope.launch {
            val app = application as? BudsAiApplication ?: return@launch
            val settings = app.repository.currentSettings()
            if (!settings.features.notificationReader) return@launch
            if (settings.features.privacyMode) return@launch

            val allowed = settings.allowedNotificationPackages
            if (allowed.isNotEmpty() && sbn.packageName !in allowed && replyPair == null) {
                return@launch
            }

            val prepared = NotificationTtsPreparer.prepareForTts(
                notificationKey = sbn.key,
                packageName = sbn.packageName,
                appName = appName,
                sender = extracted.sender,
                rawMessage = extracted.messageBody,
                preferredLanguage = settings.voiceLanguage,
                timestamp = sbn.postTime,
                canDirectReply = replyPair != null
            )

            val liveItem = LiveNotificationItem(
                key = sbn.key,
                packageName = sbn.packageName,
                appName = appName,
                sender = extracted.sender,
                messageText = extracted.messageBody,
                timestamp = sbn.postTime,
                isGroup = extracted.isGroupConversation,
                replyAction = replyPair?.first,
                remoteInput = replyPair?.second,
                preparedTtsText = prepared.preparedSpeechText,
                languageMode = prepared.languageMode,
                isSensitiveOtp = prepared.isSensitiveOtp
            )
            NotificationBridge.upsert(liveItem)
            if (!isOngoing && extracted.messageBody != NO_READABLE_TEXT) {
                NotificationBridge.enqueueForTts(prepared)
            }
            app.workingContextMemory.ingestNotificationText(extracted.sender, liveItem.messageText)

            if (persist) {
                app.repository.recordNotification(
                    NotificationRecordEntity(
                        notificationKey = sbn.key,
                        packageName = sbn.packageName,
                        appName = appName,
                        sender = extracted.sender,
                        messageText = liveItem.messageText,
                        canDirectReply = liveItem.canDirectReply,
                        isGroupConversation = liveItem.isGroup,
                        receivedAt = sbn.postTime
                    )
                )

                announceThroughEarbudsIfEligible(
                    app = app,
                    item = liveItem,
                    prepared = prepared,
                    isOngoing = isOngoing,
                    autoReadEnabled = settings.autoReadIncomingNotifications,
                    notificationReaderEnabled = settings.features.notificationReader,
                    privacyModeEnabled = settings.features.privacyMode,
                    speechSpeed = settings.speechSpeed,
                    volume = settings.assistantVolume,
                    preferredVoiceName = settings.ttsVoiceName
                )
            }
        }
    }

    private fun announceThroughEarbudsIfEligible(
        app: BudsAiApplication,
        item: LiveNotificationItem,
        prepared: PreparedNotificationSpeech,
        isOngoing: Boolean,
        autoReadEnabled: Boolean,
        notificationReaderEnabled: Boolean,
        privacyModeEnabled: Boolean,
        speechSpeed: Float,
        volume: Float,
        preferredVoiceName: String
    ) {
        val nowMs = System.currentTimeMillis()
        val dedupeKey = "${item.packageName}|${item.sender}|${item.messageText}"
        val lastSpokenMs = recentAnnouncementTimestamps[dedupeKey]
        val isDuplicate = lastSpokenMs != null && (nowMs - lastSpokenMs) < DUPLICATE_WINDOW_MS

        // Refresh live Bluetooth/headset output routing so private messages are only auto-announced in earbuds/headset
        val audioState = app.bluetoothAudioManager.refreshState()
        val earbudsConnected = audioState.activeOutputRoute == AudioOutputRoute.BLUETOOTH_EARBUDS ||
            audioState.activeOutputRoute == AudioOutputRoute.WIRED_HEADSET ||
            app.bluetoothManager.state.value.connectedEarbuds.isNotEmpty()

        val eligible = shouldAnnounceToEarbuds(
            notificationReaderEnabled = notificationReaderEnabled,
            privacyModeEnabled = privacyModeEnabled,
            autoReadEnabled = autoReadEnabled,
            earbudsConnected = earbudsConnected,
            isOngoingNotification = isOngoing,
            isDuplicateBurst = isDuplicate,
            messageText = item.messageText
        )
        if (!eligible) return

        recentAnnouncementTimestamps[dedupeKey] = nowMs
        pruneOldDedupeEntries(nowMs)

        app.notificationTtsEngine.configure(
            speechRate = speechSpeed,
            volume = volume,
            preferredVoiceName = preferredVoiceName
        )
        app.notificationTtsEngine.speak(
            prepared = prepared,
            interruptCurrent = false
        )
    }

    private fun pruneOldDedupeEntries(nowMs: Long) {
        if (recentAnnouncementTimestamps.size <= 32) return
        val cutoff = nowMs - (DUPLICATE_WINDOW_MS * 3)
        recentAnnouncementTimestamps.entries.removeIf { it.value < cutoff }
    }

    private fun extractReplyAction(notification: Notification): Pair<Notification.Action, android.app.RemoteInput>? {
        val actions = notification.actions ?: return null
        for (action in actions) {
            val remoteInputs = action.remoteInputs ?: continue
            val input = remoteInputs.firstOrNull { it.allowFreeFormInput } ?: remoteInputs.firstOrNull()
            if (input != null && action.actionIntent != null) {
                return action to input
            }
        }
        return null
    }

    private fun resolveAppLabel(pkg: String): String {
        return runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() })
    }

    companion object {
        const val NO_READABLE_TEXT = "(No readable message text)"
        private const val DUPLICATE_WINDOW_MS = 4_000L
        private const val MAX_ANNOUNCED_BODY_CHARS = 220

        /**
         * Determines whether an incoming notification should be automatically announced through
         * connected earbuds via [LanguageManager].
         */
        fun shouldAnnounceToEarbuds(
            notificationReaderEnabled: Boolean,
            privacyModeEnabled: Boolean,
            autoReadEnabled: Boolean,
            earbudsConnected: Boolean,
            isOngoingNotification: Boolean,
            isDuplicateBurst: Boolean,
            messageText: String
        ): Boolean {
            if (!notificationReaderEnabled || privacyModeEnabled || !autoReadEnabled) return false
            if (!earbudsConnected) return false
            if (isOngoingNotification || isDuplicateBurst) return false
            val clean = messageText.trim()
            return clean.isNotEmpty() && clean != NO_READABLE_TEXT
        }

        /**
         * Prefers Devanagari Hindi when the incoming text uses Devanagari script, otherwise honors
         * Hinglish detection or the user's selected assistant language mode.
         */
        fun resolveAnnouncementLanguage(
            userPreference: VoiceLanguageMode,
            detectedMessageLanguage: VoiceLanguageMode
        ): VoiceLanguageMode = when {
            detectedMessageLanguage == VoiceLanguageMode.HINDI -> VoiceLanguageMode.HINDI
            detectedMessageLanguage == VoiceLanguageMode.HINGLISH -> VoiceLanguageMode.HINGLISH
            else -> userPreference
        }

        /**
         * Formats a crisp, natural earbuds spoken announcement in English, Hindi, or Hinglish,
         * stripping raw URLs and bounding body length.
         */
        fun formatAnnouncement(
            appName: String,
            sender: String,
            messageText: String,
            languageMode: VoiceLanguageMode
        ): String {
            val cleanedBody = messageText
                .replace(Regex("https?://\\S+", RegexOption.IGNORE_CASE), "a link")
                .replace(Regex("\\s+"), " ")
                .trim()
                .let { body ->
                    if (body.length > MAX_ANNOUNCED_BODY_CHARS) {
                        body.take(MAX_ANNOUNCED_BODY_CHARS).trimEnd() + "..."
                    } else {
                        body
                    }
                }

            val cleanApp = appName.trim().ifBlank { "App" }
            val cleanSender = sender.trim().ifBlank { cleanApp }

            return when (languageMode) {
                VoiceLanguageMode.HINDI ->
                    "$cleanApp पर $cleanSender का मैसेज है: $cleanedBody"
                VoiceLanguageMode.HINGLISH ->
                    "$cleanApp par $cleanSender ka message hai: $cleanedBody"
                VoiceLanguageMode.ENGLISH ->
                    "$cleanApp message from $cleanSender: $cleanedBody"
            }
        }
    }
}
