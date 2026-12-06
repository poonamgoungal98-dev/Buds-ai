package com.example.budsai.features.copilot

import com.example.budsai.core.audio.SmartAudioAndTtsEngine
import com.example.budsai.core.command.WorkingContextMemory
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.features.pdf.PdfSmartReaderEngine
import com.example.budsai.services.BudsAccessibilityAgentService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class DeepReadMode {
    FULL_DETAIL,
    SUMMARY,
    NEXT_PAGE
}

data class DeepReaderState(
    val isActive: Boolean = false,
    val isReading: Boolean = false,
    val isPaused: Boolean = false,
    val sourceTitle: String = "",
    val fullText: String = "",
    val chunks: List<String> = emptyList(),
    val currentChunkIndex: Int = 0,
    val isLocalPdfSource: Boolean = false,
    val pdfUriString: String = "",
    val currentPageIndex: Int = 0,
    val totalPages: Int = 0
) {
    val progressLabel: String
        get() = if (chunks.isEmpty()) "" else "Part ${currentChunkIndex + 1}/${chunks.size}"
}

/**
 * Unified **Deep Agent Detail Reader** working across Adobe Acrobat, BUDS PDF Reader,
 * Chrome articles, Gemini answers, Google Files, WhatsApp chats, and ANY open app.
 *
 * - Prefers structured local PDF extraction (`PdfSmartReaderEngine`) when reading a BUDS-opened PDF,
 *   seamlessly falling back to active-window `AccessibilityNodeInfo` text extraction with UI-chrome
 *   deduplication.
 * - Splits long text into natural spoken chunks with live Pause / Resume / Next Page (auto-swiping
 *   Adobe Acrobat or Chrome!) / Repeat / Copy / Save Note voice & HUD controls.
 */
class DeepAgentDetailReader(
    private val pdfSmartReaderEngine: PdfSmartReaderEngine,
    private val audioTtsEngine: SmartAudioAndTtsEngine,
    private val workingContextMemory: WorkingContextMemory
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(DeepReaderState())
    val state: StateFlow<DeepReaderState> = _state.asStateFlow()

    @Volatile
    private var activeLanguage: VoiceLanguageMode = VoiceLanguageMode.HINGLISH
    @Volatile
    private var onHudSync: ((DeepReaderState) -> Unit)? = null
    @Volatile
    private var onReaderCompleted: ((DeepReaderState) -> Unit)? = null

    fun setCallbacks(
        onHudSync: (DeepReaderState) -> Unit,
        onReaderCompleted: (DeepReaderState) -> Unit
    ) {
        this.onHudSync = onHudSync
        this.onReaderCompleted = onReaderCompleted
    }

    /**
     * Reads already-extracted text (e.g., from Gemini AI response) in interactive chunks.
     */
    fun startReadingText(
        sourceTitle: String,
        rawText: String,
        languageMode: VoiceLanguageMode,
        summaryOnly: Boolean = false
    ): Boolean {
        val cleaned = rawText.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return false
        val spokenBody = if (summaryOnly) buildQuickSummary(cleaned) else cleaned
        val chunks = chunkForInteractiveReading(spokenBody)
        if (chunks.isEmpty()) return false

        activeLanguage = languageMode
        workingContextMemory.recordReaderText(cleaned)
        _state.value = DeepReaderState(
            isActive = true,
            isReading = true,
            isPaused = false,
            sourceTitle = sourceTitle,
            fullText = cleaned,
            chunks = chunks,
            currentChunkIndex = 0
        )
        speakCurrentChunk()
        return true
    }

    /**
     * Extracts content from either the last opened local PDF or the live foreground app screen
     * (Adobe Acrobat, Chrome, Gemini, Google Files, or any app) and begins chunked reading.
     */
    suspend fun startReadingActiveContext(
        mode: DeepReadMode,
        languageMode: VoiceLanguageMode
    ): Pair<Boolean, String> {
        activeLanguage = languageMode
        val mem = workingContextMemory.snapshot.value

        // 1. Check if we should advance page first
        if (mode == DeepReadMode.NEXT_PAGE) {
            return advanceToNextPageAndRead(languageMode)
        }

        // 2. Try structured local PDF extraction if lastFoundFile is a PDF and active app is BUDS AI or Adobe Acrobat
        val lastPdf = mem.lastFoundFile?.takeIf { it.extension.equals("pdf", ignoreCase = true) }
        val activePkg = BudsAccessibilityAgentService.agentState.value.activePackageName
        val preferLocalPdf = activePkg.isBlank() ||
            activePkg.contains("adobe", ignoreCase = true) ||
            activePkg.contains("pdf", ignoreCase = true) ||
            activePkg.contains("budsai", ignoreCase = true) ||
            activePkg.contains("example", ignoreCase = true)

        if (lastPdf != null && preferLocalPdf) {
            val page = pdfSmartReaderEngine.loadPage(lastPdf.uriString, lastPdf.displayName, mem.lastPdfPageIndex)
            if (page.errorMessage == null && page.extractedText.length >= 20) {
                val body = if (mode == DeepReadMode.SUMMARY) {
                    buildQuickSummary(page.extractedText)
                } else {
                    page.extractedText
                }
                val chunks = chunkForInteractiveReading(body)
                if (chunks.isNotEmpty()) {
                    workingContextMemory.recordReaderText(page.extractedText, page.pageIndex)
                    _state.value = DeepReaderState(
                        isActive = true,
                        isReading = true,
                        isPaused = false,
                        sourceTitle = "${lastPdf.displayName} (Page ${page.pageIndex + 1}/${page.totalPages})",
                        fullText = page.extractedText,
                        chunks = chunks,
                        currentChunkIndex = 0,
                        isLocalPdfSource = true,
                        pdfUriString = lastPdf.uriString,
                        currentPageIndex = page.pageIndex,
                        totalPages = page.totalPages
                    )
                    speakCurrentChunk()
                    return true to "Reading ${lastPdf.displayName} page ${page.pageIndex + 1}."
                }
            }
        }

        // 3. Universal active-screen extraction via AccessibilityNodeInfo (Adobe Acrobat, Chrome, Gemini, any app)
        val screenPair = BudsAccessibilityAgentService.runWithExecutor { it.extractDetailedScreenBlocks() }
        val screenBlocks = screenPair?.second.orEmpty()
        val dedupedText = cleanAndDeduplicateScreenText(screenBlocks)
        if (dedupedText.length >= 15) {
            val body = if (mode == DeepReadMode.SUMMARY) buildQuickSummary(dedupedText) else dedupedText
            val appLabel = screenPair?.first?.substringAfterLast('.')?.replaceFirstChar { it.uppercase() }
                ?.ifBlank { "Active Screen" } ?: "Active Screen"
            val chunks = chunkForInteractiveReading(body)
            if (chunks.isNotEmpty()) {
                workingContextMemory.recordReaderText(dedupedText)
                _state.value = DeepReaderState(
                    isActive = true,
                    isReading = true,
                    isPaused = false,
                    sourceTitle = "$appLabel Reader",
                    fullText = dedupedText,
                    chunks = chunks,
                    currentChunkIndex = 0,
                    isLocalPdfSource = false
                )
                speakCurrentChunk()
                return true to "Reading details from $appLabel."
            }
        }

        // 4. Fallback to cached AI answer or last reader text
        val cached = mem.lastAiAnswerText.ifBlank { mem.lastReaderText }
        if (cached.isNotBlank()) {
            startReadingText("Saved Details", cached, languageMode, summaryOnly = mode == DeepReadMode.SUMMARY)
            return true to "Reading saved details."
        }

        return false to "Screen par koi padhne layak text nahi mila. Accessibility Agent ON rakhein ya PDF kholein."
    }

    suspend fun advanceToNextPageAndRead(languageMode: VoiceLanguageMode = activeLanguage): Pair<Boolean, String> {
        activeLanguage = languageMode
        val cur = _state.value

        // If local PDF source, load next structured page directly
        if (cur.isLocalPdfSource && cur.pdfUriString.isNotBlank()) {
            val nextIdx = cur.currentPageIndex + 1
            if (cur.totalPages > 0 && nextIdx >= cur.totalPages) {
                return false to "Aap aakhiri page (${cur.totalPages}) par hain."
            }
            val fileName = workingContextMemory.snapshot.value.lastFileName.ifBlank { "Document.pdf" }
            val page = pdfSmartReaderEngine.loadPage(cur.pdfUriString, fileName, nextIdx)
            if (page.errorMessage == null && page.extractedText.isNotBlank()) {
                val chunks = chunkForInteractiveReading(page.extractedText)
                workingContextMemory.recordReaderText(page.extractedText, page.pageIndex)
                _state.value = cur.copy(
                    isActive = true,
                    isReading = true,
                    isPaused = false,
                    sourceTitle = "$fileName (Page ${page.pageIndex + 1}/${page.totalPages})",
                    fullText = page.extractedText,
                    chunks = chunks,
                    currentChunkIndex = 0,
                    currentPageIndex = page.pageIndex,
                    totalPages = page.totalPages
                )
                speakCurrentChunk()
                return true to "Reading page ${page.pageIndex + 1}."
            }
        }

        // Otherwise scroll down / swipe next page inside Adobe Acrobat, Chrome, or any app and read new content!
        audioTtsEngine.stopSpeaking()
        val scrolled = BudsAccessibilityAgentService.executeAction { it.scrollDown() }
        if (!scrolled.success) {
            return false to "Next page scroll nahi ho paya."
        }
        delay(550L)
        return startReadingActiveContext(DeepReadMode.FULL_DETAIL, languageMode)
    }

    fun pause() {
        val cur = _state.value
        if (!cur.isActive) return
        audioTtsEngine.stopSpeaking()
        val updated = cur.copy(isReading = false, isPaused = true)
        _state.value = updated
        onHudSync?.invoke(updated)
    }

    fun resume() {
        val cur = _state.value
        if (!cur.isActive || cur.chunks.isEmpty()) return
        _state.value = cur.copy(isReading = true, isPaused = false)
        speakCurrentChunk()
    }

    fun togglePauseResume() {
        if (_state.value.isPaused) resume() else pause()
    }

    fun repeatCurrentChunk() {
        val cur = _state.value
        if (!cur.isActive || cur.chunks.isEmpty()) return
        audioTtsEngine.stopSpeaking()
        _state.value = cur.copy(isReading = true, isPaused = false)
        speakCurrentChunk()
    }

    fun stop() {
        audioTtsEngine.stopSpeaking()
        _state.value = DeepReaderState()
    }

    private fun speakCurrentChunk() {
        val cur = _state.value
        if (!cur.isActive || cur.isPaused || cur.currentChunkIndex !in cur.chunks.indices) return
        onHudSync?.invoke(cur)
        val chunkText = cur.chunks[cur.currentChunkIndex]

        audioTtsEngine.speak(chunkText, activeLanguage, flushQueue = true) {
            scope.launch {
                val latest = _state.value
                if (!latest.isActive || latest.isPaused) return@launch
                val nextIdx = latest.currentChunkIndex + 1
                if (nextIdx < latest.chunks.size) {
                    _state.value = latest.copy(currentChunkIndex = nextIdx)
                    speakCurrentChunk()
                } else {
                    val finished = latest.copy(isReading = false, isPaused = false)
                    _state.value = finished
                    onReaderCompleted?.invoke(finished)
                }
            }
        }
    }

    companion object {
        private val CHROME_TOOLBAR_NOISE = setOf(
            "back", "navigate up", "more options", "share", "search", "bookmarks", "tabs",
            "switch or close tabs", "home", "menu", "settings", "close", "minimize",
            "edit", "print", "view mode", "comments", "outline", "page view", "sign in",
            "skip to main content", "accessibility", "google", "tools"
        )

        /**
         * Detects voice commands requesting Deep Agent Detail Reading.
         */
        fun parseDeepReadIntent(rawUtterance: String): DeepReadMode? {
            val lower = rawUtterance.trim().lowercase().replace(Regex("\\s+"), " ")
            if (lower.isEmpty()) return null
            return when {
                lower.contains("agla page") || lower.contains("next page") || lower.contains("agle page") ->
                    DeepReadMode.NEXT_PAGE
                lower.contains("summary batao") || lower.contains("summarize") || lower.contains("short mein batao") ||
                    lower == "summary" || lower.contains("सारांश") ->
                    DeepReadMode.SUMMARY
                lower.contains("details mein padho") || lower.contains("detail mein padho") ||
                    lower.contains("poora padh") || lower.contains("pura padh") ||
                    lower.contains("read in detail") || lower.contains("read full") ||
                    lower.contains("ise padh kar sunao") || lower.contains("padh kar sunao") ||
                    lower.contains("read this page") || lower.contains("read article") ||
                    lower.contains("डिटेल में पढ़ो") || lower.contains("पूरा पढ़कर सुनाओ") ->
                    DeepReadMode.FULL_DETAIL
                else -> null
            }
        }

        /**
         * Removes repeated headers, toolbars, icon labels, and short navigation chrome so
         * only meaningful body content is read aloud.
         */
        fun cleanAndDeduplicateScreenText(blocks: List<String>, maxChars: Int = 3_600): String {
            if (blocks.isEmpty()) return ""
            val seen = HashSet<String>()
            val meaningful = mutableListOf<String>()
            var totalLen = 0

            for (raw in blocks) {
                val clean = raw.replace(Regex("\\s+"), " ").trim()
                if (clean.length < 4) continue
                val lower = clean.lowercase()
                if (lower in CHROME_TOOLBAR_NOISE) continue
                // Skip bare timestamps / battery / page counters like "12:45" or "1 / 24"
                if (Regex("""^\d{1,2}:\d{2}(\s?(am|pm))?$""").matches(lower)) continue
                if (Regex("""^\d+\s*/\s*\d+$""").matches(lower)) continue
                if (!seen.add(lower)) continue

                meaningful += clean
                totalLen += clean.length + 2
                if (totalLen >= maxChars) break
            }

            return meaningful.joinToString(". ")
                .replace(Regex("\\.{2,}"), ".")
                .trim()
        }

        /**
         * Splits long text into natural sentence/paragraph TTS chunks (default <= 220 chars each)
         * so pause, resume, and barge-in feel immediate and smooth.
         */
        fun chunkForInteractiveReading(text: String, maxChunkChars: Int = 220): List<String> {
            val clean = text.replace(Regex("\\s+"), " ").trim()
            if (clean.isEmpty()) return emptyList()
            if (clean.length <= maxChunkChars) return listOf(clean)

            val sentences = clean.split(Regex("(?<=[.!?।])\\s+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            val chunks = mutableListOf<String>()
            val current = StringBuilder()

            fun flushCurrent() {
                if (current.isNotEmpty()) {
                    chunks += current.toString().trim()
                    current.setLength(0)
                }
            }

            for (sentence in sentences) {
                if (sentence.length > maxChunkChars) {
                    flushCurrent()
                    // Hard word-boundary split for extra-long run-on paragraphs
                    var remaining = sentence
                    while (remaining.length > maxChunkChars) {
                        val cut = remaining.take(maxChunkChars)
                        val splitAt = cut.lastIndexOf(' ').takeIf { it >= maxChunkChars / 2 } ?: maxChunkChars
                        chunks += remaining.substring(0, splitAt).trim()
                        remaining = remaining.substring(splitAt).trim()
                    }
                    if (remaining.isNotEmpty()) current.append(remaining)
                } else if (current.length + sentence.length + 1 > maxChunkChars) {
                    flushCurrent()
                    current.append(sentence)
                } else {
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(sentence)
                }
            }
            flushCurrent()
            return chunks
        }

        /**
         * Offline extractive summary picking the first 3 meaningful sentences (~360 chars max).
         */
        fun buildQuickSummary(text: String): String {
            val sentences = text.replace(Regex("\\s+"), " ")
                .split(Regex("(?<=[.!?।])\\s+"))
                .map { it.trim() }
                .filter { it.length >= 12 }
            if (sentences.isEmpty()) return text.take(300)
            val summary = sentences.take(3).joinToString(" ")
            return if (summary.length > 380) summary.take(377).trimEnd() + "..." else summary
        }
    }
}
