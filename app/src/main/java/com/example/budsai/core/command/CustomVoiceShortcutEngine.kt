package com.example.budsai.core.command

import com.example.budsai.data.database.VoiceShortcutEntity
import org.json.JSONArray
import org.json.JSONObject

enum class ShortcutTargetType(val label: String) {
    APP_LAUNCH("Launch App"),
    APP_SEARCH("App + Search"),
    APP_FORCE_STOP("Force Stop App"),
    LOCAL_FILE("Local File / PDF"),
    SYSTEM_SETTING("System Setting / Toggle"),
    MACRO("Recorded Macro"),
    ROUTINE("Smart Routine"),
    CONTACT_CALL("Call Contact"),
    CONTACT_SMS("SMS Contact"),
    YOUTUBE_PLAY("YouTube / NewPipe Song");

    companion object {
        fun fromString(raw: String): ShortcutTargetType =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: APP_LAUNCH
    }
}

data class ShortcutMatchResult(
    val shortcut: VoiceShortcutEntity,
    val matchedToken: String,
    val confidence: Float,
    val viaLearnedAlias: Boolean = false
)

data class ShortcutConflict(
    val triggerA: String,
    val triggerB: String,
    val sharedForm: String,
    val reason: String
)

/**
 * Priority #0 Offline Custom Voice Shortcut Engine.
 *
 * Supports:
 * - Single letters (`A`–`Z`) & digits (`0`–`9`) with full English + Hindi phonetic expansion.
 * - Single words (`"Bio"`, `"Net"`) & multi-word custom phrases.
 * - "Speak to Teach" learned pronunciation aliases (`learnedAliasesCsv`).
 * - **Isolated Utterance Guard (<= 2 chars)**: Single-letter/digit shortcuts NEVER fire mid-sentence
 *   or via streaming partial results (saying `"Weather"` never fires `"W"`); they match ONLY when
 *   spoken as an isolated utterance or `"<letter> kholo"` / `"<letter> open"` / `"<letter> chalao"`.
 * - Conflict warnings & offline JSON Backup/Restore.
 */
object CustomVoiceShortcutEngine {

    /**
     * Full A–Z and 0–9 English + Hindi phonetic expansion table so short spoken letters and digits
     * match Android SpeechRecognizer outputs reliably across en-IN, hi-IN, and en-US locales.
     */
    val PHONETIC_EXPANSIONS: Map<String, Set<String>> = mapOf(
        "a" to setOf("a", "ay", "ae", "eh", "ey", "ए", "ऐ"),
        "b" to setOf("b", "be", "bee", "bi", "बी"),
        "c" to setOf("c", "see", "sea", "si", "cee", "सी"),
        "d" to setOf("d", "de", "dee", "di", "डी"),
        "e" to setOf("e", "ee", "ea", "ई"),
        "f" to setOf("f", "ef", "eff", "एफ"),
        "g" to setOf("g", "ge", "gee", "ji", "jee", "जी"),
        "h" to setOf("h", "aitch", "ach", "etch", "ech", "एच"),
        "i" to setOf("i", "eye", "aye", "ai", "आई"),
        "j" to setOf("j", "jay", "je", "jey", "जे"),
        "k" to setOf("k", "kay", "ke", "kye", "के"),
        "l" to setOf("l", "el", "ell", "एल"),
        "m" to setOf("m", "em", "emm", "एम"),
        "n" to setOf("n", "en", "enn", "एन"),
        "o" to setOf("o", "oh", "owe", "ओ"),
        "p" to setOf("p", "pe", "pee", "pi", "पी"),
        "q" to setOf("q", "cue", "queue", "kyu", "qyu", "क्यू"),
        "r" to setOf("r", "ar", "are", "aar", "आर"),
        "s" to setOf("s", "es", "ess", "एस"),
        "t" to setOf("t", "te", "tee", "ti", "tea", "टी"),
        "u" to setOf("u", "you", "yu", "yoo", "यू"),
        "v" to setOf("v", "ve", "vee", "vi", "we", "वी"),
        "w" to setOf("w", "double u", "double you", "dablu", "dublu", "डब्ल्यू", "डबल्यू"),
        "x" to setOf("x", "ex", "eks", "एक्स"),
        "y" to setOf("y", "why", "wai", "wy", "वाई", "वाय"),
        "z" to setOf("z", "zed", "zee", "zi", "zay", "जेड", "ज़ी", "ज़ेड"),
        "0" to setOf("0", "zero", "shunya", "जीरो", "शून्य"),
        "1" to setOf("1", "one", "ek", "वन", "एक"),
        "2" to setOf("2", "two", "to", "too", "do", "टू", "दो"),
        "3" to setOf("3", "three", "teen", "थ्री", "तीन"),
        "4" to setOf("4", "four", "for", "char", "फोर", "चार"),
        "5" to setOf("5", "five", "paanch", "panch", "फाइव", "पांच"),
        "6" to setOf("6", "six", "chhe", "che", "सिक्स", "छह"),
        "7" to setOf("7", "seven", "saat", "sat", "सेवन", "सात"),
        "8" to setOf("8", "eight", "ate", "aath", "एट", "आठ"),
        "9" to setOf("9", "nine", "nau", "no", "नाइन", "नौ")
    )

    private val shortTriggerSuffixVerbs = setOf(
        "kholo", "khol", "khol do", "open", "open karo", "chalao", "chala do", "play", "run", "start", "on", "karo",
        "खोलो", "चलाओ"
    )

    private val shortTriggerPrefixVerbs = setOf(
        "open", "run", "play", "start", "launch", "kholo"
    )

    private val reservedSystemCommands = setOf(
        "stop", "ruko", "cancel", "haan", "yes", "nahi", "no", "next", "back", "home",
        "pause", "play", "mute", "volume up", "volume down", "next song", "previous song"
    )

    fun normalizeTrigger(raw: String): String = raw
        .trim()
        .lowercase()
        .replace(Regex("[?!.,\"'`]+"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun isShortProtectedTrigger(trigger: String): Boolean = normalizeTrigger(trigger).length <= 2

    fun parseLearnedAliases(csv: String): List<String> = csv
        .split(",")
        .map { normalizeTrigger(it) }
        .filter { it.isNotEmpty() }
        .distinct()

    fun expandTriggerForms(shortcut: VoiceShortcutEntity): Set<String> {
        val norm = normalizeTrigger(shortcut.triggerPhrase)
        if (norm.isEmpty()) return emptySet()
        val forms = LinkedHashSet<String>()
        forms += norm
        PHONETIC_EXPANSIONS[norm]?.let { forms.addAll(it) }
        forms.addAll(parseLearnedAliases(shortcut.learnedAliasesCsv))
        return forms
    }

    /**
     * Evaluates Priority #0 custom shortcuts across up to 5 SpeechRecognizer candidates.
     *
     * @param isPartialResult When true, ALL short (`<= 2` char) triggers are strictly blocked
     *                        so partial recognition (e.g., `"W..."` while saying `"Weather"`) never misfires.
     * @param isHandsFreeMode When true, only shortcuts with `allowInHandsFreeMode == true` are eligible.
     */
    fun matchPriorityZero(
        candidates: List<String>,
        shortcuts: List<VoiceShortcutEntity>,
        isPartialResult: Boolean = false,
        isHandsFreeMode: Boolean = false
    ): ShortcutMatchResult? {
        if (candidates.isEmpty() || shortcuts.isEmpty()) return null

        val eligibleShortcuts = if (isHandsFreeMode) {
            shortcuts.filter { it.allowInHandsFreeMode }
        } else {
            shortcuts
        }
        if (eligibleShortcuts.isEmpty()) return null

        val cleanedCandidates = candidates
            .take(5)
            .map { normalizeTrigger(it) }
            .filter { it.isNotEmpty() }
            .distinct()

        for ((candidateIndex, candidate) in cleanedCandidates.withIndex()) {
            val rankPenalty = candidateIndex * 0.02f

            // Pass 1: Exact / Phonetic / Learned Alias match (respecting Isolated Utterance Guard)
            for (shortcut in eligibleShortcuts) {
                val shortProtected = isShortProtectedTrigger(shortcut.triggerPhrase)
                if (shortProtected && isPartialResult) continue

                val learnedAliases = parseLearnedAliases(shortcut.learnedAliasesCsv).toSet()
                val forms = expandTriggerForms(shortcut)

                for (form in forms) {
                    if (matchesCandidateWithGuard(candidate, form, shortProtected)) {
                        return ShortcutMatchResult(
                            shortcut = shortcut,
                            matchedToken = candidate,
                            confidence = (0.99f - rankPenalty).coerceIn(0.85f, 1.0f),
                            viaLearnedAlias = form in learnedAliases
                        )
                    }
                }
            }

            // Pass 2: Bounded fuzzy match for longer (>= 4 char) word/phrase shortcuts ONLY
            if (!isPartialResult) {
                var bestFuzzy: ShortcutMatchResult? = null
                for (shortcut in eligibleShortcuts) {
                    val normTrigger = normalizeTrigger(shortcut.triggerPhrase)
                    if (normTrigger.length < 4) continue
                    val forms = expandTriggerForms(shortcut).filter { it.length >= 4 }
                    for (form in forms) {
                        val sim = FuzzyPhoneticMatcher.similarity(candidate, form)
                        val minThreshold = if (isHandsFreeMode) 0.90f else 0.84f
                        if (sim >= minThreshold) {
                            val score = (sim - rankPenalty).coerceIn(0.75f, 0.98f)
                            if (bestFuzzy == null || score > bestFuzzy.confidence) {
                                bestFuzzy = ShortcutMatchResult(
                                    shortcut = shortcut,
                                    matchedToken = candidate,
                                    confidence = score
                                )
                            }
                        }
                    }
                }
                if (bestFuzzy != null) return bestFuzzy
            }
        }

        return null
    }

    /**
     * Enforces the Isolated Utterance Guard:
     * - For short (`<= 2` char) triggers: matches ONLY if the entire candidate equals [form]
     *   OR matches `"<form> <actionVerb>"` (e.g., `"w kholo"`, `"double u open"`, `"z chalao"`)
     *   OR `"<actionVerb> <form>"` (e.g., `"open w"`). NEVER matches mid-sentence!
     * - For word/phrase triggers (> 2 chars): exact equality or `"<form> <actionVerb>"` / `"<actionVerb> <form>"`.
     */
    private fun matchesCandidateWithGuard(
        candidate: String,
        form: String,
        isShortProtected: Boolean
    ): Boolean {
        if (candidate == form) return true

        // Allow "<form> kholo" / "<form> open" / "open <form>"
        for (verb in shortTriggerSuffixVerbs) {
            if (candidate == "$form $verb") return true
        }
        for (verb in shortTriggerPrefixVerbs) {
            if (candidate == "$verb $form") return true
        }

        if (isShortProtected) {
            return false
        }

        // For multi-word custom phrases (>= 2 words), allow exact phrase match with leading "hey gamma" stripped
        val strippedWake = candidate.replace(Regex("^(hey|hi|he)\\s+gamm?a\\s+"), "").trim()
        return strippedWake == form
    }

    /**
     * Merges newly captured `SpeechRecognizer` candidates from "Speak to Teach" into the
     * shortcut's comma-separated `learnedAliasesCsv` without duplicates.
     */
    fun mergeLearnedAliases(existingCsv: String, spokenCandidates: List<String>, maxAliases: Int = 10): String {
        val merged = LinkedHashSet<String>()
        merged.addAll(parseLearnedAliases(existingCsv))
        spokenCandidates
            .map { normalizeTrigger(it) }
            .filter { it.isNotEmpty() && it.length <= 28 }
            .forEach { merged += it }
        return merged.take(maxAliases).joinToString(",")
    }

    /**
     * Detects trigger collisions against existing shortcuts (including phonetic expansions)
     * and reserved system commands so users see clear warnings inside the Shortcut Builder.
     */
    fun detectConflicts(
        candidateTrigger: String,
        learnedAliasesCsv: String = "",
        existingShortcuts: List<VoiceShortcutEntity>,
        ignoreShortcutId: Long = -1L
    ): List<ShortcutConflict> {
        val norm = normalizeTrigger(candidateTrigger)
        if (norm.isEmpty()) return emptyList()

        val tempEntity = VoiceShortcutEntity(
            id = ignoreShortcutId,
            triggerPhrase = candidateTrigger,
            normalizedTrigger = norm,
            learnedAliasesCsv = learnedAliasesCsv,
            targetType = ShortcutTargetType.APP_LAUNCH.name,
            targetValue = "",
            targetLabel = ""
        )
        val newForms = expandTriggerForms(tempEntity)
        val conflicts = mutableListOf<ShortcutConflict>()

        for (form in newForms) {
            if (form in reservedSystemCommands) {
                conflicts += ShortcutConflict(
                    triggerA = candidateTrigger,
                    triggerB = form,
                    sharedForm = form,
                    reason = "\"$form\" overlaps with a built-in system command (shortcut will take Priority #0)."
                )
            }
        }

        for (other in existingShortcuts) {
            if (other.id == ignoreShortcutId) continue
            val otherForms = expandTriggerForms(other)
            val overlap = newForms.intersect(otherForms).firstOrNull()
            if (overlap != null) {
                conflicts += ShortcutConflict(
                    triggerA = candidateTrigger,
                    triggerB = other.triggerPhrase,
                    sharedForm = overlap,
                    reason = "Conflicts with existing shortcut \"${other.triggerPhrase}\" (${other.targetLabel}) via \"$overlap\"."
                )
            }
        }
        return conflicts
    }

    fun exportShortcutsToJson(shortcuts: List<VoiceShortcutEntity>): String {
        val arr = JSONArray()
        for (s in shortcuts) {
            val obj = JSONObject().apply {
                put("triggerPhrase", s.triggerPhrase)
                put("learnedAliasesCsv", s.learnedAliasesCsv)
                put("targetType", s.targetType)
                put("targetValue", s.targetValue)
                put("targetLabel", s.targetLabel)
                put("extraPayload", s.extraPayload)
                put("requireConfirmation", s.requireConfirmation)
                put("allowInHandsFreeMode", s.allowInHandsFreeMode)
            }
            arr.put(obj)
        }
        return JSONObject().apply {
            put("version", 1)
            put("app", "BUDS_AI_OMNI_AGENT")
            put("shortcuts", arr)
        }.toString(2)
    }

    fun importShortcutsFromJson(json: String): List<VoiceShortcutEntity> {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching {
            val root = JSONObject(trimmed)
            val arr = root.optJSONArray("shortcuts") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val trigger = obj.optString("triggerPhrase").trim()
                    val targetValue = obj.optString("targetValue").trim()
                    if (trigger.isEmpty() || targetValue.isEmpty()) continue
                    add(
                        VoiceShortcutEntity(
                            triggerPhrase = trigger,
                            normalizedTrigger = normalizeTrigger(trigger),
                            learnedAliasesCsv = obj.optString("learnedAliasesCsv"),
                            targetType = ShortcutTargetType.fromString(obj.optString("targetType")).name,
                            targetValue = targetValue,
                            targetLabel = obj.optString("targetLabel").ifBlank { targetValue },
                            extraPayload = obj.optString("extraPayload"),
                            requireConfirmation = obj.optBoolean("requireConfirmation", false),
                            allowInHandsFreeMode = obj.optBoolean("allowInHandsFreeMode", true)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
