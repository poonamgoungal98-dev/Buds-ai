package com.example.budsai.core.agent

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.SystemClock
import com.example.budsai.core.audio.SmartAudioAndTtsEngine
import com.example.budsai.core.bluetooth.BluetoothAudioManager
import com.example.budsai.core.command.ConfirmationDecision
import com.example.budsai.core.command.CustomVoiceShortcutEngine
import com.example.budsai.core.command.DirectCommandShield
import com.example.budsai.core.command.NaturalLanguageCommandEngine
import com.example.budsai.core.command.PendingConfirmationTarget
import com.example.budsai.core.command.PreActionConfirmationEngine
import com.example.budsai.core.command.PreActionConfirmationUiState
import com.example.budsai.core.command.WorkingContextMemory
import com.example.budsai.core.copilot.CoPilotDomain
import com.example.budsai.core.copilot.UniversalCoPilotCoordinator
import com.example.budsai.core.permissions.PermissionManager
import com.example.budsai.core.system.DevicePowerMonitor
import com.example.budsai.core.system.DeviceSettingsController
import com.example.budsai.core.system.SensorTriggerController
import com.example.budsai.core.system.ShizukuCommandRunner
import com.example.budsai.core.system.ShizukuSystemBridge
import com.example.budsai.core.verification.ActiveScreenContext
import com.example.budsai.core.verification.CommandVerificationPipeline
import com.example.budsai.core.verification.CompletedCommandIntent
import com.example.budsai.core.verification.DeviceReadinessSnapshot
import com.example.budsai.core.verification.DeviceVocabularyIndex
import com.example.budsai.core.verification.IntentConfirmationGate
import com.example.budsai.core.verification.PipelineEvaluationResult
import com.example.budsai.core.verification.ScopeStatus
import com.example.budsai.core.verification.SetupActionType
import com.example.budsai.core.verification.VerificationGateDecision
import com.example.budsai.core.verification.VerificationSessionState
import com.example.budsai.core.verification.VocabAppEntry
import com.example.budsai.core.verification.VocabFileEntry
import com.example.budsai.core.voice.HeyGammaWakeWordEngine
import com.example.budsai.core.voice.VoiceRecognitionEngine
import com.example.budsai.data.database.RecordedMacroEntity
import com.example.budsai.data.database.SmartRoutineEntity
import com.example.budsai.data.database.VoiceShortcutEntity
import com.example.budsai.data.preferences.ActivationMode
import com.example.budsai.data.preferences.UserSettings
import com.example.budsai.data.repositories.BudsAiRepository
import com.example.budsai.features.applications.AppLauncherEngine
import com.example.budsai.features.applications.InstalledAppIndexer
import com.example.budsai.features.automation.MacroAndRoutineEngine
import com.example.budsai.features.automation.RoutineTriggerType
import com.example.budsai.features.files.LocalSmartFileIndexer
import com.example.budsai.features.media.MediaAndSearchEngine
import com.example.budsai.features.media.SmartPlaybackExecutor
import com.example.budsai.features.media.YouTubeSmartSearchEngine
import com.example.budsai.features.notifications.NotificationBridge
import com.example.budsai.features.pdf.PdfSmartReaderEngine
import com.example.budsai.features.toolkit.DailyOsToolkit
import com.example.budsai.services.BudsAccessibilityAgentService
import com.example.budsai.services.BudsAiVoiceService
import com.example.budsai.services.FloatingHudPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class MicHardwareBadgeStatus(val label: String) {
    MIC_OFF_ZERO_PERCENT("DAEMON READY • MIC OFF 0%"),
    MIC_ACTIVE_CAPTURE("MIC ACTIVE • LISTENING"),
    MIC_FOLLOW_UP_WINDOW("FOLLOW-UP WINDOW ACTIVE"),
    DIRECT_HANDS_FREE_VAD("DIRECT HANDS-FREE • SMART VAD"),
    WAKE_WORD_STANDBY("WAKE WORD STANDBY"),
    SUPPRESSED_BY_GUARD("MIC OFF 0% • POCKET/BATTERY GUARD")
}

data class HeadlessDaemonState(
    val isDaemonArmed: Boolean = true,
    val activationMode: ActivationMode = ActivationMode.ON_DEMAND_ZERO_MIC,
    val micBadgeStatus: MicHardwareBadgeStatus = MicHardwareBadgeStatus.MIC_OFF_ZERO_PERCENT,
    val isMicHardwareOpen: Boolean = false,
    val isAccessibilityCoHostConnected: Boolean = false,
    val lastTriggerSource: String = "Standby",
    val lastTranscript: String = "",
    val lastReply: String = "Headless Omni-Agent ready — mic is 100% OFF until triggered.",
    val lastShortcutTriggered: String = "",
    val followUpRemainingSeconds: Int = 0,
    val pendingConfirmation: PreActionConfirmationUiState? = null,
    val guardReason: String? = null,
    val lastLatencyMs: Long = 0L,
    val isTeachingShortcut: Boolean = false
)

/**
 * Application-scoped **Headless Omni-Agent Runtime** completely decoupled from `MainActivity`
 * and Compose `ViewModel`.
 *
 * Guarantees:
 * 1. NEVER starts `MainActivity` during voice triggers, shortcut matching, confirmations, or command execution.
 * 2. In Mode 1 (`ON_DEMAND_ZERO_MIC`, default): Mic stays 100% OFF (0% idle drain) until triggered
 *    by Earbuds button, Volume key, Quick Tile, Widget, or optional Shake/Proximity sensors.
 * 3. Bounded `PARTIAL_WAKE_LOCK` (`<= 12_000L` ms max) acquired ONLY during active screen-off command
 *    capture/execution and ALWAYS released in a `finally` block.
 * 4. Instant Barge-In (`"Ruko"`, `"Stop"`, `"Cancel"`, or Floating HUD `[STOP]`) immediately halts
 *    all running loops, TTS, HUD, and mic capture within <100ms.
 */
class HeadlessAgentRuntime(
    context: Context,
    private val repository: BudsAiRepository,
    private val bluetoothAudioManager: BluetoothAudioManager,
    private val audioTtsEngine: SmartAudioAndTtsEngine,
    private val commandEngine: NaturalLanguageCommandEngine,
    private val workingContextMemory: WorkingContextMemory,
    private val dailyOsToolkit: DailyOsToolkit,
    private val macroAndRoutineEngine: MacroAndRoutineEngine,
    private val appLauncherEngine: AppLauncherEngine,
    private val installedAppIndexer: InstalledAppIndexer,
    private val mediaAndSearchEngine: MediaAndSearchEngine,
    private val youTubeSmartSearchEngine: YouTubeSmartSearchEngine,
    private val localSmartFileIndexer: LocalSmartFileIndexer,
    private val smartPlaybackExecutor: SmartPlaybackExecutor,
    private val pdfSmartReaderEngine: PdfSmartReaderEngine,
    private val deviceSettingsController: DeviceSettingsController,
    private val devicePowerMonitor: DevicePowerMonitor,
    private val shizukuCommandRunner: ShizukuCommandRunner,
    private val shizukuBridge: ShizukuSystemBridge,
    private val permissionManager: PermissionManager
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(HeadlessDaemonState())
    val state: StateFlow<HeadlessDaemonState> = _state.asStateFlow()

    val deviceVocabularyIndex = DeviceVocabularyIndex()

    private val _verificationState = MutableStateFlow(VerificationSessionState())
    val verificationState: StateFlow<VerificationSessionState> = _verificationState.asStateFlow()

    @Volatile
    private var latestSettings: UserSettings = UserSettings()
    @Volatile
    private var cachedShortcuts: List<VoiceShortcutEntity> = emptyList()
    @Volatile
    private var cachedRoutines: List<SmartRoutineEntity> = emptyList()
    @Volatile
    private var pendingShortcutConfirmMatch: com.example.budsai.core.command.ShortcutMatchResult? = null
    @Volatile
    private var teachShortcutCallback: ((List<String>) -> Unit)? = null
    @Volatile
    private var pendingVerificationConfidence: FloatArray? = null
    @Volatile
    private var pendingVerificationIsHandsFree: Boolean = false
    @Volatile
    private var pendingVerificationStartMs: Long = 0L

    private var activeExecutionJob: Job? = null
    private var followUpJob: Job? = null
    private var confirmationTimeoutJob: Job? = null
    private var verificationTimeoutJob: Job? = null
    private var captureSessionStartMs: Long = 0L
    private var lastEarbudsConnected: Boolean = false
    private var lowBatteryRoutineFired: Boolean = false
    private var captureWakeLock: PowerManager.WakeLock? = null

    val sensorTriggerController = SensorTriggerController(appContext) { source ->
        if (latestSettings.headlessDaemonArmed && latestSettings.activationMode == ActivationMode.ON_DEMAND_ZERO_MIC) {
            triggerHeadlessOnDemandCapture(source)
        }
    }

    val voiceRecognitionEngine = VoiceRecognitionEngine(
        context = appContext,
        onPartialCandidates = { partials, _ -> handlePartialCandidates(partials) },
        onFinalResult = { candidates, scores, _ -> handleFinalCandidates(candidates, scores) }
    )

    val wakeWordEngine = HeyGammaWakeWordEngine(
        context = appContext,
        bluetoothAudioManager = bluetoothAudioManager,
        onPermissionRevoked = {
            _state.value = _state.value.copy(
                isMicHardwareOpen = false,
                micBadgeStatus = MicHardwareBadgeStatus.MIC_OFF_ZERO_PERCENT,
                lastReply = "Microphone permission revoked — listening stopped safely."
            )
        },
        onWakeDetected = { trailing ->
            if (trailing.isNotBlank()) {
                processSpokenCandidates(
                    candidates = listOf(trailing),
                    confidenceScores = floatArrayOf(0.95f),
                    isPartial = false,
                    isHandsFreeMode = latestSettings.activationMode == ActivationMode.DIRECT_HANDS_FREE,
                    source = "Wake Phrase Trailing"
                )
            } else {
                triggerHeadlessOnDemandCapture(source = "Wake Word Detected")
            }
        }
    )

    private val commandExecutor = HeadlessCommandExecutor(
        context = appContext,
        repository = repository,
        commandEngine = commandEngine,
        workingContextMemory = workingContextMemory,
        dailyOsToolkit = dailyOsToolkit,
        appLauncherEngine = appLauncherEngine,
        installedAppIndexer = installedAppIndexer,
        mediaAndSearchEngine = mediaAndSearchEngine,
        youTubeSmartSearchEngine = youTubeSmartSearchEngine,
        localSmartFileIndexer = localSmartFileIndexer,
        smartPlaybackExecutor = smartPlaybackExecutor,
        deviceSettingsController = deviceSettingsController,
        devicePowerMonitor = devicePowerMonitor,
        shizukuCommandRunner = shizukuCommandRunner,
        shizukuBridge = shizukuBridge,
        permissionManager = permissionManager,
        onStopMicAndVad = {
            voiceRecognitionEngine.stopListening()
            wakeWordEngine.pauseForActiveCommand()
        },
        onStepHudUpdate = { title, subtitle ->
            showHudIfEnabled(FloatingHudPayload(title = title, subtitle = subtitle))
        }
    )

    val coPilotCoordinator = UniversalCoPilotCoordinator(
        context = appContext,
        repository = repository,
        audioTtsEngine = audioTtsEngine,
        workingContextMemory = workingContextMemory,
        installedAppIndexer = installedAppIndexer,
        localSmartFileIndexer = localSmartFileIndexer,
        smartPlaybackExecutor = smartPlaybackExecutor,
        pdfSmartReaderEngine = pdfSmartReaderEngine,
        dailyOsToolkit = dailyOsToolkit,
        onPauseMic = {
            followUpJob?.cancel()
            voiceRecognitionEngine.stopListening()
            wakeWordEngine.pauseForActiveCommand()
        },
        onOpenChoiceMicWindow = { timeoutSeconds ->
            startFollowUpWindow(timeoutSeconds)
        },
        onFinishSessionCleanly = {
            finishMicCaptureCleanly()
        },
        onReplyUpdate = { reply ->
            _state.value = _state.value.copy(lastReply = reply)
        }
    )

    init {
        observeSettingsAndStores()
        wireServiceCallbacks()
        seedBuiltInRoutinesIfNeeded()
        observeSystemEventsForRoutines()
    }

    private fun observeSettingsAndStores() {
        scope.launch {
            repository.settings.collect { settings ->
                latestSettings = settings
                syncRuntimeToSettings(settings)
            }
        }
        scope.launch {
            repository.voiceShortcuts.collect { shortcuts ->
                cachedShortcuts = shortcuts
                deviceVocabularyIndex.updateCustomShortcuts(shortcuts.map { it.triggerPhrase })
            }
        }
        scope.launch {
            installedAppIndexer.cachedApps.collect { apps ->
                if (apps.isNotEmpty()) {
                    deviceVocabularyIndex.updateInstalledApps(
                        apps.map { VocabAppEntry(it.label, it.packageName, it.aliases.toList()) }
                    )
                }
            }
        }
        scope.launch {
            repository.smartRoutines.collect { cachedRoutines = it }
        }
        scope.launch {
            sensorTriggerController.isProximityNear.collect {
                evaluateHandsFreeGuards()
            }
        }
    }

    private fun seedBuiltInRoutinesIfNeeded() {
        scope.launch(Dispatchers.IO) {
            val existing = repository.getRoutinesSnapshot()
            if (existing.isEmpty()) {
                repository.saveRoutines(MacroAndRoutineEngine.defaultBuiltInRoutines())
            }
        }
    }

    private fun observeSystemEventsForRoutines() {
        scope.launch {
            bluetoothAudioManager.state.collect { bt ->
                val nowConnected = bt.isConnected
                if (nowConnected != lastEarbudsConnected) {
                    val trigger = if (nowConnected) {
                        RoutineTriggerType.EARBUDS_CONNECT
                    } else {
                        RoutineTriggerType.EARBUDS_DISCONNECT
                    }
                    lastEarbudsConnected = nowConnected
                    evaluateHandsFreeGuards()
                    dispatchEventRoutines(trigger, bt.connectedDeviceName)
                }
            }
        }
        scope.launch {
            devicePowerMonitor.state.collect { power ->
                evaluateHandsFreeGuards()
                if (!power.isCharging && power.batteryPercent in 1..15) {
                    if (!lowBatteryRoutineFired) {
                        lowBatteryRoutineFired = true
                        dispatchEventRoutines(RoutineTriggerType.LOW_BATTERY, power.batteryPercent.toString())
                    }
                } else if (power.batteryPercent > 20 || power.isCharging) {
                    lowBatteryRoutineFired = false
                }
            }
        }
    }

    private fun wireServiceCallbacks() {
        BudsAiVoiceService.onListenNowRequested = {
            triggerHeadlessOnDemandCapture(source = "Notification Action")
        }
        BudsAiVoiceService.onStopRequested = {
            instantStopAll("Stopped via Notification")
        }
        BudsAiVoiceService.onConfirmationApproveRequested = {
            if (_verificationState.value.isAwaitingApproval) {
                approveVerificationGate()
            } else {
                approvePendingConfirmation()
            }
        }
        BudsAiVoiceService.onConfirmationNextRequested = {
            if (_verificationState.value.isAwaitingApproval) {
                retryVerificationGate()
            } else {
                nextPendingConfirmation()
            }
        }
        BudsAiVoiceService.onConfirmationCancelRequested = {
            if (_verificationState.value.isAwaitingApproval) {
                cancelVerificationGate()
            } else {
                cancelPendingConfirmation()
            }
        }
    }

    private fun syncRuntimeToSettings(settings: UserSettings) {
        sensorTriggerController.configure(
            enableShakeTrigger = settings.headlessDaemonArmed &&
                settings.activationMode == ActivationMode.ON_DEMAND_ZERO_MIC &&
                settings.shakeTriggerEnabled,
            enableProximityWaveTrigger = settings.headlessDaemonArmed &&
                settings.activationMode == ActivationMode.ON_DEMAND_ZERO_MIC &&
                settings.proximityWaveTriggerEnabled,
            enablePocketGuard = settings.pocketGuardEnabled &&
                settings.activationMode != ActivationMode.ON_DEMAND_ZERO_MIC
        )

        coPilotCoordinator.updateSettings(settings)

        audioTtsEngine.configure(
            rate = settings.speechSpeed,
            volume = settings.assistantVolume,
            preferredVoiceName = settings.ttsVoiceName
        )

        // Mode 1 guarantees mic hardware stays 100% OFF when idle
        if (settings.activationMode == ActivationMode.ON_DEMAND_ZERO_MIC || !settings.headlessDaemonArmed) {
            if (wakeWordEngine.state.value.isMonitoring) {
                wakeWordEngine.stopMonitoring()
            }
            if (!_state.value.isMicHardwareOpen) {
                _state.value = _state.value.copy(
                    isDaemonArmed = settings.headlessDaemonArmed,
                    activationMode = settings.activationMode,
                    micBadgeStatus = MicHardwareBadgeStatus.MIC_OFF_ZERO_PERCENT,
                    guardReason = null
                )
            }
        } else {
            _state.value = _state.value.copy(
                isDaemonArmed = settings.headlessDaemonArmed,
                activationMode = settings.activationMode,
                micBadgeStatus = when (settings.activationMode) {
                    ActivationMode.DIRECT_HANDS_FREE -> MicHardwareBadgeStatus.DIRECT_HANDS_FREE_VAD
                    ActivationMode.WAKE_WORD_OPTIONAL -> MicHardwareBadgeStatus.WAKE_WORD_STANDBY
                    ActivationMode.ON_DEMAND_ZERO_MIC -> MicHardwareBadgeStatus.MIC_OFF_ZERO_PERCENT
                }
            )
            evaluateHandsFreeGuards()
        }
    }

    private fun evaluateHandsFreeGuards() {
        val settings = latestSettings
        if (settings.activationMode == ActivationMode.ON_DEMAND_ZERO_MIC) return
        val power = devicePowerMonitor.state.value
        val (suppressed, reason) = DirectCommandShield.shouldSuppressHandsFreeMic(
            pocketGuardEnabled = settings.pocketGuardEnabled,
            isProximityNear = sensorTriggerController.isProximityNear.value,
            isBluetoothEarbudsConnected = bluetoothAudioManager.state.value.isConnected,
            lowBatteryGuardEnabled = settings.lowBatteryGuardEnabled,
            batteryPercent = power.batteryPercent,
            isCharging = power.isCharging
        )
        if (suppressed) {
            if (wakeWordEngine.state.value.isMonitoring) {
                wakeWordEngine.pauseByUser()
            }
            _state.value = _state.value.copy(
                isMicHardwareOpen = false,
                micBadgeStatus = MicHardwareBadgeStatus.SUPPRESSED_BY_GUARD,
                guardReason = reason
            )
        } else {
            _state.value = _state.value.copy(guardReason = null)
        }
    }

    fun isVolumeKeyTriggerArmed(): Boolean =
        latestSettings.headlessDaemonArmed && latestSettings.volumeKeyTriggerEnabled

    fun onAccessibilityDaemonConnected() {
        _state.value = _state.value.copy(isAccessibilityCoHostConnected = true)
    }

    fun onForegroundAppChanged(packageName: String) {
        if (packageName.isBlank() || packageName == appContext.packageName) return
        val label = runCatching {
            val info = appContext.packageManager.getApplicationInfo(packageName, 0)
            appContext.packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(packageName.substringAfterLast('.'))
        workingContextMemory.recordAppInteraction(packageName, label)
        dispatchEventRoutines(RoutineTriggerType.APP_OPEN, packageName)
    }

    /**
     * Mode 1 Zero-Idle-Mic On-Demand Capture — 100% Headless (NEVER opens `MainActivity`).
     * Acquires a strictly bounded 12s `PARTIAL_WAKE_LOCK` if screen is OFF, opens the mic for
     * snappy command capture, and shuts the mic 100% OFF immediately afterward.
     */
    fun triggerHeadlessOnDemandCapture(source: String = "On-Demand Trigger") {
        val settings = latestSettings
        followUpJob?.cancel()
        audioTtsEngine.stopSpeaking()

        captureSessionStartMs = SystemClock.elapsedRealtime()
        val screenOff = isScreenOff()
        if (screenOff) {
            acquireBoundedCaptureWakeLock()
        }

        if (wakeWordEngine.state.value.isMonitoring) {
            wakeWordEngine.pauseForActiveCommand()
        }

        bluetoothAudioManager.activatePreferredMicRouting(settings.wakeWord.micSourcePreference)

        _state.value = _state.value.copy(
            isMicHardwareOpen = true,
            micBadgeStatus = MicHardwareBadgeStatus.MIC_ACTIVE_CAPTURE,
            lastTriggerSource = source,
            followUpRemainingSeconds = 0
        )

        if (!screenOff) {
            showHudIfEnabled(
                FloatingHudPayload(
                    title = "BUDS AI Listening ($source)",
                    subtitle = "Speak your shortcut or command — say 'Stop' anytime.",
                    isListening = true
                )
            )
        }

        voiceRecognitionEngine.startListening(
            language = settings.voiceLanguage,
            offlineOnly = settings.features.offlineModeOnly
        )

        // Watchdog ensures bounded WakeLock & mic always close cleanly even if SpeechRecognizer stalls
        scope.launch {
            delay(MAX_ON_DEMAND_CAPTURE_MS)
            if (_state.value.isMicHardwareOpen && !voiceRecognitionEngine.state.value.isListening) {
                finishMicCaptureCleanly()
            }
        }
    }

    /**
     * "Speak to Teach" helper for ShortcutsScreen — captures top SpeechRecognizer candidates
     * and returns them to the caller without executing a command.
     */
    fun startTeachShortcutListening(onCaptured: (List<String>) -> Unit) {
        teachShortcutCallback = onCaptured
        _state.value = _state.value.copy(isTeachingShortcut = true, isMicHardwareOpen = true)
        voiceRecognitionEngine.startListening(
            language = latestSettings.voiceLanguage,
            offlineOnly = latestSettings.features.offlineModeOnly
        )
    }

    fun instantStopAll(reason: String = "Stopped immediately.") {
        activeExecutionJob?.cancel()
        activeExecutionJob = null
        followUpJob?.cancel()
        followUpJob = null
        confirmationTimeoutJob?.cancel()
        confirmationTimeoutJob = null
        verificationTimeoutJob?.cancel()
        verificationTimeoutJob = null
        teachShortcutCallback = null
        pendingShortcutConfirmMatch = null
        _verificationState.value = VerificationSessionState()

        coPilotCoordinator.stopAll()
        voiceRecognitionEngine.stopListening()
        audioTtsEngine.stopSpeaking()
        smartPlaybackExecutor.stopLocalSongPlayback()
        bluetoothAudioManager.releaseBluetoothMicRouting()
        BudsAccessibilityAgentService.clearSetOfMarkBadges()
        BudsAccessibilityAgentService.dismissFloatingHud()
        releaseBoundedCaptureWakeLock()

        _state.value = _state.value.copy(
            isMicHardwareOpen = false,
            isTeachingShortcut = false,
            followUpRemainingSeconds = 0,
            pendingConfirmation = null,
            micBadgeStatus = if (latestSettings.activationMode == ActivationMode.ON_DEMAND_ZERO_MIC) {
                MicHardwareBadgeStatus.MIC_OFF_ZERO_PERCENT
            } else {
                MicHardwareBadgeStatus.DIRECT_HANDS_FREE_VAD
            },
            lastReply = reason
        )
    }

    private fun handlePartialCandidates(partials: List<String>): Boolean {
        if (teachShortcutCallback != null) return false

        // 1. Instant Barge-In Stop ALWAYS fires immediately (<100ms)
        if (DirectCommandShield.isInstantBargeInStop(partials)) {
            instantStopAll("Barge-in stop executed.")
            return true
        }

        // 1a. Stage 3 Verification Gate instant <250ms voice approval / reject-retry / cancel
        val verifyState = _verificationState.value
        if (verifyState.isAwaitingApproval) {
            val hasAmbiguous = verifyState.completedIntent?.ambiguousAlternative != null
            return when (IntentConfirmationGate.classifyDecision(partials, hasAmbiguousOptions = hasAmbiguous)) {
                VerificationGateDecision.APPROVE -> {
                    approveVerificationGate(selectedOption = 0)
                    true
                }
                VerificationGateDecision.APPROVE_OPTION_1 -> {
                    approveVerificationGate(selectedOption = 1)
                    true
                }
                VerificationGateDecision.APPROVE_OPTION_2 -> {
                    approveVerificationGate(selectedOption = 2)
                    true
                }
                VerificationGateDecision.REJECT_RETRY -> {
                    retryVerificationGate()
                    true
                }
                VerificationGateDecision.CANCEL -> {
                    cancelVerificationGate()
                    true
                }
                VerificationGateDecision.UNRECOGNIZED -> false
            }
        }

        // 1b. Active Universal Co-Pilot / Deep Reader instant <250ms partial choice parser
        if (coPilotCoordinator.handlePartialChoice(partials, latestSettings)) {
            return true
        }

        // 2. If awaiting Pre-Action Confirmation, classify Haan / Next / Nahi instantly
        if (_state.value.pendingConfirmation != null) {
            return when (PreActionConfirmationEngine.classifyConfirmationUtterance(partials)) {
                ConfirmationDecision.APPROVE -> {
                    approvePendingConfirmation()
                    true
                }
                ConfirmationDecision.NEXT -> {
                    nextPendingConfirmation()
                    true
                }
                ConfirmationDecision.CANCEL -> {
                    cancelPendingConfirmation()
                    true
                }
                ConfirmationDecision.UNRECOGNIZED -> false
            }
        }

        // 3. Direct <300ms partial command (only when Smart Verify is OFF or instant media bypass is ON)
        if (!latestSettings.smartVerifyEnabled || latestSettings.skipVerifyForInstantMedia) {
            val instantCmd = DirectCommandShield.detectDirectPartialCommand(partials)
            if (instantCmd != null) {
                processSpokenCandidates(
                    candidates = partials,
                    confidenceScores = floatArrayOf(0.95f),
                    isPartial = true,
                    isHandsFreeMode = latestSettings.activationMode == ActivationMode.DIRECT_HANDS_FREE,
                    source = "Instant Partial"
                )
                return true
            }
        }
        return false
    }

    private fun handleFinalCandidates(candidates: List<String>, scores: FloatArray?) {
        val teachCb = teachShortcutCallback
        if (teachCb != null) {
            teachShortcutCallback = null
            finishMicCaptureCleanly()
            _state.value = _state.value.copy(isTeachingShortcut = false)
            teachCb.invoke(candidates)
            return
        }

        processSpokenCandidates(
            candidates = candidates,
            confidenceScores = scores,
            isPartial = false,
            isHandsFreeMode = latestSettings.activationMode == ActivationMode.DIRECT_HANDS_FREE,
            source = _state.value.lastTriggerSource
        )
    }

    fun processSpokenCandidates(
        candidates: List<String>,
        confidenceScores: FloatArray? = null,
        isPartial: Boolean = false,
        isHandsFreeMode: Boolean = false,
        source: String = "Voice"
    ) {
        if (candidates.isEmpty()) {
            finishMicCaptureCleanly()
            return
        }

        // 1. Instant Barge-In Stop
        if (DirectCommandShield.isInstantBargeInStop(candidates)) {
            instantStopAll("Stopped.")
            return
        }

        // 1a. Stage 3 Verification Gate voice approval / reject-retry / cancel
        val verifyState = _verificationState.value
        if (verifyState.isAwaitingApproval) {
            val hasAmbiguous = verifyState.completedIntent?.ambiguousAlternative != null
            when (IntentConfirmationGate.classifyDecision(candidates, hasAmbiguousOptions = hasAmbiguous)) {
                VerificationGateDecision.APPROVE -> {
                    approveVerificationGate(selectedOption = 0)
                    return
                }
                VerificationGateDecision.APPROVE_OPTION_1 -> {
                    approveVerificationGate(selectedOption = 1)
                    return
                }
                VerificationGateDecision.APPROVE_OPTION_2 -> {
                    approveVerificationGate(selectedOption = 2)
                    return
                }
                VerificationGateDecision.REJECT_RETRY -> {
                    retryVerificationGate()
                    return
                }
                VerificationGateDecision.CANCEL -> {
                    cancelVerificationGate()
                    return
                }
                VerificationGateDecision.UNRECOGNIZED -> {
                    // User spoke a fresh command directly — clear stale verification gate silently
                    clearVerificationGateSilent()
                }
            }
        }

        // 1b. Active Universal Co-Pilot / Deep Agent Detail Reader choice handling
        if (coPilotCoordinator.isHandlingSession() && coPilotCoordinator.handleFinalChoice(candidates, latestSettings)) {
            return
        }

        // 2. Pending Confirmation Voice Gate
        if (_state.value.pendingConfirmation != null) {
            when (PreActionConfirmationEngine.classifyConfirmationUtterance(candidates)) {
                ConfirmationDecision.APPROVE -> {
                    approvePendingConfirmation()
                    return
                }
                ConfirmationDecision.NEXT -> {
                    nextPendingConfirmation()
                    return
                }
                ConfirmationDecision.CANCEL -> {
                    cancelPendingConfirmation()
                    return
                }
                ConfirmationDecision.UNRECOGNIZED -> {
                    // Fall through to allow speaking a new command directly
                    cancelPendingConfirmation(silent = true)
                }
            }
        }

        val settings = latestSettings
        val startMs = if (captureSessionStartMs > 0L) captureSessionStartMs else SystemClock.elapsedRealtime()

        // 3. Mode 2 Strict False-Trigger Shield
        if (isHandsFreeMode) {
            val shield = DirectCommandShield.evaluateDirectUtterance(
                candidates = candidates,
                confidenceScores = confidenceScores,
                shortcuts = cachedShortcuts,
                commandEngine = commandEngine,
                isPartialResult = isPartial
            )
            if (!shield.accepted) {
                finishMicCaptureCleanly()
                return
            }
        }

        activeExecutionJob?.cancel()
        activeExecutionJob = scope.launch {
            try {
                // Sync lightweight in-memory files snapshot into DeviceVocabularyIndex (<1ms)
                syncDeviceVocabularyFiles()

                val vocabSnapshot = deviceVocabularyIndex.getSnapshot()
                val screenContext = buildActiveScreenContext(settings)
                val readiness = buildDeviceReadinessSnapshot()

                // Run offline 3-Stage Command Intelligence & Verification Pipeline on Dispatchers.Default
                val evaluation = CommandVerificationPipeline.evaluate(
                    candidates = candidates,
                    vocab = vocabSnapshot,
                    screenContext = screenContext,
                    readiness = readiness,
                    settings = settings,
                    commandEngine = commandEngine,
                    screenTextForOptionalAi = workingContextMemory.snapshot.value.lastScreenText
                )

                val latency = (SystemClock.elapsedRealtime() - startMs).coerceIn(1L, 15_000L)
                _state.value = _state.value.copy(
                    lastTranscript = evaluation.completedIntent.rawHeardText.ifBlank { candidates.first() },
                    lastLatencyMs = latency
                )

                when (evaluation.scopeResult.status) {
                    ScopeStatus.OUT_OF_SCOPE, ScopeStatus.SAFETY_BLOCKED -> {
                        presentOutOfScopeOrSetupCard(evaluation)
                        repository.recordCommand(
                            rawTranscript = candidates.first(),
                            category = evaluation.scopeResult.status.name,
                            response = evaluation.spokenPrompt,
                            languageTag = settings.voiceLanguage.localeTag,
                            confidence = confidenceScores?.firstOrNull() ?: 0.9f,
                            succeeded = false
                        )
                        return@launch
                    }

                    ScopeStatus.IN_SCOPE_NEEDS_SETUP -> {
                        presentOutOfScopeOrSetupCard(evaluation)
                        repository.recordCommand(
                            rawTranscript = candidates.first(),
                            category = "NEEDS_SETUP",
                            response = evaluation.spokenPrompt,
                            languageTag = settings.voiceLanguage.localeTag,
                            confidence = confidenceScores?.firstOrNull() ?: 0.9f,
                            succeeded = false
                        )
                        return@launch
                    }

                    ScopeStatus.IN_SCOPE_READY, ScopeStatus.IN_SCOPE_WITH_FALLBACK -> {
                        if (evaluation.shouldBypassGate) {
                            executeVerifiedCommand(
                                executableCommand = evaluation.scopeResult.effectiveExecutableCommand,
                                completedIntent = evaluation.completedIntent,
                                rawCandidates = candidates,
                                confidenceScores = confidenceScores,
                                isPartial = isPartial,
                                isHandsFreeMode = isHandsFreeMode,
                                startMs = startMs,
                                bypassSingleTargetConfirm = false
                            )
                        } else {
                            presentVerificationGate(
                                evaluation = evaluation,
                                confidenceScores = confidenceScores,
                                isHandsFreeMode = isHandsFreeMode,
                                startMs = startMs
                            )
                        }
                    }
                }
            } finally {
                if (_state.value.pendingConfirmation == null &&
                    !_verificationState.value.isAwaitingApproval &&
                    _state.value.followUpRemainingSeconds == 0 &&
                    !coPilotCoordinator.isHandlingSession()
                ) {
                    releaseBoundedCaptureWakeLock()
                }
            }
        }
    }

    private suspend fun executeVerifiedCommand(
        executableCommand: String,
        completedIntent: CompletedCommandIntent,
        rawCandidates: List<String>,
        confidenceScores: FloatArray?,
        isPartial: Boolean,
        isHandsFreeMode: Boolean,
        startMs: Long,
        bypassSingleTargetConfirm: Boolean
    ) {
        val settings = latestSettings
        val primaryCommand = executableCommand.trim().ifBlank { completedIntent.correctedTranscript }
        val effectiveCandidates = buildList {
            if (primaryCommand.isNotBlank()) add(primaryCommand)
            if (completedIntent.correctedTranscript.isNotBlank() &&
                !completedIntent.correctedTranscript.equals(primaryCommand, ignoreCase = true)
            ) {
                add(completedIntent.correctedTranscript)
            }
            addAll(rawCandidates)
        }.distinct()

        // Priority #0 Custom Voice Shortcut Lookup (A–Z, 0–9, words, phrases, learned aliases)
        val shortcutMatch = CustomVoiceShortcutEngine.matchPriorityZero(
            candidates = effectiveCandidates,
            shortcuts = cachedShortcuts,
            isPartialResult = isPartial,
            isHandsFreeMode = isHandsFreeMode
        )

        val result = if (shortcutMatch != null) {
            if (shortcutMatch.shortcut.requireConfirmation && !bypassSingleTargetConfirm) {
                pendingShortcutConfirmMatch = shortcutMatch
            }
            _state.value = _state.value.copy(lastShortcutTriggered = shortcutMatch.shortcut.triggerPhrase)
            commandExecutor.executeShortcutMatch(
                match = shortcutMatch,
                settings = settings,
                bypassConfirmation = bypassSingleTargetConfirm
            )
        } else {
            val resolvedPrimary = workingContextMemory.resolveAnaphora(primaryCommand)
            if (coPilotCoordinator.tryStartCoPilotForUtterance(resolvedPrimary, settings)) {
                val latency = (SystemClock.elapsedRealtime() - startMs).coerceIn(1L, 15_000L)
                _state.value = _state.value.copy(
                    lastTranscript = completedIntent.rawHeardText.ifBlank { primaryCommand },
                    lastLatencyMs = latency
                )
                repository.recordCommand(
                    rawTranscript = completedIntent.rawHeardText.ifBlank { primaryCommand },
                    category = "UNIVERSAL_COPILOT",
                    response = _state.value.lastReply,
                    languageTag = settings.voiceLanguage.localeTag,
                    confidence = confidenceScores?.firstOrNull() ?: 0.9f,
                    succeeded = true
                )
                return
            }
            commandExecutor.executeSpokenUtterance(
                candidates = effectiveCandidates,
                confidenceScores = confidenceScores,
                settings = settings,
                bypassSingleTargetConfirm = bypassSingleTargetConfirm
            )
        }

        val latency = (SystemClock.elapsedRealtime() - startMs).coerceIn(1L, 15_000L)
        _state.value = _state.value.copy(
            lastTranscript = completedIntent.rawHeardText.ifBlank { primaryCommand },
            lastLatencyMs = latency
        )

        repository.recordCommand(
            rawTranscript = completedIntent.rawHeardText.ifBlank { primaryCommand },
            category = result.categoryLabel,
            response = result.spokenReply,
            languageTag = settings.voiceLanguage.localeTag,
            confidence = confidenceScores?.firstOrNull() ?: 0.9f,
            succeeded = result.success
        )

        when {
            result.coPilotPayload != null -> {
                when (val payload = result.coPilotPayload) {
                    is CoPilotLaunchPayload.YouTubeOptions ->
                        coPilotCoordinator.presentYouTubeInteractiveOptions(payload.query, payload.candidates, settings)
                    is CoPilotLaunchPayload.LocalFileOptions ->
                        coPilotCoordinator.presentLocalFileInteractiveOptions(payload.query, payload.matches, payload.targetAppHint, settings)
                }
            }
            result.pendingConfirmation != null -> {
                presentHeadlessConfirmation(result.pendingConfirmation)
            }
            else -> {
                deliverHeadlessResult(result)
            }
        }
    }

    private fun presentVerificationGate(
        evaluation: PipelineEvaluationResult,
        confidenceScores: FloatArray?,
        isHandsFreeMode: Boolean,
        startMs: Long
    ) {
        val settings = latestSettings
        pendingVerificationConfidence = confidenceScores
        pendingVerificationIsHandsFree = isHandsFreeMode
        pendingVerificationStartMs = startMs

        _verificationState.value = VerificationSessionState(
            isAwaitingApproval = true,
            completedIntent = evaluation.completedIntent,
            scopeResult = evaluation.scopeResult,
            spokenPrompt = evaluation.spokenPrompt,
            remainingSeconds = VerificationSessionState.DEFAULT_TIMEOUT_SECONDS,
            isAwaitingRetryVoice = false
        )
        _state.value = _state.value.copy(lastReply = evaluation.spokenPrompt)

        val screenOff = isScreenOff()
        if (!screenOff) {
            val alt = evaluation.completedIntent.ambiguousAlternative
            val understoodDisplay = if (alt != null && evaluation.scopeResult.status == ScopeStatus.IN_SCOPE_READY) {
                "1: ${alt.option1Label}  |  2: ${alt.option2Label}"
            } else {
                evaluation.scopeResult.effectiveHumanRestatement
            }
            val shownHud = showHudIfEnabled(
                payload = FloatingHudPayload(
                    title = "Smart Verify",
                    subtitle = if (alt != null) "Option 1, Option 2, ya Cancel bolein" else "OK / Haan, Dobara, ya Cancel bolein",
                    isVerificationCard = true,
                    heardText = evaluation.completedIntent.rawHeardText,
                    understoodText = understoodDisplay,
                    scopeBadgeText = evaluation.scopeResult.badgeText,
                    scopeBadgeTone = evaluation.scopeResult.badgeTone
                ),
                onApprove = { approveVerificationGate(selectedOption = if (alt != null) 1 else 0) },
                onRetry = { retryVerificationGate() },
                onStop = { cancelVerificationGate() }
            )
            if (!shownHud) {
                BudsAiVoiceService.enterConfirmationMode(appContext, understoodDisplay)
            }
        }

        // Half-duplex TTS over Earbuds/Speaker -> then open 8s confirmation mic window
        audioTtsEngine.speak(evaluation.spokenPrompt, settings.voiceLanguage) {
            if (_verificationState.value.isAwaitingApproval) {
                scope.launch {
                    _state.value = _state.value.copy(
                        isMicHardwareOpen = true,
                        micBadgeStatus = MicHardwareBadgeStatus.MIC_FOLLOW_UP_WINDOW
                    )
                    voiceRecognitionEngine.startListening(
                        language = settings.voiceLanguage,
                        offlineOnly = settings.features.offlineModeOnly
                    )
                }
            }
        }

        verificationTimeoutJob?.cancel()
        verificationTimeoutJob = scope.launch {
            for (rem in VerificationSessionState.DEFAULT_TIMEOUT_SECONDS downTo 1) {
                _verificationState.value = _verificationState.value.copy(remainingSeconds = rem)
                delay(1_000L)
            }
            if (_verificationState.value.isAwaitingApproval) {
                cancelVerificationGate(silent = true)
            }
        }
    }

    private fun presentOutOfScopeOrSetupCard(evaluation: PipelineEvaluationResult) {
        val settings = latestSettings
        val scopeRes = evaluation.scopeResult
        _state.value = _state.value.copy(lastReply = evaluation.spokenPrompt)

        if (!isScreenOff()) {
            showHudIfEnabled(
                payload = FloatingHudPayload(
                    title = if (scopeRes.status == ScopeStatus.IN_SCOPE_NEEDS_SETUP) "Setup Required" else "Out of Scope",
                    subtitle = scopeRes.reasonMessage,
                    isVerificationCard = true,
                    heardText = evaluation.completedIntent.rawHeardText,
                    understoodText = evaluation.completedIntent.humanRestatement,
                    scopeBadgeText = scopeRes.badgeText,
                    scopeBadgeTone = scopeRes.badgeTone,
                    setupActionLabel = scopeRes.setupActionLabel
                ),
                autoDismissAfterMs = if (scopeRes.setupActionLabel.isNotBlank()) 6_500L else 4_500L,
                onRetry = { retryVerificationGate() },
                onSetupAction = { launchSetupAction(scopeRes.setupActionType) },
                onStop = {
                    BudsAccessibilityAgentService.dismissFloatingHud()
                    finishMicCaptureCleanly()
                }
            )
        }

        audioTtsEngine.speak(evaluation.spokenPrompt, settings.voiceLanguage) {
            scope.launch { finishMicCaptureCleanly() }
        }
    }

    fun approveVerificationGate(selectedOption: Int = 0) {
        val current = _verificationState.value
        val completed = current.completedIntent ?: return
        val scopeRes = current.scopeResult ?: return
        clearVerificationGateSilent()
        BudsAccessibilityAgentService.dismissFloatingHud()
        audioTtsEngine.stopSpeaking()

        val chosenCommand = when (selectedOption) {
            1 -> completed.ambiguousAlternative?.option1Command ?: scopeRes.effectiveExecutableCommand
            2 -> completed.ambiguousAlternative?.option2Command ?: scopeRes.effectiveExecutableCommand
            else -> scopeRes.effectiveExecutableCommand
        }

        val conf = pendingVerificationConfidence
        val handsFree = pendingVerificationIsHandsFree
        val startMs = pendingVerificationStartMs.takeIf { it > 0L } ?: SystemClock.elapsedRealtime()

        activeExecutionJob = scope.launch {
            try {
                executeVerifiedCommand(
                    executableCommand = chosenCommand,
                    completedIntent = completed,
                    rawCandidates = listOf(chosenCommand, completed.rawHeardText),
                    confidenceScores = conf,
                    isPartial = false,
                    isHandsFreeMode = handsFree,
                    startMs = startMs,
                    bypassSingleTargetConfirm = true
                )
            } finally {
                if (_state.value.pendingConfirmation == null &&
                    !_verificationState.value.isAwaitingApproval &&
                    _state.value.followUpRemainingSeconds == 0 &&
                    !coPilotCoordinator.isHandlingSession()
                ) {
                    releaseBoundedCaptureWakeLock()
                }
            }
        }
    }

    fun retryVerificationGate() {
        val settings = latestSettings
        clearVerificationGateSilent()
        BudsAccessibilityAgentService.dismissFloatingHud()
        voiceRecognitionEngine.stopListening()

        val retryPrompt = IntentConfirmationGate.buildRetryPrompt(settings.voiceLanguage)
        _state.value = _state.value.copy(lastReply = retryPrompt)
        _verificationState.value = VerificationSessionState(isAwaitingRetryVoice = true)

        audioTtsEngine.speak(retryPrompt, settings.voiceLanguage) {
            scope.launch {
                _verificationState.value = VerificationSessionState()
                startFollowUpWindow(5)
            }
        }
    }

    fun cancelVerificationGate(silent: Boolean = false) {
        clearVerificationGateSilent()
        BudsAccessibilityAgentService.dismissFloatingHud()
        finishMicCaptureCleanly()
        if (!silent) {
            audioTtsEngine.speak("Cancelled.", latestSettings.voiceLanguage)
        }
    }

    private fun clearVerificationGateSilent() {
        verificationTimeoutJob?.cancel()
        verificationTimeoutJob = null
        _verificationState.value = VerificationSessionState()
    }

    private fun launchSetupAction(actionType: SetupActionType) {
        when (actionType) {
            SetupActionType.ENABLE_ACCESSIBILITY -> {
                BudsAccessibilityAgentService.openAccessibilitySettings(appContext)
            }
            SetupActionType.OPEN_WIFI_SETTINGS -> {
                deviceSettingsController.openSettingsPage("wifi")
            }
            SetupActionType.OPEN_STORAGE_PERMISSION -> {
                runCatching {
                    appContext.startActivity(permissionManager.createAppSettingsIntent())
                }
            }
            SetupActionType.NONE -> Unit
        }
        finishMicCaptureCleanly()
    }

    private fun syncDeviceVocabularyFiles() {
        val cachedFiles = localSmartFileIndexer.getCachedFilesSnapshot()
        if (cachedFiles.isNotEmpty()) {
            deviceVocabularyIndex.updateIndexedFiles(
                cachedFiles.map { f ->
                    VocabFileEntry(
                        displayName = f.displayName,
                        stemClean = f.normalizedName.substringBeforeLast('.'),
                        extension = f.extension,
                        uriString = f.uriString
                    )
                }
            )
        }
    }

    private fun buildActiveScreenContext(settings: UserSettings): ActiveScreenContext {
        val activePkg = BudsAccessibilityAgentService.agentState.value.activePackageName
        val coPilotSnap = coPilotCoordinator.sessionState.value
        val mem = workingContextMemory.snapshot.value
        val recentUnread = NotificationBridge.liveNotifications.value.firstOrNull()
        return ActiveScreenContext(
            activePackageName = activePkg,
            hasEditableSearchBox = false,
            isChromeImagesSessionActive = coPilotSnap.isActive && coPilotSnap.domain == CoPilotDomain.CHROME_IMAGES,
            hasUnreadAppNotification = recentUnread != null,
            unreadNotificationPackage = recentUnread?.packageName.orEmpty(),
            isWifiOn = isInternetAvailable(),
            isBluetoothOn = bluetoothAudioManager.state.value.isConnected,
            preferredPdfAppLabel = if (settings.openPdfInBuiltInReader) "BUDS PDF Reader" else "Adobe Acrobat",
            lastQuery = mem.lastSearchQuery,
            lastFileName = mem.lastFileName
        )
    }

    private fun buildDeviceReadinessSnapshot(): DeviceReadinessSnapshot {
        val hasContacts = androidx.core.content.ContextCompat.checkSelfPermission(
            appContext,
            android.Manifest.permission.READ_CONTACTS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val hasStorage = latestSettings.studyFolderUris.isNotEmpty() ||
            localSmartFileIndexer.cachedCount() > 0 ||
            (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
                android.os.Environment.isExternalStorageManager()) ||
            permissionManager.inspect().mediaAudioReady
        return DeviceReadinessSnapshot(
            isInternetAvailable = isInternetAvailable(),
            isAccessibilityEnabled = BudsAccessibilityAgentService.isConnected(),
            isShizukuConnected = shizukuBridge.state.value.isAuthorized,
            hasStorageAccess = hasStorage,
            hasContactsPermission = hasContacts
        )
    }

    private fun isInternetAvailable(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    private fun presentHeadlessConfirmation(target: PendingConfirmationTarget) {
        val settings = latestSettings
        val prompt = PreActionConfirmationEngine.buildConfirmationPrompt(target, settings.voiceLanguage)
        val summary = PreActionConfirmationEngine.buildNotificationSummary(target)
        val uiState = PreActionConfirmationUiState(
            target = target,
            promptText = prompt,
            notificationSummary = summary,
            remainingSeconds = PreActionConfirmationUiState.DEFAULT_TIMEOUT_SECONDS
        )
        _state.value = _state.value.copy(pendingConfirmation = uiState, lastReply = prompt)

        val screenOff = isScreenOff()
        if (!screenOff) {
            // Screen ON: compact floating pill via TYPE_ACCESSIBILITY_OVERLAY — NEVER open MainActivity
            val shownHud = showHudIfEnabled(
                payload = FloatingHudPayload(
                    title = "Confirm Action (Haan / Next / STOP)",
                    subtitle = summary,
                    showConfirmActions = true,
                    showNextAction = target.totalCandidates > 1
                ),
                onApprove = { approvePendingConfirmation() },
                onNext = { nextPendingConfirmation() },
                onStop = { cancelPendingConfirmation() }
            )
            if (!shownHud) {
                BudsAiVoiceService.enterConfirmationMode(appContext, summary)
            }
        }

        // Speak prompt over Earbuds/Speaker and open brief hands-free confirmation mic window
        audioTtsEngine.speak(prompt, settings.voiceLanguage) {
            if (_state.value.pendingConfirmation != null) {
                scope.launch {
                    voiceRecognitionEngine.startListening(settings.voiceLanguage, settings.features.offlineModeOnly)
                }
            }
        }

        confirmationTimeoutJob?.cancel()
        confirmationTimeoutJob = scope.launch {
            for (rem in PreActionConfirmationUiState.DEFAULT_TIMEOUT_SECONDS downTo 1) {
                _state.value = _state.value.copy(
                    pendingConfirmation = _state.value.pendingConfirmation?.copy(remainingSeconds = rem)
                )
                delay(1_000L)
            }
            if (_state.value.pendingConfirmation != null) {
                cancelPendingConfirmation()
            }
        }
    }

    fun approvePendingConfirmation() {
        val pending = _state.value.pendingConfirmation ?: return
        val shortcutMatch = pendingShortcutConfirmMatch
        pendingShortcutConfirmMatch = null
        confirmationTimeoutJob?.cancel()
        _state.value = _state.value.copy(pendingConfirmation = null)
        BudsAccessibilityAgentService.dismissFloatingHud()

        activeExecutionJob = scope.launch {
            try {
                val res = if (shortcutMatch != null) {
                    commandExecutor.executeShortcutMatch(shortcutMatch, latestSettings, bypassConfirmation = true)
                } else {
                    commandExecutor.executeConfirmedTarget(pending.target, latestSettings)
                }
                deliverHeadlessResult(res)
            } finally {
                releaseBoundedCaptureWakeLock()
            }
        }
    }

    fun nextPendingConfirmation() {
        val current = _state.value.pendingConfirmation ?: return
        val nextTarget: PendingConfirmationTarget? = when (val t = current.target) {
            is PendingConfirmationTarget.YouTubeVideo ->
                if (t.candidates.size > 1) t.copy(activeIndex = (t.activeIndex + 1) % t.candidates.size) else null
            is PendingConfirmationTarget.LocalFile ->
                if (t.candidates.size > 1) t.copy(activeIndex = (t.activeIndex + 1) % t.candidates.size) else null
            is PendingConfirmationTarget.AppLaunch ->
                if (t.candidates.size > 1) t.copy(activeIndex = (t.activeIndex + 1) % t.candidates.size) else null
            is PendingConfirmationTarget.LocalSong ->
                if (t.candidates.size > 1) t.copy(activeIndex = (t.activeIndex + 1) % t.candidates.size) else null
            else -> null
        }
        if (nextTarget != null) {
            presentHeadlessConfirmation(nextTarget)
        } else {
            cancelPendingConfirmation()
        }
    }

    fun cancelPendingConfirmation(silent: Boolean = false) {
        confirmationTimeoutJob?.cancel()
        pendingShortcutConfirmMatch = null
        _state.value = _state.value.copy(pendingConfirmation = null)
        BudsAccessibilityAgentService.dismissFloatingHud()
        finishMicCaptureCleanly()
        if (!silent) {
            audioTtsEngine.speak("Cancelled.", latestSettings.voiceLanguage)
        }
    }

    private fun deliverHeadlessResult(result: HeadlessExecutionResult) {
        val settings = latestSettings
        _state.value = _state.value.copy(lastReply = result.spokenReply)

        if (!isScreenOff() && result.spokenReply.isNotBlank()) {
            showHudIfEnabled(
                payload = FloatingHudPayload(
                    title = if (result.success) "BUDS AI Done" else "BUDS AI Notice",
                    subtitle = result.spokenReply
                ),
                autoDismissAfterMs = 2_400L
            )
        }

        if (result.spokenReply.isNotBlank()) {
            audioTtsEngine.speak(result.spokenReply, settings.voiceLanguage) {
                scope.launch {
                    if (result.shouldOpenFollowUp && settings.followUpWindowSeconds in 4..8 && !isScreenOff()) {
                        startFollowUpWindow(settings.followUpWindowSeconds)
                    } else {
                        finishMicCaptureCleanly()
                    }
                }
            }
        } else {
            finishMicCaptureCleanly()
        }
    }

    private fun startFollowUpWindow(seconds: Int) {
        followUpJob?.cancel()
        _state.value = _state.value.copy(
            isMicHardwareOpen = true,
            micBadgeStatus = MicHardwareBadgeStatus.MIC_FOLLOW_UP_WINDOW,
            followUpRemainingSeconds = seconds
        )
        voiceRecognitionEngine.startListening(
            language = latestSettings.voiceLanguage,
            offlineOnly = latestSettings.features.offlineModeOnly
        )
        followUpJob = scope.launch {
            for (rem in seconds downTo 1) {
                _state.value = _state.value.copy(followUpRemainingSeconds = rem)
                delay(1_000L)
            }
            finishMicCaptureCleanly()
        }
    }

    private fun finishMicCaptureCleanly() {
        followUpJob?.cancel()
        voiceRecognitionEngine.stopListening()
        bluetoothAudioManager.releaseBluetoothMicRouting()
        releaseBoundedCaptureWakeLock()

        val mode = latestSettings.activationMode
        val badge = when (mode) {
            ActivationMode.ON_DEMAND_ZERO_MIC -> MicHardwareBadgeStatus.MIC_OFF_ZERO_PERCENT
            ActivationMode.DIRECT_HANDS_FREE -> MicHardwareBadgeStatus.DIRECT_HANDS_FREE_VAD
            ActivationMode.WAKE_WORD_OPTIONAL -> MicHardwareBadgeStatus.WAKE_WORD_STANDBY
        }
        _state.value = _state.value.copy(
            isMicHardwareOpen = false,
            followUpRemainingSeconds = 0,
            micBadgeStatus = badge
        )
    }

    fun runRoutineById(routineId: String) {
        scope.launch {
            val routine = repository.getRoutinesSnapshot().firstOrNull { it.id == routineId } ?: return@launch
            val out = commandExecutor.executeRoutine(routine)
            _state.value = _state.value.copy(lastReply = out.message)
            audioTtsEngine.speak(out.message, latestSettings.voiceLanguage)
        }
    }

    fun replayMacroNow(macro: RecordedMacroEntity) {
        scope.launch {
            val out = commandExecutor.replayMacro(macro)
            _state.value = _state.value.copy(lastReply = out.message)
            audioTtsEngine.speak(out.message, latestSettings.voiceLanguage)
        }
    }

    private fun dispatchEventRoutines(triggerType: RoutineTriggerType, eventValue: String) {
        val matching = MacroAndRoutineEngine.findMatchingRoutinesForEvent(cachedRoutines, triggerType, eventValue)
        if (matching.isEmpty()) return
        scope.launch {
            for (routine in matching) {
                val out = commandExecutor.executeRoutine(routine)
                _state.value = _state.value.copy(lastReply = "${routine.name}: ${out.message}")
            }
        }
    }

    private fun showHudIfEnabled(
        payload: FloatingHudPayload,
        autoDismissAfterMs: Long = 0L,
        onApprove: (() -> Unit)? = null,
        onNext: (() -> Unit)? = null,
        onStop: (() -> Unit)? = { instantStopAll("Stopped via Floating HUD.") },
        onRetry: (() -> Unit)? = null,
        onSetupAction: (() -> Unit)? = null
    ): Boolean {
        if (!latestSettings.floatingHudEnabled) return false
        return BudsAccessibilityAgentService.showFloatingHud(
            payload = payload,
            autoDismissAfterMs = autoDismissAfterMs,
            onApprove = onApprove,
            onNext = onNext,
            onStop = onStop,
            onRetry = onRetry,
            onSetupAction = onSetupAction
        )
    }

    private fun isScreenOff(): Boolean {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return runCatching { !pm.isInteractive }.getOrDefault(false)
    }

    private fun acquireBoundedCaptureWakeLock() {
        runCatching {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val lock = captureWakeLock ?: pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                CAPTURE_WAKE_LOCK_TAG
            ).apply {
                setReferenceCounted(false)
                captureWakeLock = this
            }
            if (!lock.isHeld) {
                lock.acquire(CAPTURE_WAKE_LOCK_MAX_MS)
            }
        }
    }

    private fun releaseBoundedCaptureWakeLock() {
        runCatching {
            captureWakeLock?.let { if (it.isHeld) it.release() }
        }
        captureWakeLock = null
    }

    fun shutdown() {
        instantStopAll("Runtime stopped.")
        sensorTriggerController.stopAll()
        voiceRecognitionEngine.destroy()
        wakeWordEngine.destroy()
    }

    companion object {
        const val CAPTURE_WAKE_LOCK_MAX_MS = 12_000L
        private const val MAX_ON_DEMAND_CAPTURE_MS = 11_500L
        private const val CAPTURE_WAKE_LOCK_TAG = "BudsAi:HeadlessCaptureWakeLock"
    }
}
