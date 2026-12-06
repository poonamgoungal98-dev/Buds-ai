package com.example.budsai.features.notifications

import android.app.Notification
import android.os.Build
import android.os.Bundle
import com.example.budsai.core.language.LanguageManager
import com.example.budsai.data.preferences.VoiceLanguageMode

/**
 * Structured text extracted from any Android notification style
 * (`MessagingStyle`, `InboxStyle`, `BigTextStyle`, or standard title/text).
 */
data class ExtractedNotificationContent(
    val sender: String,
    val messageBody: String,
    val isGroupConversation: Boolean,
    val styleSource: String
)

/**
 * A captured app notification cleaned, language-tagged, and formatted so it can be fed
 * directly into Android `TextToSpeech` (either automatically via earbuds or on demand).
 */
data class PreparedNotificationSpeech(
    val notificationKey: String,
    val packageName: String,
    val appName: String,
    val sender: String,
    val rawMessage: String,
    val preparedSpeechText: String,
    val languageMode: VoiceLanguageMode,
    val timestamp: Long,
    val isSensitiveOtp: Boolean = false,
    val canDirectReply: Boolean = false,
    val isSpoken: Boolean = false
)

/**
 * Extracts readable notification content across all modern Android notification styles and
 * prepares natural, TTS-safe spoken text for English, Hindi, and Hinglish playback.
 */
object NotificationTtsPreparer {

    const val NO_READABLE_TEXT = "(No readable message text)"
    private const val MAX_PREPARED_BODY_CHARS = 220

    private val urlRegex = Regex(
        "(?:https?://|www\\.)\\S+?(?=[!?.,;:)\\]]*(?:\\s|$))",
        RegexOption.IGNORE_CASE
    )
    private val markdownRegex = Regex("[*_~`#>]+")
    private val repeatedPunctuationRegex = Regex("([!?.,])\\1{2,}")
    private val whitespaceRegex = Regex("\\s+")
    private val otpHintRegex = Regex(
        "(?i)\\b(?:otp|one[-\\s]?time\\s+password|verification\\s+code|passcode|mpin|pin)\\b"
    )
    private val otpDigitsRegex = Regex("\\b\\d{4,8}\\b")

    /**
     * Returns true when a notification represents noisy non-speech status UI
     * (e.g., media transport controls, active download progress bars, or group summaries).
     */
    fun shouldSkipForTtsCapture(notification: Notification): Boolean {
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return true
        val category = notification.category
        if (category == Notification.CATEGORY_TRANSPORT || category == Notification.CATEGORY_PROGRESS) {
            return true
        }
        val extras = notification.extras ?: return true
        val hasProgress = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0 ||
            extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        return hasProgress && (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
    }

    /**
     * Extracts sender and message text from `MessagingStyle` (`EXTRA_MESSAGES`),
     * `InboxStyle` (`EXTRA_TEXT_LINES`), `BigTextStyle` (`EXTRA_BIG_TEXT`), and standard fields.
     */
    fun extractContent(
        notification: Notification,
        appName: String
    ): ExtractedNotificationContent? {
        val extras = notification.extras ?: return null

        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?.toString()?.trim().orEmpty()
        val bigTitle = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)
            ?.toString()?.trim().orEmpty()
        val baseTitle = extras.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString()?.trim().orEmpty()
        val effectiveTitle = bigTitle.ifBlank { baseTitle }
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?.toString()?.trim().orEmpty()
        val shortText = extras.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()?.trim().orEmpty()

        // 1. MessagingStyle (WhatsApp, Messages, Telegram, Slack)
        val messagingPair = extractLatestMessagingEntry(extras)
        if (messagingPair != null) {
            val (msgSender, msgText) = messagingPair
            val resolvedSender = when {
                conversationTitle.isNotBlank() && msgSender.isNotBlank() && conversationTitle != msgSender ->
                    "$msgSender ($conversationTitle)"
                msgSender.isNotBlank() -> msgSender
                effectiveTitle.isNotBlank() -> effectiveTitle
                else -> appName
            }
            return ExtractedNotificationContent(
                sender = resolvedSender,
                messageBody = msgText,
                isGroupConversation = conversationTitle.isNotBlank(),
                styleSource = "MessagingStyle"
            )
        }

        // 2. InboxStyle multi-line summary (Gmail, bundled messages)
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
            .orEmpty()
        if (bigText.isBlank() && textLines.isNotEmpty()) {
            val summarizedLines = if (textLines.size == 1) {
                textLines.first()
            } else {
                val recent = textLines.takeLast(2).joinToString(". ")
                if (textLines.size > 2) "${textLines.size} updates: $recent" else recent
            }
            val sender = buildSender(effectiveTitle, conversationTitle, appName)
            return ExtractedNotificationContent(
                sender = sender,
                messageBody = summarizedLines,
                isGroupConversation = conversationTitle.isNotBlank(),
                styleSource = "InboxStyle"
            )
        }

        // 3. BigTextStyle or Standard notification
        val body = bigText.ifBlank { shortText }
        if (effectiveTitle.isBlank() && body.isBlank()) return null

        val sender = buildSender(effectiveTitle, conversationTitle, appName)
        return ExtractedNotificationContent(
            sender = sender,
            messageBody = body.ifBlank { NO_READABLE_TEXT },
            isGroupConversation = conversationTitle.isNotBlank(),
            styleSource = if (bigText.isNotBlank()) "BigTextStyle" else "Standard"
        )
    }

    /**
     * Cleans raw notification text so Android `TextToSpeech` reads it naturally without reading
     * raw URLs, markdown symbols, or excessively long payloads.
     */
    fun sanitizeForTts(rawText: String, maxChars: Int = MAX_PREPARED_BODY_CHARS): String {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty() || trimmed == NO_READABLE_TEXT) return ""

        val cleaned = trimmed
            .replace(urlRegex, "a link")
            .replace("\uD83D\uDCF7", "Photo ")
            .replace("\uD83C\uDFA5", "Video ")
            .replace("\uD83C\uDFA4", "Voice message ")
            .replace("\uD83D\uDCC4", "Document ")
            .replace(markdownRegex, "")
            .replace(repeatedPunctuationRegex, "$1")
            .replace(whitespaceRegex, " ")
            .trim()

        if (cleaned.length <= maxChars) return cleaned
        val cut = cleaned.take(maxChars)
        val lastSpace = cut.lastIndexOf(' ')
        val bounded = if (lastSpace >= maxChars / 2) cut.substring(0, lastSpace) else cut
        return bounded.trimEnd('.', ',', ';', ' ') + "..."
    }

    /**
     * Detects whether a notification likely contains a sensitive one-time password / verification code.
     */
    fun containsSensitiveOtp(text: String): Boolean =
        otpHintRegex.containsMatchIn(text) && otpDigitsRegex.containsMatchIn(text)

    /**
     * Builds a ready-to-speak [PreparedNotificationSpeech] payload for `TextToSpeech`.
     */
    fun prepareForTts(
        notificationKey: String,
        packageName: String,
        appName: String,
        sender: String,
        rawMessage: String,
        preferredLanguage: VoiceLanguageMode,
        timestamp: Long,
        canDirectReply: Boolean = false
    ): PreparedNotificationSpeech {
        val detectedPattern = LanguageManager.detectLanguagePattern(rawMessage)
        val targetLanguage = when {
            detectedPattern == VoiceLanguageMode.HINDI -> VoiceLanguageMode.HINDI
            detectedPattern == VoiceLanguageMode.HINGLISH -> VoiceLanguageMode.HINGLISH
            else -> preferredLanguage
        }
        val cleanBody = sanitizeForTts(rawMessage)
        val cleanApp = appName.trim().ifBlank { "App" }
        val cleanSender = sender.trim().ifBlank { cleanApp }

        val speechText = if (cleanBody.isEmpty()) {
            when (targetLanguage) {
                VoiceLanguageMode.HINDI -> "$cleanApp पर $cleanSender का नया नोटिफिकेशन आया है।"
                VoiceLanguageMode.HINGLISH -> "$cleanApp par $cleanSender ka naya notification aaya hai."
                VoiceLanguageMode.ENGLISH -> "New $cleanApp notification from $cleanSender."
            }
        } else {
            when (targetLanguage) {
                VoiceLanguageMode.HINDI -> "$cleanApp पर $cleanSender का मैसेज है: $cleanBody"
                VoiceLanguageMode.HINGLISH -> "$cleanApp par $cleanSender ka message hai: $cleanBody"
                VoiceLanguageMode.ENGLISH -> "$cleanApp message from $cleanSender: $cleanBody"
            }
        }

        return PreparedNotificationSpeech(
            notificationKey = notificationKey,
            packageName = packageName,
            appName = cleanApp,
            sender = cleanSender,
            rawMessage = rawMessage,
            preparedSpeechText = speechText,
            languageMode = targetLanguage,
            timestamp = timestamp,
            isSensitiveOtp = containsSensitiveOtp("$sender $rawMessage"),
            canDirectReply = canDirectReply,
            isSpoken = false
        )
    }

    @Suppress("DEPRECATION")
    private fun extractLatestMessagingEntry(extras: Bundle): Pair<String, String>? {
        val rawParcelables = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java)
        } else {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        } ?: return null

        val bundles = rawParcelables.mapNotNull { it as? Bundle }
        val latest = bundles.lastOrNull { b ->
            b.getCharSequence("text")?.toString()?.isNotBlank() == true
        } ?: return null

        val text = latest.getCharSequence("text")?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return null
        val sender = latest.getCharSequence("sender")?.toString()?.trim().orEmpty()
        return sender to text
    }

    private fun buildSender(title: String, conversationTitle: String, appName: String): String {
        return if (conversationTitle.isNotBlank() && title.isNotBlank() && conversationTitle != title) {
            "$title ($conversationTitle)"
        } else {
            title.ifBlank { appName }
        }
    }
}
