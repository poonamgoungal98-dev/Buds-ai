package com.example.budsai

import com.example.budsai.core.copilot.CoPilotDomain
import com.example.budsai.core.copilot.CoPilotOptionItem
import com.example.budsai.core.copilot.CoPilotOptionPayload
import com.example.budsai.core.copilot.CoPilotPhase
import com.example.budsai.core.copilot.ScreenBadgeRect
import com.example.budsai.core.copilot.UniversalCoPilotSession
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.features.files.IndexedLocalFile
import com.example.budsai.features.files.LocalFileCategory
import com.example.budsai.features.files.RankedLocalFileMatch
import com.example.budsai.features.media.YouTubeVideoCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Core Unit Test suite for [UniversalCoPilotSession] verifying full headless state transitions,
 * batch paging (`1..3` -> `4..6`), safety confirmation gates, multilingual Hinglish/Hindi/English
 * spoken prompt formatting, and typed option payload builders.
 */
class UniversalCoPilotSessionTest {

    private fun sampleYouTubeVideos(count: Int = 6): List<YouTubeVideoCandidate> = (1..count).map { idx ->
        YouTubeVideoCandidate(
            videoId = "yt_$idx",
            title = "Track $idx Official Audio",
            channelName = "T-Series",
            viewCount = (700_000_000L / idx),
            formattedViews = "${700 / idx}M",
            durationText = "4:1$idx",
            durationSeconds = 250 + idx,
            isShort = false,
            isOfficialChannel = true
        )
    }

    private fun sampleLocalFileMatches(count: Int = 5): List<RankedLocalFileMatch> = (1..count).map { idx ->
        RankedLocalFileMatch(
            file = IndexedLocalFile(
                uriString = "content://media/external/file/$idx",
                displayName = "Zoology_Unit_$idx.pdf",
                normalizedName = "zoology_unit_$idx.pdf",
                extension = "pdf",
                category = LocalFileCategory.PDF,
                sizeBytes = 1_500_000L * idx,
                lastModifiedMs = 1_700_000_000_000L + idx,
                parentFolder = "Downloads",
                source = "MediaStore"
            ),
            matchPercent = 98 - idx,
            rawScore = 0.98f - (idx * 0.02f)
        )
    }

    @Test
    fun stateMachineLifecycle_transitionsCleanlyFromIdleThroughFollowUpAndReset() {
        val session = UniversalCoPilotSession()
        assertEquals(CoPilotPhase.IDLE, session.snapshot.value.phase)
        assertFalse(session.snapshot.value.isActive)

        // markAwaitingChoice from IDLE is a safe no-op
        session.markAwaitingChoice()
        assertEquals(CoPilotPhase.IDLE, session.snapshot.value.phase)

        // 1. DISCOVERING
        session.beginDiscovering(
            domain = CoPilotDomain.YOUTUBE_MEDIA,
            headerTitle = "Searching YouTube",
            query = "Arijit Singh"
        )
        assertEquals(CoPilotPhase.DISCOVERING, session.snapshot.value.phase)
        assertTrue(session.snapshot.value.isActive)

        // 2. PRESENTING_OPTIONS
        val options = UniversalCoPilotSession.buildYouTubeOptions(sampleYouTubeVideos(6))
        val presented = session.presentOptions(
            domain = CoPilotDomain.YOUTUBE_MEDIA,
            headerTitle = "YouTube Top Viewed",
            query = "Arijit Singh",
            options = options,
            pageSize = 3
        )
        assertEquals(CoPilotPhase.PRESENTING_OPTIONS, presented.phase)
        assertEquals(3, presented.visibleOptions.size)

        // 3. AWAITING_OPTION_CHOICE
        session.markAwaitingChoice()
        assertEquals(CoPilotPhase.AWAITING_OPTION_CHOICE, session.snapshot.value.phase)

        // 4. EXECUTING
        val selected = session.resolveOptionByNumber(2)
        assertNotNull(selected)
        session.markExecuting(selected)
        assertEquals(CoPilotPhase.EXECUTING, session.snapshot.value.phase)
        assertEquals(selected, session.snapshot.value.lastSelectedOption)

        // 5. POST_ACTION_FOLLOWUP -> AWAITING_OPTION_CHOICE
        val followUp = listOf(
            CoPilotOptionItem(0, "fu_1", "Open", payload = CoPilotOptionPayload.ActionPayload("OPEN"))
        )
        session.enterPostActionFollowUp(
            domain = CoPilotDomain.POST_DOWNLOAD,
            headerTitle = "Follow-Up",
            options = followUp,
            spokenSummary = "Kya kholna hai?"
        )
        assertEquals(CoPilotPhase.POST_ACTION_FOLLOWUP, session.snapshot.value.phase)
        session.markAwaitingChoice()
        assertEquals(CoPilotPhase.AWAITING_OPTION_CHOICE, session.snapshot.value.phase)

        // 6. Reset back to IDLE
        session.reset()
        assertEquals(CoPilotPhase.IDLE, session.snapshot.value.phase)
        assertEquals(CoPilotDomain.NONE, session.snapshot.value.domain)
        assertFalse(session.snapshot.value.isActive)
    }

    @Test
    fun presentOptions_emptyListResetsToIdle_andClampsPageSize() {
        val session = UniversalCoPilotSession()
        val emptySnap = session.presentOptions(
            domain = CoPilotDomain.LOCAL_FILES,
            headerTitle = "No Files",
            query = "missing",
            options = emptyList(),
            pageSize = 3
        )
        assertEquals(CoPilotPhase.IDLE, emptySnap.phase)
        assertEquals(CoPilotDomain.NONE, emptySnap.domain)
        assertEquals("", session.buildSpokenOptionsPrompt(VoiceLanguageMode.HINGLISH))

        val options = UniversalCoPilotSession.buildYouTubeOptions(sampleYouTubeVideos(6))
        val clampedHigh = session.presentOptions(
            domain = CoPilotDomain.YOUTUBE_MEDIA,
            headerTitle = "All",
            query = "test",
            options = options,
            pageSize = 99
        )
        assertEquals(6, clampedHigh.pageSize)

        val clampedLow = session.presentOptions(
            domain = CoPilotDomain.YOUTUBE_MEDIA,
            headerTitle = "One",
            query = "test",
            options = options,
            pageSize = 0
        )
        assertEquals(1, clampedLow.pageSize)
    }

    @Test
    fun pagingAndOptionResolution_supportsVisibleBatchAndGlobalIndexFallback() {
        val session = UniversalCoPilotSession()
        val options = UniversalCoPilotSession.buildYouTubeOptions(sampleYouTubeVideos(6))
        session.presentOptions(
            domain = CoPilotDomain.YOUTUBE_MEDIA,
            headerTitle = "YouTube",
            query = "Tamma Tamma",
            options = options,
            pageSize = 3
        )

        // Page 1: options 1..3 visible
        assertFalse(session.previousBatch())
        assertTrue(session.snapshot.value.hasNextBatch)
        assertFalse(session.snapshot.value.hasPreviousBatch)
        assertEquals("yt_yt_1", session.resolveOptionByNumber(1)?.id)
        assertEquals("yt_yt_3", session.resolveOptionByNumber(3)?.id)
        // Global fallback works even from page 1 (e.g. "Option 5")
        assertEquals("yt_yt_5", session.resolveOptionByNumber(5)?.id)
        assertNull(session.resolveOptionByNumber(0))
        assertNull(session.resolveOptionByNumber(9))

        // Page 2: options 4..6 visible as relative 1..3
        assertTrue(session.nextBatch())
        assertEquals(CoPilotPhase.PRESENTING_OPTIONS, session.snapshot.value.phase)
        assertEquals(3, session.snapshot.value.pageOffset)
        assertFalse(session.snapshot.value.hasNextBatch)
        assertTrue(session.snapshot.value.hasPreviousBatch)
        assertEquals("yt_yt_4", session.resolveOptionByNumber(1)?.id)
        assertEquals("yt_yt_6", session.resolveOptionByNumber(3)?.id)
        assertFalse(session.nextBatch())

        // Back to Page 1
        assertTrue(session.previousBatch())
        assertEquals(0, session.snapshot.value.pageOffset)
        assertEquals("yt_yt_1", session.resolveOptionByNumber(1)?.id)
    }

    @Test
    fun safetyConfirmationGate_tracksAndClearsAwaitingSafetyOption() {
        val session = UniversalCoPilotSession()
        val riskyOption = CoPilotOptionItem(
            globalIndex = 0,
            id = "screen_pay_1",
            title = "Pay ₹999 Now",
            subtitle = "Safety confirm required",
            badgeBounds = ScreenBadgeRect(20, 200, 900, 320),
            safetyBlocked = true,
            safetyReason = "Financial UPI action",
            payload = CoPilotOptionPayload.ScreenNodePayload(
                nodeLabel = "Pay ₹999 Now",
                packageName = "com.example.shop",
                bounds = ScreenBadgeRect(20, 200, 900, 320)
            )
        )
        session.presentOptions(
            domain = CoPilotDomain.UNIVERSAL_SCREEN,
            headerTitle = "Screen Options",
            query = "shop",
            options = listOf(riskyOption),
            pageSize = 6
        )

        session.requireSafetyConfirmation(riskyOption)
        assertEquals(CoPilotPhase.AWAITING_OPTION_CHOICE, session.snapshot.value.phase)
        assertEquals(riskyOption, session.snapshot.value.awaitingSafetyConfirmOption)

        // Marking executing after user confirmation clears awaitingSafetyConfirmOption
        session.markExecuting(riskyOption)
        assertNull(session.snapshot.value.awaitingSafetyConfirmOption)
        assertEquals(CoPilotPhase.EXECUTING, session.snapshot.value.phase)
    }

    @Test
    fun buildSpokenOptionsPrompt_generatesLocalizedHinglishHindiAndEnglishPrompts() {
        val session = UniversalCoPilotSession()

        // 1. YouTube Media (Hinglish, Hindi, English)
        val ytOptions = UniversalCoPilotSession.buildYouTubeOptions(sampleYouTubeVideos(6))
        session.presentOptions(
            domain = CoPilotDomain.YOUTUBE_MEDIA,
            headerTitle = "YouTube",
            query = "Kesariya",
            options = ytOptions,
            pageSize = 3
        )
        val ytHinglish = session.buildSpokenOptionsPrompt(VoiceLanguageMode.HINGLISH)
        assertTrue(ytHinglish.contains("Kesariya ke top most-viewed"))
        assertTrue(ytHinglish.contains("Option 1: Track 1 Official Audio"))
        assertTrue(ytHinglish.contains("Next bolein"))

        val ytHindi = session.buildSpokenOptionsPrompt(VoiceLanguageMode.HINDI)
        assertTrue(ytHindi.contains("टॉप मोस्ट-व्यूड"))
        assertTrue(ytHindi.contains("Next बोलें"))

        val ytEnglish = session.buildSpokenOptionsPrompt(VoiceLanguageMode.ENGLISH)
        assertTrue(ytEnglish.contains("Top most-viewed results for Kesariya"))
        assertTrue(ytEnglish.contains("say Next for more"))

        // 2. Local Files with explicit target app hint (Adobe Acrobat)
        val fileOptions = UniversalCoPilotSession.buildLocalFileOptions(
            matches = sampleLocalFileMatches(3),
            preferredTargetApp = "Adobe Acrobat"
        )
        assertEquals("Zoology_Unit_1.pdf", fileOptions.first().title)
        assertTrue(fileOptions.first().subtitle.contains("Downloads"))
        session.presentOptions(
            domain = CoPilotDomain.LOCAL_FILES,
            headerTitle = "Open in Adobe Acrobat",
            query = "zoology",
            options = fileOptions,
            pageSize = 3,
            targetAppHint = "Adobe Acrobat"
        )
        assertTrue(session.buildSpokenOptionsPrompt(VoiceLanguageMode.HINGLISH).contains("Adobe Acrobat mein kholun"))
        assertTrue(session.buildSpokenOptionsPrompt(VoiceLanguageMode.HINDI).contains("Adobe Acrobat में खोलूँ"))
        assertTrue(session.buildSpokenOptionsPrompt(VoiceLanguageMode.ENGLISH).contains("open in Adobe Acrobat"))

        // 3. Chrome Images prompt
        val imageItems = listOf(
            CoPilotOptionItem(
                globalIndex = 0,
                id = "img_1",
                title = "Sunset Beach",
                badgeBounds = ScreenBadgeRect(10, 200, 400, 600),
                payload = CoPilotOptionPayload.ScreenNodePayload(
                    nodeLabel = "Sunset Beach",
                    packageName = "com.android.chrome",
                    bounds = ScreenBadgeRect(10, 200, 400, 600),
                    isImageTile = true
                )
            )
        )
        session.presentOptions(
            domain = CoPilotDomain.CHROME_IMAGES,
            headerTitle = "Chrome Images",
            query = "sunset",
            options = imageItems,
            pageSize = 6
        )
        assertTrue(session.buildSpokenOptionsPrompt(VoiceLanguageMode.HINGLISH).contains("Number 2 download karo"))
        assertTrue(session.buildSpokenOptionsPrompt(VoiceLanguageMode.HINDI).contains("इमेजेज़ 1 से 1"))
        assertTrue(session.buildSpokenOptionsPrompt(VoiceLanguageMode.ENGLISH).contains("Images loaded and numbered 1 to 1"))

        // 4. Custom spokenSummary overrides page 0 only, falls back to dynamic batch text on page 2
        session.presentOptions(
            domain = CoPilotDomain.YOUTUBE_MEDIA,
            headerTitle = "Custom",
            query = "test",
            options = ytOptions,
            pageSize = 3,
            spokenSummary = "Custom page 1 summary"
        )
        assertEquals("Custom page 1 summary", session.buildSpokenOptionsPrompt(VoiceLanguageMode.HINGLISH))
        assertTrue(session.nextBatch())
        assertTrue(session.buildSpokenOptionsPrompt(VoiceLanguageMode.HINGLISH).contains("Track 4 Official Audio"))
    }
}
