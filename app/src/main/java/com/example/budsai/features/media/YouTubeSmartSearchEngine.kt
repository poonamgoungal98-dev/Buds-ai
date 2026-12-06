package com.example.budsai.features.media

import com.example.budsai.core.command.FuzzyPhoneticMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.log10
import kotlin.math.max

data class YouTubeVideoCandidate(
    val videoId: String,
    val title: String,
    val channelName: String,
    val viewCount: Long,
    val formattedViews: String,
    val durationText: String,
    val durationSeconds: Int,
    val isShort: Boolean,
    val isOfficialChannel: Boolean,
    val rankScore: Double = 0.0
) {
    val watchUrl: String get() = "https://www.youtube.com/watch?v=$videoId"
}

data class YouTubeSearchDiscoveryResult(
    val query: String,
    val topCandidates: List<YouTubeVideoCandidate>,
    val usedNetwork: Boolean,
    val fallbackMessage: String? = null
)

/**
 * Zero-API-key, low-RAM YouTube "Best View" Discovery Engine.
 *
 * Fetches up to 10 search results via bounded standard HTTP + safe JSON extraction of YouTube's
 * initial search data (`ytInitialData`), ranks candidates by log-scaled view count, fuzzy title
 * relevance, official music/audio bonus, and Shorts/reaction/karaoke penalties, and returns the
 * Top 3 matches in memory so users can confirm or cycle to #2/#3 without re-searching.
 */
class YouTubeSmartSearchEngine {

    suspend fun searchBestMatches(
        query: String,
        qualityModifiers: List<String> = emptyList(),
        limit: Int = 6
    ): YouTubeSearchDiscoveryResult = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext YouTubeSearchDiscoveryResult(
                query = cleanQuery,
                topCandidates = emptyList(),
                usedNetwork = false,
                fallbackMessage = "Please say a song or video name to search on YouTube."
            )
        }

        val encoded = URLEncoder.encode(cleanQuery, StandardCharsets.UTF_8.name())
        val requestUrl = "https://www.youtube.com/results?search_query=$encoded&hl=en"

        val html = runCatching { fetchBoundedHtml(requestUrl) }.getOrNull()
        if (html.isNullOrBlank()) {
            return@withContext YouTubeSearchDiscoveryResult(
                query = cleanQuery,
                topCandidates = emptyList(),
                usedNetwork = false,
                fallbackMessage = "Could not fetch live YouTube rankings (offline or restricted). Would you like to open YouTube search directly?"
            )
        }

        val parsed = runCatching { extractVideoCandidatesFromHtml(html, maxResults = 10) }
            .getOrDefault(emptyList())

        if (parsed.isEmpty()) {
            return@withContext YouTubeSearchDiscoveryResult(
                query = cleanQuery,
                topCandidates = emptyList(),
                usedNetwork = true,
                fallbackMessage = "No ranked video metadata returned right now. Would you like to open YouTube search for \"$cleanQuery\"?"
            )
        }

        val rankedTop = scoreAndRankCandidates(
            candidates = parsed,
            query = cleanQuery,
            qualityModifiers = qualityModifiers,
            limit = limit.coerceIn(1, 10)
        )

        YouTubeSearchDiscoveryResult(
            query = cleanQuery,
            topCandidates = rankedTop,
            usedNetwork = true,
            fallbackMessage = null
        )
    }

    private fun fetchBoundedHtml(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            )
            setRequestProperty("Accept-Language", "en-US,en;q=0.9,hi;q=0.8")
        }
        return try {
            if (conn.responseCode !in 200..299) return ""
            val sb = StringBuilder(65_536)
            BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { reader ->
                val chunk = CharArray(8_192)
                var totalRead = 0
                while (totalRead < MAX_HTML_CHARS) {
                    val read = reader.read(chunk)
                    if (read <= 0) break
                    sb.append(chunk, 0, read)
                    totalRead += read
                    // Stop early once ytInitialData script block has been captured
                    if (totalRead > 180_000 && sb.contains("videoRenderer") && sb.contains("</script>")) {
                        val markerIdx = sb.indexOf("ytInitialData")
                        if (markerIdx >= 0 && sb.indexOf("</script>", markerIdx) > markerIdx) {
                            break
                        }
                    }
                }
            }
            sb.toString()
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 4_500
        private const val READ_TIMEOUT_MS = 4_500
        private const val MAX_HTML_CHARS = 750_000

        private val OFFICIAL_CHANNEL_KEYWORDS = listOf(
            "official", "t-series", "tseries", "sony music", "zee music", "saregama",
            "yrf", "tips", "vevo", "speed records", "desi melodies", "coke studio",
            "universal music", "warner music", "eros now", "shemaroo"
        )

        private val OFFICIAL_TITLE_HINTS = listOf(
            "official video", "official music video", "official audio", "full video",
            "full song", "original", "lyrical video", "official lyrical"
        )

        private val REACTION_NOISE_HINTS = listOf(
            "reaction", "reacts", "review", "breakdown", "roast", "explained", "parody", "status"
        )

        private val COVER_NOISE_HINTS = listOf(
            "karaoke", "instrumental", "cover", "piano tutorial", "guitar lesson", "dance tutorial", "slowed"
        )

        /**
         * Parses human-readable YouTube view counts into a numeric [Long].
         * Supports `"420,123,456 views"`, `"420M views"`, `"1.2B views"`, `"85K views"`,
         * `"42 lakh views"`, `"2.3 crore views"`, and `"No views"`.
         */
        fun parseViewCount(raw: String): Long {
            val clean = raw.trim().lowercase()
            if (clean.isEmpty() || clean.contains("no view")) return 0L

            val compactRegex = Regex("""(\d+(?:\.\d+)?)\s*(b|billion|m|million|k|thousand|cr|crore|lakh|lac)\b""")
            compactRegex.find(clean)?.let { match ->
                val value = match.groupValues[1].toDoubleOrNull() ?: return 0L
                val multiplier = when (match.groupValues[2]) {
                    "b", "billion" -> 1_000_000_000.0
                    "m", "million" -> 1_000_000.0
                    "k", "thousand" -> 1_000.0
                    "cr", "crore" -> 10_000_000.0
                    "lakh", "lac" -> 100_000.0
                    else -> 1.0
                }
                return (value * multiplier).toLong().coerceAtLeast(0L)
            }

            val digitsOnly = clean
                .replace(",", "")
                .let { Regex("""\d+""").find(it)?.value }
                ?: return 0L
            return digitsOnly.toLongOrNull() ?: 0L
        }

        fun formatViewCount(views: Long): String {
            return when {
                views >= 1_000_000_000L -> {
                    String.format(java.util.Locale.US, "%.1fB", views / 1_000_000_000.0)
                        .replace(".0B", "B")
                }
                views >= 1_000_000L -> {
                    val m = views / 1_000_000.0
                    if (m >= 100.0) "${m.toLong()}M"
                    else String.format(java.util.Locale.US, "%.1fM", m).replace(".0M", "M")
                }
                views >= 1_000L -> "${views / 1_000L}K"
                views > 0L -> "$views"
                else -> ""
            }
        }

        /**
         * Parses duration labels like `"3:42"`, `"1:04:15"`, or `"0:45"` into total seconds.
         */
        fun parseDurationSeconds(raw: String): Int {
            val parts = raw.trim().split(":").mapNotNull { it.trim().toIntOrNull() }
            return when (parts.size) {
                2 -> parts[0] * 60 + parts[1]
                3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
                else -> 0
            }
        }

        /**
         * Transparent Smart Scoring Algorithm ranking YouTube candidates:
         * 1. Log-scaled View Count weight (400M beats 50K covers decisively).
         * 2. Title & Fuzzy Keyword Relevance + Quality Modifier alignment.
         * 3. Official Music/Audio Bonus for official channels / official song titles.
         * 4. Spam/Noise Penalty for Shorts (<60s), reactions, covers, and karaoke unless requested.
         */
        fun scoreAndRankCandidates(
            candidates: List<YouTubeVideoCandidate>,
            query: String,
            qualityModifiers: List<String> = emptyList(),
            limit: Int = 3
        ): List<YouTubeVideoCandidate> {
            if (candidates.isEmpty()) return emptyList()

            val normalizedQuery = FuzzyPhoneticMatcher.applyPhoneticAndFuzzyRewrite(query.lowercase())
                .ifBlank { query.lowercase() }
            val queryTokens = normalizedQuery
                .split(Regex("[^a-z0-9\\u0900-\\u097F]+"))
                .filter { it.length >= 2 && it !in setOf("song", "video", "youtube", "the", "and") }
            val modSet = qualityModifiers.map { it.lowercase() }.toSet()
            val wantsShorts = "shorts" in modSet || normalizedQuery.contains("short")
            val wantsReaction = "reaction" in modSet || normalizedQuery.contains("reaction")
            val wantsKaraokeOrCover = "karaoke" in modSet || normalizedQuery.contains("karaoke") ||
                normalizedQuery.contains("cover") || normalizedQuery.contains("remix")
            val wantsMusicOrSong = normalizedQuery.contains("song") || normalizedQuery.contains("gana") ||
                normalizedQuery.contains("music") || normalizedQuery.contains("audio") ||
                "full song" in modSet || "official" in modSet

            return candidates
                .distinctBy { it.videoId }
                .map { item ->
                    val titleLower = item.title.lowercase()
                    val channelLower = item.channelName.lowercase()

                    // 1. Log-scaled view score: 400M (~8.6) -> 103.2 pts; 50K (~4.7) -> 56.4 pts
                    val viewScore = if (item.viewCount > 0L) {
                        log10(max(item.viewCount.toDouble(), 10.0)) * 12.0
                    } else {
                        12.0
                    }

                    // 2. Title & Fuzzy keyword relevance
                    val titleTokens = titleLower.split(Regex("[^a-z0-9\\u0900-\\u097F]+")).filter { it.isNotEmpty() }
                    val tokenCoverage = if (queryTokens.isNotEmpty() && titleTokens.isNotEmpty()) {
                        queryTokens.map { qt ->
                            if (titleLower.contains(qt)) 1.0
                            else titleTokens.maxOf { tt -> FuzzyPhoneticMatcher.similarity(qt, tt).toDouble() }
                        }.average()
                    } else {
                        0.5
                    }
                    var relevanceScore = tokenCoverage * 38.0
                    val cleanPhrase = queryTokens.joinToString(" ")
                    if (cleanPhrase.isNotEmpty() && titleLower.contains(cleanPhrase)) {
                        relevanceScore += 22.0
                    }
                    for (mod in modSet) {
                        if (titleLower.contains(mod)) {
                            relevanceScore += 14.0
                        }
                    }

                    // 3. Official music/audio bonus
                    var officialBonus = 0.0
                    val isKnownOfficialChannel = item.isOfficialChannel ||
                        OFFICIAL_CHANNEL_KEYWORDS.any { channelLower.contains(it) }
                    if (isKnownOfficialChannel) {
                        officialBonus += if (wantsMusicOrSong) 20.0 else 12.0
                    }
                    if (!wantsKaraokeOrCover && OFFICIAL_TITLE_HINTS.any { titleLower.contains(it) }) {
                        officialBonus += 14.0
                    }

                    // 4. Spam / Noise penalty
                    var penalty = 0.0
                    val looksLikeShort = item.isShort ||
                        (item.durationSeconds in 1..60) ||
                        titleLower.contains("#short") ||
                        titleLower.contains("shorts")
                    if (looksLikeShort && !wantsShorts) {
                        penalty += 48.0
                    }
                    if (!wantsReaction && REACTION_NOISE_HINTS.any { titleLower.contains(it) }) {
                        penalty += 30.0
                    }
                    if (!wantsKaraokeOrCover && COVER_NOISE_HINTS.any { titleLower.contains(it) }) {
                        penalty += 26.0
                    }

                    val total = viewScore + relevanceScore + officialBonus - penalty
                    item.copy(
                        isShort = looksLikeShort,
                        isOfficialChannel = isKnownOfficialChannel,
                        formattedViews = if (item.formattedViews.isBlank()) formatViewCount(item.viewCount) else item.formattedViews,
                        rankScore = total
                    )
                }
                .sortedByDescending { it.rankScore }
                .take(limit)
        }

        /**
         * Safely extracts video metadata objects from YouTube's `ytInitialData` JSON payload
         * without regex backtracking or full DOM parsing.
         */
        fun extractVideoCandidatesFromHtml(html: String, maxResults: Int = 10): List<YouTubeVideoCandidate> {
            val jsonText = extractYtInitialDataJson(html) ?: return emptyList()
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
            val collected = mutableListOf<YouTubeVideoCandidate>()
            collectVideoRenderers(root, collected, maxResults)
            return collected
        }

        private fun extractYtInitialDataJson(html: String): String? {
            val markers = listOf(
                "var ytInitialData = ",
                "window[\"ytInitialData\"] = ",
                "ytInitialData = "
            )
            var startBrace = -1
            for (marker in markers) {
                val idx = html.indexOf(marker)
                if (idx >= 0) {
                    val braceIdx = html.indexOf('{', idx + marker.length)
                    if (braceIdx >= 0) {
                        startBrace = braceIdx
                        break
                    }
                }
            }
            if (startBrace < 0) return null

            var depth = 0
            var inString = false
            var escaped = false
            for (i in startBrace until html.length) {
                val c = html[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                } else {
                    when (c) {
                        '"' -> inString = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) {
                                return html.substring(startBrace, i + 1)
                            }
                        }
                    }
                }
            }
            return null
        }

        private fun collectVideoRenderers(
            node: Any?,
            out: MutableList<YouTubeVideoCandidate>,
            maxResults: Int
        ) {
            if (out.size >= maxResults || node == null) return
            when (node) {
                is JSONObject -> {
                    val renderer = node.optJSONObject("videoRenderer")
                        ?: node.optJSONObject("videoWithContextRenderer")
                    if (renderer != null) {
                        parseVideoRenderer(renderer)?.let { out += it }
                        if (out.size >= maxResults) return
                    }
                    val keys = node.keys()
                    while (keys.hasNext() && out.size < maxResults) {
                        val key = keys.next()
                        if (key == "videoRenderer" || key == "videoWithContextRenderer") continue
                        collectVideoRenderers(node.opt(key), out, maxResults)
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        if (out.size >= maxResults) break
                        collectVideoRenderers(node.opt(i), out, maxResults)
                    }
                }
            }
        }

        private fun parseVideoRenderer(obj: JSONObject): YouTubeVideoCandidate? {
            val videoId = obj.optString("videoId").trim()
            if (videoId.length < 6) return null

            val title = readTextField(obj.optJSONObject("title"))
                .ifBlank { readTextField(obj.optJSONObject("headline")) }
            if (title.isBlank()) return null

            val channel = readTextField(obj.optJSONObject("ownerText"))
                .ifBlank { readTextField(obj.optJSONObject("longBylineText")) }
                .ifBlank { readTextField(obj.optJSONObject("shortBylineText")) }
                .ifBlank { "YouTube" }

            val viewRaw = readTextField(obj.optJSONObject("viewCountText"))
                .ifBlank { readTextField(obj.optJSONObject("shortViewCountText")) }
            val views = parseViewCount(viewRaw)

            val durationText = readTextField(obj.optJSONObject("lengthText"))
            val durationSec = parseDurationSeconds(durationText)

            val navUrl = obj.optJSONObject("navigationEndpoint")
                ?.optJSONObject("commandMetadata")
                ?.optJSONObject("webCommandMetadata")
                ?.optString("url")
                .orEmpty()
            val isShort = navUrl.contains("/shorts/") || (durationSec in 1..60)

            val badgesJson = obj.optJSONArray("ownerBadges")?.toString().orEmpty()
            val isOfficial = badgesJson.contains("OFFICIAL_ARTIST", ignoreCase = true) ||
                badgesJson.contains("VERIFIED", ignoreCase = true)

            return YouTubeVideoCandidate(
                videoId = videoId,
                title = title,
                channelName = channel,
                viewCount = views,
                formattedViews = formatViewCount(views),
                durationText = durationText.ifBlank { if (isShort) "Short" else "Video" },
                durationSeconds = durationSec,
                isShort = isShort,
                isOfficialChannel = isOfficial
            )
        }

        private fun readTextField(obj: JSONObject?): String {
            if (obj == null) return ""
            val simple = obj.optString("simpleText").trim()
            if (simple.isNotEmpty()) return simple
            val runs = obj.optJSONArray("runs") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until runs.length()) {
                sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
            }
            return sb.toString().trim()
        }
    }
}
