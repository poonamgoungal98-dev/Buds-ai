package com.example.budsai.core.copilot

/**
 * Structured extraction for combined Target-App + Local File voice commands:
 * e.g. `"Adobe Acrobat mein zoology pdf kholo"`, `"Google Files mein biology notes dikhao"`,
 * `"MX Player mein movie chalao"`, `"VLC mein lecture video play karo"`.
 */
data class TargetAppFileIntent(
    val targetAppLabel: String,
    val preferredPackage: String?,
    val fileQuery: String,
    val fileTypeHint: String, // "PDF", "VIDEO", "AUDIO", "IMAGE", "DOC", "APK", ""
    val useBuiltInBudsReader: Boolean = false
)

object TargetAppFileIntentParser {

    private data class KnownViewerApp(
        val aliases: List<String>,
        val canonicalLabel: String,
        val packageName: String?,
        val defaultFileTypeHint: String = "",
        val isBuiltInReader: Boolean = false
    )

    private val knownViewers = listOf(
        KnownViewerApp(
            aliases = listOf("adobe acrobat", "adobe reader", "acrobat reader", "acrobat", "adobe"),
            canonicalLabel = "Adobe Acrobat",
            packageName = "com.adobe.reader",
            defaultFileTypeHint = "PDF"
        ),
        KnownViewerApp(
            aliases = listOf("google files", "files by google", "my files", "file manager"),
            canonicalLabel = "Google Files",
            packageName = "com.google.android.apps.nbu.files"
        ),
        KnownViewerApp(
            aliases = listOf("mx player", "mxplayer"),
            canonicalLabel = "MX Player",
            packageName = "com.mxtech.videoplayer.ad",
            defaultFileTypeHint = "VIDEO"
        ),
        KnownViewerApp(
            aliases = listOf("vlc player", "vlc"),
            canonicalLabel = "VLC",
            packageName = "org.videolan.vlc",
            defaultFileTypeHint = "VIDEO"
        ),
        KnownViewerApp(
            aliases = listOf("wps office", "wps"),
            canonicalLabel = "WPS Office",
            packageName = "cn.wps.moffice_eng",
            defaultFileTypeHint = "DOC"
        ),
        KnownViewerApp(
            aliases = listOf("buds reader", "buds pdf", "buds ai reader"),
            canonicalLabel = "BUDS PDF Reader",
            packageName = null,
            defaultFileTypeHint = "PDF",
            isBuiltInReader = true
        )
    )

    private val fileTypeKeywords: List<Pair<String, List<String>>> = listOf(
        "PDF" to listOf("pdf", "पीडीएफ"),
        "VIDEO" to listOf("video", "videos", "movie", "movies", "film", "mp4", "mkv", "वीडियो", "मूवी"),
        "AUDIO" to listOf("song", "songs", "gaana", "audio", "mp3", "music", "ऑडियो", "गाना"),
        "IMAGE" to listOf("photo", "photos", "image", "images", "pic", "picture", "jpg", "png", "फोटो"),
        "DOC" to listOf("doc", "docx", "document", "notes", "note", "word", "book", "chapter", "unit", "pyq", "नोट्स"),
        "APK" to listOf("apk", "installer")
    )

    private val fillerTokens = setOf(
        "mein", "me", "in", "on", "par", "pe", "with", "using", "se", "ko", "ka", "ki", "ke",
        "kholo", "khole", "khol", "kholna", "open", "dikhao", "dikha", "show", "chalao", "play",
        "find", "search", "dhundo", "file", "files", "karo", "kar", "do", "please", "meri", "mera",
        "mere", "my", "the", "a", "an", "that", "this"
    )

    fun resolveKnownAppPackage(appHint: String): Pair<String, String?>? {
        val lower = appHint.trim().lowercase()
        if (lower.isEmpty()) return null
        val viewer = knownViewers.firstOrNull { v ->
            v.aliases.any { lower.contains(it) }
        } ?: return null
        return viewer.canonicalLabel to viewer.packageName
    }

    /**
     * Extracts a [TargetAppFileIntent] when the utterance explicitly pairs a known file/media/PDF
     * viewer app with a file query or file type. Returns null for unrelated utterances.
     */
    fun parse(rawUtterance: String): TargetAppFileIntent? {
        val trimmed = rawUtterance.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
            .replace(Regex("[.,!?]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        var matchedViewer: KnownViewerApp? = null
        var matchedAlias = ""
        for (viewer in knownViewers) {
            val alias = viewer.aliases.firstOrNull { lower.contains(it) }
            if (alias != null) {
                matchedViewer = viewer
                matchedAlias = alias
                break
            }
        }
        val viewer = matchedViewer ?: return null

        // Require either a preposition ("mein/me/in/with") or a file-type keyword so plain "open Adobe Acrobat" still launches the app
        val hasPreposition = Regex("""\b(mein|me|in|with|using|par|pe)\b""").containsMatchIn(lower)
        val detectedType = detectFileType(lower)
        if (!hasPreposition && detectedType.isEmpty()) return null

        val stripped = lower
            .replace(matchedAlias, " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val tokens = stripped.split(" ").filter { tok ->
            tok.isNotBlank() && tok !in fillerTokens
        }

        // Remove generic standalone extension words if there are descriptive subject tokens too
        val nonTypeTokens = tokens.filterNot { tok ->
            tok in setOf("pdf", "video", "videos", "audio", "mp3", "mp4", "photo", "image", "doc", "docx", "apk")
        }
        val query = (if (nonTypeTokens.isNotEmpty()) nonTypeTokens else tokens).joinToString(" ").trim()
        if (query.isEmpty()) return null

        return TargetAppFileIntent(
            targetAppLabel = viewer.canonicalLabel,
            preferredPackage = viewer.packageName,
            fileQuery = query,
            fileTypeHint = detectedType.ifBlank { viewer.defaultFileTypeHint },
            useBuiltInBudsReader = viewer.isBuiltInReader
        )
    }

    private fun detectFileType(lower: String): String {
        val tokens = lower.split(" ").toSet()
        for ((hint, words) in fileTypeKeywords) {
            if (words.any { it in tokens || lower.contains(" $it") }) {
                return hint
            }
        }
        return ""
    }
}
