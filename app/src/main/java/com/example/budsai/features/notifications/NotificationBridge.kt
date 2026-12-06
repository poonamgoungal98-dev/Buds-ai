package com.example.budsai.features.notifications

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.features.media.ActionOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

data class LiveNotificationItem(
    val key: String,
    val packageName: String,
    val appName: String,
    val sender: String,
    val messageText: String,
    val timestamp: Long,
    val isGroup: Boolean,
    val replyAction: Notification.Action?,
    val remoteInput: RemoteInput?,
    val preparedTtsText: String = "",
    val languageMode: VoiceLanguageMode = VoiceLanguageMode.HINGLISH,
    val isSensitiveOtp: Boolean = false
) {
    val canDirectReply: Boolean get() = replyAction != null && remoteInput != null
}

/**
 * In-memory bridge between BudsAiNotificationListenerService and the UI/Command/TTS engines.
 * Holds live RemoteInput handles and prepared Text-to-Speech notification queue safely in RAM.
 */
object NotificationBridge {
    private val activeMap = ConcurrentHashMap<String, LiveNotificationItem>()
    private val ttsQueueMap = ConcurrentHashMap<String, PreparedNotificationSpeech>()

    private val _liveNotifications = MutableStateFlow<List<LiveNotificationItem>>(emptyList())
    val liveNotifications: StateFlow<List<LiveNotificationItem>> = _liveNotifications.asStateFlow()

    private val _ttsQueue = MutableStateFlow<List<PreparedNotificationSpeech>>(emptyList())
    val ttsQueue: StateFlow<List<PreparedNotificationSpeech>> = _ttsQueue.asStateFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    fun setListenerConnected(connected: Boolean) {
        _listenerConnected.value = connected
        if (!connected) {
            clearLiveCache()
        }
    }

    fun upsert(item: LiveNotificationItem) {
        activeMap[item.key] = item
        emitSorted()
    }

    fun enqueueForTts(prepared: PreparedNotificationSpeech) {
        ttsQueueMap[prepared.notificationKey] = prepared
        emitTtsQueue()
    }

    fun markSpoken(notificationKey: String) {
        val current = ttsQueueMap[notificationKey] ?: return
        ttsQueueMap[notificationKey] = current.copy(isSpoken = true)
        emitTtsQueue()
    }

    fun getPendingTtsItems(): List<PreparedNotificationSpeech> =
        _ttsQueue.value.filter { !it.isSpoken }

    fun clearTtsQueue() {
        ttsQueueMap.clear()
        _ttsQueue.value = emptyList()
    }

    fun remove(key: String) {
        activeMap.remove(key)
        ttsQueueMap.remove(key)
        emitSorted()
        emitTtsQueue()
    }

    fun clearLiveCache() {
        activeMap.clear()
        ttsQueueMap.clear()
        _liveNotifications.value = emptyList()
        _ttsQueue.value = emptyList()
    }

    fun findBySenderOrKey(recipientOrKey: String): LiveNotificationItem? {
        val needle = recipientOrKey.trim().lowercase()
        if (needle.isEmpty()) return _liveNotifications.value.firstOrNull()
        return _liveNotifications.value.firstOrNull { it.key == recipientOrKey }
            ?: _liveNotifications.value.firstOrNull {
                it.sender.lowercase().contains(needle) || it.appName.lowercase().contains(needle)
            }
    }

    fun sendDirectReply(
        context: Context,
        recipient: String,
        replyText: String,
        notificationKey: String? = null
    ): ActionOutcome {
        val target = notificationKey?.let { activeMap[it] } ?: findBySenderOrKey(recipient)
        if (target != null && target.replyAction != null && target.remoteInput != null) {
            return runCatching {
                val replyIntent = Intent()
                val bundle = Bundle().apply {
                    putCharSequence(target.remoteInput.resultKey, replyText)
                }
                RemoteInput.addResultsToIntent(arrayOf(target.remoteInput), replyIntent, bundle)
                target.replyAction.actionIntent.send(context, 0, replyIntent)
                ActionOutcome(
                    success = true,
                    message = "Reply sent to ${target.sender} via ${target.appName}."
                )
            }.getOrElse { err ->
                openFallbackComposer(context, recipient, replyText, "Direct reply failed (${err.localizedMessage ?: "blocked"}). Opened messaging app instead.")
            }
        }

        // Honest Android fallback when no active RemoteInput notification exists
        return openFallbackComposer(
            context = context,
            recipient = recipient,
            body = replyText,
            reason = "No active replyable notification from \"$recipient\" is present. Android does not allow silent background sending, so your messaging composer is opened with the text ready."
        )
    }

    private fun openFallbackComposer(
        context: Context,
        recipient: String,
        body: String,
        reason: String
    ): ActionOutcome {
        val smsIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")).apply {
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching { context.startActivity(smsIntent) }.isSuccess
        return if (launched) {
            ActionOutcome(
                success = true,
                message = "Prepared message for $recipient in your Messages app. Tap Send to complete.",
                limitationNote = reason
            )
        } else {
            ActionOutcome(
                success = false,
                message = "No direct reply action or SMS composer available for $recipient.",
                limitationNote = reason
            )
        }
    }

    private fun emitSorted() {
        _liveNotifications.value = activeMap.values
            .sortedByDescending { it.timestamp }
            .take(40)
    }

    private fun emitTtsQueue() {
        _ttsQueue.value = ttsQueueMap.values
            .sortedBy { it.timestamp }
            .takeLast(30)
    }
}
