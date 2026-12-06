package com.example.budsai.core.command

import com.example.budsai.data.database.VoiceShortcutEntity

data class DirectShieldDecision(
    val accepted: Boolean,
    val reason: String,
    val shortcutMatch: ShortcutMatchResult? = null,
    val parsedCommand: ParsedCommand? = null,
    val isBargeInStop: Boolean = false
)

/**
 * Strict False-Trigger Shield & Instant Barge-In policy for Mode 2 (Wake-Word-Free Direct Command Mode).
 *
 * Rules:
 * 1. Instant Barge-In (`"Ruko"`, `"Stop"`, `"Cancel"`) is ALWAYS recognized immediately.
 * 2. Priority #0 Custom Shortcuts marked `allowInHandsFreeMode = true` match strictly (respecting
 *    the Isolated Utterance Guard for <=2-char triggers).
 * 3. Standard commands MUST achieve high-confidence grammar (`>= 0.82f`) and MUST NOT look like
 *    casual background conversation; otherwise they are ignored silently.
 */
object DirectCommandShield {

    const val MIN_DIRECT_CONFIDENCE = 0.82f

    private val bargeInStopPhrases = setOf(
        "ruko", "stop", "cancel", "stop listening", "band karo", "abort",
        "stop everything", "chup", "shant", "रुको", "बंद करो", "रद्द"
    )

    private val directAllowedInstantCategories = setOf(
        CommandCategory.MEDIA_NEXT,
        CommandCategory.MEDIA_PREVIOUS,
        CommandCategory.MEDIA_PAUSE,
        CommandCategory.MEDIA_PLAY,
        CommandCategory.VOLUME_UP,
        CommandCategory.VOLUME_DOWN,
        CommandCategory.VOLUME_MUTE,
        CommandCategory.VOLUME_SET,
        CommandCategory.TORCH_ON,
        CommandCategory.TORCH_OFF,
        CommandCategory.UI_BACK,
        CommandCategory.UI_HOME,
        CommandCategory.UI_SCROLL_DOWN,
        CommandCategory.UI_SCROLL_UP,
        CommandCategory.UI_SCREENSHOT,
        CommandCategory.UI_READ_SCREEN,
        CommandCategory.UI_CLICK,
        CommandCategory.UI_TYPE,
        CommandCategory.APP_OPEN,
        CommandCategory.APP_CLOSE,
        CommandCategory.WIFI_TOGGLE,
        CommandCategory.MOBILE_DATA_TOGGLE,
        CommandCategory.BLUETOOTH_TOGGLE,
        CommandCategory.DARK_MODE_TOGGLE,
        CommandCategory.DND_TOGGLE,
        CommandCategory.AUTO_ROTATE_TOGGLE,
        CommandCategory.BRIGHTNESS_SET,
        CommandCategory.YOUTUBE_SEARCH,
        CommandCategory.LOCAL_FILE_OPEN,
        CommandCategory.PDF_OPEN,
        CommandCategory.TELL_TIME,
        CommandCategory.TELL_DATE,
        CommandCategory.BATTERY_STATUS,
        CommandCategory.BLUETOOTH_STATUS,
        CommandCategory.STOP_LISTENING
    )

    private val casualConversationIndicators = setOf(
        "hello", "hey", "bro", "bhai", "yaar", "actually", "basically", "listen",
        "kal", "aaj", "subah", "sham", "khana", "dinner", "lunch", "meeting",
        "how are you", "kaise ho", "kya kar rahe ho", "theek hoon", "good morning",
        "good night", "thanks", "thank you", "ok bye", "see you"
    )

    fun isInstantBargeInStop(candidates: List<String>): Boolean {
        for (raw in candidates.take(4)) {
            val clean = CustomVoiceShortcutEngine.normalizeTrigger(raw)
            if (clean in bargeInStopPhrases) return true
        }
        return false
    }

    /**
     * Evaluates whether a speech snippet captured in Mode 2 (Wake-Word-Free Direct Command Mode)
     * should execute or be silently ignored as casual background speech.
     */
    fun evaluateDirectUtterance(
        candidates: List<String>,
        confidenceScores: FloatArray?,
        shortcuts: List<VoiceShortcutEntity>,
        commandEngine: NaturalLanguageCommandEngine,
        isPartialResult: Boolean = false
    ): DirectShieldDecision {
        if (candidates.isEmpty()) {
            return DirectShieldDecision(false, "Empty utterance ignored.")
        }

        // 1. Instant Barge-In Stop always wins
        if (isInstantBargeInStop(candidates)) {
            return DirectShieldDecision(
                accepted = true,
                reason = "Instant barge-in stop detected.",
                isBargeInStop = true
            )
        }

        // 2. Priority #0 Custom Shortcut check (hands-free safe + isolated utterance guard)
        val shortcutMatch = CustomVoiceShortcutEngine.matchPriorityZero(
            candidates = candidates,
            shortcuts = shortcuts,
            isPartialResult = isPartialResult,
            isHandsFreeMode = true
        )
        if (shortcutMatch != null && shortcutMatch.confidence >= MIN_DIRECT_CONFIDENCE) {
            return DirectShieldDecision(
                accepted = true,
                reason = "Matched hands-free custom shortcut '${shortcutMatch.shortcut.triggerPhrase}'.",
                shortcutMatch = shortcutMatch
            )
        }

        // 3. On partial results, allow ONLY unambiguous instant commands (<300ms fast path)
        if (isPartialResult) {
            val instantPartial = detectDirectPartialCommand(candidates)
            if (instantPartial != null) {
                return DirectShieldDecision(
                    accepted = true,
                    reason = "High-confidence direct partial command.",
                    parsedCommand = instantPartial
                )
            }
            return DirectShieldDecision(false, "Waiting for final high-confidence utterance.")
        }

        // 4. Reject casual conversation quickly
        val primaryNorm = CustomVoiceShortcutEngine.normalizeTrigger(candidates.first())
        val words = primaryNorm.split(" ").filter { it.isNotBlank() }
        if (words.size >= 7 && casualConversationIndicators.any { primaryNorm.contains(it) }) {
            return DirectShieldDecision(false, "Ignored casual conversation silently.")
        }
        if (primaryNorm in casualConversationIndicators) {
            return DirectShieldDecision(false, "Ignored casual greeting/speech silently.")
        }

        // 5. Parse with NaturalLanguageCommandEngine and enforce strict >= 0.82 confidence
        val parsed = commandEngine.parseBestCandidate(
            candidates = candidates,
            confidenceScores = confidenceScores
        )
        if (parsed.category == CommandCategory.UNKNOWN_COMMAND ||
            parsed.category == CommandCategory.WAKE_ASSISTANT
        ) {
            return DirectShieldDecision(false, "Not a recognized OS command — ignored silently.")
        }

        if (parsed.category !in directAllowedInstantCategories) {
            return DirectShieldDecision(false, "Category ${parsed.category} blocked in hands-free direct mode.")
        }

        if (parsed.confidence < MIN_DIRECT_CONFIDENCE) {
            return DirectShieldDecision(
                accepted = false,
                reason = "Confidence ${parsed.confidence} below $MIN_DIRECT_CONFIDENCE threshold — ignored silently."
            )
        }

        return DirectShieldDecision(
            accepted = true,
            reason = "Accepted direct command ${parsed.category} (${(parsed.confidence * 100).toInt()}%).",
            parsedCommand = parsed
        )
    }

    /**
     * <300ms partial-result detector for Wake-Word-Free Direct Mode covering instant media & OS controls.
     */
    fun detectDirectPartialCommand(partialCandidates: List<String>): ParsedCommand? {
        CompoundCommandPlanner.detectInstantPartialCommand(partialCandidates)?.let { return it }
        for (raw in partialCandidates.take(3)) {
            val clean = CustomVoiceShortcutEngine.normalizeTrigger(raw)
            val category = when (clean) {
                "next song", "agla song", "agla gaana", "gaana badlo", "next track" -> CommandCategory.MEDIA_NEXT
                "previous song", "pichla song", "pichla gaana", "previous track" -> CommandCategory.MEDIA_PREVIOUS
                "pause", "pause music", "gaana roko", "pause song" -> CommandCategory.MEDIA_PAUSE
                "play music", "resume music", "gaana chalao" -> CommandCategory.MEDIA_PLAY
                "volume up", "awaz badhao", "volume badhao" -> CommandCategory.VOLUME_UP
                "volume down", "awaz kam karo", "volume kam karo" -> CommandCategory.VOLUME_DOWN
                else -> null
            }
            if (category != null) {
                return ParsedCommand(category = category, rawText = raw, confidence = 0.94f)
            }
        }
        return null
    }

    /**
     * Pocket & Low-Battery Guard for Mode 2 Direct Hands-Free Mic.
     * Returns true if mic VAD MUST stay 100% OFF to save battery / avoid pocket triggers.
     */
    fun shouldSuppressHandsFreeMic(
        pocketGuardEnabled: Boolean,
        isProximityNear: Boolean,
        isBluetoothEarbudsConnected: Boolean,
        lowBatteryGuardEnabled: Boolean,
        batteryPercent: Int,
        isCharging: Boolean
    ): Pair<Boolean, String?> {
        if (pocketGuardEnabled && isProximityNear && !isBluetoothEarbudsConnected) {
            return true to "Pocket Guard active — mic 100% OFF while phone is covered/in pocket."
        }
        if (lowBatteryGuardEnabled && !isCharging && batteryPercent in 1..15) {
            return true to "Low Battery Guard ($batteryPercent%) — hands-free mic auto-disabled to save power."
        }
        return false to null
    }
}
