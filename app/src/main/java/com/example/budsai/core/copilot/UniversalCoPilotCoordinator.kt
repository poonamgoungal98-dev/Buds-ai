package com.example.budsai.core.copilot

import android.content.Context
import android.os.PowerManager
import com.example.budsai.core.audio.SmartAudioAndTtsEngine
import com.example.budsai.core.command.ConfirmationDecision
import com.example.budsai.core.command.PreActionConfirmationEngine
import com.example.budsai.core.command.WorkingContextMemory
import com.example.budsai.data.preferences.UserSettings
import com.example.budsai.data.repositories.BudsAiRepository
import com.example.budsai.features.applications.InstalledAppIndexer
import com.example.budsai.features.copilot.ChromeInteractiveMediaAgent
import com.example.budsai.features.copilot.DeepAgentDetailReader
import com.example.budsai.features.copilot.DeepReadMode
import com.example.budsai.features.copilot.DeepReaderState
import com.example.budsai.features.copilot.GeminiAppCoPilotAgent
import com.example.budsai.features.copilot.LiveAccessibilityGeminiDriver
import com.example.budsai.features.copilot.WallpaperTarget
import com.example.budsai.features.files.LocalSmartFileIndexer
import com.example.budsai.features.files.RankedLocalFileMatch
import com.example.budsai.features.media.SmartPlaybackExecutor
import com.example.budsai.features.media.YouTubeVideoCandidate
import com.example.budsai.features.pdf.PdfSmartReaderEngine
import com.example.budsai.features.toolkit.DailyOsToolkit
import com.example.budsai.services.BudsAccessibilityAgentService
import com.example.budsai.services.FloatingHudPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Unified Headless Coordinator connecting [UniversalCoPilotSession], [OptionChoiceParser],
 * [ChromeInteractiveMediaAgent], [GeminiAppCoPilotAgent], [DeepAgentDetailReader],
 * Set-of-Mark overlays, and Floating Robotic HUD chips — 100% background-first without EVER
 * launching `MainActivity`.
 */
class UniversalCoPilotCoordinator(
    context: Context,
    private val repository: BudsAiRepository,
    private val audioTtsEngine: SmartAudioAndTtsEngine,
    private val workingContextMemory: WorkingContextMemory,
    private val installedAppIndexer: InstalledAppIndexer,
    private val localSmartFileIndexer: LocalSmartFileIndexer,
    private val smartPlaybackExecutor: SmartPlaybackExecutor,
    private val pdfSmartReaderEngine: PdfSmartReaderEngine,
    private val dailyOsToolkit: DailyOsToolkit,
    private val onPauseMic: () -> Unit,
    private val onOpenChoiceMicWindow: (timeoutSeconds: Int) -> Unit,
    private val onFinishSessionCleanly: () -> Unit,
    private val onReplyUpdate: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val session = UniversalCoPilotSession()
    val chromeAgent = ChromeInteractiveMediaAgent(appContext, workingContextMemory)
    val geminiAgent = GeminiAppCoPilotAgent(
        driver = LiveAccessibilityGeminiDriver(appContext, installedAppIndexer),
        workingContextMemory = workingContextMemory
    )
    val deepReader = DeepAgentDetailReader(
        pdfSmartReaderEngine = pdfSmartReaderEngine,
        audioTtsEngine = audioTtsEngine,
        workingContextMemory = workingContextMemory
    )

    val sessionState: StateFlow<CoPilotSessionSnapshot> = session.snapshot
    val readerState: StateFlow<DeepReaderState> = deepReader.state

    @Volatile
    private var latestSettings: UserSettings = UserSettings()
    @Volatile
    private var pendingAiFollowUpOptions: List<CoPilotOptionItem> = emptyList()
    private var activeTaskJob: Job? = null

    init {
        deepReader.setCallbacks(
            onHudSync = { state -> syncReaderHud(state) },
            onReaderCompleted = { state ->
                val followUps = pendingAiFollowUpOptions
                pendingAiFollowUpOptions = emptyList()
                if (followUps.isNotEmpty()) {
                    val prompt = "Padhna poora hua. Kya aap follow-up sawal puchhna, copy karna, ya note save karna chahte hain? Option 1, 2, 3 ya Cancel bolein."
                    session.enterPostActionFollowUp(
                        domain = CoPilotDomain.GEMINI_AI,
                        headerTitle = "AI Answer Options",
                        options = followUps,
                        spokenSummary = prompt
                    )
                    presentCurrentSessionBatch(latestSettings)
                } else {
                    val msg = "Reading finished (${state.sourceTitle}). Say 'Next page', 'Copy', or 'Stop'."
                    onReplyUpdate(msg)
                    if (!isScreenOff() && latestSettings.floatingHudEnabled) {
                        BudsAccessibilityAgentService.showFloatingHud(
                            payload = FloatingHudPayload(
                                title = "Reader Done",
                                subtitle = state.sourceTitle,
                                showReaderControls = true,
                                isReaderPaused = true
                            ),
                            autoDismissAfterMs = 6_000L,
                            onStop = { stopAll() },
                            onReaderPauseResume = { deepReader.repeatCurrentChunk() },
                            onReaderNextPage = { launchNextReaderPage() },
                            onReaderCopy = { copyActiveReaderText() }
                        )
                    }
                    onFinishSessionCleanly()
                }
            }
        )
    }

    fun updateSettings(settings: UserSettings) {
        latestSettings = settings
    }

    fun isHandlingSession(): Boolean =
        session.snapshot.value.isActive || deepReader.state.value.isActive

    fun stopAll() {
        activeTaskJob?.cancel()
        activeTaskJob = null
        pendingAiFollowUpOptions = emptyList()
        deepReader.stop()
        session.reset()
        BudsAccessibilityAgentService.clearSetOfMarkBadges()
    }

    /**
     * Evaluates `onPartialResults()` for instant <250ms bilingual option selection & reader controls.
     */
    fun handlePartialChoice(partials: List<String>, settings: UserSettings): Boolean {
        latestSettings = settings
        if (!isHandlingSession()) return false

        // Safety confirmation gate on partials
        if (session.snapshot.value.awaitingSafetyConfirmOption != null) {
            return when (PreActionConfirmationEngine.classifyConfirmationUtterance(partials)) {
                ConfirmationDecision.APPROVE -> {
                    val opt = session.snapshot.value.awaitingSafetyConfirmOption ?: return false
                    launchOptionExecution(opt, CoPilotChoiceAction.SELECT_DEFAULT, "", "", safetyConfirmed = true)
                    true
                }
                ConfirmationDecision.CANCEL -> {
                    cancelSessionAndAnnounce(settings)
                    true
                }
                else -> false
            }
        }

        val parsed = OptionChoiceParser.parseBest(partials, isPartial = true) ?: return false
        if (!parsed.isPartialSafe) return false

        // Avoid firing prematurely when user starts saying "1" and intends "1 Adobe mein kholo" or "2 download karo"
        // Allow immediate execution for explicit phrases like "option 2", "pehla", "cancel", "pause", "next"
        val rawLower = parsed.rawUtterance.trim().lowercase()
        val isSingleDigitOnly = rawLower in setOf("1", "2", "3", "4", "5", "6")
        if (isSingleDigitOnly && session.snapshot.value.domain in setOf(CoPilotDomain.CHROME_IMAGES, CoPilotDomain.LOCAL_FILES)) {
            return false
        }

        return dispatchParsedChoice(parsed, settings)
    }

    /**
     * Handles final speech recognition candidates when a Co-Pilot or Deep Reader session is active.
     */
    fun handleFinalChoice(candidates: List<String>, settings: UserSettings): Boolean {
        latestSettings = settings
        if (!isHandlingSession()) return false

        // 1. Safety confirmation gate for dangerous/financial/.apk screen targets
        val awaitingSafety = session.snapshot.value.awaitingSafetyConfirmOption
        if (awaitingSafety != null) {
            return when (PreActionConfirmationEngine.classifyConfirmationUtterance(candidates)) {
                ConfirmationDecision.APPROVE -> {
                    launchOptionExecution(awaitingSafety, CoPilotChoiceAction.SELECT_DEFAULT, "", "", safetyConfirmed = true)
                    true
                }
                ConfirmationDecision.CANCEL -> {
                    cancelSessionAndAnnounce(settings)
                    true
                }
                else -> {
                    speakAndOpenChoiceWindow(
                        "Safety confirmation required for ${awaitingSafety.title}. Please say Haan to proceed or Cancel.",
                        settings
                    )
                    true
                }
            }
        }

        // 2. Parse bilingual option / action choice
        val parsed = OptionChoiceParser.parseBest(candidates, isPartial = false)
        if (parsed != null) {
            return dispatchParsedChoice(parsed, settings)
        }

        // 3. If user spoke a completely unrelated new command, gracefully close stale option session so new command executes
        if (session.snapshot.value.isActive) {
            BudsAccessibilityAgentService.clearSetOfMarkBadges()
            session.reset()
        }
        return false
    }

    /**
     * Intercepts Co-Pilot entry utterances before falling back to standard command execution.
     * Returns true if this coordinator took full headless ownership of the request.
     */
    suspend fun tryStartCoPilotForUtterance(utterance: String, settings: UserSettings): Boolean {
        latestSettings = settings
        val lower = utterance.trim().lowercase().replace(Regex("\\s+"), " ")

        // 1. Follow-up YouTube option from WorkingContextMemory ("Agla option chalao" / "Play next option")
        if (isPlayNextYouTubeOptionPhrase(lower)) {
            val nextVideo = workingContextMemory.selectNextRankedYouTubeVideo()
            if (nextVideo != null) {
                onPauseMic()
                val out = smartPlaybackExecutor.executeConfirmedVideoPlayback(
                    video = nextVideo,
                    preferredPlayer = settings.preferredVideoPlayer,
                    keepNewPipeAlive = settings.keepNewPipeAlive,
                    wakeScreenForOfficialYouTube = settings.wakeScreenForOfficialYouTube,
                    onStopMicAndVad = onPauseMic
                )
                announceTerminalResult(out.message, settings)
                return true
            }
        }

        // 2. Universal "Any-App" Screen Numbering ("Options dikhao", "Screen par numbers lagao")
        if (isUniversalScreenNumberingTrigger(lower)) {
            startUniversalScreenNumbering(settings)
            return true
        }

        // 3. Deep Agent Detail Reader ("Ise details mein padho", "Summary batao", "Agla page padho")
        DeepAgentDetailReader.parseDeepReadIntent(utterance)?.let { mode ->
            startDeepDetailReading(mode, settings)
            return true
        }

        // 4. Chrome Visual Image & Web Interactive Co-Pilot
        ChromeInteractiveMediaAgent.parseChromeIntent(utterance)?.let { chromeIntent ->
            startChromeCoPilot(chromeIntent, settings)
            return true
        }

        // 5. Gemini & AI App Interactive Search Co-Pilot
        GeminiAppCoPilotAgent.parseAiSearchIntent(utterance)?.let { aiIntent ->
            startGeminiCoPilot(aiIntent, settings)
            return true
        }

        // 6. Universal Target-App + Local File Co-Pilot ("Adobe Acrobat mein zoology pdf kholo")
        TargetAppFileIntentParser.parse(utterance)?.let { fileIntent ->
            startTargetAppFileCoPilot(fileIntent, settings)
            return true
        }

        return false
    }

    /**
     * Entry point used by `HeadlessCommandExecutor` / `HeadlessAgentRuntime` for multi-option
     * YouTube / NewPipe Top-Viewed selection (Top 3 shown, #4–#6 ready on "Next").
     */
    fun presentYouTubeInteractiveOptions(
        query: String,
        videos: List<YouTubeVideoCandidate>,
        settings: UserSettings
    ) {
        latestSettings = settings
        workingContextMemory.recordRankedYouTubeOptions(videos, selectedIndex = -1)
        val options = UniversalCoPilotSession.buildYouTubeOptions(videos)
        session.presentOptions(
            domain = CoPilotDomain.YOUTUBE_MEDIA,
            headerTitle = "YouTube Top Viewed",
            query = query,
            options = options,
            pageSize = 3
        )
        presentCurrentSessionBatch(settings)
    }

    /**
     * Entry point for multi-option Local File / PDF / Video Co-Pilot selection.
     */
    fun presentLocalFileInteractiveOptions(
        query: String,
        matches: List<RankedLocalFileMatch>,
        targetAppHint: String,
        settings: UserSettings
    ) {
        latestSettings = settings
        val options = UniversalCoPilotSession.buildLocalFileOptions(matches, preferredTargetApp = targetAppHint)
        session.presentOptions(
            domain = CoPilotDomain.LOCAL_FILES,
            headerTitle = if (targetAppHint.isNotBlank()) "Open in $targetAppHint" else "Matching Files",
            query = query,
            options = options,
            pageSize = 3,
            targetAppHint = targetAppHint
        )
        presentCurrentSessionBatch(settings)
    }

    fun selectOptionByHudTap(optionNumber: Int) {
        val option = session.resolveOptionByNumber(optionNumber) ?: return
        val domain = session.snapshot.value.domain
        val defaultAction = if (domain == CoPilotDomain.CHROME_IMAGES) {
            CoPilotChoiceAction.DOWNLOAD
        } else {
            CoPilotChoiceAction.SELECT_DEFAULT
        }
        launchOptionExecution(option, defaultAction, "", "", safetyConfirmed = false)
    }

    private suspend fun startTargetAppFileCoPilot(intent: TargetAppFileIntent, settings: UserSettings) {
        session.beginDiscovering(
            domain = CoPilotDomain.LOCAL_FILES,
            headerTitle = "Searching for ${intent.fileQuery}...",
            query = intent.fileQuery,
            targetAppHint = intent.targetAppLabel
        )
        val matches = localSmartFileIndexer.findBestMatches(
            query = intent.fileQuery,
            fileTypeHint = intent.fileTypeHint,
            limit = 6
        )
        if (matches.isEmpty()) {
            // If user specifically asked for Google Files, open Google Files & number its visible items!
            if (intent.preferredPackage == "com.google.android.apps.nbu.files") {
                val pm = appContext.packageManager
                val launch = pm.getLaunchIntentForPackage(intent.preferredPackage)?.apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (launch != null && runCatching { appContext.startActivity(launch); true }.getOrDefault(false)) {
                    delay(1_100L)
                    startUniversalScreenNumbering(settings, customTitle = "Google Files Items")
                    return
                }
            }
            session.reset()
            announceTerminalResult(
                "Mujhe '${intent.fileQuery}' naam ki koi local file nahi mili.",
                settings
            )
            return
        }

        presentLocalFileInteractiveOptions(
            query = intent.fileQuery,
            matches = matches,
            targetAppHint = intent.targetAppLabel,
            settings = settings
        )
    }

    private suspend fun startChromeCoPilot(
        intent: com.example.budsai.features.copilot.ChromeSearchIntent,
        settings: UserSettings
    ) {
        val domain = if (intent.isImageSearch) CoPilotDomain.CHROME_IMAGES else CoPilotDomain.CHROME_WEB
        session.beginDiscovering(
            domain = domain,
            headerTitle = if (intent.isImageSearch) "Chrome Images: ${intent.query}" else "Chrome Web: ${intent.query}",
            query = intent.query
        )
        val launched = chromeAgent.launchChromeSearch(intent)
        if (!launched.success) {
            session.reset()
            announceTerminalResult(launched.message, settings)
            return
        }

        if (!BudsAccessibilityAgentService.isConnected()) {
            session.reset()
            announceTerminalResult(
                "${launched.message} Enable In-App Accessibility Agent for 1 to 6 Set-of-Mark badges and voice download.",
                settings
            )
            return
        }

        // Wait for Chrome page/images to render, then scan visible tiles & paint 1..6 Set-of-Mark badges
        delay(1_500L)
        scanAndPresentScreenItems(
            domain = domain,
            headerTitle = if (intent.isImageSearch) "Chrome Images (${intent.query})" else "Chrome Results (${intent.query})",
            query = intent.query,
            chromeImageMode = intent.isImageSearch,
            settings = settings
        )
    }

    private suspend fun startGeminiCoPilot(
        intent: com.example.budsai.features.copilot.AiAppSearchIntent,
        settings: UserSettings
    ) {
        session.beginDiscovering(
            domain = CoPilotDomain.GEMINI_AI,
            headerTitle = "${intent.targetAppName}: ${intent.query.take(28)}",
            query = intent.query
        )
        if (!isScreenOff() && settings.floatingHudEnabled) {
            BudsAccessibilityAgentService.showFloatingHud(
                payload = FloatingHudPayload(
                    title = "${intent.targetAppName} Co-Pilot",
                    subtitle = "Typing query & waiting for response..."
                ),
                onStop = { stopAll() }
            )
        }

        val result = geminiAgent.runSearchAndReadFlow(
            intent = intent,
            onStatusUpdate = { status ->
                if (!isScreenOff() && settings.floatingHudEnabled) {
                    BudsAccessibilityAgentService.showFloatingHud(
                        payload = FloatingHudPayload(title = "${intent.targetAppName} Co-Pilot", subtitle = status),
                        onStop = { stopAll() }
                    )
                }
            }
        )

        if (result.success && result.extractedAnswer.isNotBlank()) {
            pendingAiFollowUpOptions = result.followUpOptions
            session.reset()
            onPauseMic()
            onReplyUpdate(result.extractedAnswer)
            deepReader.startReadingText(
                sourceTitle = "${intent.targetAppName}: ${intent.query.take(28)}",
                rawText = result.extractedAnswer,
                languageMode = settings.voiceLanguage
            )
        } else {
            session.reset()
            announceTerminalResult(result.spokenMessage, settings)
        }
    }

    private suspend fun startDeepDetailReading(mode: DeepReadMode, settings: UserSettings) {
        onPauseMic()
        BudsAccessibilityAgentService.clearSetOfMarkBadges()
        session.reset()
        val (ok, msg) = deepReader.startReadingActiveContext(mode, settings.voiceLanguage)
        onReplyUpdate(msg)
        if (!ok) {
            announceTerminalResult(msg, settings)
        }
    }

    private suspend fun startUniversalScreenNumbering(
        settings: UserSettings,
        customTitle: String? = null
    ) {
        if (!BudsAccessibilityAgentService.isConnected()) {
            announceTerminalResult(
                "In-App Accessibility Agent is OFF — enable it in Control Center to number on-screen options.",
                settings
            )
            return
        }
        val activePkg = BudsAccessibilityAgentService.agentState.value.activePackageName
        val isChrome = activePkg == ChromeInteractiveMediaAgent.CHROME_PACKAGE
        scanAndPresentScreenItems(
            domain = if (isChrome) CoPilotDomain.CHROME_WEB else CoPilotDomain.UNIVERSAL_SCREEN,
            headerTitle = customTitle ?: "Screen Options",
            query = activePkg.substringAfterLast('.'),
            chromeImageMode = false,
            settings = settings
        )
    }

    private suspend fun scanAndPresentScreenItems(
        domain: CoPilotDomain,
        headerTitle: String,
        query: String,
        chromeImageMode: Boolean,
        settings: UserSettings
    ) {
        var scanned = BudsAccessibilityAgentService.runWithExecutor {
            it.scanNumberedTargets(chromeImageMode = chromeImageMode)
        }.orEmpty()

        // Fallback from strict >=120px image scan to general clickable items if Chrome hasn't exposed image nodes yet
        if (scanned.isEmpty() && chromeImageMode) {
            scanned = BudsAccessibilityAgentService.runWithExecutor {
                it.scanNumberedTargets(chromeImageMode = false)
            }.orEmpty()
        }

        if (scanned.isEmpty()) {
            session.reset()
            BudsAccessibilityAgentService.clearSetOfMarkBadges()
            announceTerminalResult(
                "Screen par koi clickable options nahi mile. Neeche scroll karein ya page load hone dein.",
                settings
            )
            return
        }

        val options = scanned.mapIndexed { idx, target -> target.toCoPilotOption(idx) }
        session.presentOptions(
            domain = domain,
            headerTitle = headerTitle,
            query = query,
            options = options,
            pageSize = options.size.coerceIn(1, 6)
        )
        presentCurrentSessionBatch(settings)
    }

    private fun dispatchParsedChoice(parsed: ParsedOptionChoice, settings: UserSettings): Boolean {
        // Deep Reader controls take precedence while Deep Reader is actively speaking/paused
        if (deepReader.state.value.isActive) {
            when (parsed.action) {
                CoPilotChoiceAction.PAUSE -> {
                    deepReader.pause()
                    return true
                }
                CoPilotChoiceAction.RESUME -> {
                    deepReader.resume()
                    return true
                }
                CoPilotChoiceAction.REPEAT -> {
                    deepReader.repeatCurrentChunk()
                    return true
                }
                CoPilotChoiceAction.COPY -> {
                    copyActiveReaderText()
                    return true
                }
                CoPilotChoiceAction.SAVE_NOTE -> {
                    saveActiveReaderToNote(settings)
                    return true
                }
                CoPilotChoiceAction.CANCEL -> {
                    cancelSessionAndAnnounce(settings)
                    return true
                }
                else -> Unit
            }
        }

        val snap = session.snapshot.value
        if (!snap.isActive) return false

        when (parsed.action) {
            CoPilotChoiceAction.CANCEL -> {
                cancelSessionAndAnnounce(settings)
                return true
            }

            CoPilotChoiceAction.NEXT_BATCH -> {
                if (session.nextBatch()) {
                    presentCurrentSessionBatch(settings)
                } else if (snap.domain in setOf(CoPilotDomain.CHROME_IMAGES, CoPilotDomain.CHROME_WEB, CoPilotDomain.UNIVERSAL_SCREEN)) {
                    scrollAndRescan(scrollDown = true, settings = settings)
                } else {
                    speakAndOpenChoiceWindow("Aur options nahi hain. Option 1, 2, 3 ya Cancel bolein.", settings)
                }
                return true
            }

            CoPilotChoiceAction.PREVIOUS_BATCH -> {
                if (session.previousBatch()) {
                    presentCurrentSessionBatch(settings)
                } else {
                    speakAndOpenChoiceWindow("Aap pehle page par hain. Option 1, 2, 3 ya Cancel bolein.", settings)
                }
                return true
            }

            CoPilotChoiceAction.SCROLL_DOWN -> {
                scrollAndRescan(scrollDown = true, settings = settings)
                return true
            }

            CoPilotChoiceAction.SCROLL_UP -> {
                scrollAndRescan(scrollDown = false, settings = settings)
                return true
            }

            CoPilotChoiceAction.BACK -> {
                BudsAccessibilityAgentService.clearSetOfMarkBadges()
                session.reset()
                BudsAccessibilityAgentService.executeAction { it.pressBack() }
                onFinishSessionCleanly()
                return true
            }

            CoPilotChoiceAction.WALLPAPER_HOME,
            CoPilotChoiceAction.WALLPAPER_LOCK,
            CoPilotChoiceAction.WALLPAPER_BOTH -> {
                val uri = workingContextMemory.snapshot.value.lastDownloadedImageUri
                val target = when (parsed.action) {
                    CoPilotChoiceAction.WALLPAPER_HOME -> WallpaperTarget.HOME
                    CoPilotChoiceAction.WALLPAPER_LOCK -> WallpaperTarget.LOCK
                    else -> WallpaperTarget.BOTH
                }
                activeTaskJob?.cancel()
                activeTaskJob = scope.launch {
                    session.markExecuting(null)
                    val out = chromeAgent.setWallpaperFromUri(uri, target)
                    session.reset()
                    announceTerminalResult(out.message, settings)
                }
                return true
            }

            CoPilotChoiceAction.SET_WALLPAPER -> {
                val uri = workingContextMemory.snapshot.value.lastDownloadedImageUri
                if (uri.isNotBlank()) {
                    val wpOptions = ChromeInteractiveMediaAgent.buildWallpaperTargetOptions(uri)
                    session.enterPostActionFollowUp(
                        domain = CoPilotDomain.WALLPAPER_TARGET,
                        headerTitle = "Set Wallpaper Target",
                        options = wpOptions,
                        spokenSummary = "Wallpaper kahan lagana hai? Option 1 Home Screen, Option 2 Lock Screen, ya Option 3 Dono?"
                    )
                    presentCurrentSessionBatch(settings)
                    return true
                }
            }

            CoPilotChoiceAction.WHATSAPP_SEND -> {
                val uri = workingContextMemory.snapshot.value.lastDownloadedImageUri
                if (uri.isNotBlank()) {
                    val out = chromeAgent.shareImageToWhatsAppGuided(uri, parsed.extraPayload)
                    session.reset()
                    announceTerminalResult(out.message, settings)
                    return true
                }
            }

            else -> Unit
        }

        // Resolve target option (either explicit 1..6 number, or default #1 for contextual verbs like "Options batao" / "Copy")
        val targetNumber = parsed.optionNumber ?: when (parsed.action) {
            CoPilotChoiceAction.SHOW_OPTIONS,
            CoPilotChoiceAction.SHARE,
            CoPilotChoiceAction.COPY,
            CoPilotChoiceAction.SAVE_NOTE,
            CoPilotChoiceAction.FOLLOW_UP,
            CoPilotChoiceAction.READ_DETAILS -> 1
            else -> null
        } ?: return false

        val chosen = session.resolveOptionByNumber(targetNumber)
        if (chosen == null) {
            speakAndOpenChoiceWindow(
                "Option $targetNumber available nahi hai. Kripya 1 se ${snap.visibleOptions.size} ke beech bolein.",
                settings
            )
            return true
        }

        launchOptionExecution(
            option = chosen,
            action = parsed.action,
            targetAppOverride = parsed.targetAppHint,
            extraPayload = parsed.extraPayload,
            safetyConfirmed = false
        )
        return true
    }

    private fun launchOptionExecution(
        option: CoPilotOptionItem,
        action: CoPilotChoiceAction,
        targetAppOverride: String,
        extraPayload: String,
        safetyConfirmed: Boolean
    ) {
        val settings = latestSettings
        // HARD SAFETY GUARDRAIL: never auto-click payment, UPI, bank, delete, uninstall, or .apk download targets
        if (option.safetyBlocked && !safetyConfirmed) {
            session.requireSafetyConfirmation(option)
            val warning = "Safety Alert: '${option.title}' ek sensitive action hai (${option.safetyReason}). Kya aap sach mein ise click karna chahte hain? Haan ya Cancel bolein."
            onReplyUpdate(warning)
            if (!isScreenOff() && settings.floatingHudEnabled) {
                BudsAccessibilityAgentService.showFloatingHud(
                    payload = FloatingHudPayload(
                        title = "Safety Guardrail Alert",
                        subtitle = "${option.title} — ${option.safetyReason}",
                        showConfirmActions = true,
                        isSafetyWarning = true
                    ),
                    onApprove = {
                        launchOptionExecution(option, action, targetAppOverride, extraPayload, safetyConfirmed = true)
                    },
                    onStop = { cancelSessionAndAnnounce(settings) }
                )
            }
            speakAndOpenChoiceWindow(warning, settings)
            return
        }

        activeTaskJob?.cancel()
        activeTaskJob = scope.launch {
            onPauseMic()
            session.markExecuting(option)
            BudsAccessibilityAgentService.clearSetOfMarkBadges()

            when (val payload = option.payload) {
                is CoPilotOptionPayload.YouTubePayload -> {
                    workingContextMemory.recordRankedYouTubeOptions(
                        videos = workingContextMemory.snapshot.value.lastRankedYouTubeVideos,
                        selectedIndex = option.globalIndex
                    )
                    workingContextMemory.recordMediaPlay(payload.video.title)
                    session.reset()
                    val out = smartPlaybackExecutor.executeConfirmedVideoPlayback(
                        video = payload.video,
                        preferredPlayer = settings.preferredVideoPlayer,
                        keepNewPipeAlive = settings.keepNewPipeAlive,
                        wakeScreenForOfficialYouTube = settings.wakeScreenForOfficialYouTube,
                        onStopMicAndVad = onPauseMic
                    )
                    announceTerminalResult(out.message, settings)
                }

                is CoPilotOptionPayload.LocalFilePayload -> {
                    val file = payload.match.file
                    workingContextMemory.recordFoundLocalFile(file, pageIndex = 0)
                    val desiredApp = targetAppOverride.ifBlank { payload.preferredTargetApp }

                    if (action == CoPilotChoiceAction.READ_DETAILS || desiredApp.equals("BUDS PDF Reader", ignoreCase = true) ||
                        desiredApp.equals("BUDS AI PDF", ignoreCase = true)
                    ) {
                        session.reset()
                        startDeepDetailReading(DeepReadMode.FULL_DETAIL, settings)
                        return@launch
                    }

                    val resolvedPkg = TargetAppFileIntentParser.resolveKnownAppPackage(desiredApp)
                    val out = if (resolvedPkg?.second != null) {
                        localSmartFileIndexer.openFileInTargetApp(
                            file = file,
                            targetPackage = resolvedPkg.second,
                            targetAppLabel = resolvedPkg.first
                        )
                    } else {
                        val ok = localSmartFileIndexer.openExternalFileViewer(file)
                        com.example.budsai.features.media.ActionOutcome(
                            ok,
                            if (ok) "Opened ${file.displayName}." else "Could not open ${file.displayName}."
                        )
                    }
                    session.reset()
                    announceTerminalResult(out.message, settings)
                }

                is CoPilotOptionPayload.ScreenNodePayload -> {
                    executeScreenNodeAction(option, payload, action, settings)
                }

                is CoPilotOptionPayload.ActionPayload -> {
                    executeFollowUpActionPayload(payload, extraPayload, settings)
                }
            }
        }
    }

    private suspend fun executeScreenNodeAction(
        option: CoPilotOptionItem,
        payload: CoPilotOptionPayload.ScreenNodePayload,
        action: CoPilotChoiceAction,
        settings: UserSettings
    ) {
        when (action) {
            CoPilotChoiceAction.DOWNLOAD -> {
                val dl = chromeAgent.downloadSelectedImage(payload.bounds, option.title)
                if (dl.success && dl.followUpOptions.isNotEmpty()) {
                    session.enterPostActionFollowUp(
                        domain = CoPilotDomain.POST_DOWNLOAD,
                        headerTitle = "Image Downloaded",
                        options = dl.followUpOptions,
                        spokenSummary = dl.message
                    )
                    presentCurrentSessionBatch(settings)
                } else {
                    session.reset()
                    announceTerminalResult(dl.message, settings)
                }
            }

            CoPilotChoiceAction.SHOW_OPTIONS -> {
                val out = chromeAgent.inspectChromeMenuOptions(payload.bounds)
                session.reset()
                announceTerminalResult(out.message, settings)
            }

            CoPilotChoiceAction.SHARE -> {
                val out = chromeAgent.performChromeContextAction(
                    payload.bounds,
                    ChromeInteractiveMediaAgent.SHARE_MENU_KEYWORDS,
                    "Share"
                )
                session.reset()
                announceTerminalResult(out.message, settings)
            }

            CoPilotChoiceAction.COPY -> {
                val out = chromeAgent.performChromeContextAction(
                    payload.bounds,
                    ChromeInteractiveMediaAgent.COPY_MENU_KEYWORDS,
                    "Copy"
                )
                session.reset()
                announceTerminalResult(out.message, settings)
            }

            CoPilotChoiceAction.READ_DETAILS -> {
                BudsAccessibilityAgentService.executeAction {
                    it.tapAtCoordinates(payload.bounds.centerX, payload.bounds.centerY, option.title)
                }
                delay(900L)
                session.reset()
                startDeepDetailReading(DeepReadMode.FULL_DETAIL, settings)
            }

            else -> {
                val out = BudsAccessibilityAgentService.executeAction {
                    it.tapAtCoordinates(payload.bounds.centerX, payload.bounds.centerY, option.title)
                }
                session.reset()
                announceTerminalResult(out.message, settings)
            }
        }
    }

    private suspend fun executeFollowUpActionPayload(
        payload: CoPilotOptionPayload.ActionPayload,
        extraPayload: String,
        settings: UserSettings
    ) {
        when (payload.actionId) {
            "OPEN_DOWNLOADED_IMAGE" -> {
                val uri = payload.data.ifBlank { workingContextMemory.snapshot.value.lastDownloadedImageUri }
                val out = chromeAgent.openDownloadedImage(uri)
                session.reset()
                announceTerminalResult(out.message, settings)
            }
            "SHARE_WHATSAPP_IMAGE" -> {
                val uri = payload.data.ifBlank { workingContextMemory.snapshot.value.lastDownloadedImageUri }
                val out = chromeAgent.shareImageToWhatsAppGuided(uri, extraPayload)
                session.reset()
                announceTerminalResult(out.message, settings)
            }
            "SET_WALLPAPER_ASK" -> {
                val uri = payload.data.ifBlank { workingContextMemory.snapshot.value.lastDownloadedImageUri }
                val wpOptions = ChromeInteractiveMediaAgent.buildWallpaperTargetOptions(uri)
                session.enterPostActionFollowUp(
                    domain = CoPilotDomain.WALLPAPER_TARGET,
                    headerTitle = "Wallpaper Target",
                    options = wpOptions,
                    spokenSummary = "Wallpaper kahan lagana hai? Option 1 Home Screen, Option 2 Lock Screen, ya Option 3 Both?"
                )
                presentCurrentSessionBatch(settings)
            }
            "WALLPAPER_HOME" -> {
                val out = chromeAgent.setWallpaperFromUri(payload.data, WallpaperTarget.HOME)
                session.reset()
                announceTerminalResult(out.message, settings)
            }
            "WALLPAPER_LOCK" -> {
                val out = chromeAgent.setWallpaperFromUri(payload.data, WallpaperTarget.LOCK)
                session.reset()
                announceTerminalResult(out.message, settings)
            }
            "WALLPAPER_BOTH" -> {
                val out = chromeAgent.setWallpaperFromUri(payload.data, WallpaperTarget.BOTH)
                session.reset()
                announceTerminalResult(out.message, settings)
            }
            "AI_COPY_ANSWER" -> {
                val text = payload.data.ifBlank { workingContextMemory.snapshot.value.lastAiAnswerText }
                val out = dailyOsToolkit.copyToClipboard("BUDS AI Answer", text)
                session.reset()
                announceTerminalResult(out.message, settings)
            }
            "AI_SAVE_NOTE" -> {
                val text = payload.data.ifBlank { workingContextMemory.snapshot.value.lastAiAnswerText }
                repository.addQuickNote("AI Answer", text.take(1_500))
                session.reset()
                announceTerminalResult("AI jawab Quick Note mein save ho gaya hai.", settings)
            }
            "AI_FOLLOW_UP" -> {
                session.reset()
                speakAndOpenChoiceWindow("Apna follow-up sawal bolein — jaise 'Gemini se ... puchho'.", settings)
            }
            else -> {
                session.reset()
                onFinishSessionCleanly()
            }
        }
    }

    private fun scrollAndRescan(scrollDown: Boolean, settings: UserSettings) {
        val snap = session.snapshot.value
        activeTaskJob?.cancel()
        activeTaskJob = scope.launch {
            BudsAccessibilityAgentService.clearSetOfMarkBadges()
            BudsAccessibilityAgentService.executeAction { exec ->
                if (scrollDown) exec.scrollDown() else exec.scrollUp()
            }
            delay(650L)
            scanAndPresentScreenItems(
                domain = snap.domain,
                headerTitle = snap.headerTitle,
                query = snap.query,
                chromeImageMode = snap.domain == CoPilotDomain.CHROME_IMAGES,
                settings = settings
            )
        }
    }

    private fun presentCurrentSessionBatch(settings: UserSettings) {
        val snap = session.snapshot.value
        val visible = snap.visibleOptions
        if (visible.isEmpty()) {
            session.reset()
            onFinishSessionCleanly()
            return
        }

        val spokenPrompt = session.buildSpokenOptionsPrompt(settings.voiceLanguage)
        onReplyUpdate(spokenPrompt)

        // Dual Presentation: Screen ON -> Set-of-Mark badges + compact Floating HUD chips; Screen OFF -> audio only
        if (!isScreenOff()) {
            if (visible.any { it.badgeBounds != null }) {
                BudsAccessibilityAgentService.showSetOfMarkBadges(visible)
            } else {
                BudsAccessibilityAgentService.clearSetOfMarkBadges()
            }

            if (settings.floatingHudEnabled) {
                val summaryLines = visible.take(3).mapIndexed { idx, opt ->
                    "${idx + 1}. ${opt.title.take(34)}${if (opt.subtitle.isNotBlank()) " (${opt.subtitle.take(18)})" else ""}"
                }.joinToString("\n")
                val chips = visible.take(4).mapIndexed { idx, _ -> "[${idx + 1}]" }

                BudsAccessibilityAgentService.showFloatingHud(
                    payload = FloatingHudPayload(
                        title = snap.headerTitle.ifBlank { "BUDS AI Co-Pilot" },
                        subtitle = summaryLines,
                        optionChips = chips,
                        showNextAction = snap.hasNextBatch || snap.domain in setOf(
                            CoPilotDomain.CHROME_IMAGES, CoPilotDomain.CHROME_WEB, CoPilotDomain.UNIVERSAL_SCREEN
                        )
                    ),
                    onNext = {
                        dispatchParsedChoice(ParsedOptionChoice(CoPilotChoiceAction.NEXT_BATCH), settings)
                    },
                    onStop = { cancelSessionAndAnnounce(settings) },
                    onSelectOption = { num -> selectOptionByHudTap(num) }
                )
            }
        }

        // Half-Duplex Echo Guard: pause mic BEFORE speaking, open 10s choice window ONLY after TTS finishes
        speakAndOpenChoiceWindow(spokenPrompt, settings)
    }

    private fun speakAndOpenChoiceWindow(text: String, settings: UserSettings) {
        onPauseMic()
        audioTtsEngine.speak(text, settings.voiceLanguage, flushQueue = true) {
            scope.launch {
                if (session.snapshot.value.isActive) {
                    session.markAwaitingChoice()
                    onOpenChoiceMicWindow(CHOICE_WINDOW_SECONDS)
                }
            }
        }
    }

    private fun announceTerminalResult(message: String, settings: UserSettings) {
        onReplyUpdate(message)
        if (!isScreenOff() && settings.floatingHudEnabled && message.isNotBlank()) {
            BudsAccessibilityAgentService.showFloatingHud(
                payload = FloatingHudPayload(title = "BUDS AI Co-Pilot", subtitle = message),
                autoDismissAfterMs = 2_800L,
                onStop = { stopAll() }
            )
        }
        if (message.isNotBlank()) {
            onPauseMic()
            audioTtsEngine.speak(message, settings.voiceLanguage) {
                scope.launch { onFinishSessionCleanly() }
            }
        } else {
            onFinishSessionCleanly()
        }
    }

    private fun cancelSessionAndAnnounce(settings: UserSettings) {
        stopAll()
        BudsAccessibilityAgentService.dismissFloatingHud()
        onReplyUpdate("Cancelled.")
        onPauseMic()
        audioTtsEngine.speak("Cancelled.", settings.voiceLanguage) {
            scope.launch { onFinishSessionCleanly() }
        }
    }

    private fun syncReaderHud(state: DeepReaderState) {
        if (isScreenOff() || !latestSettings.floatingHudEnabled) return
        val preview = state.chunks.getOrNull(state.currentChunkIndex).orEmpty().take(90)
        BudsAccessibilityAgentService.showFloatingHud(
            payload = FloatingHudPayload(
                title = "${state.sourceTitle} • ${state.progressLabel}",
                subtitle = preview,
                showReaderControls = true,
                isReaderPaused = state.isPaused
            ),
            onStop = { stopAll(); BudsAccessibilityAgentService.dismissFloatingHud() },
            onReaderPauseResume = { deepReader.togglePauseResume() },
            onReaderNextPage = { launchNextReaderPage() },
            onReaderCopy = { copyActiveReaderText() }
        )
    }

    private fun launchNextReaderPage() {
        activeTaskJob?.cancel()
        activeTaskJob = scope.launch {
            val (ok, msg) = deepReader.advanceToNextPageAndRead(latestSettings.voiceLanguage)
            onReplyUpdate(msg)
            if (!ok) {
                announceTerminalResult(msg, latestSettings)
            }
        }
    }

    private fun copyActiveReaderText() {
        val text = deepReader.state.value.fullText.ifBlank { workingContextMemory.snapshot.value.lastReaderText }
        if (text.isNotBlank()) {
            val out = dailyOsToolkit.copyToClipboard("BUDS AI Reader", text)
            onReplyUpdate(out.message)
        }
    }

    private fun saveActiveReaderToNote(settings: UserSettings) {
        val text = deepReader.state.value.fullText.ifBlank { workingContextMemory.snapshot.value.lastReaderText }
        if (text.isNotBlank()) {
            scope.launch(Dispatchers.IO) {
                repository.addQuickNote(deepReader.state.value.sourceTitle.ifBlank { "Reader Note" }, text.take(1_500))
            }
            announceTerminalResult("Saved text to Quick Note.", settings)
        }
    }

    private fun isScreenOff(): Boolean {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return runCatching { !pm.isInteractive }.getOrDefault(false)
    }

    companion object {
        const val CHOICE_WINDOW_SECONDS = 10

        fun isUniversalScreenNumberingTrigger(utterance: String): Boolean {
            val lower = utterance.trim().lowercase().replace(Regex("\\s+"), " ")
            return lower in setOf(
                "options dikhao", "show options", "screen par numbers lagao", "numbers lagao",
                "number lagao", "screen options", "options number karo", "ऑप्शन दिखाओ", "स्क्रीन पर नंबर लगाओ"
            ) || lower.contains("screen par number") || lower.contains("options dikhao") ||
                lower.contains("show screen options")
        }

        fun isPlayNextYouTubeOptionPhrase(utterance: String): Boolean {
            val lower = utterance.trim().lowercase().replace(Regex("\\s+"), " ")
            return lower in setOf(
                "agla option chalao", "next option chalao", "play next option",
                "dusra option chalao", "doosra option chalao", "agla gaana option"
            ) || (lower.contains("agla option") && (lower.contains("chalao") || lower.contains("play")))
        }
    }
}
