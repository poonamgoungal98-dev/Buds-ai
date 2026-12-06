package com.example.budsai.core.copilot

/**
 * Action requested either standalone or combined with a numbered option choice
 * (e.g. `"Option 2 play karo"`, `"Number 3 download karo"`, `"1 Adobe mein kholo"`).
 */
enum class CoPilotChoiceAction {
    SELECT_DEFAULT,
    PLAY,
    DOWNLOAD,
    OPEN,
    OPEN_IN_APP,
    READ_DETAILS,
    SHARE,
    COPY,
    SAVE_NOTE,
    SET_WALLPAPER,
    SHOW_OPTIONS,
    NEXT_BATCH,
    PREVIOUS_BATCH,
    SCROLL_DOWN,
    SCROLL_UP,
    BACK,
    CANCEL,
    PAUSE,
    RESUME,
    REPEAT,
    FOLLOW_UP,
    WALLPAPER_HOME,
    WALLPAPER_LOCK,
    WALLPAPER_BOTH,
    WHATSAPP_SEND
}

/**
 * Result of parsing a partial or final spoken utterance during an active [UniversalCoPilotSession]
 * or [com.example.budsai.features.copilot.DeepAgentDetailReader] session.
 */
data class ParsedOptionChoice(
    val action: CoPilotChoiceAction,
    val optionNumber: Int? = null, // 1-based (1..6)
    val targetAppHint: String = "",
    val extraPayload: String = "",
    val rawUtterance: String = "",
    val isPartialSafe: Boolean = true
) {
    val zeroBasedIndex: Int? get() = optionNumber?.minus(1)?.takeIf { it >= 0 }
}

/**
 * Ultra-fast (<1ms), offline bilingual (Hindi / Hinglish / English) choice & action parser
 * designed to run directly on `SpeechRecognizer.onPartialResults()` for <250ms interactive response.
 */
object OptionChoiceParser {

    private val ordinalPatterns: List<Pair<Int, List<String>>> = listOf(
        1 to listOf(
            "option 1", "option one", "number 1", "number one", "no 1", "no. 1",
            "pehla", "pahla", "pehli", "pahli", "first", "1st", "ek", "one", "1",
            "पहला", "पहली", "ऑप्शन 1", "ऑप्शन एक", "नंबर 1", "नंबर एक", "एक"
        ),
        2 to listOf(
            "option 2", "option two", "number 2", "number two", "no 2", "no. 2",
            "doosra", "dusra", "doosri", "dusri", "second", "2nd", "two", "2",
            "दूसरा", "दूसरी", "ऑप्शन 2", "ऑप्शन दो", "नंबर 2", "नंबर दो", "दो"
        ),
        3 to listOf(
            "option 3", "option three", "number 3", "number three", "no 3", "no. 3",
            "teesra", "tisra", "teesri", "tisri", "third", "3rd", "teen", "three", "3",
            "तीसरा", "तीसरी", "ऑप्शन 3", "ऑप्शन तीन", "नंबर 3", "नंबर तीन", "तीन"
        ),
        4 to listOf(
            "option 4", "option four", "number 4", "number four", "no 4", "no. 4",
            "chautha", "chauthi", "fourth", "4th", "char", "chaar", "four", "4",
            "चौथा", "चौथी", "ऑप्शन 4", "नंबर 4", "चार"
        ),
        5 to listOf(
            "option 5", "option five", "number 5", "number five", "no 5", "no. 5",
            "panchwa", "panchva", "paanchwa", "fifth", "5th", "paanch", "panch", "five", "5",
            "पांचवा", "ऑप्शन 5", "नंबर 5", "पांच"
        ),
        6 to listOf(
            "option 6", "option six", "number 6", "number six", "no 6", "no. 6",
            "chhatha", "chatha", "chhata", "sixth", "6th", "chhah", "chhe", "six", "6",
            "छठा", "ऑप्शन 6", "नंबर 6", "छह"
        )
    )

    private val cancelPhrases = setOf(
        "cancel", "band karo", "band kar", "band", "stop", "ruko", "close", "exit",
        "rehne do", "chhodo", "nahi chahiye", "कैंसल", "बंद करो", "रुको", "नहीं"
    )

    private val nextBatchPhrases = listOf(
        "next", "aur dikhao", "aur batao", "agla", "agle", "more", "more options",
        "aage dikhao", "show more", "अगला", "और दिखाओ", "नेक्स्ट"
    )

    private val prevBatchPhrases = listOf(
        "pichhla", "pichla", "previous", "prev", "peeche", "wapas", "back", "पिछला", "वापस"
    )

    private val knownTargetApps: List<Pair<String, String>> = listOf(
        "adobe acrobat" to "Adobe Acrobat",
        "acrobat" to "Adobe Acrobat",
        "adobe" to "Adobe Acrobat",
        "buds reader" to "BUDS AI PDF",
        "buds pdf" to "BUDS AI PDF",
        "buds ai" to "BUDS AI PDF",
        "google files" to "Google Files",
        "files by google" to "Google Files",
        "mx player" to "MX Player",
        "vlc" to "VLC",
        "newpipe" to "NewPipe",
        "youtube" to "YouTube",
        "chrome" to "Chrome",
        "whatsapp" to "WhatsApp",
        "wps" to "WPS Office",
        "drive" to "Google Drive"
    )

    /**
     * Parses a list of top speech recognition candidates (partial or final).
     * Returns null when the utterance is not an option choice or co-pilot control.
     */
    fun parseBest(
        candidates: List<String>,
        isPartial: Boolean = false
    ): ParsedOptionChoice? {
        for (raw in candidates.take(4)) {
            val parsed = parse(raw, isPartial = isPartial)
            if (parsed != null) return parsed
        }
        return null
    }

    fun parse(rawInput: String, isPartial: Boolean = false): ParsedOptionChoice? {
        val raw = rawInput.trim()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase()
            .replace(Regex("[.,!?]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // 1. Exact/clear cancel or stop
        if (lower in cancelPhrases || cancelPhrases.any { it.contains(" ") && lower.contains(it) }) {
            return ParsedOptionChoice(
                action = CoPilotChoiceAction.CANCEL,
                rawUtterance = raw
            )
        }

        // 2. WhatsApp follow-up share ("WhatsApp par Rahul ko bhejo", "send to Mom on WhatsApp")
        if (lower.contains("whatsapp") && (lower.contains("bhej") || lower.contains("send") || lower.contains("share"))) {
            val contact = extractWhatsAppRecipient(raw)
            return ParsedOptionChoice(
                action = CoPilotChoiceAction.WHATSAPP_SEND,
                extraPayload = contact,
                rawUtterance = raw,
                isPartialSafe = false
            )
        }

        // 3. Wallpaper target choices ("home screen", "lock screen", "dono / both")
        if (lower.contains("wallpaper") || lower.contains("wall paper")) {
            val subAction = when {
                lower.contains("both") || lower.contains("dono") -> CoPilotChoiceAction.WALLPAPER_BOTH
                lower.contains("lock") -> CoPilotChoiceAction.WALLPAPER_LOCK
                lower.contains("home") -> CoPilotChoiceAction.WALLPAPER_HOME
                else -> CoPilotChoiceAction.SET_WALLPAPER
            }
            return ParsedOptionChoice(action = subAction, rawUtterance = raw)
        }
        if (lower in setOf("home screen", "home", "hom screen")) {
            return ParsedOptionChoice(action = CoPilotChoiceAction.WALLPAPER_HOME, rawUtterance = raw)
        }
        if (lower in setOf("lock screen", "lock")) {
            return ParsedOptionChoice(action = CoPilotChoiceAction.WALLPAPER_LOCK, rawUtterance = raw)
        }
        if (lower in setOf("both", "dono", "both screens", "dono par")) {
            return ParsedOptionChoice(action = CoPilotChoiceAction.WALLPAPER_BOTH, rawUtterance = raw)
        }

        // 4. Detect option number (1..6)
        val number = extractOptionNumber(lower)

        // 5. Detect target app override ("1 Adobe mein kholo", "Option 2 BUDS Reader mein kholo")
        val targetApp = detectTargetAppInChoice(lower)

        // 6. Detect explicit action modifier
        val explicitAction = detectActionVerb(lower, hasNumber = number != null, hasTargetApp = targetApp.isNotEmpty())

        if (number != null) {
            val resolvedAction = when {
                targetApp.isNotEmpty() -> CoPilotChoiceAction.OPEN_IN_APP
                explicitAction != null -> explicitAction
                else -> CoPilotChoiceAction.SELECT_DEFAULT
            }
            // On partial results, wait briefly if user just said "1" or "option 1" followed by "adobe" still typing?
            // Actually, pure number choices ("option 2", "pehla", "2") should fire instantly on partials for <250ms UX!
            return ParsedOptionChoice(
                action = resolvedAction,
                optionNumber = number,
                targetAppHint = targetApp,
                rawUtterance = raw,
                isPartialSafe = true
            )
        }

        // 7. Standalone co-pilot navigation / control phrases (without a number)
        if (lower.contains("scroll down") || lower.contains("neeche scroll") || lower.contains("niche scroll") || lower == "neeche" || lower == "niche") {
            return ParsedOptionChoice(action = CoPilotChoiceAction.SCROLL_DOWN, rawUtterance = raw)
        }
        if (lower.contains("scroll up") || lower.contains("upar scroll") || lower == "upar") {
            return ParsedOptionChoice(action = CoPilotChoiceAction.SCROLL_UP, rawUtterance = raw)
        }
        if (nextBatchPhrases.any { lower == it || lower.startsWith("$it ") || lower.endsWith(" $it") }) {
            return ParsedOptionChoice(action = CoPilotChoiceAction.NEXT_BATCH, rawUtterance = raw)
        }
        if (prevBatchPhrases.any { lower == it || lower.startsWith("$it ") }) {
            return ParsedOptionChoice(
                action = if (lower == "back" || lower == "wapas" || lower == "peeche") CoPilotChoiceAction.BACK else CoPilotChoiceAction.PREVIOUS_BATCH,
                rawUtterance = raw
            )
        }
        if (lower.contains("options batao") || lower.contains("menu batao") || lower.contains("kya options") || lower == "options") {
            return ParsedOptionChoice(action = CoPilotChoiceAction.SHOW_OPTIONS, rawUtterance = raw)
        }
        if (lower.contains("pause") || lower == "ruk jao") {
            return ParsedOptionChoice(action = CoPilotChoiceAction.PAUSE, rawUtterance = raw)
        }
        if (lower.contains("resume") || lower.contains("continue") || lower.contains("aage padho") || lower.contains("padhna shuru")) {
            return ParsedOptionChoice(action = CoPilotChoiceAction.RESUME, rawUtterance = raw)
        }
        if (lower.contains("dobara padho") || lower.contains("phir se padho") || lower == "repeat") {
            return ParsedOptionChoice(action = CoPilotChoiceAction.REPEAT, rawUtterance = raw)
        }
        if (lower.contains("follow up") || lower.contains("follow-up") || lower.contains("sawal puchho") || lower.contains("aur puchho")) {
            return ParsedOptionChoice(action = CoPilotChoiceAction.FOLLOW_UP, rawUtterance = raw)
        }

        if (explicitAction != null) {
            return ParsedOptionChoice(
                action = explicitAction,
                targetAppHint = targetApp,
                rawUtterance = raw,
                isPartialSafe = !isPartial || explicitAction in setOf(
                    CoPilotChoiceAction.DOWNLOAD,
                    CoPilotChoiceAction.SHARE,
                    CoPilotChoiceAction.COPY,
                    CoPilotChoiceAction.SAVE_NOTE,
                    CoPilotChoiceAction.READ_DETAILS
                )
            )
        }

        return null
    }

    private fun extractOptionNumber(lower: String): Int? {
        // Explicit "option N" / "number N" check first so "option 2" never confuses "do" in "kar do"
        Regex("""(?:option|number|no\.?|ऑप्शन|नंबर)\s*([1-6])\b""").find(lower)?.let {
            return it.groupValues[1].toIntOrNull()
        }

        val tokens = lower.split(" ").filter { it.isNotBlank() }

        // Special guard for Hindi "do" ("kar do" / "bhej do" / "sunao do" is a verb auxiliary, NOT number 2!)
        if (lower == "do" || lower == "do number" || lower == "do option" || lower == "option do" || lower == "number do") {
            return 2
        }

        for ((num, keywords) in ordinalPatterns) {
            for (kw in keywords) {
                if (kw.contains(" ")) {
                    if (lower.contains(kw)) return num
                } else {
                    if (kw in tokens) return num
                }
            }
        }
        return null
    }

    private fun detectTargetAppInChoice(lower: String): String {
        val hasOpenContext = lower.contains("mein") || lower.contains("me ") || lower.contains("in ") ||
            lower.contains("khol") || lower.contains("open") || lower.contains("chalao") || lower.contains("play")
        if (!hasOpenContext) return ""
        for ((alias, canonical) in knownTargetApps) {
            if (lower.contains(alias)) return canonical
        }
        return ""
    }

    private fun detectActionVerb(
        lower: String,
        hasNumber: Boolean,
        hasTargetApp: Boolean
    ): CoPilotChoiceAction? {
        return when {
            lower.contains("download") || lower.contains("save image") || lower.contains("डाउनलोड") ->
                CoPilotChoiceAction.DOWNLOAD
            lower.contains("details") || lower.contains("detail") || lower.contains("poora padh") ||
                lower.contains("pura padh") || lower.contains("padho") || lower.contains("read") ||
                lower.contains("summary") || lower.contains("पढ़ो") ->
                CoPilotChoiceAction.READ_DETAILS
            lower.contains("note") && (lower.contains("save") || lower.contains("likh")) ->
                CoPilotChoiceAction.SAVE_NOTE
            lower.contains("copy") || lower.contains("कॉपी") ->
                CoPilotChoiceAction.COPY
            lower.contains("share") || lower.contains("शेयर") ->
                CoPilotChoiceAction.SHARE
            lower.contains("play") || lower.contains("chalao") || lower.contains("bajao") || lower.contains("चलाओ") ->
                CoPilotChoiceAction.PLAY
            hasTargetApp ->
                CoPilotChoiceAction.OPEN_IN_APP
            lower.contains("khol") || lower.contains("open") || lower.contains("click") || lower.contains("tap") || lower.contains("खोलो") ->
                CoPilotChoiceAction.OPEN
            hasNumber -> CoPilotChoiceAction.SELECT_DEFAULT
            else -> null
        }
    }

    private fun extractWhatsAppRecipient(raw: String): String {
        val patterns = listOf(
            Regex("""(?i)whatsapp\s+(?:par|pe|mein|me|on)?\s*([a-zA-Z\u0900-\u097F0-9 ]+?)\s+(?:ko|to)\b"""),
            Regex("""(?i)(?:send|share|bhej\w*)\s+(?:to\s+)?([a-zA-Z\u0900-\u097F0-9 ]+?)\s+(?:on|par|pe)\s+whatsapp""")
        )
        for (p in patterns) {
            p.find(raw)?.let { m ->
                val name = m.groupValues[1].trim()
                if (name.isNotBlank()) return name
            }
        }
        return ""
    }
}
