package com.example.budsai.core.command

import com.example.budsai.features.files.IndexedLocalFile
import com.example.budsai.features.media.YouTubeVideoCandidate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ExtractedScreenEntities(
    val phoneNumbers: List<String> = emptyList(),
    val urls: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
    val otps: List<String> = emptyList()
) {
    val hasAny: Boolean
        get() = phoneNumbers.isNotEmpty() || urls.isNotEmpty() || emails.isNotEmpty() || otps.isNotEmpty()
}

data class WorkingMemorySnapshot(
    val lastAppPackage: String = "",
    val lastAppLabel: String = "",
    val lastSearchQuery: String = "",
    val lastFileName: String = "",
    val lastFileUri: String = "",
    val lastMediaTitle: String = "",
    val lastContactName: String = "",
    val lastContactPhone: String = "",
    val lastSpokenCommand: String = "",
    val lastAssistantReply: String = "",
    val lastScreenText: String = "",
    val lastScreenEntities: ExtractedScreenEntities = ExtractedScreenEntities(),
    val lastOtpCode: String = "",
    val lastOtpSource: String = "",
    val lastRankedYouTubeVideos: List<YouTubeVideoCandidate> = emptyList(),
    val lastYouTubeSelectedIndex: Int = -1,
    val lastFoundFile: IndexedLocalFile? = null,
    val lastDownloadedImageUri: String = "",
    val lastDownloadedImageName: String = "",
    val lastAiAnswerText: String = "",
    val lastReaderText: String = "",
    val lastPdfPageIndex: Int = 0,
    val lastUpdatedAtMs: Long = 0L
)

/**
 * Cross-App Working Context Memory & Screen/Notification Intelligence Engine.
 *
 * - Remembers active context across follow-up commands (last app, search query, file, media,
 *   contact, phone number, URL, email, and 4–8 digit OTP).
 * - Resolves Hinglish/English pronouns & anaphora (`"wahi"`, `"iska"`, `"wahan"`, `"dobara"`,
 *   `"agla"`, `"copy karo"`, `"bhej do"`).
 * - Extracts structured entities (Phone Numbers, URLs, Emails, 4–8 digit OTPs) from active
 *   screen text or incoming notifications.
 */
class WorkingContextMemory {

    private val _snapshot = MutableStateFlow(WorkingMemorySnapshot())
    val snapshot: StateFlow<WorkingMemorySnapshot> = _snapshot.asStateFlow()

    fun recordAppInteraction(packageName: String, appLabel: String) {
        _snapshot.value = _snapshot.value.copy(
            lastAppPackage = packageName,
            lastAppLabel = appLabel,
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun recordSearchQuery(query: String) {
        if (query.isBlank()) return
        _snapshot.value = _snapshot.value.copy(
            lastSearchQuery = query.trim(),
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun recordFileAccess(fileName: String, uri: String) {
        _snapshot.value = _snapshot.value.copy(
            lastFileName = fileName,
            lastFileUri = uri,
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun recordMediaPlay(title: String) {
        if (title.isBlank()) return
        _snapshot.value = _snapshot.value.copy(
            lastMediaTitle = title.trim(),
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun recordContact(name: String, phone: String) {
        _snapshot.value = _snapshot.value.copy(
            lastContactName = name.trim(),
            lastContactPhone = phone.trim(),
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun recordCommandTurn(command: String, reply: String) {
        _snapshot.value = _snapshot.value.copy(
            lastSpokenCommand = command.trim(),
            lastAssistantReply = reply.trim(),
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun recordRankedYouTubeOptions(videos: List<YouTubeVideoCandidate>, selectedIndex: Int = -1) {
        _snapshot.value = _snapshot.value.copy(
            lastRankedYouTubeVideos = videos,
            lastYouTubeSelectedIndex = selectedIndex,
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun selectNextRankedYouTubeVideo(): YouTubeVideoCandidate? {
        val cur = _snapshot.value
        val list = cur.lastRankedYouTubeVideos
        if (list.isEmpty()) return null
        val nextIdx = (cur.lastYouTubeSelectedIndex + 1) % list.size
        val chosen = list[nextIdx]
        _snapshot.value = cur.copy(
            lastYouTubeSelectedIndex = nextIdx,
            lastMediaTitle = chosen.title,
            lastUpdatedAtMs = System.currentTimeMillis()
        )
        return chosen
    }

    fun recordFoundLocalFile(file: IndexedLocalFile, pageIndex: Int = 0) {
        _snapshot.value = _snapshot.value.copy(
            lastFoundFile = file,
            lastFileName = file.displayName,
            lastFileUri = file.uriString,
            lastPdfPageIndex = pageIndex,
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun recordDownloadedImage(uriString: String, displayName: String) {
        if (uriString.isBlank()) return
        _snapshot.value = _snapshot.value.copy(
            lastDownloadedImageUri = uriString,
            lastDownloadedImageName = displayName,
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun recordAiAnswer(answerText: String) {
        if (answerText.isBlank()) return
        _snapshot.value = _snapshot.value.copy(
            lastAiAnswerText = answerText.trim(),
            lastReaderText = answerText.trim(),
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun recordReaderText(text: String, pdfPageIndex: Int = _snapshot.value.lastPdfPageIndex) {
        _snapshot.value = _snapshot.value.copy(
            lastReaderText = text.trim(),
            lastPdfPageIndex = pdfPageIndex,
            lastUpdatedAtMs = System.currentTimeMillis()
        )
    }

    fun ingestScreenText(screenText: String): ExtractedScreenEntities {
        val entities = extractEntities(screenText)
        val latestOtp = entities.otps.firstOrNull().orEmpty()
        _snapshot.value = _snapshot.value.copy(
            lastScreenText = screenText.take(2_000),
            lastScreenEntities = entities,
            lastOtpCode = if (latestOtp.isNotEmpty()) latestOtp else _snapshot.value.lastOtpCode,
            lastOtpSource = if (latestOtp.isNotEmpty()) "Screen" else _snapshot.value.lastOtpSource,
            lastUpdatedAtMs = System.currentTimeMillis()
        )
        return entities
    }

    fun ingestNotificationText(sender: String, body: String): ExtractedScreenEntities {
        val entities = extractEntities("$sender $body")
        val latestOtp = entities.otps.firstOrNull().orEmpty()
        if (latestOtp.isNotEmpty()) {
            _snapshot.value = _snapshot.value.copy(
                lastOtpCode = latestOtp,
                lastOtpSource = sender.ifBlank { "Notification" },
                lastUpdatedAtMs = System.currentTimeMillis()
            )
        }
        return entities
    }

    /**
     * Resolves anaphoric follow-up phrases using working memory before command parsing.
     * Examples:
     * - `"dobara"` / `"phir se"` -> repeats [lastSpokenCommand]
     * - `"screen par jo number hai uspe call karo"` -> `"call <extractedPhone>"`
     * - `"wahi file kholo"` -> `"open <lastFileName>"`
     * - `"wahi gaana chalao"` -> `"play <lastMediaTitle> on YouTube"`
     * - `"wahan search karo <X>"` -> `"open <lastAppLabel> and search <X>"`
     */
    fun resolveAnaphora(rawUtterance: String): String {
        val trimmed = rawUtterance.trim()
        val lower = trimmed.lowercase()
        val mem = _snapshot.value

        // Repeat last command ("dobara", "dobara karo", "repeat that")
        if (lower in setOf("dobara", "dobara karo", "phir se", "phir se karo", "repeat", "do it again", "wahi karo")) {
            if (mem.lastSpokenCommand.isNotBlank()) return mem.lastSpokenCommand
        }

        // Screen number call ("screen par jo number hai uspe call karo", "call the number on screen")
        if ((lower.contains("screen") || lower.contains("uspe") || lower.contains("ispe") || lower.contains("iska")) &&
            (lower.contains("number") || lower.contains("call"))
        ) {
            val phone = mem.lastScreenEntities.phoneNumbers.firstOrNull() ?: mem.lastContactPhone
            if (phone.isNotBlank()) return "call $phone"
        }

        // "wahi file" / "wahi pdf"
        if ((lower.contains("wahi") || lower.contains("vahi") || lower.contains("same")) &&
            (lower.contains("file") || lower.contains("pdf") || lower.contains("document")) &&
            mem.lastFileName.isNotBlank()
        ) {
            return "open ${mem.lastFileName}"
        }

        // "wahi gaana" / "wahi song" / "wahi video"
        if ((lower.contains("wahi") || lower.contains("vahi") || lower.contains("same")) &&
            (lower.contains("song") || lower.contains("gaana") || lower.contains("video")) &&
            mem.lastMediaTitle.isNotBlank()
        ) {
            return "play ${mem.lastMediaTitle} on YouTube"
        }

        // "wahan <query> search karo" -> search inside last active app
        if ((lower.contains("wahan") || lower.contains("vahan") || lower.contains("usme")) &&
            lower.contains("search") &&
            mem.lastAppLabel.isNotBlank()
        ) {
            val cleanedQuery = lower
                .replace(Regex("\\b(wahan|vahan|usme|search|karo|kar|do|for|mein)\\b"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (cleanedQuery.isNotBlank()) {
                return "${mem.lastAppLabel} mein $cleanedQuery search karo"
            }
        }

        // "uska info" / "iska app info" / "isko band karo"
        if ((lower.contains("isko") || lower.contains("iska") || lower.contains("ise")) &&
            mem.lastAppLabel.isNotBlank()
        ) {
            if (lower.contains("band") || lower.contains("close") || lower.contains("stop")) {
                return "close ${mem.lastAppLabel}"
            }
        }

        // "bhej do" / "send it" -> send last search/OTP/URL to last contact if referenced
        if ((lower.startsWith("bhej do") || lower == "send it") &&
            mem.lastContactName.isNotBlank() &&
            mem.lastAssistantReply.isNotBlank()
        ) {
            return "WhatsApp par ${mem.lastContactName} ko ${mem.lastAssistantReply.take(80)} bhejo"
        }

        return trimmed
    }

    fun clear() {
        _snapshot.value = WorkingMemorySnapshot()
    }

    companion object {
        private val PHONE_REGEX = Regex("""(?<!\d)(?:\+?\d{1,3}[\s-]?)?(?:\(?\d{3,5}\)?[\s-]?)?\d{5,10}(?!\d)""")
        private val URL_REGEX = Regex("""https?://[^\s<>"{}|\\^`\[\]]+|www\.[a-zA-Z0-9-]+\.[a-zA-Z]{2,}[^\s]*""")
        private val EMAIL_REGEX = Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
        private val OTP_CONTEXT_REGEX = Regex(
            """(?:otp|code|verification|verify|pin|passcode|password|one[\s-]?time)[^0-9]{0,24}(\d{4,8})|(\d{4,8})[^0-9]{0,20}(?:is your|otp|verification|code)""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Pure entity extractor for Screen & Notification Intelligence:
         * extracts Phone Numbers, URLs, Emails, and 4–8 digit OTPs safely offline.
         */
        fun extractEntities(rawText: String): ExtractedScreenEntities {
            if (rawText.isBlank()) return ExtractedScreenEntities()

            val urls = URL_REGEX.findAll(rawText).map { it.value.trimEnd('.', ',', ')') }.distinct().toList()
            val emails = EMAIL_REGEX.findAll(rawText).map { it.value }.distinct().toList()

            val otps = LinkedHashSet<String>()
            OTP_CONTEXT_REGEX.findAll(rawText).forEach { m ->
                val code = m.groupValues[1].ifBlank { m.groupValues[2] }
                if (code.length in 4..8) otps += code
            }

            val phones = LinkedHashSet<String>()
            PHONE_REGEX.findAll(rawText).forEach { m ->
                val digitsOnly = m.value.filter { it.isDigit() }
                // Avoid misclassifying 4–8 digit OTPs or years as phone numbers; require 10..13 digits
                if (digitsOnly.length in 10..13 && digitsOnly !in otps) {
                    phones += m.value.trim()
                }
            }

            return ExtractedScreenEntities(
                phoneNumbers = phones.toList(),
                urls = urls,
                emails = emails,
                otps = otps.toList()
            )
        }
    }
}
