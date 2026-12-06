package com.example.budsai.core.copilot

import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.features.files.LocalSmartFileIndexer
import com.example.budsai.features.files.RankedLocalFileMatch
import com.example.budsai.features.media.YouTubeVideoCandidate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Reusable headless state machine phases for the Universal Cross-App Interactive Co-Pilot.
 */
enum class CoPilotPhase {
    IDLE,
    DISCOVERING,
    PRESENTING_OPTIONS,
    AWAITING_OPTION_CHOICE,
    EXECUTING,
    POST_ACTION_FOLLOWUP
}

/**
 * Active workflow domain managed by [UniversalCoPilotSession].
 */
enum class CoPilotDomain {
    NONE,
    YOUTUBE_MEDIA,
    LOCAL_FILES,
    CHROME_IMAGES,
    CHROME_WEB,
    GEMINI_AI,
    DEEP_READER,
    UNIVERSAL_SCREEN,
    POST_DOWNLOAD,
    WALLPAPER_TARGET
}

/**
 * Screen coordinates for placing a `TYPE_ACCESSIBILITY_OVERLAY` Set-of-Mark `1..6` badge.
 */
data class ScreenBadgeRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

/**
 * Strongly typed payloads attached to each numbered option item.
 */
sealed interface CoPilotOptionPayload {
    data class YouTubePayload(val video: YouTubeVideoCandidate) : CoPilotOptionPayload
    data class LocalFilePayload(
        val match: RankedLocalFileMatch,
        val preferredTargetApp: String = ""
    ) : CoPilotOptionPayload
    data class ScreenNodePayload(
        val nodeLabel: String,
        val packageName: String,
        val bounds: ScreenBadgeRect,
        val isImageTile: Boolean = false
    ) : CoPilotOptionPayload
    data class ActionPayload(
        val actionId: String,
        val data: String = ""
    ) : CoPilotOptionPayload
}

/**
 * A single numbered interactive option presented via TTS + Floating HUD + optional Set-of-Mark badge.
 */
data class CoPilotOptionItem(
    val globalIndex: Int,
    val id: String,
    val title: String,
    val subtitle: String = "",
    val badgeBounds: ScreenBadgeRect? = null,
    val safetyBlocked: Boolean = false,
    val safetyReason: String = "",
    val payload: CoPilotOptionPayload
)

/**
 * Immutable snapshot of the active [UniversalCoPilotSession] observed by HUD, Runtime, and UI.
 */
data class CoPilotSessionSnapshot(
    val phase: CoPilotPhase = CoPilotPhase.IDLE,
    val domain: CoPilotDomain = CoPilotDomain.NONE,
    val headerTitle: String = "",
    val query: String = "",
    val targetAppHint: String = "",
    val allOptions: List<CoPilotOptionItem> = emptyList(),
    val pageOffset: Int = 0,
    val pageSize: Int = 3,
    val spokenSummary: String = "",
    val lastSelectedOption: CoPilotOptionItem? = null,
    val awaitingSafetyConfirmOption: CoPilotOptionItem? = null
) {
    val isActive: Boolean get() = phase != CoPilotPhase.IDLE

    val visibleOptions: List<CoPilotOptionItem>
        get() = allOptions.drop(pageOffset).take(pageSize)

    val hasNextBatch: Boolean
        get() = (pageOffset + pageSize) < allOptions.size

    val hasPreviousBatch: Boolean
        get() = pageOffset > 0
}

/**
 * Single reusable headless state machine powering interactive `Option 1, 2, 3...` selection
 * across YouTube/NewPipe, Local Files/PDFs/Adobe Acrobat, Chrome Images/Web, Gemini AI,
 * Deep Agent Detail Reader, and Universal Any-App Screen Numbering.
 */
class UniversalCoPilotSession {

    private val _snapshot = MutableStateFlow(CoPilotSessionSnapshot())
    val snapshot: StateFlow<CoPilotSessionSnapshot> = _snapshot.asStateFlow()

    fun beginDiscovering(
        domain: CoPilotDomain,
        headerTitle: String,
        query: String,
        targetAppHint: String = ""
    ) {
        _snapshot.value = CoPilotSessionSnapshot(
            phase = CoPilotPhase.DISCOVERING,
            domain = domain,
            headerTitle = headerTitle,
            query = query,
            targetAppHint = targetAppHint
        )
    }

    fun presentOptions(
        domain: CoPilotDomain,
        headerTitle: String,
        query: String,
        options: List<CoPilotOptionItem>,
        pageSize: Int = 3,
        targetAppHint: String = "",
        spokenSummary: String = ""
    ): CoPilotSessionSnapshot {
        val next = CoPilotSessionSnapshot(
            phase = if (options.isEmpty()) CoPilotPhase.IDLE else CoPilotPhase.PRESENTING_OPTIONS,
            domain = if (options.isEmpty()) CoPilotDomain.NONE else domain,
            headerTitle = headerTitle,
            query = query,
            targetAppHint = targetAppHint,
            allOptions = options,
            pageOffset = 0,
            pageSize = pageSize.coerceIn(1, 6),
            spokenSummary = spokenSummary
        )
        _snapshot.value = next
        return next
    }

    fun markAwaitingChoice() {
        val cur = _snapshot.value
        if (cur.phase == CoPilotPhase.PRESENTING_OPTIONS || cur.phase == CoPilotPhase.POST_ACTION_FOLLOWUP) {
            _snapshot.value = cur.copy(phase = CoPilotPhase.AWAITING_OPTION_CHOICE)
        }
    }

    fun markExecuting(selected: CoPilotOptionItem?) {
        val cur = _snapshot.value
        _snapshot.value = cur.copy(
            phase = CoPilotPhase.EXECUTING,
            lastSelectedOption = selected ?: cur.lastSelectedOption,
            awaitingSafetyConfirmOption = null
        )
    }

    fun requireSafetyConfirmation(option: CoPilotOptionItem) {
        val cur = _snapshot.value
        _snapshot.value = cur.copy(
            phase = CoPilotPhase.AWAITING_OPTION_CHOICE,
            awaitingSafetyConfirmOption = option
        )
    }

    fun enterPostActionFollowUp(
        domain: CoPilotDomain,
        headerTitle: String,
        options: List<CoPilotOptionItem>,
        spokenSummary: String
    ): CoPilotSessionSnapshot {
        val next = CoPilotSessionSnapshot(
            phase = CoPilotPhase.POST_ACTION_FOLLOWUP,
            domain = domain,
            headerTitle = headerTitle,
            query = _snapshot.value.query,
            allOptions = options,
            pageOffset = 0,
            pageSize = options.size.coerceIn(1, 6),
            spokenSummary = spokenSummary
        )
        _snapshot.value = next
        return next
    }

    /**
     * Resolves a spoken 1-based option number (`1..6`) against the currently visible batch.
     */
    fun resolveOptionByNumber(optionNumber: Int): CoPilotOptionItem? {
        val visible = _snapshot.value.visibleOptions
        if (optionNumber in 1..visible.size) {
            return visible[optionNumber - 1]
        }
        // Also support global number when paging (e.g., user says "Option 4" on page 2)
        val all = _snapshot.value.allOptions
        return all.getOrNull(optionNumber - 1)
    }

    fun nextBatch(): Boolean {
        val cur = _snapshot.value
        if (!cur.hasNextBatch) return false
        _snapshot.value = cur.copy(
            phase = CoPilotPhase.PRESENTING_OPTIONS,
            pageOffset = cur.pageOffset + cur.pageSize,
            awaitingSafetyConfirmOption = null
        )
        return true
    }

    fun previousBatch(): Boolean {
        val cur = _snapshot.value
        if (!cur.hasPreviousBatch) return false
        _snapshot.value = cur.copy(
            phase = CoPilotPhase.PRESENTING_OPTIONS,
            pageOffset = (cur.pageOffset - cur.pageSize).coerceAtLeast(0),
            awaitingSafetyConfirmOption = null
        )
        return true
    }

    fun reset() {
        _snapshot.value = CoPilotSessionSnapshot()
    }

    /**
     * Builds a crisp, natural bilingual TTS prompt for the currently visible option batch.
     */
    fun buildSpokenOptionsPrompt(languageMode: VoiceLanguageMode = VoiceLanguageMode.HINGLISH): String {
        val snap = _snapshot.value
        val visible = snap.visibleOptions
        if (visible.isEmpty()) return ""
        if (snap.spokenSummary.isNotBlank() && snap.pageOffset == 0) {
            return snap.spokenSummary
        }

        val itemsText = visible.mapIndexed { idx, opt ->
            val displayNum = idx + 1
            val meta = if (opt.subtitle.isNotBlank()) " (${opt.subtitle})" else ""
            "Option $displayNum: ${opt.title.take(64)}$meta"
        }.joinToString(", ")

        val nextSuffix = if (snap.hasNextBatch) {
            when (languageMode) {
                VoiceLanguageMode.ENGLISH -> ", or say Next for more."
                VoiceLanguageMode.HINDI -> ", या और देखने के लिए Next बोलें।"
                VoiceLanguageMode.HINGLISH -> ", ya Next bolein."
            }
        } else {
            when (languageMode) {
                VoiceLanguageMode.ENGLISH -> ". Say Option 1, 2, or Cancel."
                VoiceLanguageMode.HINDI -> "। कृपया Option 1, 2, या Cancel बोलें।"
                VoiceLanguageMode.HINGLISH -> ". Aap Option 1, 2, ya Cancel bolein."
            }
        }

        return when (snap.domain) {
            CoPilotDomain.YOUTUBE_MEDIA -> {
                val intro = when (languageMode) {
                    VoiceLanguageMode.ENGLISH -> "Top most-viewed results for ${snap.query}."
                    VoiceLanguageMode.HINDI -> "${snap.query} के टॉप मोस्ट-व्यूड नतीजे मिले हैं।"
                    VoiceLanguageMode.HINGLISH -> "${snap.query} ke top most-viewed gaane mile hain."
                }
                "$intro $itemsText$nextSuffix"
            }

            CoPilotDomain.LOCAL_FILES -> {
                val appPhrase = snap.targetAppHint.takeIf { it.isNotBlank() }
                val intro = when (languageMode) {
                    VoiceLanguageMode.ENGLISH -> "Found ${snap.allOptions.size} matching files."
                    VoiceLanguageMode.HINDI -> "मुझे ${snap.allOptions.size} मिलती-जुलती फाइलें मिली हैं।"
                    VoiceLanguageMode.HINGLISH -> "Mujhe ${snap.allOptions.size} matching files mili hain."
                }
                val ask = if (appPhrase != null) {
                    when (languageMode) {
                        VoiceLanguageMode.ENGLISH -> " Which option should I open in $appPhrase?"
                        VoiceLanguageMode.HINDI -> " कौन सा ऑप्शन $appPhrase में खोलूँ?"
                        VoiceLanguageMode.HINGLISH -> " Kaunsa option $appPhrase mein kholun?"
                    }
                } else nextSuffix
                "$intro $itemsText.$ask"
            }

            CoPilotDomain.CHROME_IMAGES -> {
                when (languageMode) {
                    VoiceLanguageMode.ENGLISH ->
                        "Images loaded and numbered 1 to ${visible.size}. Say Number 2 download, Number 1 open, Scroll down, Share, or Show options."
                    VoiceLanguageMode.HINDI ->
                        "इमेजेज़ 1 से ${visible.size} तक नंबर हो गई हैं। Number 2 download karo, Number 1 kholo, Neeche scroll karo, ya Options batao बोलें।"
                    VoiceLanguageMode.HINGLISH ->
                        "Images par 1 se ${visible.size} numbers lag gaye hain. Number 2 download karo, Number 1 kholo, Neeche scroll karo, Share karo, ya Options batao bolein."
                }
            }

            CoPilotDomain.UNIVERSAL_SCREEN, CoPilotDomain.CHROME_WEB -> {
                val top3Summary = visible.take(3).mapIndexed { idx, opt ->
                    "${idx + 1}: ${opt.title.take(38)}"
                }.joinToString(", ")
                when (languageMode) {
                    VoiceLanguageMode.ENGLISH ->
                        "Numbered ${visible.size} items on screen. $top3Summary. Say Option 1 to ${visible.size}, Read details, Scroll down, or Cancel."
                    else ->
                        "Screen par ${visible.size} options number ho gaye hain. $top3Summary. Option 1 se ${visible.size}, Details padho, Neeche scroll karo, ya Cancel bolein."
                }
            }

            else -> "$itemsText$nextSuffix"
        }
    }

    companion object {
        fun buildYouTubeOptions(videos: List<YouTubeVideoCandidate>): List<CoPilotOptionItem> {
            return videos.mapIndexed { idx, video ->
                val viewsPart = video.formattedViews.takeIf { it.isNotBlank() }?.let { "$it views" }.orEmpty()
                val subtitle = listOf(viewsPart, video.channelName.take(22)).filter { it.isNotBlank() }.joinToString(" • ")
                CoPilotOptionItem(
                    globalIndex = idx,
                    id = "yt_${video.videoId}",
                    title = video.title,
                    subtitle = subtitle,
                    payload = CoPilotOptionPayload.YouTubePayload(video)
                )
            }
        }

        fun buildLocalFileOptions(
            matches: List<RankedLocalFileMatch>,
            preferredTargetApp: String = ""
        ): List<CoPilotOptionItem> {
            return matches.mapIndexed { idx, match ->
                val size = LocalSmartFileIndexer.formatFileSize(match.file.sizeBytes)
                val subtitle = "${match.file.parentFolder}, $size"
                CoPilotOptionItem(
                    globalIndex = idx,
                    id = "file_${match.file.uriString.hashCode()}_$idx",
                    title = match.file.displayName,
                    subtitle = subtitle,
                    payload = CoPilotOptionPayload.LocalFilePayload(match, preferredTargetApp)
                )
            }
        }
    }
}
