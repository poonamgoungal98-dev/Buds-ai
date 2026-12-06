package com.example.budsai

import com.example.budsai.core.command.WorkingContextMemory
import com.example.budsai.core.copilot.CoPilotChoiceAction
import com.example.budsai.core.copilot.CoPilotDomain
import com.example.budsai.core.copilot.CoPilotPhase
import com.example.budsai.core.copilot.OptionChoiceParser
import com.example.budsai.core.copilot.TargetAppFileIntentParser
import com.example.budsai.core.copilot.UniversalCoPilotCoordinator
import com.example.budsai.core.copilot.UniversalCoPilotSession
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.features.automation.UiNodeSnapshot
import com.example.budsai.features.automation.UniversalScreenNumberingScanner
import com.example.budsai.features.copilot.ChromeInteractiveMediaAgent
import com.example.budsai.features.copilot.DeepAgentDetailReader
import com.example.budsai.features.copilot.DeepReadMode
import com.example.budsai.features.copilot.GeminiAppCoPilotAgent
import com.example.budsai.features.copilot.GeminiAutomationDriver
import com.example.budsai.features.copilot.GeminiAutomationPhase
import com.example.budsai.features.files.LocalSmartFileIndexer
import com.example.budsai.features.media.ActionOutcome
import com.example.budsai.features.media.YouTubeSmartSearchEngine
import com.example.budsai.features.media.YouTubeVideoCandidate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Comprehensive JVM unit test suite for the BUDS AI **Universal Cross-App Interactive Co-Pilot
 * (`Option 1, 2, 3...`) & Deep Agent Reader** framework.
 */
class UniversalCoPilotFrameworkTest {

    // ============================================================================================
    // 1. OptionChoiceParser — Bilingual Hindi / Hinglish / English + Combined Actions
    // ============================================================================================

    @Test
    fun optionChoiceParser_parsesHindiHinglishEnglishOrdinalsAndCombinedActions() {
        val p1 = OptionChoiceParser.parse("pehla")
        assertNotNull(p1)
        assertEquals(1, p1!!.optionNumber)
        assertEquals(CoPilotChoiceAction.SELECT_DEFAULT, p1.action)

        val p2 = OptionChoiceParser.parse("Option 2 play karo")
        assertNotNull(p2)
        assertEquals(2, p2!!.optionNumber)
        assertEquals(CoPilotChoiceAction.PLAY, p2.action)

        val p3 = OptionChoiceParser.parse("Number 3 download karo")
        assertNotNull(p3)
        assertEquals(3, p3!!.optionNumber)
        assertEquals(CoPilotChoiceAction.DOWNLOAD, p3.action)

        val p4 = OptionChoiceParser.parse("1 Adobe mein kholo")
        assertNotNull(p4)
        assertEquals(1, p4!!.optionNumber)
        assertEquals(CoPilotChoiceAction.OPEN_IN_APP, p4.action)
        assertEquals("Adobe Acrobat", p4.targetAppHint)

        val p5 = OptionChoiceParser.parse("Option 1 details mein padho")
        assertNotNull(p5)
        assertEquals(1, p5!!.optionNumber)
        assertEquals(CoPilotChoiceAction.READ_DETAILS, p5.action)

        val p6 = OptionChoiceParser.parse("छठा")
        assertNotNull(p6)
        assertEquals(6, p6!!.optionNumber)

        assertEquals(CoPilotChoiceAction.NEXT_BATCH, OptionChoiceParser.parse("Aur dikhao")?.action)
        assertEquals(CoPilotChoiceAction.PREVIOUS_BATCH, OptionChoiceParser.parse("Pichhla")?.action)
        assertEquals(CoPilotChoiceAction.CANCEL, OptionChoiceParser.parse("Band karo")?.action)
        assertEquals(CoPilotChoiceAction.WALLPAPER_LOCK, OptionChoiceParser.parse("Lock screen")?.action)
        assertEquals(CoPilotChoiceAction.WALLPAPER_BOTH, OptionChoiceParser.parse("Dono")?.action)

        val wa = OptionChoiceParser.parse("WhatsApp par Rahul ko bhejo")
        assertNotNull(wa)
        assertEquals(CoPilotChoiceAction.WHATSAPP_SEND, wa!!.action)
        assertEquals("Rahul", wa.extraPayload)
    }

    @Test
    fun optionChoiceParser_hindiDoAuxiliaryGuard_neverConfusesVerbWithNumberTwo() {
        val downloadVerb = OptionChoiceParser.parse("download kar do")
        assertNotNull(downloadVerb)
        assertNull("Verb auxiliary 'kar do' must NOT extract optionNumber = 2", downloadVerb!!.optionNumber)
        assertEquals(CoPilotChoiceAction.DOWNLOAD, downloadVerb.action)

        val explicitTwo = OptionChoiceParser.parse("do number")
        assertNotNull(explicitTwo)
        assertEquals(2, explicitTwo!!.optionNumber)
    }

    // ============================================================================================
    // 2. YouTube Multi-Option Ranking + Session Paging + WorkingContextMemory Follow-Up
    // ============================================================================================

    @Test
    fun youtubeTopViewedRankingAndSessionPaging_surfacesTop3ThenBatch4To6() {
        val rawCandidates = listOf(
            YouTubeVideoCandidate("vid_short", "Kesariya #shorts status", "StatusHub", 18_000_000L, "18M", "0:28", 28, isShort = true, isOfficialChannel = false),
            YouTubeVideoCandidate("vid_cover", "Kesariya Guitar Cover by Fan", "IndieCover", 4_000_000L, "4M", "3:45", 225, isShort = false, isOfficialChannel = false),
            YouTubeVideoCandidate("vid_official", "Kesariya - Full Video | Arijit Singh | Official", "Sony Music India", 610_000_000L, "610M", "4:28", 268, isShort = false, isOfficialChannel = true),
            YouTubeVideoCandidate("vid_audio", "Kesariya Audio | Brahmastra | Arijit Singh", "Sony Music India", 215_000_000L, "215M", "4:28", 268, isShort = false, isOfficialChannel = true),
            YouTubeVideoCandidate("vid_live", "Kesariya Live Concert Arijit Singh", "LiveStage", 45_000_000L, "45M", "5:10", 310, isShort = false, isOfficialChannel = false),
            YouTubeVideoCandidate("vid_lyric", "Kesariya Lyrical Song Arijit Singh", "T-Series", 120_000_000L, "120M", "4:29", 269, isShort = false, isOfficialChannel = true),
            YouTubeVideoCandidate("vid_lofi", "Kesariya Slowed Reverb Lofi", "ChillBeats", 12_000_000L, "12M", "5:00", 300, isShort = false, isOfficialChannel = false)
        )

        val ranked = YouTubeSmartSearchEngine.scoreAndRankCandidates(
            candidates = rawCandidates,
            query = "Kesariya Arijit Singh",
            limit = 6
        )
        assertEquals(6, ranked.size)
        assertEquals("vid_official", ranked.first().videoId)

        val session = UniversalCoPilotSession()
        val options = UniversalCoPilotSession.buildYouTubeOptions(ranked)
        val snap1 = session.presentOptions(
            domain = CoPilotDomain.YOUTUBE_MEDIA,
            headerTitle = "YouTube Top Viewed",
            query = "Kesariya Arijit Singh",
            options = options,
            pageSize = 3
        )
        assertEquals(CoPilotPhase.PRESENTING_OPTIONS, snap1.phase)
        assertEquals(3, snap1.visibleOptions.size)
        assertTrue(snap1.hasNextBatch)
        assertEquals("yt_vid_official", session.resolveOptionByNumber(1)?.id)

        val prompt = session.buildSpokenOptionsPrompt(VoiceLanguageMode.HINGLISH)
        assertTrue(prompt.contains("Option 1:"))
        assertTrue(prompt.contains("Next"))

        // Advance to batch #4–#6
        assertTrue(session.nextBatch())
        val snap2 = session.snapshot.value
        assertEquals(3, snap2.pageOffset)
        assertEquals(3, snap2.visibleOptions.size)
        assertTrue(snap2.hasPreviousBatch)
        assertFalse(snap2.hasNextBatch)

        // WorkingContextMemory follow-up cycling ("Agla option chalao")
        val memory = WorkingContextMemory()
        memory.recordRankedYouTubeOptions(ranked, selectedIndex = 0)
        val nextVid = memory.selectNextRankedYouTubeVideo()
        assertNotNull(nextVid)
        assertEquals(ranked[1].videoId, nextVid!!.videoId)
        assertTrue(UniversalCoPilotCoordinator.isPlayNextYouTubeOptionPhrase("agla option chalao"))
    }

    // ============================================================================================
    // 3. Universal Target-App + File Co-Pilot Parser & MIME Resolver
    // ============================================================================================

    @Test
    fun targetAppFileIntentParser_parsesExplicitViewerAppAndFileQuery() {
        val adobe = TargetAppFileIntentParser.parse("Adobe Acrobat me zoology pdf khole")
        assertNotNull(adobe)
        assertEquals("Adobe Acrobat", adobe!!.targetAppLabel)
        assertEquals("com.adobe.reader", adobe.preferredPackage)
        assertEquals("zoology", adobe.fileQuery)
        assertEquals("PDF", adobe.fileTypeHint)

        val gFiles = TargetAppFileIntentParser.parse("Google Files mein biology notes dikhao")
        assertNotNull(gFiles)
        assertEquals("Google Files", gFiles!!.targetAppLabel)
        assertEquals("com.google.android.apps.nbu.files", gFiles.preferredPackage)
        assertEquals("biology notes", gFiles.fileQuery)

        val mx = TargetAppFileIntentParser.parse("MX Player mein avengers movie chalao")
        assertNotNull(mx)
        assertEquals("MX Player", mx!!.targetAppLabel)
        assertEquals("com.mxtech.videoplayer.ad", mx.preferredPackage)
        assertEquals("VIDEO", mx.fileTypeHint)

        val budsReader = TargetAppFileIntentParser.parse("BUDS Reader mein unit 3 pdf kholo")
        assertNotNull(budsReader)
        assertTrue(budsReader!!.useBuiltInBudsReader)
        assertEquals("unit 3", budsReader.fileQuery)

        // Plain app launch without file target must return null so AppLauncher handles it directly
        assertNull(TargetAppFileIntentParser.parse("open Adobe Acrobat"))

        // MIME type helper verification
        assertEquals("application/pdf", LocalSmartFileIndexer.mimeTypeForExtension("pdf"))
        assertEquals("video/*", LocalSmartFileIndexer.mimeTypeForExtension("mp4"))
        assertEquals("audio/*", LocalSmartFileIndexer.mimeTypeForExtension("mp3"))
    }

    // ============================================================================================
    // 4. Chrome Visual Image & Web Co-Pilot + Set-of-Mark Image Tile Filtering
    // ============================================================================================

    @Test
    fun chromeInteractiveMediaAgent_parsesIntentsMatchesMenusAndFiltersImageTiles() {
        val imgIntent = ChromeInteractiveMediaAgent.parseChromeIntent("Chrome par cat image search kare phir download kare")
        assertNotNull(imgIntent)
        assertEquals("cat", imgIntent!!.query)
        assertTrue(imgIntent.isImageSearch)
        assertTrue(imgIntent.autoDownloadFlowHint)

        val webIntent = ChromeInteractiveMediaAgent.parseChromeIntent("Chrome par BSc zoology syllabus search karo")
        assertNotNull(webIntent)
        assertFalse(webIntent!!.isImageSearch)
        assertTrue(webIntent.query.contains("zoology"))

        // Multilingual Download menu fuzzy matching (English & Hindi)
        assertEquals(
            "Download image",
            ChromeInteractiveMediaAgent.matchChromeDownloadMenuItem(
                listOf("Open image in new tab", "Preview image", "Download image", "Share image")
            )
        )
        assertEquals(
            "इमेज डाउनलोड करें",
            ChromeInteractiveMediaAgent.matchChromeDownloadMenuItem(
                listOf("नए टैब में खोलें", "इमेज डाउनलोड करें", "शेयर करें")
            )
        )

        // "Download file again?" dialog auto-confirm button match
        assertEquals(
            "Download",
            ChromeInteractiveMediaAgent.matchDownloadAgainConfirmButton(
                listOf("Download file again?", "cat.jpg already exists", "Cancel", "Download")
            )
        )

        // Chrome image tile scanner must filter out <120px icons & chrome noise, keeping top >=120px tiles
        val chromeNodes = listOf(
            UiNodeSnapshot(1, text = "Google", className = "android.widget.ImageView", isClickable = true, boundsLeft = 20, boundsTop = 140, boundsRight = 220, boundsBottom = 300),
            UiNodeSnapshot(2, text = "Tiny icon", className = "android.widget.ImageView", isClickable = true, boundsLeft = 20, boundsTop = 260, boundsRight = 90, boundsBottom = 320),
            UiNodeSnapshot(3, contentDescription = "Cute Orange Cat", className = "android.widget.ImageView", isClickable = true, boundsLeft = 20, boundsTop = 300, boundsRight = 500, boundsBottom = 680, centerX = 260f, centerY = 490f),
            UiNodeSnapshot(4, contentDescription = "White Kitten HD", className = "android.widget.ImageView", isClickable = true, boundsLeft = 520, boundsTop = 300, boundsRight = 1040, boundsBottom = 680, centerX = 780f, centerY = 490f),
            UiNodeSnapshot(5, contentDescription = "Sleeping Tabby Cat", className = "android.widget.ImageView", isClickable = true, boundsLeft = 20, boundsTop = 700, boundsRight = 500, boundsBottom = 1080, centerX = 260f, centerY = 890f)
        )
        val scanned = UniversalScreenNumberingScanner.scanVisibleTargets(
            nodes = chromeNodes,
            packageName = ChromeInteractiveMediaAgent.CHROME_PACKAGE,
            chromeImageMode = true
        )
        assertEquals(3, scanned.size)
        assertEquals(1, scanned[0].number)
        assertEquals("Cute Orange Cat", scanned[0].label)
        assertEquals(2, scanned[1].number)
        assertEquals("White Kitten HD", scanned[1].label)
        assertEquals(3, scanned[2].number)
        assertEquals("Sleeping Tabby Cat", scanned[2].label)

        // Post-download & wallpaper target follow-up options
        assertEquals(3, ChromeInteractiveMediaAgent.buildPostDownloadFollowUpOptions("content://img/1").size)
        assertEquals(3, ChromeInteractiveMediaAgent.buildWallpaperTargetOptions("content://img/1").size)
    }

    // ============================================================================================
    // 5. Gemini AI Co-Pilot Streaming Stabilization & Deep Agent Detail Reader
    // ============================================================================================

    @Test
    fun geminiAppCoPilotAgent_streamsUntilStableAndExtractsCleanAnswer() = runBlocking {
        val parsed = GeminiAppCoPilotAgent.parseAiSearchIntent("Gemini par photosynthesis search karo")
        assertNotNull(parsed)
        assertEquals("Gemini", parsed!!.targetAppName)
        assertEquals("photosynthesis", parsed.query)

        val gpt = GeminiAppCoPilotAgent.parseAiSearchIntent("ChatGPT par Kotlin coroutines search karo")
        assertNotNull(gpt)
        assertEquals("ChatGPT", gpt!!.targetAppName)

        // Simulate progressive streaming frames then 3 identical stable frames
        val frames = listOf(
            listOf("Ask Gemini", "New chat"), // baseline before typing
            listOf("Ask Gemini", "photosynthesis", "Photosynthesis is the process"),
            listOf("Ask Gemini", "photosynthesis", "Photosynthesis is the process by which green plants convert sunlight into chemical energy."),
            listOf("Ask Gemini", "photosynthesis", "Photosynthesis is the process by which green plants convert sunlight into chemical energy."),
            listOf("Ask Gemini", "photosynthesis", "Photosynthesis is the process by which green plants convert sunlight into chemical energy."),
            listOf("Ask Gemini", "photosynthesis", "Photosynthesis is the process by which green plants convert sunlight into chemical energy.")
        )
        var frameIdx = 0
        val fakeDriver = object : GeminiAutomationDriver {
            override fun launchTargetAiApp(preferredPackage: String, fallbackAppName: String, query: String): Boolean = true
            override fun typeAndSendPrompt(query: String): ActionOutcome = ActionOutcome(true, "Sent")
            override fun readCurrentScreenBlocks(): List<String> {
                val res = frames[frameIdx.coerceAtMost(frames.lastIndex)]
                frameIdx++
                return res
            }
        }

        val memory = WorkingContextMemory()
        val agent = GeminiAppCoPilotAgent(fakeDriver, memory)
        val result = agent.runSearchAndReadFlow(
            intent = parsed,
            launchDelayMs = 0L,
            pollIntervalMs = 1L,
            stablePollsRequired = 3,
            maxWaitMs = 5_000L
        )

        assertTrue(result.success)
        assertEquals(GeminiAutomationPhase.ANSWER_READY, result.phase)
        assertTrue(result.extractedAnswer.contains("green plants convert sunlight"))
        assertFalse(result.extractedAnswer.contains("Ask Gemini"))
        assertEquals(3, result.followUpOptions.size)
        assertEquals(result.extractedAnswer, memory.snapshot.value.lastAiAnswerText)
    }

    @Test
    fun deepAgentDetailReader_parsesIntentsDeduplicatesChromeAndChunksCleanly() {
        assertEquals(DeepReadMode.FULL_DETAIL, DeepAgentDetailReader.parseDeepReadIntent("Ise details mein padho"))
        assertEquals(DeepReadMode.SUMMARY, DeepAgentDetailReader.parseDeepReadIntent("Summary batao"))
        assertEquals(DeepReadMode.NEXT_PAGE, DeepAgentDetailReader.parseDeepReadIntent("Agla page padho"))

        val cleaned = DeepAgentDetailReader.cleanAndDeduplicateScreenText(
            listOf(
                "Back", "Share", "12:45 PM", "1 / 24",
                "Cell biology explains the structure and function of living cells.",
                "Cell biology explains the structure and function of living cells.",
                "Mitochondria generate most of the cell's supply of ATP energy."
            )
        )
        assertFalse(cleaned.contains("12:45 PM"))
        assertFalse(cleaned.contains("Share"))
        assertTrue(cleaned.contains("Mitochondria generate"))

        val longArticle = (1..8).joinToString(" ") { idx ->
            "Paragraph sentence number $idx describes key biological mechanisms for exam revision."
        }
        val chunks = DeepAgentDetailReader.chunkForInteractiveReading(longArticle, maxChunkChars = 220)
        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.length <= 220 })

        val summary = DeepAgentDetailReader.buildQuickSummary(longArticle)
        assertTrue(summary.length <= 380)
        assertTrue(summary.contains("sentence number 1"))
    }

    // ============================================================================================
    // 6. Universal Any-App Screen Numbering & Hard Safety Guardrail Enforcement
    // ============================================================================================

    @Test
    fun universalScreenNumbering_tagsFinancialDeleteUninstallAndApkItemsAsSafetyBlocked() {
        assertTrue(UniversalCoPilotCoordinator.isUniversalScreenNumberingTrigger("Options dikhao"))
        assertTrue(UniversalCoPilotCoordinator.isUniversalScreenNumberingTrigger("Screen par numbers lagao"))

        val mixedScreenNodes = listOf(
            UiNodeSnapshot(1, text = "Zoology Unit 4 Notes.pdf", isClickable = true, boundsLeft = 20, boundsTop = 180, boundsRight = 980, boundsBottom = 290, centerX = 500f, centerY = 235f),
            UiNodeSnapshot(2, text = "Pay ₹500 via UPI", isClickable = true, boundsLeft = 20, boundsTop = 310, boundsRight = 980, boundsBottom = 420, centerX = 500f, centerY = 365f),
            UiNodeSnapshot(3, text = "Delete Account Permanently", isClickable = true, boundsLeft = 20, boundsTop = 440, boundsRight = 980, boundsBottom = 550, centerX = 500f, centerY = 495f),
            UiNodeSnapshot(4, text = "Download unknown_mod.apk", isClickable = true, boundsLeft = 20, boundsTop = 570, boundsRight = 980, boundsBottom = 680, centerX = 500f, centerY = 625f),
            UiNodeSnapshot(5, text = "Uninstall App", isClickable = true, boundsLeft = 20, boundsTop = 700, boundsRight = 980, boundsBottom = 810, centerX = 500f, centerY = 755f)
        )

        val numbered = UniversalScreenNumberingScanner.scanVisibleTargets(
            nodes = mixedScreenNodes,
            packageName = "com.example.testapp",
            chromeImageMode = false
        )

        assertEquals(5, numbered.size)
        assertFalse("Safe PDF row must NOT be safety-blocked", numbered[0].safetyBlocked)
        assertTrue("UPI payment button MUST be safety-blocked", numbered[1].safetyBlocked)
        assertTrue("Delete action MUST be safety-blocked", numbered[2].safetyBlocked)
        assertTrue("Suspicious .apk download MUST be safety-blocked", numbered[3].safetyBlocked)
        assertTrue("Uninstall action MUST be safety-blocked", numbered[4].safetyBlocked)
    }
}
