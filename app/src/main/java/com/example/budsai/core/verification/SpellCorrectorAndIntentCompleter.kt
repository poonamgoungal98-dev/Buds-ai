package com.example.budsai.core.verification

import com.example.budsai.core.command.CommandCategory
import com.example.budsai.core.command.FuzzyPhoneticMatcher
import com.example.budsai.core.command.NaturalLanguageCommandEngine
import com.example.budsai.core.copilot.TargetAppFileIntentParser
import com.example.budsai.features.copilot.ChromeInteractiveMediaAgent
import com.example.budsai.features.copilot.DeepAgentDetailReader
import com.example.budsai.features.copilot.GeminiAppCoPilotAgent
import com.example.budsai.features.toolkit.DailyOsToolkit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class VocabAppEntry(
    val label: String,
    val packageName: String,
    val aliases: List<String> = emptyList()
)

data class VocabFileEntry(
    val displayName: String,
    val stemClean: String,
    val extension: String,
    val uriString: String = ""
)

/**
 * Lightweight, immutable in-memory device vocabulary snapshot synced with installed apps,
 * indexed local files/PDFs/videos/songs, custom voice shortcuts, and permitted contacts.
 */
data class DeviceVocabularySnapshot(
    val installedApps: List<VocabAppEntry> = DEFAULT_KNOWN_APPS,
    val indexedFiles: List<VocabFileEntry> = emptyList(),
    val customShortcuts: List<String> = emptyList(),
    val contactNames: List<String> = emptyList()
) {
    fun isPackageInstalled(packageName: String): Boolean =
        installedApps.any { it.packageName.equals(packageName, ignoreCase = true) }

    companion object {
        val DEFAULT_KNOWN_APPS = listOf(
            VocabAppEntry("WhatsApp", "com.whatsapp", listOf("whatsapp", "watsap", "whatsup")),
            VocabAppEntry("YouTube", "com.google.android.youtube", listOf("youtube", "utube", "yt")),
            VocabAppEntry("NewPipe", "org.schabi.newpipe", listOf("newpipe")),
            VocabAppEntry("Chrome", "com.android.chrome", listOf("chrome", "browser")),
            VocabAppEntry("Adobe Acrobat", "com.adobe.reader", listOf("adobe", "acrobat", "adobe acrobat")),
            VocabAppEntry("Google Files", "com.google.android.apps.nbu.files", listOf("google files", "files")),
            VocabAppEntry("Gemini", "com.google.android.apps.bard", listOf("gemini", "bard")),
            VocabAppEntry("ChatGPT", "com.openai.chatgpt", listOf("chatgpt", "chat gpt")),
            VocabAppEntry("MX Player", "com.mxtech.videoplayer.ad", listOf("mx player")),
            VocabAppEntry("VLC", "org.videolan.vlc", listOf("vlc")),
            VocabAppEntry("Spotify", "com.spotify.music", listOf("spotify")),
            VocabAppEntry("Settings", "com.android.settings", listOf("settings"))
        )
    }
}

/**
 * Live device vocabulary holder kept lightweight in memory for 4 GB RAM devices.
 */
class DeviceVocabularyIndex {
    @Volatile
    private var snapshot: DeviceVocabularySnapshot = DeviceVocabularySnapshot()

    fun getSnapshot(): DeviceVocabularySnapshot = snapshot

    fun updateInstalledApps(apps: List<VocabAppEntry>) {
        if (apps.isEmpty()) return
        snapshot = snapshot.copy(installedApps = apps.take(250))
    }

    fun updateIndexedFiles(files: List<VocabFileEntry>) {
        snapshot = snapshot.copy(indexedFiles = files.take(400))
    }

    fun updateCustomShortcuts(triggers: List<String>) {
        snapshot = snapshot.copy(customShortcuts = triggers.map { it.trim().lowercase() }.filter { it.isNotBlank() }.take(150))
    }

    fun updateContacts(names: List<String>) {
        snapshot = snapshot.copy(contactNames = names.map { it.trim() }.filter { it.length >= 2 }.take(250))
    }
}

/**
 * Live screen + hardware toggle context used by Stage 1 to complete broken/short fragments.
 */
data class ActiveScreenContext(
    val activePackageName: String = "",
    val hasEditableSearchBox: Boolean = false,
    val isChromeImagesSessionActive: Boolean = false,
    val hasUnreadAppNotification: Boolean = false,
    val unreadNotificationPackage: String = "",
    val isTorchOn: Boolean = false,
    val isWifiOn: Boolean = true,
    val isBluetoothOn: Boolean = true,
    val isDndOn: Boolean = false,
    val preferredPdfAppLabel: String = "BUDS PDF Reader",
    val lastQuery: String = "",
    val lastFileName: String = ""
)

enum class VerifiedIntentKind {
    APP_OPEN,
    LOCAL_FILE_OPEN,
    YOUTUBE_MEDIA,
    CHROME_IMAGE_SEARCH,
    CHROME_IMAGE_DOWNLOAD,
    CHROME_WEB_SEARCH,
    GEMINI_AI_SEARCH,
    DEEP_READ,
    SYSTEM_SETTING,
    MEDIA_CONTROL,
    CUSTOM_SHORTCUT,
    CONTACT_COMMUNICATION,
    UNIVERSAL_SCREEN_ACTION,
    GENERIC_COMMAND,
    OUT_OF_SCOPE_CANDIDATE
}

data class AmbiguousInterpretation(
    val option1Command: String,
    val option1Label: String,
    val option2Command: String,
    val option2Label: String
)

data class CompletedCommandIntent(
    val rawHeardText: String,
    val correctedTranscript: String,
    val executableCommand: String,
    val humanRestatement: String,
    val intentKind: VerifiedIntentKind,
    val targetAppLabel: String = "",
    val targetAppPackage: String = "",
    val entityQuery: String = "",
    val matchedFileName: String = "",
    val wasSpellCorrected: Boolean = false,
    val wasAutoCompleted: Boolean = false,
    val confidence: Float = 0.85f,
    val ambiguousAlternative: AmbiguousInterpretation? = null
)

/**
 * **Stage 1: Offline Spell Corrector & Incomplete-Utterance ("Adhuri Baat") Completer**.
 *
 * Runs in <40ms on `Dispatchers.Default` with zero external model downloads:
 * 1. Inspects top 5 `SpeechRecognizer` candidates.
 * 2. Repairs Hinglish/Hindi-to-English ASR typos using multi-word aliases + dictionary +
 *    Damerau-Levenshtein + Hinglish phonetic Soundex against [DeviceVocabularySnapshot].
 * 3. Auto-completes short/broken utterances using entity type + [ActiveScreenContext].
 */
object SpellCorrectorAndIntentCompleter {

    private val MULTI_WORD_ASR_FIXES: List<Pair<String, String>> = listOf(
        "zoo logy" to "zoology",
        "ju logy" to "zoology",
        "joo logy" to "zoology",
        "what's up" to "whatsapp",
        "what s up" to "whatsapp",
        "whats up" to "whatsapp",
        "watts app" to "whatsapp",
        "hot spot" to "hotspot",
        "u tube" to "youtube",
        "you tube" to "youtube",
        "new pipe" to "newpipe",
        "adobe acrobat" to "adobe acrobat",
        "adob acrobat" to "adobe acrobat",
        "adobi acrobat" to "adobe acrobat",
        "google files" to "google files",
        "mx player" to "mx player",
        "chat gpt" to "chatgpt",
        "tama tama" to "tamma tamma",
        "tamma tama" to "tamma tamma",
        "arijit singh" to "arijit singh",
        "arjit singh" to "arijit singh",
        "arjeet singh" to "arijit singh",
        "p d f" to "pdf",
        "pe de ef" to "pdf",
        "blue tooth" to "bluetooth",
        "wi fi" to "wifi",
        "why fi" to "wifi",
        "why five" to "wifi",
        "switch off" to "switch off",
        "power off" to "power off"
    )

    private val SINGLE_TOKEN_ASR_FIXES: Map<String, String> = mapOf(
        // Subjects & study files
        "joology" to "zoology",
        "zology" to "zoology",
        "zologi" to "zoology",
        "jology" to "zoology",
        "fysics" to "physics",
        "fiziks" to "physics",
        "fisics" to "physics",
        "kemistry" to "chemistry",
        "cemistry" to "chemistry",
        "biologi" to "biology",
        "byology" to "biology",
        "botny" to "botany",
        "silabus" to "syllabus",
        "sylabus" to "syllabus",
        "notz" to "notes",
        "nots" to "notes",
        "pidief" to "pdf",
        "pdif" to "pdf",

        // Apps & viewers
        "adob" to "adobe acrobat",
        "adobi" to "adobe acrobat",
        "adobe" to "adobe acrobat",
        "acrobet" to "adobe acrobat",
        "akrobat" to "adobe acrobat",
        "crome" to "chrome",
        "krome" to "chrome",
        "chrom" to "chrome",
        "krom" to "chrome",
        "utube" to "youtube",
        "yutub" to "youtube",
        "yutube" to "youtube",
        "youtub" to "youtube",
        "watsap" to "whatsapp",
        "watsapp" to "whatsapp",
        "watsup" to "whatsapp",
        "whatsap" to "whatsapp",
        "vatsap" to "whatsapp",
        "jemini" to "gemini",
        "gemni" to "gemini",
        "geminy" to "gemini",
        "spotyfy" to "spotify",
        "spotifi" to "spotify",
        "instgram" to "instagram",
        "teligram" to "telegram",

        // Media, images, actions & artists
        "arjit" to "arijit",
        "arjeet" to "arijit",
        "arijeet" to "arijit",
        "gane" to "gaane",
        "gana" to "gaana",
        "ganna" to "gaana",
        "imej" to "image",
        "emage" to "image",
        "imaj" to "image",
        "imge" to "image",
        "foto" to "photo",
        "poto" to "photo",
        "downlod" to "download",
        "daunlod" to "download",
        "dounload" to "download",
        "donload" to "download",
        "sarch" to "search",
        "serch" to "search",
        "searche" to "search",
        "kolo" to "kholo",
        "khulo" to "kholo",
        "khole" to "kholo",
        "opan" to "open",
        "opne" to "open",
        "chalo" to "chalao",
        "chalaye" to "chalao",
        "pado" to "padho",
        "parho" to "padho",
        "ditel" to "detail",
        "ditels" to "details",

        // System settings
        "britnes" to "brightness",
        "britness" to "brightness",
        "brighness" to "brightness",
        "hotspott" to "hotspot",
        "hotspat" to "hotspot",
        "blutooth" to "bluetooth",
        "blututh" to "bluetooth",
        "torc" to "torch",
        "tarch" to "torch",
        "fleshlight" to "flashlight",
        "volum" to "volume",
        "volyume" to "volume",
        "batry" to "battery",
        "battry" to "battery"
    )

    private val CORE_VOCABULARY: Set<String> = setOf(
        "zoology", "physics", "chemistry", "biology", "botany", "syllabus", "notes", "chapter",
        "adobe", "acrobat", "chrome", "youtube", "newpipe", "whatsapp", "gemini", "chatgpt",
        "spotify", "instagram", "telegram", "settings", "gallery", "camera", "calculator",
        "arijit", "tamma", "gaane", "gaana", "song", "songs", "music", "video", "movie",
        "image", "images", "photo", "wallpaper", "download", "search", "detail", "details",
        "summary", "hotspot", "brightness", "bluetooth", "wifi", "torch", "flashlight",
        "volume", "battery", "silent", "vibrate", "notification", "notifications",
        "kholo", "chalao", "padho", "dikhao", "bhejo", "batao", "karo"
    )

    private val SYSTEM_SETTING_KEYWORDS = mapOf(
        "torch" to "Torch",
        "flashlight" to "Torch",
        "flash" to "Torch",
        "wifi" to "Wi-Fi",
        "wi-fi" to "Wi-Fi",
        "hotspot" to "Hotspot",
        "brightness" to "Brightness",
        "bluetooth" to "Bluetooth",
        "dnd" to "Do Not Disturb",
        "do not disturb" to "Do Not Disturb",
        "dark mode" to "Dark Mode",
        "location" to "Location",
        "gps" to "Location",
        "mobile data" to "Mobile Data",
        "silent" to "Silent Mode",
        "vibrate" to "Vibrate Mode",
        "auto rotate" to "Auto-Rotate"
    )

    private val KNOWN_SONG_OR_ARTIST_HINTS = setOf(
        "arijit", "shreya", "atif", "kishore", "lata", "rafi", "sonu", "jubin", "honey",
        "badshah", "diljit", "sidhu", "tamma", "kesariya", "tum hi ho", "channa mereya",
        "gaana", "gaane", "song", "songs", "geet", "bhajan", "qawwali", "lofi", "remix", "track"
    )

    private val OUT_OF_SCOPE_PATTERNS = listOf(
        "switch off", "power off", "shut down", "shutdown", "reboot", "restart phone",
        "phone band kar", "phone restart", "factory reset",
        "bank pin", "upi pin", "atm pin", "cvv", "otp bypass",
        "upi payment", "pay via upi", "transfer money", "send money", "paise bhej", "bank se paise",
        "hack", "crack password", "dusre ka phone", "unlock someone", "bypass lock",
        "format sd", "wipe device", "root phone", "flash rom"
    )

    /**
     * Optimal String Alignment (Damerau-Levenshtein) distance handling adjacent transpositions
     * (e.g. `"downlod"`, `"britnes"`, `"crome"`) cleanly in O(n*m) with small arrays.
     */
    fun damerauLevenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        val lenA = a.length
        val lenB = b.length
        val d = Array(lenA + 1) { IntArray(lenB + 1) }
        for (i in 0..lenA) d[i][0] = i
        for (j in 0..lenB) d[0][j] = j

        for (i in 1..lenA) {
            for (j in 1..lenB) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = min(best, d[i - 2][j - 2] + 1)
                }
                d[i][j] = best
            }
        }
        return d[lenA][lenB]
    }

    /**
     * Hinglish-aware Soundex phonetic key merging Indian-English ASR confusions:
     * `j/z` (`joology` == `zoology`), `c/k/q` (`crome` == `krome`), `v/w` (`vatsap` == `watsap`),
     * `ph/f` (`fysics` == `physics`), `ee/i`, `oo/u`, and collapsed double consonants.
     */
    fun hinglishPhoneticKey(word: String): String {
        val clean = word.lowercase().filter { it in 'a'..'z' }
        if (clean.length <= 2) return clean
        val normalized = clean
            .replace("ph", "f")
            .replace("gh", "g")
            .replace("kh", "k")
            .replace("sh", "s")
            .replace("zh", "z")
            .replace("ck", "k")
            .replace('j', 'z')
            .replace('q', 'k')
            .replace('c', 'k')
            .replace('v', 'w')
            .replace('y', 'i')
            .replace("ee", "i")
            .replace("oo", "u")
        val sb = StringBuilder()
        sb.append(normalized.first())
        var prev = normalized.first()
        for (idx in 1 until normalized.length) {
            val ch = normalized[idx]
            if (ch == prev) continue
            prev = ch
            if (ch in "aeiouh") continue
            sb.append(ch)
            if (sb.length >= 6) break
        }
        return sb.toString()
    }

    /**
     * Stage 1A: Repaired spelling for a single raw utterance using built-in Hinglish/English ASR
     * aliases + dynamic [DeviceVocabularySnapshot] + Damerau-Levenshtein + Phonetic Soundex.
     */
    fun correctSpelling(
        rawUtterance: String,
        vocab: DeviceVocabularySnapshot = DeviceVocabularySnapshot()
    ): Pair<String, Boolean> {
        val trimmed = rawUtterance.trim()
        if (trimmed.isEmpty()) return "" to false

        val normalized = trimmed.lowercase()
            .replace(Regex("[.,!?]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        var working = " $normalized "
        for ((pattern, replacement) in MULTI_WORD_ASR_FIXES) {
            if (working.contains(" $pattern ")) {
                working = working.replace(" $pattern ", " $replacement ")
            }
        }
        working = FuzzyPhoneticMatcher.applySafeMultiWordAliases(working.trim())

        // Build dynamic token lexicon from device vocabulary + core vocabulary
        val dynamicWords = buildDynamicTokenLexicon(vocab)

        val tokens = working.split(" ").filter { it.isNotBlank() }
        val repairedTokens = mutableListOf<String>()
        for (tok in tokens) {
            val fixed = repairToken(tok, dynamicWords)
            // Avoid consecutive duplicate words if "adobe acrobat" followed by "acrobat"
            val parts = fixed.split(" ").filter { it.isNotBlank() }
            for (p in parts) {
                if (repairedTokens.lastOrNull() != p) {
                    repairedTokens += p
                }
            }
        }

        val repaired = repairedTokens.joinToString(" ").trim()
        val changed = !repaired.equals(normalized, ignoreCase = true)
        return repaired to changed
    }

    /**
     * Full Stage 1 entry point: inspects up to top 5 `SpeechRecognizer` candidates, applies spelling
     * correction, and auto-completes short/incomplete ("Adhuri Baat") utterances using
     * [DeviceVocabularySnapshot] + [ActiveScreenContext].
     */
    fun processCandidates(
        candidates: List<String>,
        vocab: DeviceVocabularySnapshot = DeviceVocabularySnapshot(),
        screenContext: ActiveScreenContext = ActiveScreenContext(),
        commandEngine: NaturalLanguageCommandEngine = NaturalLanguageCommandEngine()
    ): CompletedCommandIntent {
        val cleanCandidates = candidates.map { it.trim() }.filter { it.isNotEmpty() }.take(5)
        val rawFirst = cleanCandidates.firstOrNull().orEmpty()
        if (rawFirst.isEmpty()) {
            return CompletedCommandIntent(
                rawHeardText = "",
                correctedTranscript = "",
                executableCommand = "",
                humanRestatement = "",
                intentKind = VerifiedIntentKind.GENERIC_COMMAND,
                confidence = 0f
            )
        }

        // Evaluate top 5 ASR candidates and pick the highest-scoring corrected + completed interpretation
        val evaluated = cleanCandidates.mapIndexed { idx, cand ->
            val (corrected, wasCorrected) = correctSpelling(cand, vocab)
            val completed = completeUtterance(
                rawHeard = rawFirst,
                corrected = corrected,
                wasSpellCorrected = wasCorrected,
                vocab = vocab,
                screenContext = screenContext,
                commandEngine = commandEngine
            )
            // Small tie-break preference for earlier ASR rank
            val rankScore = completed.confidence - (idx * 0.03f)
            completed to rankScore
        }

        return evaluated.maxByOrNull { it.second }!!.first
    }

    private fun completeUtterance(
        rawHeard: String,
        corrected: String,
        wasSpellCorrected: Boolean,
        vocab: DeviceVocabularySnapshot,
        screenContext: ActiveScreenContext,
        commandEngine: NaturalLanguageCommandEngine
    ): CompletedCommandIntent {
        val lower = corrected.lowercase().trim()

        // 0. Detect clearly out-of-scope / dangerous requests first so Stage 2 catches them cleanly
        if (OUT_OF_SCOPE_PATTERNS.any { lower.contains(it) }) {
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = corrected,
                humanRestatement = corrected,
                intentKind = VerifiedIntentKind.OUT_OF_SCOPE_CANDIDATE,
                wasSpellCorrected = wasSpellCorrected,
                confidence = 0.96f
            )
        }

        // 1. Custom shortcut exact match
        if (lower in vocab.customShortcuts) {
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = corrected,
                humanRestatement = "Custom shortcut '$corrected' chalao",
                intentKind = VerifiedIntentKind.CUSTOM_SHORTCUT,
                entityQuery = corrected,
                wasSpellCorrected = wasSpellCorrected,
                confidence = 0.98f
            )
        }

        // 2. Context-aware short follow-ups inside Chrome Images ("2 down", "number do save", "2 download")
        val inChrome = screenContext.activePackageName == ChromeInteractiveMediaAgent.CHROME_PACKAGE ||
            screenContext.isChromeImagesSessionActive
        if (inChrome) {
            detectShortChromeImageDownload(lower)?.let { imgNum ->
                return CompletedCommandIntent(
                    rawHeardText = rawHeard,
                    correctedTranscript = corrected,
                    executableCommand = "Number $imgNum download karo",
                    humanRestatement = "Chrome mein Number $imgNum image download karo",
                    intentKind = VerifiedIntentKind.CHROME_IMAGE_DOWNLOAD,
                    targetAppLabel = "Chrome",
                    targetAppPackage = ChromeInteractiveMediaAgent.CHROME_PACKAGE,
                    entityQuery = imgNum.toString(),
                    wasSpellCorrected = wasSpellCorrected,
                    wasAutoCompleted = true,
                    confidence = 0.94f
                )
            }
        }

        // 3. Context-aware short Detail Reader fragments inside Adobe / Gemini / Chrome ("padho", "detail")
        val inReadableApp = screenContext.activePackageName in setOf(
            "com.adobe.reader", ChromeInteractiveMediaAgent.CHROME_PACKAGE,
            GeminiAppCoPilotAgent.GEMINI_PACKAGE, GeminiAppCoPilotAgent.CHATGPT_PACKAGE,
            "com.google.android.apps.nbu.files"
        )
        if (inReadableApp && lower in setOf("padho", "detail", "details", "read", "poora", "pura", "summary")) {
            val isSummary = lower == "summary"
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = if (isSummary) "Summary batao" else "Ise details mein padho",
                humanRestatement = if (isSummary) "Current screen/PDF ka summary sunao" else "Current screen/PDF ko details mein padho",
                intentKind = VerifiedIntentKind.DEEP_READ,
                targetAppPackage = screenContext.activePackageName,
                wasSpellCorrected = wasSpellCorrected,
                wasAutoCompleted = true,
                confidence = 0.93f
            )
        }

        // 4. Deep Read full command
        DeepAgentDetailReader.parseDeepReadIntent(corrected)?.let { mode ->
            val restate = when (mode) {
                com.example.budsai.features.copilot.DeepReadMode.NEXT_PAGE -> "Agla page padh kar sunao"
                com.example.budsai.features.copilot.DeepReadMode.SUMMARY -> "Current screen ya PDF ka summary sunao"
                com.example.budsai.features.copilot.DeepReadMode.FULL_DETAIL -> "Current screen ya PDF ko details mein padho"
            }
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = corrected,
                humanRestatement = restate,
                intentKind = VerifiedIntentKind.DEEP_READ,
                wasSpellCorrected = wasSpellCorrected,
                confidence = 0.94f
            )
        }

        // 5. Chrome Visual Image or Web Search (including incomplete "sunset image" / "cat image download" missing "Chrome")
        ChromeInteractiveMediaAgent.parseChromeIntent(corrected)?.let { ci ->
            val restate = when {
                ci.isImageSearch && ci.autoDownloadFlowHint ->
                    "Chrome par '${ci.query}' image search karke options dikhao aur download ke liye taiyar karo"
                ci.isImageSearch ->
                    "Chrome par '${ci.query}' image search karke options dikhao"
                else ->
                    "Chrome par '${ci.query}' search karo"
            }
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = corrected,
                humanRestatement = restate,
                intentKind = if (ci.isImageSearch) VerifiedIntentKind.CHROME_IMAGE_SEARCH else VerifiedIntentKind.CHROME_WEB_SEARCH,
                targetAppLabel = "Chrome",
                targetAppPackage = ChromeInteractiveMediaAgent.CHROME_PACKAGE,
                entityQuery = ci.query,
                wasSpellCorrected = wasSpellCorrected,
                confidence = 0.95f
            )
        }
        // Missing target app for "<query> image search/download" -> default to Chrome!
        if ((lower.contains("image") || lower.contains("photo") || lower.contains("wallpaper")) &&
            (lower.contains("search") || lower.contains("download") || lower.contains("dikhao") || lower.split(" ").size <= 4) &&
            !lower.contains("gallery") && !lower.contains("whatsapp")
        ) {
            val cleanQuery = lower
                .replace(Regex("""\b(image|images|photo|photos|wallpaper|search|download|karo|dikhao|find|pic|picture)\b"""), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (cleanQuery.isNotEmpty()) {
                val hasDl = lower.contains("download")
                val exec = if (hasDl) "Chrome par $cleanQuery image search kare phir download kare"
                else "Chrome par $cleanQuery image search karo"
                val restate = if (hasDl) "Chrome par '$cleanQuery' image search karke options dikhao aur download ke liye taiyar karo"
                else "Chrome par '$cleanQuery' image search karke options dikhao"
                return CompletedCommandIntent(
                    rawHeardText = rawHeard,
                    correctedTranscript = corrected,
                    executableCommand = exec,
                    humanRestatement = restate,
                    intentKind = VerifiedIntentKind.CHROME_IMAGE_SEARCH,
                    targetAppLabel = "Chrome",
                    targetAppPackage = ChromeInteractiveMediaAgent.CHROME_PACKAGE,
                    entityQuery = cleanQuery,
                    wasSpellCorrected = wasSpellCorrected,
                    wasAutoCompleted = true,
                    confidence = 0.91f
                )
            }
        }

        // 6. Gemini / ChatGPT AI Search
        GeminiAppCoPilotAgent.parseAiSearchIntent(corrected)?.let { ai ->
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = corrected,
                humanRestatement = "${ai.targetAppName} par '${ai.query}' search karke jawab padho",
                intentKind = VerifiedIntentKind.GEMINI_AI_SEARCH,
                targetAppLabel = ai.targetAppName,
                targetAppPackage = ai.preferredPackage,
                entityQuery = ai.query,
                wasSpellCorrected = wasSpellCorrected,
                confidence = 0.95f
            )
        }

        // 7. Combined Target-App + File ("joology pdf adob" -> "zoology pdf adobe acrobat" -> "Adobe Acrobat mein Zoology PDF kholo")
        TargetAppFileIntentParser.parse(corrected)?.let { tf ->
            val bestFile = findBestVocabFile(tf.fileQuery, tf.fileTypeHint, vocab)
            val fileDisplay = bestFile?.displayName ?: buildReadableFileTitle(tf.fileQuery, tf.fileTypeHint)
            val exec = "${tf.targetAppLabel} mein ${tf.fileQuery} ${tf.fileTypeHint.lowercase()} kholo".replace(Regex("\\s+"), " ").trim()
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = exec,
                humanRestatement = "${tf.targetAppLabel} mein $fileDisplay kholo",
                intentKind = VerifiedIntentKind.LOCAL_FILE_OPEN,
                targetAppLabel = tf.targetAppLabel,
                targetAppPackage = tf.preferredPackage.orEmpty(),
                entityQuery = tf.fileQuery,
                matchedFileName = fileDisplay,
                wasSpellCorrected = wasSpellCorrected,
                wasAutoCompleted = !lower.contains("kholo") && !lower.contains("open") && !lower.contains("dikhao") && !lower.contains("chalao"),
                confidence = 0.95f
            )
        }

        // 8. Fragment = Incomplete System Setting ("hotspot", "brightness", "wifi", "torch")
        detectSystemSettingFragment(lower, screenContext)?.let { (exec, restate, label, wasAuto) ->
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = exec,
                humanRestatement = restate,
                intentKind = VerifiedIntentKind.SYSTEM_SETTING,
                entityQuery = label,
                wasSpellCorrected = wasSpellCorrected,
                wasAutoCompleted = wasAuto,
                confidence = 0.93f
            )
        }

        // 9. Fragment = Local File / PDF / Notes ("zoology", "physics notes", "zoo pdf")
        val matchedFile = findBestVocabFile(lower, if (lower.contains("pdf")) "PDF" else "", vocab)
        val looksLikeStudyFileFragment = matchedFile != null ||
            Regex("""\b(pdf|notes|syllabus|chapter|unit|pyq|zoology|physics|chemistry|biology|botany)\b""").containsMatchIn(lower)
        if (looksLikeStudyFileFragment && !lower.contains("youtube") && !lower.contains("google") && !lower.contains("search")) {
            val cleanQuery = lower.replace(Regex("""\b(open|kholo|dikhao|file|pdf|mera|meri|my)\b"""), " ")
                .replace(Regex("\\s+"), " ").trim().ifBlank { lower }
            val bestName = matchedFile?.displayName ?: buildReadableFileTitle(cleanQuery, "PDF")
            val preferredApp = screenContext.preferredPdfAppLabel.ifBlank { "File Manager" }
            val exec = if (preferredApp == "Adobe Acrobat") {
                "Adobe Acrobat mein $cleanQuery pdf kholo"
            } else {
                "open $cleanQuery pdf"
            }
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = exec,
                humanRestatement = "$preferredApp mein '$bestName' kholo",
                intentKind = VerifiedIntentKind.LOCAL_FILE_OPEN,
                targetAppLabel = preferredApp,
                targetAppPackage = if (preferredApp == "Adobe Acrobat") "com.adobe.reader" else "",
                entityQuery = cleanQuery,
                matchedFileName = bestName,
                wasSpellCorrected = wasSpellCorrected,
                wasAutoCompleted = true,
                confidence = if (matchedFile != null) 0.94f else 0.88f
            )
        }

        // 10. Fragment = Song / Singer ("arjit gane", "arijit ke gaane", "tamma tamma")
        val tokens = lower.split(" ").filter { it.isNotBlank() }
        val isMediaControlWord = lower in setOf("next", "next song", "agla gaana", "previous", "previous song", "pause", "play", "resume", "stop")
        if (!isMediaControlWord && tokens.any { it in KNOWN_SONG_OR_ARTIST_HINTS } &&
            !lower.contains("open youtube") && !lower.contains("youtube kholo")
        ) {
            val cleanSongQuery = lower
                .replace(Regex("""\b(youtube|newpipe|par|pe|on|chalao|play|karo|dikhao|sunao|ke|ka|ki|gaane|gaana|song|songs)\b"""), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifBlank { lower }
            val displayQuery = cleanSongQuery.split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
            val exec = "$cleanSongQuery YouTube par chalao"
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = exec,
                humanRestatement = "YouTube / NewPipe par '$displayQuery' ke top most-viewed gaane dikhao",
                intentKind = VerifiedIntentKind.YOUTUBE_MEDIA,
                targetAppLabel = "YouTube / NewPipe",
                entityQuery = cleanSongQuery,
                wasSpellCorrected = wasSpellCorrected,
                wasAutoCompleted = !lower.contains("youtube") && !lower.contains("chalao") && !lower.contains("play"),
                confidence = 0.92f
            )
        }

        // 11. Fragment = Installed App Name only ("whatsapp", "adobe acrobat", "chrome")
        findBareAppFragment(lower, vocab)?.let { app ->
            val ambiguous = if (app.packageName == "com.whatsapp" &&
                screenContext.hasUnreadAppNotification &&
                screenContext.unreadNotificationPackage == "com.whatsapp"
            ) {
                AmbiguousInterpretation(
                    option1Command = "open ${app.label}",
                    option1Label = "${app.label} open karo",
                    option2Command = "WhatsApp notification padho",
                    option2Label = "${app.label} notification padho"
                )
            } else {
                null
            }
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = "open ${app.label}",
                humanRestatement = "'${app.label}' app open karo",
                intentKind = VerifiedIntentKind.APP_OPEN,
                targetAppLabel = app.label,
                targetAppPackage = app.packageName,
                entityQuery = app.label,
                wasSpellCorrected = wasSpellCorrected,
                wasAutoCompleted = true,
                confidence = 0.92f,
                ambiguousAlternative = ambiguous
            )
        }

        // 12. Standard NaturalLanguageCommandEngine & DailyOsToolkit
        if (DailyOsToolkit.parseAlarmSpec(corrected) != null || DailyOsToolkit.parseTimerSpec(corrected) != null ||
            DailyOsToolkit.evaluateOfflineMath(corrected) != null
        ) {
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = corrected,
                humanRestatement = corrected.replaceFirstChar { it.uppercase() },
                intentKind = VerifiedIntentKind.GENERIC_COMMAND,
                wasSpellCorrected = wasSpellCorrected,
                confidence = 0.90f
            )
        }

        val parsed = commandEngine.parse(corrected)
        if (parsed.category != CommandCategory.UNKNOWN_COMMAND) {
            val kind = mapCategoryToVerifiedKind(parsed.category)
            val restate = buildRestatementFromParsed(parsed.category, parsed.target, corrected)
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = corrected,
                humanRestatement = restate,
                intentKind = kind,
                targetAppLabel = if (kind == VerifiedIntentKind.APP_OPEN) parsed.target else "",
                entityQuery = parsed.target,
                wasSpellCorrected = wasSpellCorrected,
                confidence = parsed.confidence.coerceAtLeast(0.75f)
            )
        }

        // 13. Context-aware fallback: Inside any app with an open search/input box -> search inside active app
        if (screenContext.hasEditableSearchBox && lower.length >= 2) {
            return CompletedCommandIntent(
                rawHeardText = rawHeard,
                correctedTranscript = corrected,
                executableCommand = "type $corrected",
                humanRestatement = "Current app mein '$corrected' search karo",
                intentKind = VerifiedIntentKind.UNIVERSAL_SCREEN_ACTION,
                targetAppPackage = screenContext.activePackageName,
                entityQuery = corrected,
                wasSpellCorrected = wasSpellCorrected,
                wasAutoCompleted = true,
                confidence = 0.72f
            )
        }

        return CompletedCommandIntent(
            rawHeardText = rawHeard,
            correctedTranscript = corrected,
            executableCommand = corrected,
            humanRestatement = corrected,
            intentKind = VerifiedIntentKind.GENERIC_COMMAND,
            wasSpellCorrected = wasSpellCorrected,
            confidence = 0.35f
        )
    }

    private fun buildDynamicTokenLexicon(vocab: DeviceVocabularySnapshot): Set<String> {
        val set = HashSet<String>(CORE_VOCABULARY.size + 128)
        set.addAll(CORE_VOCABULARY)
        vocab.installedApps.forEach { app ->
            app.label.lowercase().split(Regex("[\\s_-]+")).filter { it.length >= 4 }.forEach { set.add(it) }
            app.aliases.forEach { a -> a.lowercase().split(" ").filter { it.length >= 4 }.forEach { set.add(it) } }
        }
        vocab.indexedFiles.forEach { file ->
            file.stemClean.lowercase().split(Regex("[\\s_-]+")).filter { it.length >= 4 }.forEach { set.add(it) }
        }
        vocab.contactNames.forEach { name ->
            name.lowercase().split(" ").filter { it.length >= 4 }.forEach { set.add(it) }
        }
        return set
    }

    private fun repairToken(token: String, lexicon: Set<String>): String {
        SINGLE_TOKEN_ASR_FIXES[token]?.let { return it }

        if (token.length < 4 || token.any { !it.isLetter() || it.code > 127 }) {
            return token
        }
        if (token in lexicon) return token

        val tokenPhonetic = hinglishPhoneticKey(token)
        val maxDist = if (token.length <= 5) 1 else 2
        var bestWord = token
        var bestScore = 0f

        for (candidate in lexicon) {
            if (abs(candidate.length - token.length) > maxDist + 1) continue
            val dist = damerauLevenshteinDistance(token, candidate)
            val phoneticMatch = tokenPhonetic.length >= 3 && tokenPhonetic == hinglishPhoneticKey(candidate)
            if (dist <= maxDist || (phoneticMatch && dist <= maxDist + 1)) {
                val baseSim = 1f - (dist.toFloat() / max(token.length, candidate.length).toFloat())
                val score = baseSim + if (phoneticMatch) 0.12f else 0f
                if (score >= 0.75f && score > bestScore) {
                    bestScore = score
                    bestWord = candidate
                }
            }
        }
        return bestWord
    }

    private fun detectShortChromeImageDownload(lower: String): Int? {
        val hasDownloadIntent = lower.contains("down") || lower.contains("save") || lower.contains("dl")
        if (!hasDownloadIntent) return null
        val numMap = mapOf(
            "1" to 1, "ek" to 1, "one" to 1, "pehla" to 1, "first" to 1,
            "2" to 2, "do" to 2, "two" to 2, "doosra" to 2, "dusra" to 2, "second" to 2,
            "3" to 3, "teen" to 3, "three" to 3, "teesra" to 3, "third" to 3,
            "4" to 4, "char" to 4, "four" to 4, "chautha" to 4,
            "5" to 5, "paanch" to 5, "five" to 5,
            "6" to 6, "chhah" to 6, "six" to 6
        )
        val tokens = lower.split(" ")
        for (tok in tokens) {
            numMap[tok]?.let { return it }
        }
        return null
    }

    private fun detectSystemSettingFragment(
        lower: String,
        ctx: ActiveScreenContext
    ): Quadruple<String, String, String, Boolean>? {
        val matched = SYSTEM_SETTING_KEYWORDS.entries.firstOrNull { (kw, _) ->
            lower == kw || lower == "$kw settings" || lower == "$kw setting" ||
                lower == "$kw on" || lower == "$kw off" ||
                lower == "$kw on karo" || lower == "$kw off karo" ||
                lower == "$kw chalu karo" || lower == "$kw band karo"
        } ?: return null

        val (kw, label) = matched
        val explicitOn = lower.contains(" on") || lower.contains("chalu")
        val explicitOff = lower.contains(" off") || lower.contains("band")

        if (explicitOn || explicitOff) {
            val stateWord = if (explicitOn) "on" else "off"
            return Quadruple("$kw $stateWord karo", "$label $stateWord karo", label, false)
        }

        // Bare fragment (e.g., "hotspot", "torch", "wifi", "brightness") -> infer smart action from live device state!
        return when (kw) {
            "torch", "flashlight", "flash" -> {
                val next = if (ctx.isTorchOn) "off" else "on"
                Quadruple("torch $next karo", "Torch $next karo", label, true)
            }
            "wifi", "wi-fi" -> {
                val next = if (ctx.isWifiOn) "off" else "on"
                Quadruple("wifi $next karo", "Wi-Fi $next karo", label, true)
            }
            "bluetooth" -> {
                val next = if (ctx.isBluetoothOn) "off" else "on"
                Quadruple("bluetooth $next karo", "Bluetooth $next karo", label, true)
            }
            "dnd", "do not disturb" -> {
                val next = if (ctx.isDndOn) "off" else "on"
                Quadruple("dnd $next karo", "Do Not Disturb $next karo", label, true)
            }
            "hotspot" -> Quadruple("open hotspot settings", "Hotspot settings kholo", label, true)
            "brightness" -> Quadruple("open display settings", "Brightness settings kholo ya level set karo", label, true)
            else -> Quadruple("open $kw settings", "$label settings kholo", label, true)
        }
    }

    private fun findBestVocabFile(
        query: String,
        typeHint: String,
        vocab: DeviceVocabularySnapshot
    ): VocabFileEntry? {
        if (vocab.indexedFiles.isEmpty()) return null
        val q = query.lowercase()
            .replace(Regex("""\b(pdf|file|notes|open|kholo|dikhao|mein|me|adobe|acrobat)\b"""), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (q.length < 2) return null

        var best: VocabFileEntry? = null
        var bestScore = 0f
        for (file in vocab.indexedFiles) {
            if (typeHint.equals("PDF", ignoreCase = true) && !file.extension.equals("pdf", ignoreCase = true)) {
                continue
            }
            val stem = file.stemClean.lowercase()
            val score = when {
                stem == q -> 1.0f
                stem.contains(q) -> 0.90f
                else -> FuzzyPhoneticMatcher.similarity(q, stem)
            }
            if (score >= 0.72f && score > bestScore) {
                bestScore = score
                best = file
            }
        }
        return best
    }

    private fun findBareAppFragment(lower: String, vocab: DeviceVocabularySnapshot): VocabAppEntry? {
        val wordCount = lower.split(" ").filter { it.isNotBlank() }.size
        if (wordCount > 2) return null
        return vocab.installedApps.firstOrNull { app ->
            app.label.equals(lower, ignoreCase = true) ||
                app.aliases.any { it.equals(lower, ignoreCase = true) }
        }
    }

    private fun buildReadableFileTitle(query: String, fileTypeHint: String): String {
        val titled = query.split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
        return if (fileTypeHint.isNotBlank() && !titled.lowercase().contains(fileTypeHint.lowercase())) {
            "$titled ${fileTypeHint.uppercase()}"
        } else {
            titled.ifBlank { "PDF Document" }
        }
    }

    private fun mapCategoryToVerifiedKind(category: CommandCategory): VerifiedIntentKind = when (category) {
        CommandCategory.APP_OPEN, CommandCategory.APP_CLOSE -> VerifiedIntentKind.APP_OPEN
        CommandCategory.LOCAL_FILE_OPEN, CommandCategory.PDF_OPEN -> VerifiedIntentKind.LOCAL_FILE_OPEN
        CommandCategory.YOUTUBE_SEARCH, CommandCategory.LOCAL_SONG_PLAY -> VerifiedIntentKind.YOUTUBE_MEDIA
        CommandCategory.MEDIA_NEXT, CommandCategory.MEDIA_PREVIOUS,
        CommandCategory.MEDIA_PAUSE, CommandCategory.MEDIA_PLAY,
        CommandCategory.VOLUME_UP, CommandCategory.VOLUME_DOWN,
        CommandCategory.VOLUME_SET, CommandCategory.VOLUME_MUTE -> VerifiedIntentKind.MEDIA_CONTROL
        CommandCategory.TORCH_ON, CommandCategory.TORCH_OFF,
        CommandCategory.BRIGHTNESS_SET, CommandCategory.WIFI_TOGGLE,
        CommandCategory.MOBILE_DATA_TOGGLE, CommandCategory.BLUETOOTH_TOGGLE,
        CommandCategory.DARK_MODE_TOGGLE, CommandCategory.DND_TOGGLE,
        CommandCategory.AUTO_ROTATE_TOGGLE, CommandCategory.OPEN_SETTINGS_PAGE -> VerifiedIntentKind.SYSTEM_SETTING
        CommandCategory.DIAL_CALL, CommandCategory.WHATSAPP_GUIDED_SEND, CommandCategory.MESSAGE_REPLY -> VerifiedIntentKind.CONTACT_COMMUNICATION
        CommandCategory.UI_CLICK, CommandCategory.UI_TYPE,
        CommandCategory.UI_SCROLL_DOWN, CommandCategory.UI_SCROLL_UP,
        CommandCategory.UI_BACK, CommandCategory.UI_HOME,
        CommandCategory.UI_RECENTS, CommandCategory.UI_NOTIFICATIONS,
        CommandCategory.UI_SCREENSHOT, CommandCategory.UI_READ_SCREEN -> VerifiedIntentKind.UNIVERSAL_SCREEN_ACTION
        else -> VerifiedIntentKind.GENERIC_COMMAND
    }

    private fun buildRestatementFromParsed(
        category: CommandCategory,
        target: String,
        corrected: String
    ): String = when (category) {
        CommandCategory.APP_OPEN -> "'${target.replaceFirstChar { it.uppercase() }}' app open karo"
        CommandCategory.YOUTUBE_SEARCH -> "YouTube par '${target.ifBlank { corrected }}' ke top most-viewed gaane dikhao"
        CommandCategory.LOCAL_FILE_OPEN, CommandCategory.PDF_OPEN -> "'${target.ifBlank { corrected }}' file kholo"
        CommandCategory.TORCH_ON -> "Torch on karo"
        CommandCategory.TORCH_OFF -> "Torch off karo"
        CommandCategory.WIFI_TOGGLE -> "Wi-Fi ${if (target.equals("off", true)) "off" else "on"} karo"
        CommandCategory.BLUETOOTH_TOGGLE -> "Bluetooth ${if (target.equals("off", true)) "off" else "on"} karo"
        CommandCategory.MEDIA_NEXT -> "Agla gaana chalao"
        CommandCategory.MEDIA_PREVIOUS -> "Pichhla gaana chalao"
        CommandCategory.MEDIA_PAUSE -> "Media pause karo"
        CommandCategory.MEDIA_PLAY -> "Media play karo"
        CommandCategory.VOLUME_UP -> "Volume badhao"
        CommandCategory.VOLUME_DOWN -> "Volume kam karo"
        else -> corrected.replaceFirstChar { it.uppercase() }
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
