package com.example.budsai.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.budsai.BudsAiApplication
import com.example.budsai.core.agent.HeadlessDaemonState
import com.example.budsai.core.audio.MicAudioSourceOption
import com.example.budsai.core.audio.SoftVoicePreset
import com.example.budsai.core.audio.TtsState
import com.example.budsai.core.bluetooth.BluetoothAudioState
import com.example.budsai.core.bluetooth.EarbudsBluetoothState
import com.example.budsai.core.command.CommandCategory
import com.example.budsai.core.command.CompoundCommandPlanner
import com.example.budsai.core.command.ConfirmationDecision
import com.example.budsai.core.command.CustomVoiceShortcutEngine
import com.example.budsai.core.command.ParsedCommand
import com.example.budsai.core.command.PendingConfirmationTarget
import com.example.budsai.core.command.PendingDialogState
import com.example.budsai.core.command.PreActionConfirmationEngine
import com.example.budsai.core.command.PreActionConfirmationUiState
import com.example.budsai.core.command.WorkingMemorySnapshot
import com.example.budsai.core.permissions.PermissionSnapshot
import com.example.budsai.core.security.CrashGuard
import com.example.budsai.core.system.DevicePowerState
import com.example.budsai.core.system.OemAutoStartHelper
import com.example.budsai.core.system.ShizukuAutoUnlockReport
import com.example.budsai.core.system.ShizukuPowerState
import com.example.budsai.core.system.ShizukuState
import com.example.budsai.core.voice.HeyGammaWakeWordEngine
import com.example.budsai.core.voice.SpeechRecognitionState
import com.example.budsai.core.voice.VoiceRecognitionEngine
import com.example.budsai.core.voice.WakeWordEngineState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.example.budsai.data.database.CommandHistoryEntity
import com.example.budsai.data.database.CustomAliasEntity
import com.example.budsai.data.database.FavoriteAppEntity
import com.example.budsai.data.database.NotificationRecordEntity
import com.example.budsai.data.database.PdfDocumentEntity
import com.example.budsai.data.database.QuickNoteEntity
import com.example.budsai.data.database.RecordedMacroEntity
import com.example.budsai.data.database.SmartRoutineEntity
import com.example.budsai.data.database.VoiceShortcutEntity
import com.example.budsai.data.preferences.ActivationMode
import com.example.budsai.data.preferences.AppThemeMode
import com.example.budsai.data.preferences.MicrophoneSourcePreference
import com.example.budsai.data.preferences.PreferredVideoPlayer
import com.example.budsai.data.preferences.UserSettings
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.features.applications.InstalledAppIndexer
import com.example.budsai.features.applications.InstalledAppInfo
import com.example.budsai.features.automation.MacroRecorderState
import com.example.budsai.features.files.IndexedLocalFile
import com.example.budsai.features.media.ActiveMediaInfo
import com.example.budsai.features.media.YouTubeVideoCandidate
import com.example.budsai.features.notifications.LiveNotificationItem
import com.example.budsai.features.notifications.NotificationBridge
import com.example.budsai.features.notifications.NotificationTtsPreparer
import com.example.budsai.features.notifications.NotificationTtsState
import com.example.budsai.features.notifications.PreparedNotificationSpeech
import com.example.budsai.features.pdf.PdfPageContent
import com.example.budsai.services.AccessibilityAgentState
import com.example.budsai.services.AssistantIntegrationState
import com.example.budsai.services.BudsAccessibilityAgentService
import com.example.budsai.services.BudsAiVoiceInteractionService
import com.example.budsai.services.BudsAiVoiceService
import com.example.budsai.services.CommandProcessingService
import com.example.budsai.services.CommandProcessingSnapshot
import com.example.budsai.services.MicrophoneServiceSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class PdfSortOrder { NAME, DATE }

data class PdfReaderUiState(
    val activePage: PdfPageContent? = null,
    val isLoadingPage: Boolean = false,
    val isReadingAloud: Boolean = false,
    val isPaused: Boolean = false,
    val sortOrder: PdfSortOrder = PdfSortOrder.NAME,
    val searchQuery: String = "",
    val statusBanner: String = "Select a local PDF or folder using Storage Access Framework."
)

enum class WakeActivationStage {
    IDLE,
    WAKE_DETECTED,
    CONFIRMING_VOICE,
    LISTENING_COMMAND,
    PROCESSING_COMMAND,
    SUCCEEDED,
    FAILED
}

data class AssistantUiState(
    val lastSpokenText: String = "",
    val assistantReply: String = "Namaste! Say \"Hey Gamma\" (when enabled), tap the mic, or type a command.",
    val limitationNotice: String? = null,
    val lastCategory: CommandCategory? = null,
    val dialogState: PendingDialogState = PendingDialogState.Idle,
    val activeMediaInfo: ActiveMediaInfo = ActiveMediaInfo(false),
    val activationStage: WakeActivationStage = WakeActivationStage.IDLE,
    val lastCrashReport: String? = null
)

class BudsAiViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as BudsAiApplication
    private val repository = app.repository
    val permissionManager = app.permissionManager

    val settings: StateFlow<UserSettings> = repository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UserSettings()
    )

    val recentCommands: StateFlow<List<CommandHistoryEntity>> = repository.recentCommands.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val pdfDocumentsByName: StateFlow<List<PdfDocumentEntity>> = repository.pdfDocumentsByName.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val pdfDocumentsByDate: StateFlow<List<PdfDocumentEntity>> = repository.pdfDocumentsByDate.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val recentPdfDocuments: StateFlow<List<PdfDocumentEntity>> = repository.recentPdfDocuments.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val customAliases: StateFlow<List<CustomAliasEntity>> = repository.customAliases.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val storedNotifications: StateFlow<List<NotificationRecordEntity>> = repository.notifications.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val favoriteApps: StateFlow<List<FavoriteAppEntity>> = repository.favoriteApps.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val recentApps: StateFlow<List<FavoriteAppEntity>> = repository.recentApps.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val liveNotifications: StateFlow<List<LiveNotificationItem>> = NotificationBridge.liveNotifications
    val notificationTtsQueue: StateFlow<List<PreparedNotificationSpeech>> = NotificationBridge.ttsQueue
    val notificationTtsState: StateFlow<NotificationTtsState> = app.notificationTtsEngine.state
    val notificationListenerConnected: StateFlow<Boolean> = NotificationBridge.listenerConnected

    val bluetoothState: StateFlow<BluetoothAudioState> = app.bluetoothAudioManager.state
    val earbudsBluetoothState: StateFlow<EarbudsBluetoothState> = app.bluetoothManager.state
    val ttsState: StateFlow<TtsState> = app.audioTtsEngine.state
    val commandProcessingState: StateFlow<CommandProcessingSnapshot> = CommandProcessingService.lastSnapshot
    val devicePowerState: StateFlow<DevicePowerState> = app.devicePowerMonitor.state
    val shizukuState: StateFlow<ShizukuState> = app.shizukuBridge.state
    val shizukuPowerState: StateFlow<ShizukuPowerState> = app.shizukuCommandRunner.state
    val assistantIntegrationState: StateFlow<AssistantIntegrationState> =
        BudsAiVoiceInteractionService.assistantState
    val headlessState: StateFlow<HeadlessDaemonState> = app.headlessRuntime.state
    val workingMemoryState: StateFlow<WorkingMemorySnapshot> = app.workingContextMemory.snapshot
    val macroRecorderState: StateFlow<MacroRecorderState> = app.macroAndRoutineEngine.recorderState

    val voiceShortcuts: StateFlow<List<VoiceShortcutEntity>> = repository.voiceShortcuts.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val recordedMacros: StateFlow<List<RecordedMacroEntity>> = repository.recordedMacros.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val smartRoutines: StateFlow<List<SmartRoutineEntity>> = repository.smartRoutines.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val quickNotes: StateFlow<List<QuickNoteEntity>> = repository.quickNotes.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val accessibilityAgentState: StateFlow<AccessibilityAgentState> =
        BudsAccessibilityAgentService.agentState
    val indexedAppsCount: StateFlow<Int> = app.installedAppIndexer.cachedApps
        .map { it.size }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0
        )

    private val _lastResponseLatencyMs = MutableStateFlow(0L)
    val lastResponseLatencyMs: StateFlow<Long> = _lastResponseLatencyMs.asStateFlow()

    private val _shizukuAutoUnlockReport = MutableStateFlow<ShizukuAutoUnlockReport?>(null)
    val shizukuAutoUnlockReport: StateFlow<ShizukuAutoUnlockReport?> = _shizukuAutoUnlockReport.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PreActionConfirmationUiState?>(null)
    val pendingConfirmation: StateFlow<PreActionConfirmationUiState?> = _pendingConfirmation.asStateFlow()

    private val _missingFileQueryForSafWizard = MutableStateFlow<String?>(null)
    val missingFileQueryForSafWizard: StateFlow<String?> = _missingFileQueryForSafWizard.asStateFlow()

    private val _indexedLocalFilesCount = MutableStateFlow(0)
    val indexedLocalFilesCount: StateFlow<Int> = _indexedLocalFilesCount.asStateFlow()

    private val _isNewPipeInstalled = MutableStateFlow(false)
    val isNewPipeInstalled: StateFlow<Boolean> = _isNewPipeInstalled.asStateFlow()

    // In-memory Session Quick Replay cache (works even when Privacy "Save Voice History" is OFF)
    private var lastConfirmedYouTubeVideo: YouTubeVideoCandidate? = null
    private var lastConfirmedLocalFile: IndexedLocalFile? = null
    private var confirmationTimerJob: Job? = null

    private val _permissions = MutableStateFlow(permissionManager.inspect())
    val permissions: StateFlow<PermissionSnapshot> = _permissions.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _assistantState = MutableStateFlow(
        AssistantUiState(lastCrashReport = CrashGuard.readLastCrashReport(application))
    )
    val assistantState: StateFlow<AssistantUiState> = _assistantState.asStateFlow()

    private val _pdfUiState = MutableStateFlow(PdfReaderUiState())
    val pdfUiState: StateFlow<PdfReaderUiState> = _pdfUiState.asStateFlow()

    private val _navigationEvent = MutableStateFlow<String?>(null)
    val navigationEvent: StateFlow<String?> = _navigationEvent.asStateFlow()

    private val voiceEngine = VoiceRecognitionEngine(
        context = application,
        onPartialCandidates = { partials, lang ->
            handlePartialVoiceCandidates(partials, lang)
        },
        onFinalResult = { candidates, scores, lang ->
            app.audioTtsEngine.releaseInputRouting()
            if (_pendingConfirmation.value != null) {
                handleConfirmationVoiceCandidates(candidates)
                return@VoiceRecognitionEngine
            }
            if (settings.value.wakeWord.enabled) {
                BudsAiVoiceService.markCommandProcessing(app)
            } else {
                BudsAiVoiceService.stop(app)
            }
            handleCommandCandidates(candidates, scores, lang)
        }
    )

    private val wakeWordEngine = HeyGammaWakeWordEngine(
        context = application,
        bluetoothAudioManager = app.bluetoothAudioManager,
        onPermissionRevoked = {
            BudsAiVoiceService.stop(app)
            _permissions.value = permissionManager.inspect()
            publishReply("Microphone permission was revoked — Hey Gamma stopped safely.", speak = false)
        }
    ) { trailingCommand ->
        onHeyGammaDetected(trailingCommand)
    }

    val speechState: StateFlow<SpeechRecognitionState> = voiceEngine.state
    val wakeWordState: StateFlow<WakeWordEngineState> = wakeWordEngine.state
    val micServiceState: StateFlow<MicrophoneServiceSnapshot> = BudsAiVoiceService.state

    init {
        app.devicePowerMonitor.startMonitoring()
        app.shizukuBridge.startMonitoring()
        app.shizukuCommandRunner.startMonitoring()

        BudsAiVoiceService.onStopRequested = { stopAllListening() }
        BudsAiVoiceService.onPauseRequested = { wakeWordEngine.pauseByUser() }
        BudsAiVoiceService.onResumeRequested = { wakeWordEngine.resumeByUser() }
        BudsAiVoiceService.onListenNowRequested = { startListening() }
        BudsAiVoiceService.onReleaseWakeMicRequested = { wakeWordEngine.pauseForActiveCommand() }
        BudsAiVoiceService.onHandoffReadyForCommand = { proceedAfterWakeWordHandoff() }
        BudsAiVoiceService.onConfirmationApproveRequested = { approvePendingConfirmation() }
        BudsAiVoiceService.onConfirmationNextRequested = { nextPendingConfirmation() }
        BudsAiVoiceService.onConfirmationCancelRequested = { cancelPendingConfirmation(timedOut = false) }
        BudsAiVoiceService.onCommandWatchdogTimeout = { resumedWakeWord ->
            voiceEngine.stopListening()
            app.audioTtsEngine.releaseInputRouting()
            _assistantState.value = _assistantState.value.copy(
                activationStage = WakeActivationStage.IDLE
            )
            if (resumedWakeWord && settings.value.wakeWord.enabled && !wakeWordState.value.isPausedByUser) {
                wakeWordEngine.resumeAfterCommand()
            }
        }

        app.bluetoothAudioManager.onConnectionChanged = { connected, deviceName ->
            val cfg = settings.value
            if (connected && cfg.wakeWord.autoEnableOnBluetoothConnect &&
                cfg.features.voiceRecognition &&
                permissionManager.inspect().recordAudioGranted &&
                !cfg.wakeWord.enabled
            ) {
                setWakeWordEnabled(true)
                publishReply("Connected to $deviceName — Hey Gamma auto-enabled.", speak = false)
            } else if (!connected && cfg.wakeWord.enabled) {
                app.bluetoothAudioManager.releaseBluetoothMicRouting()
                publishReply("Bluetooth earbuds disconnected — switched cleanly to Phone Microphone fallback.", speak = false)
            }
        }

        refreshInstalledApps()
        refreshSystemStates()
        reindexLocalFiles(silent = true)

        viewModelScope.launch {
            devicePowerState.collect { power ->
                val cfg = settings.value
                wakeWordEngine.updateSettings(
                    settings = cfg.wakeWord,
                    languageMode = cfg.voiceLanguage,
                    devicePowerThrottled = power.shouldAutoThrottleVad
                )
            }
        }

        viewModelScope.launch {
            settings.collect { cfg ->
                app.audioTtsEngine.configure(
                    rate = cfg.speechSpeed,
                    volume = cfg.assistantVolume,
                    preferredVoiceName = cfg.ttsVoiceName
                )
                if (cfg.features.bluetoothEngine) {
                    app.bluetoothManager.start()
                    app.bluetoothAudioManager.startMonitoring()
                } else {
                    app.bluetoothManager.stop()
                    app.bluetoothAudioManager.stopMonitoring()
                }
                voiceEngine.refreshCapabilities(cfg.features.offlineModeOnly)
                val throttled = devicePowerState.value.shouldAutoThrottleVad
                wakeWordEngine.updateSettings(
                    settings = cfg.wakeWord,
                    languageMode = cfg.voiceLanguage,
                    devicePowerThrottled = throttled
                )
                if (cfg.wakeWord.enabled && cfg.features.voiceRecognition) {
                    if (!wakeWordState.value.isPausedByUser) {
                        val started = wakeWordEngine.startMonitoring(
                            settings = cfg.wakeWord,
                            languageMode = cfg.voiceLanguage,
                            devicePowerThrottled = throttled
                        )
                        if (started) {
                            BudsAiVoiceService.startWakeWordMode(app, cfg.wakeWord.wakePhrase)
                        } else if (!speechState.value.isListening) {
                            BudsAiVoiceService.stop(app)
                        }
                    }
                } else if (!speechState.value.isListening) {
                    wakeWordEngine.stopMonitoring()
                    BudsAiVoiceService.stop(app)
                }
            }
        }
    }

    fun consumeNavigationEvent() {
        _navigationEvent.value = null
    }

    fun refreshSystemStates() {
        val snap = permissionManager.inspect()
        _permissions.value = snap
        val cfg = settings.value
        if (cfg.features.bluetoothEngine) {
            app.bluetoothManager.refresh()
            app.bluetoothAudioManager.refreshState()
        }
        app.devicePowerMonitor.refresh()
        app.shizukuBridge.refreshStatus()
        app.shizukuCommandRunner.refreshConnectionState()
        val hasDirectStorage = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            runCatching { android.os.Environment.isExternalStorageManager() }.getOrDefault(false)
        } else {
            false
        }
        app.shizukuCommandRunner.syncCapabilityBadges(
            micGranted = snap.recordAudioGranted,
            notificationsGranted = snap.postNotificationsGranted,
            bluetoothGranted = snap.bluetoothConnectGranted,
            dozeExempt = snap.batteryOptimizationExempt,
            notificationListenerAllowed = snap.notificationAccessEnabled,
            pdfStorageUnlocked = hasDirectStorage || cfg.studyFolderUris.isNotEmpty()
        )
        _isNewPipeInstalled.value = app.smartPlaybackExecutor.findInstalledNewPipePackage() != null
        voiceEngine.refreshCapabilities(cfg.features.offlineModeOnly)
        wakeWordEngine.inspectCapability(cfg.wakeWord.allowNetworkSpeechFallback)
        val media = app.mediaAndSearchEngine.inspectActiveMedia(snap.notificationAccessEnabled)
        _assistantState.value = _assistantState.value.copy(activeMediaInfo = media)
    }

    fun refreshInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            val indexed = app.installedAppIndexer.refreshNow()
            _installedApps.value = indexed.map { it.toInstalledAppInfo() }
        }
    }

    fun toggleListening() {
        if (speechState.value.isListening) {
            stopListening()
        } else {
            startListening()
        }
    }

    private fun onHeyGammaDetected(trailingCommand: String) {
        val cfg = settings.value
        val hasTrailing = trailingCommand.isNotBlank()
        _assistantState.value = _assistantState.value.copy(
            activationStage = WakeActivationStage.WAKE_DETECTED,
            lastSpokenText = cfg.wakeWord.wakePhrase,
            assistantReply = "Yes, I'm listening.",
            limitationNotice = null
        )

        val transitioned = BudsAiVoiceService.transitionWakeWordToCommand(
            context = app,
            wakePhrase = cfg.wakeWord.wakePhrase,
            hasTrailingCommand = hasTrailing
        )

        if (hasTrailing) {
            handleCommandInput(trailingCommand, confidence = 0.95f, language = cfg.voiceLanguage)
            return
        }

        // If the foreground service could not handle the async HAL handoff (e.g. direct trigger), proceed directly
        if (!transitioned) {
            proceedAfterWakeWordHandoff()
        }
    }

    private fun proceedAfterWakeWordHandoff() {
        val cfg = settings.value
        if (cfg.wakeWord.voiceConfirmationEnabled) {
            _assistantState.value = _assistantState.value.copy(
                activationStage = WakeActivationStage.CONFIRMING_VOICE
            )
            app.audioTtsEngine.speak(
                text = "Yes, I'm listening.",
                languageMode = VoiceLanguageMode.ENGLISH,
                flushQueue = true,
                onDone = { startListening() }
            )
        } else {
            startListening()
        }
    }

    fun startListening() {
        val cfg = settings.value
        if (!cfg.features.voiceRecognition) {
            publishReply("Voice Recognition is disabled in Feature Control Center.", speak = false)
            return
        }
        refreshSystemStates()
        if (!_permissions.value.recordAudioGranted) {
            publishReply(
                text = "Microphone permission is required for voice commands.",
                limitation = "Grant RECORD_AUDIO in the Permissions screen, or type a command below.",
                speak = false
            )
            return
        }
        wakeWordEngine.pauseForActiveCommand()
        app.audioTtsEngine.stopSpeaking()
        if (cfg.features.bluetoothEngine) {
            app.audioTtsEngine.prepareInputRouting(cfg.wakeWord.micSourcePreference)
        }
        _assistantState.value = _assistantState.value.copy(
            activationStage = WakeActivationStage.LISTENING_COMMAND
        )
        BudsAiVoiceService.startCommandCapture(
            context = app,
            returnToWakeWord = cfg.wakeWord.enabled,
            wakePhrase = cfg.wakeWord.wakePhrase
        )
        val offlineOnly = cfg.features.offlineModeOnly || !cfg.wakeWord.allowNetworkSpeechFallback
        voiceEngine.startListening(cfg.voiceLanguage, offlineOnly)
    }

    fun pauseWakeListening() {
        wakeWordEngine.pauseByUser()
        BudsAiVoiceService.pauseWakeWord(app)
    }

    fun resumeWakeListening() {
        val cfg = settings.value
        if (!cfg.wakeWord.enabled) {
            setWakeWordEnabled(true)
            return
        }
        val ok = wakeWordEngine.resumeByUser()
        if (ok) {
            BudsAiVoiceService.resumeWakeWord(app, cfg.wakeWord.wakePhrase)
        }
    }

    fun stopListening() {
        voiceEngine.stopListening()
        app.audioTtsEngine.releaseInputRouting()
        _assistantState.value = _assistantState.value.copy(
            activationStage = WakeActivationStage.IDLE
        )
        if (settings.value.wakeWord.enabled && settings.value.features.voiceRecognition && !wakeWordState.value.isPausedByUser) {
            wakeWordEngine.resumeAfterCommand()
            BudsAiVoiceService.returnToWakeWordMode(app, settings.value.wakeWord.wakePhrase)
        } else if (!settings.value.wakeWord.enabled) {
            BudsAiVoiceService.stop(app)
        }
    }

    fun stopAllListening() {
        voiceEngine.stopListening()
        wakeWordEngine.stopMonitoring()
        app.audioTtsEngine.stopSpeaking()
        app.audioTtsEngine.releaseInputRouting()
        BudsAiVoiceService.stop(app)
        _assistantState.value = _assistantState.value.copy(
            activationStage = WakeActivationStage.IDLE,
            assistantReply = "Listening stopped and microphone released."
        )
        viewModelScope.launch {
            if (settings.value.wakeWord.enabled) {
                repository.setWakeWordEnabled(false)
            }
        }
    }

    fun stopSpeaking() {
        app.audioTtsEngine.stopSpeaking()
        if (_pdfUiState.value.isReadingAloud) {
            _pdfUiState.value = _pdfUiState.value.copy(isReadingAloud = false, isPaused = false)
        }
    }

    fun handleTypedCommand(text: String) {
        if (text.isBlank()) return
        if (_pendingConfirmation.value != null) {
            val decision = PreActionConfirmationEngine.classifyConfirmationUtterance(listOf(text.trim()))
            if (decision != ConfirmationDecision.UNRECOGNIZED) {
                handleConfirmationVoiceCandidates(listOf(text.trim()))
                return
            } else {
                // User typed a brand new command instead of answering confirmation
                cancelPendingConfirmation(timedOut = false, silent = true)
            }
        }
        handleCommandInput(text.trim(), confidence = 1.0f, language = settings.value.voiceLanguage)
    }

    fun cancelPendingDialog() {
        _assistantState.value = _assistantState.value.copy(
            dialogState = PendingDialogState.Idle,
            assistantReply = "Cancelled.",
            limitationNotice = null
        )
    }

    fun confirmPendingDialog() {
        if (_assistantState.value.dialogState != PendingDialogState.Idle) {
            handleTypedCommand("Haan")
        }
    }

    private fun handleCommandInput(
        transcript: String,
        confidence: Float,
        language: VoiceLanguageMode
    ) {
        handleCommandCandidates(
            candidates = listOf(transcript),
            confidenceScores = floatArrayOf(confidence),
            language = language
        )
    }

    /**
     * Ultra-low-latency streaming partial-result short-circuit (<200ms).
     * Immediately acts on confirmation replies ("haan", "yes", "no", "next") and, when
     * Quick Execute Safe Controls is opted in, on unambiguous harmless instant commands.
     */
    private fun handlePartialVoiceCandidates(
        partials: List<String>,
        language: VoiceLanguageMode
    ): Boolean {
        if (partials.isEmpty()) return false
        val startedAt = SystemClock.elapsedRealtime()

        // 1. Instant confirmation response (<200ms) while confirmation gate is open
        if (_pendingConfirmation.value != null) {
            val decision = PreActionConfirmationEngine.classifyConfirmationUtterance(partials)
            if (decision != ConfirmationDecision.UNRECOGNIZED) {
                app.audioTtsEngine.releaseInputRouting()
                when (decision) {
                    ConfirmationDecision.APPROVE -> approvePendingConfirmation()
                    ConfirmationDecision.NEXT -> nextPendingConfirmation()
                    ConfirmationDecision.CANCEL -> cancelPendingConfirmation(timedOut = false)
                    ConfirmationDecision.UNRECOGNIZED -> Unit
                }
                _lastResponseLatencyMs.value = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(35L)
                return true
            }
            return false
        }

        // 2. Unambiguous instant safe commands when user enables Quick Execute Safe Controls
        if (settings.value.quickExecuteSafeControls) {
            val instantCmd = CompoundCommandPlanner.detectInstantPartialCommand(partials)
            if (instantCmd != null) {
                app.audioTtsEngine.releaseInputRouting()
                viewModelScope.launch {
                    val t0 = SystemClock.elapsedRealtime()
                    executeParsedCommand(instantCmd, language)
                    _lastResponseLatencyMs.value = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(25L)
                }
                return true
            }
        }

        return false
    }

    private fun handleCommandCandidates(
        candidates: List<String>,
        confidenceScores: FloatArray?,
        language: VoiceLanguageMode
    ) {
        val cleanCandidates = candidates.map { it.trim() }.filter { it.isNotEmpty() }.take(5)
        if (cleanCandidates.isEmpty()) return
        val primaryTranscript = cleanCandidates.first()
        val pipelineStartMs = SystemClock.elapsedRealtime()

        viewModelScope.launch {
            val cfg = repository.currentSettings()
            val currentDialog = _assistantState.value.dialogState
            val aliases = repository.getAliasesSnapshot()

            _assistantState.value = _assistantState.value.copy(
                activationStage = WakeActivationStage.PROCESSING_COMMAND
            )

            // Multi-step Compound Command Planner (splits on "aur", "and", "phir", "uske baad", "then", max 3 steps)
            if (currentDialog == PendingDialogState.Idle) {
                val compoundSteps = CompoundCommandPlanner.splitCompoundCommand(primaryTranscript)
                if (compoundSteps.size > 1) {
                    _assistantState.value = _assistantState.value.copy(lastSpokenText = primaryTranscript)
                    for (stepText in compoundSteps) {
                        val parsedStep = app.commandEngine.parseBestCandidate(
                            candidates = listOf(stepText),
                            confidenceScores = confidenceScores,
                            customAliases = aliases,
                            wakePhrase = cfg.wakeWord.wakePhrase
                        )
                        if (parsedStep.category == CommandCategory.UNKNOWN_COMMAND) continue
                        val openedGate = executeParsedCommand(
                            command = parsedStep,
                            language = language,
                            allCandidates = listOf(stepText)
                        )
                        if (openedGate) break
                    }
                    val execMs = (SystemClock.elapsedRealtime() - pipelineStartMs).coerceAtLeast(15L)
                    _lastResponseLatencyMs.value = execMs
                    return@launch
                }
            }

            val parsedIfIdle = if (currentDialog == PendingDialogState.Idle) {
                app.commandEngine.parseBestCandidate(
                    candidates = cleanCandidates,
                    confidenceScores = confidenceScores,
                    customAliases = aliases,
                    wakePhrase = cfg.wakeWord.wakePhrase
                )
            } else {
                null
            }
            val transcript = parsedIfIdle?.rawText?.ifBlank { primaryTranscript } ?: primaryTranscript
            val confidence = parsedIfIdle?.confidence
                ?: confidenceScores?.firstOrNull()?.takeIf { it >= 0f }
                ?: 0.85f

            val turn = app.dialogStateMachine.processTurn(
                currentState = currentDialog,
                userUtterance = transcript,
                parsedIfIdle = parsedIfIdle,
                requireConfirmation = cfg.requireConfirmationForActions
            )

            _assistantState.value = _assistantState.value.copy(
                lastSpokenText = transcript,
                dialogState = turn.nextState,
                lastCategory = parsedIfIdle?.category ?: _assistantState.value.lastCategory
            )

            // Handle confirmed message sending
            val confirmedMsg = turn.confirmedMessageSend
            if (confirmedMsg != null) {
                if (!cfg.features.messageReply) {
                    publishReply("Message Reply is disabled in Feature Control Center.", speak = true)
                    return@launch
                }
                val (recipient, body, notifKey) = confirmedMsg
                val outcome = NotificationBridge.sendDirectReply(app, recipient, body, notifKey)
                publishReply(outcome.message, outcome.limitationNote, speak = true)
                repository.recordCommand(
                    transcript,
                    CommandCategory.MESSAGE_REPLY.name,
                    outcome.message,
                    language.localeTag,
                    confidence,
                    outcome.success
                )
                _lastResponseLatencyMs.value = (SystemClock.elapsedRealtime() - pipelineStartMs).coerceAtLeast(15L)
                return@launch
            }

            // If dialog is waiting for user follow-up / confirmation, speak the prompt
            val commandToRun = turn.readyToExecute
            if (commandToRun == null) {
                publishReply(turn.spokenPrompt, speak = true)
                _lastResponseLatencyMs.value = (SystemClock.elapsedRealtime() - pipelineStartMs).coerceAtLeast(15L)
                return@launch
            }

            executeParsedCommand(commandToRun, language, allCandidates = cleanCandidates)
            val sttMs = voiceEngine.state.value.lastRecognitionLatencyMs
            val execMs = (SystemClock.elapsedRealtime() - pipelineStartMs).coerceAtLeast(10L)
            _lastResponseLatencyMs.value = if (sttMs in 1L..3_000L) (sttMs + execMs) else execMs
        }
    }

    /**
     * Executes a single parsed command. Returns `true` if the Mandatory Pre-Action Confirmation Gate
     * was opened (so compound command chains pause cleanly awaiting user confirmation).
     */
    private suspend fun executeParsedCommand(
        command: ParsedCommand,
        language: VoiceLanguageMode,
        allCandidates: List<String> = listOf(command.rawText)
    ): Boolean {
        val cfg = repository.currentSettings()
        val perm = permissionManager.inspect()
        _permissions.value = perm

        var reply = ""
        var limitation: String? = null
        var succeeded = true

        when (command.category) {
            CommandCategory.APP_OPEN -> {
                if (command.target.equals("BUDS AI PDF", ignoreCase = true)) {
                    _navigationEvent.value = "pdf"
                    reply = "Opening built-in BUDS AI PDF Reader."
                } else {
                    val searchQueries = (listOf(command.target) + allCandidates)
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinct()
                    val rankedApps = app.installedAppIndexer.findTopMatches(searchQueries, limit = 3)
                    val topApps = rankedApps.map { it.appInfo }.ifEmpty {
                        val appsList = _installedApps.value.ifEmpty {
                            app.installedAppIndexer.refreshNow().map { it.toInstalledAppInfo() }
                                .also { _installedApps.value = it }
                        }
                        app.appLauncherEngine.findTopMatches(command.target, appsList, limit = 3)
                    }
                    val topConfidence = rankedApps.firstOrNull()?.confidence ?: 0.80f

                    if (topApps.isNotEmpty()) {
                        val mustConfirm = CompoundCommandPlanner.requiresConfirmation(
                            category = CommandCategory.APP_OPEN,
                            matchConfidence = topConfidence,
                            alwaysAskBeforeOpening = cfg.alwaysAskBeforeOpening,
                            quickExecuteSafeControls = cfg.quickExecuteSafeControls
                        )
                        if (mustConfirm) {
                            presentPreActionConfirmation(
                                PendingConfirmationTarget.AppLaunch(
                                    candidates = topApps,
                                    activeIndex = 0,
                                    spokenQuery = command.target
                                )
                            )
                            return true
                        } else {
                            val outcome = app.smartPlaybackExecutor.executeConfirmedAppLaunch(
                                app = topApps.first(),
                                onStopMicAndVad = { stopMicAndPauseVadForPlayback() }
                            )
                            reply = outcome.message
                            limitation = outcome.limitationNote
                            succeeded = outcome.success
                            if (outcome.success) {
                                repository.recordAppLaunch(topApps.first().packageName, topApps.first().label)
                            }
                        }
                    } else {
                        val result = CommandProcessingService.dispatchAndAwait(
                            context = app,
                            spokenText = command.rawText.ifBlank { "Open ${command.target}" },
                            languageMode = language,
                            speakFeedback = false,
                            recordHistory = false
                        )
                        reply = result.spokenFeedback
                        limitation = result.limitationNote
                        succeeded = result.succeeded
                    }
                }
            }

            CommandCategory.APP_CLOSE -> {
                val targetName = command.target.trim()
                val matchedApp = _installedApps.value.firstOrNull {
                    it.label.equals(targetName, ignoreCase = true) ||
                        it.normalizedLabel.contains(targetName.lowercase())
                }
                if (cfg.wakeWord.shizukuAppCloseEnabled &&
                    app.shizukuBridge.state.value.isAuthorized &&
                    matchedApp != null
                ) {
                    val shizukuResult = app.shizukuBridge.forceStopUserApp(
                        packageName = matchedApp.packageName,
                        displayLabel = matchedApp.label
                    )
                    reply = shizukuResult.message
                    succeeded = shizukuResult.success
                    if (!shizukuResult.success) {
                        navigateToHomeScreen()
                    }
                } else {
                    navigateToHomeScreen()
                    reply = if (targetName.isNotBlank()) {
                        "Minimized $targetName and returned to the Home screen."
                    } else {
                        "Returned to the Home screen."
                    }
                    limitation = "Android blocks standard apps from force-closing other apps. Enable optional Shizuku App Close in Hey Gamma Control Center for direct non-root closing."
                }
            }

            CommandCategory.APP_SEARCH -> {
                _navigationEvent.value = "apps"
                val matches = _installedApps.value.filter {
                    it.normalizedLabel.contains(command.target.lowercase())
                }
                reply = if (matches.isEmpty()) {
                    succeeded = false
                    "No installed app matched \"${command.target}\"."
                } else {
                    "Found ${matches.size} app(s): ${matches.take(4).joinToString { it.label }}."
                }
            }

            CommandCategory.MEDIA_PLAY -> {
                if (!cfg.features.musicControl) {
                    succeeded = false
                    reply = "Music Control is disabled in Feature Control Center."
                } else {
                    val outcome = app.mediaAndSearchEngine.play(perm.notificationAccessEnabled)
                    reply = outcome.message
                    limitation = outcome.limitationNote
                    succeeded = outcome.success
                }
            }

            CommandCategory.MEDIA_PAUSE -> {
                if (!cfg.features.musicControl) {
                    succeeded = false
                    reply = "Music Control is disabled in Feature Control Center."
                } else {
                    val outcome = app.mediaAndSearchEngine.pause(perm.notificationAccessEnabled)
                    reply = outcome.message
                    succeeded = outcome.success
                }
            }

            CommandCategory.MEDIA_NEXT -> {
                if (!cfg.features.musicControl) {
                    succeeded = false
                    reply = "Music Control is disabled in Feature Control Center."
                } else {
                    val outcome = app.mediaAndSearchEngine.next(perm.notificationAccessEnabled)
                    reply = outcome.message
                    succeeded = outcome.success
                }
            }

            CommandCategory.MEDIA_PREVIOUS -> {
                if (!cfg.features.musicControl) {
                    succeeded = false
                    reply = "Music Control is disabled in Feature Control Center."
                } else {
                    val outcome = app.mediaAndSearchEngine.previous(perm.notificationAccessEnabled)
                    reply = outcome.message
                    succeeded = outcome.success
                }
            }

            CommandCategory.MEDIA_INFO -> {
                val info = app.mediaAndSearchEngine.inspectActiveMedia(perm.notificationAccessEnabled)
                _assistantState.value = _assistantState.value.copy(activeMediaInfo = info)
                reply = if (info.hasActiveSession && info.title.isNotBlank()) {
                    val by = if (info.artist.isNotBlank()) " by ${info.artist}" else ""
                    "Currently ${if (info.isPlaying) "playing" else "paused"}: ${info.title}$by."
                } else {
                    succeeded = false
                    limitation = if (!perm.notificationAccessEnabled) {
                        "Grant Notification Access to inspect active MediaSession titles."
                    } else null
                    "No active media session detected right now."
                }
            }

            CommandCategory.VOLUME_UP -> {
                val outcome = app.mediaAndSearchEngine.volumeUp()
                reply = outcome.message
            }

            CommandCategory.VOLUME_DOWN -> {
                val outcome = app.mediaAndSearchEngine.volumeDown()
                reply = outcome.message
            }

            CommandCategory.YOUTUBE_SEARCH -> {
                if (!cfg.features.videoControl) {
                    succeeded = false
                    reply = "Video Control is disabled in Feature Control Center."
                } else {
                    _assistantState.value = _assistantState.value.copy(
                        assistantReply = "Searching top YouTube matches for \"${command.target}\"..."
                    )
                    val discovery = app.youTubeSmartSearchEngine.searchBestMatches(
                        query = command.target,
                        qualityModifiers = command.qualityModifiers
                    )
                    if (discovery.topCandidates.isNotEmpty()) {
                        if (cfg.alwaysAskBeforeOpening) {
                            presentPreActionConfirmation(
                                PendingConfirmationTarget.YouTubeVideo(
                                    candidates = discovery.topCandidates,
                                    activeIndex = 0,
                                    fallbackSearchQuery = command.target
                                )
                            )
                            return true
                        } else {
                            val chosen = discovery.topCandidates.first()
                            lastConfirmedYouTubeVideo = chosen
                            val outcome = app.smartPlaybackExecutor.executeConfirmedVideoPlayback(
                                video = chosen,
                                preferredPlayer = cfg.preferredVideoPlayer,
                                keepNewPipeAlive = cfg.keepNewPipeAlive,
                                wakeScreenForOfficialYouTube = cfg.wakeScreenForOfficialYouTube,
                                onStopMicAndVad = { stopMicAndPauseVadForPlayback() }
                            )
                            reply = outcome.message
                            limitation = outcome.limitationNote
                            succeeded = outcome.success
                        }
                    } else if (cfg.alwaysAskBeforeOpening) {
                        presentPreActionConfirmation(
                            PendingConfirmationTarget.YouTubeFallbackSearch(query = command.target)
                        )
                        return true
                    } else {
                        val outcome = app.mediaAndSearchEngine.searchYouTube(command.target)
                        reply = outcome.message
                        limitation = discovery.fallbackMessage ?: outcome.limitationNote
                        succeeded = outcome.success
                    }
                }
            }

            CommandCategory.REPLAY_LAST_MEDIA -> {
                val cachedVideo = lastConfirmedYouTubeVideo
                if (cachedVideo == null) {
                    succeeded = false
                    reply = if (language == VoiceLanguageMode.ENGLISH) {
                        "No YouTube song or video has been played in this session yet."
                    } else {
                        "Is session mein abhi tak koi song ya video play nahi hua hai."
                    }
                } else if (cfg.alwaysAskBeforeOpening) {
                    presentPreActionConfirmation(
                        PendingConfirmationTarget.YouTubeVideo(
                            candidates = listOf(cachedVideo),
                            activeIndex = 0,
                            fallbackSearchQuery = cachedVideo.title
                        )
                    )
                    return true
                } else {
                    val outcome = app.smartPlaybackExecutor.executeConfirmedVideoPlayback(
                        video = cachedVideo,
                        preferredPlayer = cfg.preferredVideoPlayer,
                        keepNewPipeAlive = cfg.keepNewPipeAlive,
                        wakeScreenForOfficialYouTube = cfg.wakeScreenForOfficialYouTube,
                        onStopMicAndVad = { stopMicAndPauseVadForPlayback() }
                    )
                    reply = outcome.message
                    limitation = outcome.limitationNote
                    succeeded = outcome.success
                }
            }

            CommandCategory.GOOGLE_SEARCH -> {
                if (!cfg.features.googleSearch) {
                    succeeded = false
                    reply = "Google Search is disabled in Feature Control Center."
                } else if (cfg.features.offlineModeOnly) {
                    succeeded = false
                    reply = "Offline-only mode is active. Disable it in Feature Control Center to open web searches."
                } else {
                    val outcome = app.mediaAndSearchEngine.searchGoogle(command.target)
                    reply = outcome.message
                    limitation = outcome.limitationNote
                    succeeded = outcome.success
                }
            }

            CommandCategory.MESSAGE_READ -> {
                if (!cfg.features.notificationReader) {
                    succeeded = false
                    reply = "Notification Reader is disabled in Feature Control Center."
                } else if (cfg.features.privacyMode) {
                    succeeded = false
                    reply = "Privacy Mode is ON — notification reading is paused."
                } else if (!perm.notificationAccessEnabled) {
                    succeeded = false
                    limitation = "Enable BUDS AI in Android Notification Access settings to read incoming messages."
                    reply = "Notification Access is not enabled yet. Opening Permissions guide."
                    _navigationEvent.value = "permissions"
                } else {
                    val filter = command.target.trim().lowercase()
                    val live = NotificationBridge.liveNotifications.value
                    val matchedLive = if (filter.isEmpty()) live.take(3) else live.filter {
                        it.sender.lowercase().contains(filter) || it.appName.lowercase().contains(filter)
                    }.take(3)

                    if (matchedLive.isNotEmpty()) {
                        matchedLive.forEach { NotificationBridge.markSpoken(it.key) }
                        reply = matchedLive.joinToString(" ") { item ->
                            item.preparedTtsText.ifBlank {
                                NotificationTtsPreparer.prepareForTts(
                                    notificationKey = item.key,
                                    packageName = item.packageName,
                                    appName = item.appName,
                                    sender = item.sender,
                                    rawMessage = item.messageText,
                                    preferredLanguage = cfg.voiceLanguage,
                                    timestamp = item.timestamp,
                                    canDirectReply = item.canDirectReply
                                ).preparedSpeechText
                            }
                        }
                    } else {
                        val stored = repository.getRecentNotificationsSnapshot()
                        val matchedStored = if (filter.isEmpty()) stored.take(3) else stored.filter {
                            it.sender.lowercase().contains(filter) || it.appName.lowercase().contains(filter)
                        }.take(3)
                        if (matchedStored.isNotEmpty()) {
                            reply = matchedStored.joinToString(" ") { rec ->
                                NotificationTtsPreparer.prepareForTts(
                                    notificationKey = rec.notificationKey,
                                    packageName = rec.packageName,
                                    appName = rec.appName,
                                    sender = rec.sender,
                                    rawMessage = rec.messageText,
                                    preferredLanguage = cfg.voiceLanguage,
                                    timestamp = rec.receivedAt,
                                    canDirectReply = rec.canDirectReply
                                ).preparedSpeechText
                            }
                        } else {
                            succeeded = false
                            reply = if (filter.isEmpty()) {
                                "Abhi koi naya readable notification nahi hai."
                            } else {
                                "${command.target} ka koi recent notification nahi mila."
                            }
                        }
                    }
                }
            }

            CommandCategory.MESSAGE_REPLY -> {
                // Handled by DialogStateMachine before reaching executeParsedCommand
                reply = "Reply flow initialized."
            }

            CommandCategory.VOICE_TYPING -> {
                if (!cfg.features.voiceKeyboard) {
                    succeeded = false
                    reply = "Voice Keyboard is disabled in Feature Control Center."
                } else if (!perm.voiceKeyboardEnabled) {
                    limitation = "Enable BUDS AI Voice Keyboard in Android System Keyboard settings first."
                    reply = "BUDS AI Voice Keyboard is built in. Opening setup instructions."
                    _navigationEvent.value = "keyboard"
                } else {
                    permissionManager.showKeyboardPicker()
                    reply = "Showing Android keyboard picker — choose BUDS AI Voice Keyboard."
                }
            }

            CommandCategory.PDF_LIST -> {
                if (!cfg.features.pdfReader) {
                    succeeded = false
                    reply = "PDF Reader is disabled in Feature Control Center."
                } else {
                    val docs = repository.getPdfSnapshot()
                    _navigationEvent.value = "pdf"
                    if (docs.isEmpty()) {
                        succeeded = false
                        reply = "Abhi koi PDF folder index nahi hua hai. PDF tab mein folder select karein."
                    } else {
                        val names = docs.take(6).joinToString(", ") { it.fileName.removeSuffix(".pdf") }
                        reply = "Aapki library mein ${docs.size} PDF files hain: $names."
                    }
                }
            }

            CommandCategory.LOCAL_FILE_OPEN, CommandCategory.PDF_OPEN, CommandCategory.PDF_READ -> {
                if (!cfg.features.pdfReader && command.category != CommandCategory.LOCAL_FILE_OPEN) {
                    succeeded = false
                    reply = "PDF Reader is disabled in Feature Control Center."
                } else {
                    val docs = repository.getPdfSnapshot()
                    val folders = effectiveStudyFolders(cfg)
                    val matches = app.localSmartFileIndexer.findBestMatches(
                        query = command.target,
                        fileTypeHint = command.fileTypeHint.ifBlank {
                            if (command.category == CommandCategory.LOCAL_FILE_OPEN) "" else "PDF"
                        },
                        qualityModifiers = command.qualityModifiers,
                        roomPdfs = docs,
                        studyFolderUris = folders,
                        limit = 3
                    )
                    _indexedLocalFilesCount.value = app.localSmartFileIndexer.cachedCount()

                    if (matches.isEmpty()) {
                        succeeded = false
                        _missingFileQueryForSafWizard.value = command.target.ifBlank { "PDF" }
                        reply = if (language == VoiceLanguageMode.ENGLISH) {
                            "No local file matching \"${command.target}\" was found. Tap Grant Study Folder to add your Downloads or Notes folder."
                        } else {
                            "Aapke phone mein \"${command.target}\" naam ki koi PDF ya file nahi mili. Niche Grant Study Folder par tap karein."
                        }
                    } else if (cfg.alwaysAskBeforeOpening && command.category != CommandCategory.PDF_READ) {
                        presentPreActionConfirmation(
                            PendingConfirmationTarget.LocalFile(
                                candidates = matches,
                                activeIndex = 0,
                                query = command.target
                            )
                        )
                        return true
                    } else {
                        val chosen = matches.first().file
                        val shouldSpeakPage = command.category == CommandCategory.PDF_READ
                        val opened = openIndexedLocalFile(chosen, cfg, autoReadAloud = shouldSpeakPage)
                        succeeded = opened
                        reply = if (opened) {
                            if (shouldSpeakPage) "${chosen.displayName} khol kar padh raha hoon."
                            else "${chosen.displayName} open ho gaya hai."
                        } else {
                            "Could not open ${chosen.displayName}."
                        }
                    }
                }
            }

            CommandCategory.REPLAY_LAST_FILE -> {
                val cachedFile = lastConfirmedLocalFile
                if (cachedFile == null) {
                    succeeded = false
                    reply = if (language == VoiceLanguageMode.ENGLISH) {
                        "No local PDF or file has been opened in this session yet."
                    } else {
                        "Is session mein abhi tak koi PDF ya file open nahi hui hai."
                    }
                } else if (cfg.alwaysAskBeforeOpening) {
                    presentPreActionConfirmation(
                        PendingConfirmationTarget.LocalFile(
                            candidates = listOf(
                                com.example.budsai.features.files.RankedLocalFileMatch(
                                    file = cachedFile,
                                    matchPercent = 100,
                                    rawScore = 1.0f
                                )
                            ),
                            activeIndex = 0,
                            query = cachedFile.displayName
                        )
                    )
                    return true
                } else {
                    val opened = openIndexedLocalFile(cachedFile, cfg, autoReadAloud = false)
                    succeeded = opened
                    reply = if (opened) "Re-opening ${cachedFile.displayName}." else "Could not re-open ${cachedFile.displayName}."
                }
            }

            CommandCategory.PDF_NEXT_PAGE -> {
                val active = _pdfUiState.value.activePage
                if (active == null) {
                    succeeded = false
                    reply = "Abhi koi PDF khula nahi hai."
                } else if (active.pageIndex + 1 >= active.totalPages) {
                    succeeded = false
                    reply = "Yeh PDF ka aakhiri page hai."
                } else {
                    loadPdfPageByIndex(active.uriString, active.fileName, active.pageIndex + 1, autoRead = true)
                    reply = "Page ${active.pageIndex + 2} khol kar padh raha hoon."
                }
            }

            CommandCategory.PDF_PREV_PAGE -> {
                val active = _pdfUiState.value.activePage
                if (active == null) {
                    succeeded = false
                    reply = "Abhi koi PDF khula nahi hai."
                } else if (active.pageIndex <= 0) {
                    succeeded = false
                    reply = "Aap pehle page par hain."
                } else {
                    loadPdfPageByIndex(active.uriString, active.fileName, active.pageIndex - 1, autoRead = true)
                    reply = "Page ${active.pageIndex} khol kar padh raha hoon."
                }
            }

            CommandCategory.PDF_PAUSE -> {
                pausePdfReading()
                reply = "PDF reading pause kar di gayi hai."
            }

            CommandCategory.PDF_RESUME -> {
                resumePdfReading()
                reply = "PDF reading dobara shuru ki ja rahi hai."
            }

            CommandCategory.PDF_STOP -> {
                stopPdfReading()
                reply = "PDF reading band kar di gayi hai."
            }

            CommandCategory.BLUETOOTH_STATUS -> {
                val bt = app.bluetoothAudioManager.refreshState()
                reply = bt.statusDetail
            }

            CommandCategory.TELL_TIME -> {
                val nowStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
                reply = when (language) {
                    VoiceLanguageMode.HINDI -> "अभी समय $nowStr है।"
                    VoiceLanguageMode.HINGLISH -> "Abhi $nowStr baje hain."
                    VoiceLanguageMode.ENGLISH -> "It is currently $nowStr."
                }
            }

            CommandCategory.TELL_DATE -> {
                val dateStr = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date())
                reply = when (language) {
                    VoiceLanguageMode.HINDI -> "आज की तारीख $dateStr है।"
                    VoiceLanguageMode.HINGLISH -> "Aaj $dateStr hai."
                    VoiceLanguageMode.ENGLISH -> "Today is $dateStr."
                }
            }

            CommandCategory.BATTERY_STATUS -> {
                val power = app.devicePowerMonitor.refresh()
                val chargingLabel = if (power.isCharging) "charging" else "not charging"
                reply = when (language) {
                    VoiceLanguageMode.HINDI -> "फ़ोन की बैटरी ${power.batteryPercent} प्रतिशत है।"
                    VoiceLanguageMode.HINGLISH -> "Phone ki battery ${power.batteryPercent} percent hai ($chargingLabel)."
                    VoiceLanguageMode.ENGLISH -> "Battery is at ${power.batteryPercent} percent and $chargingLabel."
                }
            }

            CommandCategory.DIAL_CALL -> {
                val rawTarget = command.target.trim()
                val digits = rawTarget.filter { it.isDigit() || it == '+' }
                if (digits.length >= 3 && cfg.wakeWord.shizukuDirectCallEnabled && app.shizukuBridge.state.value.isAuthorized) {
                    val outcome = app.shizukuBridge.placeDirectCallIfAuthorized(digits)
                    reply = outcome.message
                    succeeded = outcome.success
                    if (!outcome.success) {
                        openSafeDialer(digits)
                    }
                } else {
                    openSafeDialer(digits)
                    reply = if (digits.isNotEmpty()) {
                        "Opening Phone Dialer for $digits."
                    } else if (rawTarget.isNotEmpty()) {
                        "Opening Phone Dialer — select \"$rawTarget\" to call."
                    } else {
                        "Opening Phone Dialer."
                    }
                }
            }

            CommandCategory.STOP_LISTENING -> {
                reply = "Turning off listening and releasing the microphone."
                wakeWordEngine.stopMonitoring()
                BudsAiVoiceService.stop(app)
                repository.setWakeWordEnabled(false)
            }

            CommandCategory.WAKE_ASSISTANT -> {
                reply = "Yes, I'm listening."
            }

            CommandCategory.TORCH_ON -> {
                val outcome = app.deviceSettingsController.setTorch(true)
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.TORCH_OFF -> {
                val outcome = app.deviceSettingsController.setTorch(false)
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.VOLUME_SET -> {
                val pct = command.target.toIntOrNull() ?: 50
                val outcome = app.deviceSettingsController.setVolumePercent(pct)
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.VOLUME_MUTE -> {
                val mute = !command.target.equals("OFF", ignoreCase = true)
                val outcome = app.deviceSettingsController.setMuted(mute)
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.BRIGHTNESS_SET -> {
                val pct = command.target.toIntOrNull() ?: 50
                val outcome = app.deviceSettingsController.setBrightnessPercent(pct)
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.WIFI_TOGGLE -> {
                val enable = !command.target.equals("OFF", ignoreCase = true)
                val outcome = app.deviceSettingsController.setWifiEnabled(enable)
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.MOBILE_DATA_TOGGLE -> {
                val enable = !command.target.equals("OFF", ignoreCase = true)
                presentPreActionConfirmation(
                    PendingConfirmationTarget.SensitiveSettingChange(
                        settingLabel = if (enable) "Turn Mobile Data ON" else "Turn Mobile Data OFF",
                        command = command
                    )
                )
                return true
            }

            CommandCategory.BLUETOOTH_TOGGLE -> {
                val enable = !command.target.equals("OFF", ignoreCase = true)
                val outcome = app.deviceSettingsController.setBluetoothEnabled(enable)
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.DARK_MODE_TOGGLE -> {
                val enable = !command.target.equals("OFF", ignoreCase = true)
                val outcome = app.deviceSettingsController.setDarkModeEnabled(enable)
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.DND_TOGGLE -> {
                val enable = !command.target.equals("OFF", ignoreCase = true)
                presentPreActionConfirmation(
                    PendingConfirmationTarget.SensitiveSettingChange(
                        settingLabel = if (enable) "Turn Do Not Disturb ON" else "Turn Do Not Disturb OFF",
                        command = command
                    )
                )
                return true
            }

            CommandCategory.AUTO_ROTATE_TOGGLE -> {
                val enable = !command.target.equals("OFF", ignoreCase = true)
                val outcome = app.deviceSettingsController.setAutoRotateEnabled(enable)
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.OPEN_SETTINGS_PAGE -> {
                val outcome = app.deviceSettingsController.openSettingsPage(command.target)
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.APP_DEEP_LINK_SEARCH -> {
                val spec = InstalledAppIndexer.resolveDeepLinkSpec(
                    appQuery = command.target,
                    searchQuery = command.secondaryPayload,
                    installedApps = app.installedAppIndexer.getSnapshotOrRefresh()
                )
                if (spec == null) {
                    succeeded = false
                    reply = "Could not build deep-link search for \"${command.target}\"."
                } else if (cfg.alwaysAskBeforeOpening) {
                    presentPreActionConfirmation(PendingConfirmationTarget.AppDeepLink(spec))
                    return true
                } else {
                    val outcome = app.installedAppIndexer.launchDeepLink(spec)
                    reply = outcome.message
                    succeeded = outcome.success
                }
            }

            CommandCategory.LOCAL_SONG_PLAY -> {
                val matches = app.localSmartFileIndexer.findBestLocalSongs(
                    query = command.target,
                    studyFolderUris = effectiveStudyFolders(cfg),
                    limit = 3
                )
                _indexedLocalFilesCount.value = app.localSmartFileIndexer.cachedCount()
                if (matches.isEmpty()) {
                    succeeded = false
                    reply = if (language == VoiceLanguageMode.ENGLISH) {
                        "No local audio track matching \"${command.target}\" found on your device."
                    } else {
                        "Phone mein \"${command.target}\" naam ka koi local song nahi mila."
                    }
                } else if (cfg.alwaysAskBeforeOpening) {
                    presentPreActionConfirmation(
                        PendingConfirmationTarget.LocalSong(
                            candidates = matches,
                            activeIndex = 0,
                            query = command.target
                        )
                    )
                    return true
                } else {
                    val outcome = app.smartPlaybackExecutor.executeConfirmedLocalSongPlayback(
                        song = matches.first().file,
                        onStopMicAndVad = { stopMicAndPauseVadForPlayback() }
                    )
                    reply = outcome.message
                    succeeded = outcome.success
                }
            }

            CommandCategory.UI_CLICK -> {
                val outcome = BudsAccessibilityAgentService.executeAction { it.clickByText(command.target) }
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.UI_TYPE -> {
                val submit = command.secondaryPayload.equals("SUBMIT_SEARCH", ignoreCase = true)
                val outcome = BudsAccessibilityAgentService.executeAction { it.typeText(command.target, submitSearch = submit) }
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.UI_SCROLL_DOWN -> {
                val outcome = BudsAccessibilityAgentService.executeAction { it.scrollDown() }
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.UI_SCROLL_UP -> {
                val outcome = BudsAccessibilityAgentService.executeAction { it.scrollUp() }
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.UI_BACK -> {
                val outcome = BudsAccessibilityAgentService.executeAction { it.performBack() }
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.UI_HOME -> {
                val outcome = if (BudsAccessibilityAgentService.isConnected()) {
                    BudsAccessibilityAgentService.executeAction { it.performHome() }
                } else {
                    navigateToHomeScreen()
                    com.example.budsai.features.media.ActionOutcome(true, "Returned to Home screen.")
                }
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.UI_RECENTS -> {
                val outcome = BudsAccessibilityAgentService.executeAction { it.openRecents() }
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.UI_NOTIFICATIONS -> {
                val outcome = BudsAccessibilityAgentService.executeAction { it.openNotifications() }
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.UI_SCREENSHOT -> {
                val outcome = BudsAccessibilityAgentService.executeAction { it.takeScreenshot() }
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.UI_READ_SCREEN -> {
                val outcome = BudsAccessibilityAgentService.executeAction { it.readScreenSummary() }
                reply = outcome.message
                succeeded = outcome.success
            }

            CommandCategory.WHATSAPP_GUIDED_SEND -> {
                val contact = command.target.ifBlank { "recipient" }
                val body = command.secondaryPayload.trim()
                // Open WhatsApp with pre-filled share/send text, then ALWAYS stop for mandatory voice confirmation before Send!
                val waIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    setPackage("com.whatsapp")
                    putExtra(Intent.EXTRA_TEXT, body)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { app.startActivity(waIntent) }
                    .onFailure {
                        app.installedAppIndexer.findTopMatches(listOf("whatsapp"), limit = 1).firstOrNull()?.let { match ->
                            app.appLauncherEngine.launchPackage(match.appInfo)
                        }
                    }
                presentPreActionConfirmation(
                    PendingConfirmationTarget.GuidedMessageSend(
                        appName = "WhatsApp",
                        contactName = contact,
                        messageBody = body
                    )
                )
                return true
            }

            CommandCategory.HELP -> {
                reply = "Aap bol sakte hain: Torch jalao, Brightness 40% karo, Wi-Fi on karo, Chrome mein weather search karo, Phone mein Kesariya bajao, Neeche scroll karo, Screen padho, ya YouTube par Tamma Tamma chalao."
            }

            CommandCategory.UNKNOWN_COMMAND -> {
                succeeded = false
                reply = "\"${command.rawText}\" samajh nahi aaya. 'Help' bolein ya supported quick commands try karein."
            }
        }

        _assistantState.value = _assistantState.value.copy(
            activationStage = if (succeeded) WakeActivationStage.SUCCEEDED else WakeActivationStage.FAILED
        )

        val speakNow = command.category !in setOf(
            CommandCategory.PDF_READ,
            CommandCategory.PDF_NEXT_PAGE,
            CommandCategory.PDF_PREV_PAGE,
            CommandCategory.PDF_RESUME,
            CommandCategory.YOUTUBE_SEARCH,
            CommandCategory.REPLAY_LAST_MEDIA,
            CommandCategory.LOCAL_SONG_PLAY
        )
        val shouldResumeWakeWord = command.category != CommandCategory.STOP_LISTENING && settings.value.wakeWord.enabled
        publishReply(
            text = reply,
            limitation = limitation,
            speak = speakNow,
            onSpeechFinished = {
                if (shouldResumeWakeWord) {
                    wakeWordEngine.resumeAfterCommand()
                    BudsAiVoiceService.returnToWakeWordMode(app, settings.value.wakeWord.wakePhrase)
                }
            }
        )
        repository.recordCommand(
            rawTranscript = command.rawText,
            category = command.category.name,
            response = reply,
            languageTag = language.localeTag,
            confidence = command.confidence,
            succeeded = succeeded
        )
        return false
    }

    // --- Mandatory Pre-Action Permission & Confirmation Gate (Half-Duplex Echo-Safe) ---

    private fun presentPreActionConfirmation(target: PendingConfirmationTarget) {
        val cfg = settings.value
        confirmationTimerJob?.cancel()
        stopMicAndPauseVadForPlayback()
        _missingFileQueryForSafWizard.value = null

        val prompt = PreActionConfirmationEngine.buildConfirmationPrompt(target, cfg.voiceLanguage)
        val summary = PreActionConfirmationEngine.buildNotificationSummary(target)

        _pendingConfirmation.value = PreActionConfirmationUiState(
            target = target,
            promptText = prompt,
            notificationSummary = summary,
            remainingSeconds = PreActionConfirmationUiState.DEFAULT_TIMEOUT_SECONDS,
            totalSeconds = PreActionConfirmationUiState.DEFAULT_TIMEOUT_SECONDS,
            isSpeakingPrompt = true,
            isListeningForConfirmation = false
        )
        _assistantState.value = _assistantState.value.copy(
            activationStage = WakeActivationStage.CONFIRMING_VOICE,
            assistantReply = prompt,
            limitationNotice = null
        )

        BudsAiVoiceService.enterConfirmationMode(app, summary)

        // Half-Duplex Echo Safety: Speak prompt first; open 8-second mic window ONLY AFTER TTS finishes.
        app.audioTtsEngine.speak(
            text = prompt,
            languageMode = cfg.voiceLanguage,
            flushQueue = true,
            onDone = { beginConfirmationListeningWindow() }
        )
    }

    private fun beginConfirmationListeningWindow() {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            val active = _pendingConfirmation.value ?: return@launch
            val cfg = settings.value
            val canUseVoice = _permissions.value.recordAudioGranted && cfg.features.voiceRecognition

            _pendingConfirmation.value = active.copy(
                isSpeakingPrompt = false,
                isListeningForConfirmation = canUseVoice
            )

            if (canUseVoice) {
                wakeWordEngine.pauseForActiveCommand()
                if (cfg.features.bluetoothEngine) {
                    app.audioTtsEngine.prepareInputRouting(cfg.wakeWord.micSourcePreference)
                }
                val offlineOnly = cfg.features.offlineModeOnly || !cfg.wakeWord.allowNetworkSpeechFallback
                voiceEngine.startListening(cfg.voiceLanguage, offlineOnly)
            }

            confirmationTimerJob?.cancel()
            confirmationTimerJob = viewModelScope.launch {
                for (sec in PreActionConfirmationUiState.DEFAULT_TIMEOUT_SECONDS downTo 1) {
                    val cur = _pendingConfirmation.value ?: return@launch
                    _pendingConfirmation.value = cur.copy(remainingSeconds = sec)
                    delay(1_000L)
                }
                if (_pendingConfirmation.value != null) {
                    cancelPendingConfirmation(timedOut = true)
                }
            }
        }
    }

    private fun handleConfirmationVoiceCandidates(candidates: List<String>) {
        val current = _pendingConfirmation.value ?: return
        when (PreActionConfirmationEngine.classifyConfirmationUtterance(candidates)) {
            ConfirmationDecision.APPROVE -> approvePendingConfirmation()
            ConfirmationDecision.NEXT -> nextPendingConfirmation()
            ConfirmationDecision.CANCEL -> cancelPendingConfirmation(timedOut = false)
            ConfirmationDecision.UNRECOGNIZED -> {
                // Keep listening if there is still time on the 8-second countdown
                val cfg = settings.value
                if (current.remainingSeconds > 2 && _permissions.value.recordAudioGranted && cfg.features.voiceRecognition) {
                    val offlineOnly = cfg.features.offlineModeOnly || !cfg.wakeWord.allowNetworkSpeechFallback
                    voiceEngine.startListening(cfg.voiceLanguage, offlineOnly)
                }
            }
        }
    }

    fun approvePendingConfirmation() {
        val active = _pendingConfirmation.value ?: return
        confirmationTimerJob?.cancel()
        confirmationTimerJob = null
        voiceEngine.stopListening()
        app.audioTtsEngine.stopSpeaking()
        _pendingConfirmation.value = null

        viewModelScope.launch {
            val cfg = repository.currentSettings()
            var reply = ""
            var limitation: String? = null
            var succeeded = true
            var shouldSpeakReply = false

            when (val target = active.target) {
                is PendingConfirmationTarget.YouTubeVideo -> {
                    val video = target.activeCandidate
                    lastConfirmedYouTubeVideo = video
                    val outcome = app.smartPlaybackExecutor.executeConfirmedVideoPlayback(
                        video = video,
                        preferredPlayer = cfg.preferredVideoPlayer,
                        keepNewPipeAlive = cfg.keepNewPipeAlive,
                        wakeScreenForOfficialYouTube = cfg.wakeScreenForOfficialYouTube,
                        onStopMicAndVad = { stopMicAndPauseVadForPlayback() }
                    )
                    reply = outcome.message
                    limitation = outcome.limitationNote
                    succeeded = outcome.success
                    shouldSpeakReply = !outcome.success
                }

                is PendingConfirmationTarget.YouTubeFallbackSearch -> {
                    stopMicAndPauseVadForPlayback()
                    app.bluetoothAudioManager.prepareCleanA2dpPlaybackHandoff(350L)
                    val outcome = app.mediaAndSearchEngine.searchYouTube(target.query)
                    reply = outcome.message
                    limitation = outcome.limitationNote
                    succeeded = outcome.success
                }

                is PendingConfirmationTarget.LocalFile -> {
                    val file = target.activeMatch.file
                    lastConfirmedLocalFile = file
                    val opened = openIndexedLocalFile(file, cfg, autoReadAloud = false)
                    succeeded = opened
                    reply = if (opened) {
                        "${file.displayName} open ho gaya hai."
                    } else {
                        "Could not open ${file.displayName}."
                    }
                    shouldSpeakReply = true
                }

                is PendingConfirmationTarget.AppLaunch -> {
                    val appInfo = target.activeApp
                    val outcome = app.smartPlaybackExecutor.executeConfirmedAppLaunch(
                        app = appInfo,
                        onStopMicAndVad = { stopMicAndPauseVadForPlayback() }
                    )
                    reply = outcome.message
                    limitation = outcome.limitationNote
                    succeeded = outcome.success
                    if (outcome.success) {
                        repository.recordAppLaunch(appInfo.packageName, appInfo.label)
                    }
                    shouldSpeakReply = !outcome.success
                }

                is PendingConfirmationTarget.LocalSong -> {
                    val song = target.activeSong.file
                    val outcome = app.smartPlaybackExecutor.executeConfirmedLocalSongPlayback(
                        song = song,
                        onStopMicAndVad = { stopMicAndPauseVadForPlayback() }
                    )
                    reply = outcome.message
                    limitation = outcome.limitationNote
                    succeeded = outcome.success
                    shouldSpeakReply = !outcome.success
                }

                is PendingConfirmationTarget.AppDeepLink -> {
                    stopMicAndPauseVadForPlayback()
                    val outcome = app.installedAppIndexer.launchDeepLink(target.spec)
                    reply = outcome.message
                    limitation = outcome.limitationNote
                    succeeded = outcome.success
                    shouldSpeakReply = !outcome.success
                }

                is PendingConfirmationTarget.GuidedMessageSend -> {
                    val outcome = if (BudsAccessibilityAgentService.isConnected()) {
                        BudsAccessibilityAgentService.executeAction { it.clickSendButtonAfterConfirmation() }
                    } else {
                        NotificationBridge.sendDirectReply(app, target.contactName, target.messageBody, null)
                    }
                    reply = outcome.message
                    limitation = outcome.limitationNote
                    succeeded = outcome.success
                    shouldSpeakReply = true
                }

                is PendingConfirmationTarget.SensitiveSettingChange -> {
                    val enable = !target.command.target.equals("OFF", ignoreCase = true)
                    val outcome = when (target.command.category) {
                        CommandCategory.MOBILE_DATA_TOGGLE -> app.deviceSettingsController.setMobileDataEnabled(enable)
                        CommandCategory.DND_TOGGLE -> app.deviceSettingsController.setDoNotDisturb(enable)
                        else -> com.example.budsai.features.media.ActionOutcome(true, "${target.settingLabel} applied.")
                    }
                    reply = outcome.message
                    limitation = outcome.limitationNote
                    succeeded = outcome.success
                    shouldSpeakReply = true
                }
            }

            _assistantState.value = _assistantState.value.copy(
                activationStage = if (succeeded) WakeActivationStage.SUCCEEDED else WakeActivationStage.FAILED
            )
            publishReply(
                text = reply,
                limitation = limitation,
                speak = shouldSpeakReply,
                onSpeechFinished = { resumeWakeModeIfEnabled() }
            )
        }
    }

    fun nextPendingConfirmation() {
        val active = _pendingConfirmation.value ?: return
        val nextTarget: PendingConfirmationTarget = when (val t = active.target) {
            is PendingConfirmationTarget.YouTubeVideo -> {
                if (t.candidates.size <= 1) {
                    presentPreActionConfirmation(t)
                    return
                }
                t.copy(activeIndex = (t.activeIndex + 1) % t.candidates.size)
            }
            is PendingConfirmationTarget.LocalFile -> {
                if (t.candidates.size <= 1) {
                    presentPreActionConfirmation(t)
                    return
                }
                t.copy(activeIndex = (t.activeIndex + 1) % t.candidates.size)
            }
            is PendingConfirmationTarget.LocalSong -> {
                if (t.candidates.size <= 1) {
                    presentPreActionConfirmation(t)
                    return
                }
                t.copy(activeIndex = (t.activeIndex + 1) % t.candidates.size)
            }
            is PendingConfirmationTarget.AppLaunch -> {
                if (t.candidates.size <= 1) {
                    presentPreActionConfirmation(t)
                    return
                }
                t.copy(activeIndex = (t.activeIndex + 1) % t.candidates.size)
            }
            is PendingConfirmationTarget.YouTubeFallbackSearch,
            is PendingConfirmationTarget.AppDeepLink,
            is PendingConfirmationTarget.GuidedMessageSend,
            is PendingConfirmationTarget.SensitiveSettingChange -> t
        }
        presentPreActionConfirmation(nextTarget)
    }

    fun cancelPendingConfirmation(timedOut: Boolean = false, silent: Boolean = false) {
        if (_pendingConfirmation.value == null && confirmationTimerJob == null) return
        confirmationTimerJob?.cancel()
        confirmationTimerJob = null
        voiceEngine.stopListening()
        app.audioTtsEngine.stopSpeaking()
        app.audioTtsEngine.releaseInputRouting()
        _pendingConfirmation.value = null

        val cfg = settings.value
        val msg = when {
            timedOut && cfg.voiceLanguage == VoiceLanguageMode.ENGLISH -> "Confirmation timed out — cancelled safely."
            timedOut -> "Samay samapt — theek hai, cancel kar diya."
            cfg.voiceLanguage == VoiceLanguageMode.ENGLISH -> "Okay, cancelled."
            else -> "Theek hai, cancel kar diya."
        }
        _assistantState.value = _assistantState.value.copy(
            activationStage = WakeActivationStage.IDLE
        )
        publishReply(
            text = msg,
            speak = !silent,
            onSpeechFinished = { resumeWakeModeIfEnabled() }
        )
    }

    private fun stopMicAndPauseVadForPlayback() {
        voiceEngine.stopListening()
        wakeWordEngine.pauseForActiveCommand()
        app.audioTtsEngine.stopSpeaking()
    }

    private fun resumeWakeModeIfEnabled() {
        val cfg = settings.value
        if (cfg.wakeWord.enabled && cfg.features.voiceRecognition && !wakeWordState.value.isPausedByUser) {
            wakeWordEngine.resumeAfterCommand()
            BudsAiVoiceService.returnToWakeWordMode(app, cfg.wakeWord.wakePhrase)
        } else if (!cfg.wakeWord.enabled) {
            BudsAiVoiceService.stop(app)
        }
    }

    private fun effectiveStudyFolders(cfg: UserSettings): Set<String> {
        val folders = LinkedHashSet<String>()
        if (cfg.selectedPdfFolderUri.isNotBlank()) folders.add(cfg.selectedPdfFolderUri)
        folders.addAll(cfg.studyFolderUris)
        return folders
    }

    private fun openIndexedLocalFile(
        file: IndexedLocalFile,
        cfg: UserSettings,
        autoReadAloud: Boolean
    ): Boolean {
        lastConfirmedLocalFile = file
        _missingFileQueryForSafWizard.value = null
        return if (file.extension.equals("pdf", ignoreCase = true) && cfg.openPdfInBuiltInReader) {
            _navigationEvent.value = "pdf"
            loadPdfPageByIndex(file.uriString, file.displayName, pageIndex = 0, autoRead = autoReadAloud)
            true
        } else {
            app.localSmartFileIndexer.openExternalFileViewer(file)
        }
    }

    fun grantStudyFolderUri(treeUri: Uri) {
        viewModelScope.launch {
            runCatching {
                app.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            repository.addStudyFolderUri(treeUri.toString())
            if (settings.value.selectedPdfFolderUri.isBlank()) {
                repository.setSelectedPdfFolderUri(treeUri.toString())
            }
            // Also populate Room PDF library for the PDF tab
            val pdfDocs = app.pdfSmartReaderEngine.indexFolder(treeUri)
            if (pdfDocs.isNotEmpty()) {
                repository.savePdfDocuments(pdfDocs)
            }
            _missingFileQueryForSafWizard.value = null
            reindexLocalFiles(silent = false)
            refreshSystemStates()
        }
    }

    fun reindexLocalFiles(silent: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = repository.currentSettings()
            val roomDocs = repository.getPdfSnapshot()
            val count = app.localSmartFileIndexer.refreshIndexNow(
                roomPdfs = roomDocs,
                studyFolderUris = effectiveStudyFolders(cfg)
            )
            _indexedLocalFilesCount.value = count
            if (!silent) {
                publishReply(
                    "Local Smart File Index refreshed: $count file(s) ready for instant fuzzy search.",
                    speak = false
                )
            }
        }
    }

    fun dismissMissingFileBanner() {
        _missingFileQueryForSafWizard.value = null
    }

    private fun publishReply(
        text: String,
        limitation: String? = null,
        speak: Boolean,
        onSpeechFinished: (() -> Unit)? = null
    ) {
        _assistantState.value = _assistantState.value.copy(
            assistantReply = text,
            limitationNotice = limitation
        )
        if (speak && text.isNotBlank()) {
            app.audioTtsEngine.speak(text, settings.value.voiceLanguage, onDone = onSpeechFinished)
        } else {
            onSpeechFinished?.invoke()
        }
    }

    // --- Bluetooth Earbuds Discovery & Pairing ---

    fun toggleEarbudsDiscovery() {
        if (!settings.value.features.bluetoothEngine) {
            publishReply("Bluetooth Audio Engine is disabled in Feature Control Center.", speak = false)
            return
        }
        if (app.bluetoothManager.state.value.isDiscovering) {
            app.bluetoothManager.stopDiscovery()
        } else {
            app.bluetoothManager.startDiscovery()
        }
    }

    fun pairEarbudDevice(address: String) {
        val (_, msg) = app.bluetoothManager.pairDevice(address)
        publishReply(msg, speak = false)
    }

    fun createBluetoothSettingsIntent() = app.bluetoothManager.createBluetoothSettingsIntent()

    // --- App Launcher UI Actions ---

    fun launchInstalledApp(info: InstalledAppInfo) {
        val outcome = app.appLauncherEngine.launchPackage(info)
        publishReply(outcome.message, outcome.limitationNote, speak = false)
        if (outcome.success) {
            viewModelScope.launch { repository.recordAppLaunch(info.packageName, info.label) }
        }
    }

    fun toggleFavoriteApp(info: InstalledAppInfo) {
        viewModelScope.launch { repository.toggleFavoriteApp(info.packageName, info.label) }
    }

    // --- Notification & Quick Reply UI Actions ---

    fun readNotificationAloud(sender: String, appName: String, text: String) {
        val cfg = settings.value
        if (cfg.features.privacyMode) {
            publishReply("Disable Privacy Mode to read notifications aloud.", speak = false)
            return
        }
        val prepared = NotificationTtsPreparer.prepareForTts(
            notificationKey = "$appName|$sender",
            packageName = "",
            appName = appName,
            sender = sender,
            rawMessage = text,
            preferredLanguage = cfg.voiceLanguage,
            timestamp = System.currentTimeMillis()
        )
        app.notificationTtsEngine.configure(
            speechRate = cfg.speechSpeed,
            volume = cfg.assistantVolume,
            preferredVoiceName = cfg.ttsVoiceName
        )
        app.notificationTtsEngine.speak(
            prepared = prepared,
            interruptCurrent = true
        )
    }

    fun speakPreparedNotificationQueue() {
        val cfg = settings.value
        if (cfg.features.privacyMode) {
            publishReply("Disable Privacy Mode to read notifications aloud.", speak = false)
            return
        }
        val pending = NotificationBridge.getPendingTtsItems()
        val toSpeak = if (pending.isNotEmpty()) pending else NotificationBridge.ttsQueue.value.takeLast(5)
        if (toSpeak.isEmpty()) {
            publishReply("No prepared notifications in the TTS queue yet.", speak = false)
            return
        }
        app.notificationTtsEngine.configure(
            speechRate = cfg.speechSpeed,
            volume = cfg.assistantVolume,
            preferredVoiceName = cfg.ttsVoiceName
        )
        app.notificationTtsEngine.speakBatch(
            items = toSpeak,
            interruptCurrent = true
        )
        publishReply(
            "Speaking ${toSpeak.size} prepared notification${if (toSpeak.size == 1) "" else "s"} via Android TTS.",
            speak = false
        )
    }

    fun skipCurrentNotificationSpeech() {
        app.notificationTtsEngine.skipCurrent()
    }

    fun stopNotificationSpeech() {
        app.notificationTtsEngine.stop()
    }

    fun clearNotificationTtsQueue() {
        app.notificationTtsEngine.stop()
        NotificationBridge.clearTtsQueue()
    }

    fun sendQuickReplyToNotification(item: LiveNotificationItem, replyBody: String) {
        if (replyBody.isBlank()) return
        val outcome = NotificationBridge.sendDirectReply(app, item.sender, replyBody.trim(), item.key)
        publishReply(outcome.message, outcome.limitationNote, speak = true)
    }

    fun clearNotificationHistory() {
        app.notificationTtsEngine.stop()
        NotificationBridge.clearTtsQueue()
        viewModelScope.launch { repository.clearNotifications() }
    }

    // --- PDF Smart Reader Actions ---

    fun importPdfFolder(treeUri: Uri) {
        viewModelScope.launch {
            _pdfUiState.value = _pdfUiState.value.copy(
                isLoadingPage = true,
                statusBanner = "Indexing local PDF files..."
            )
            repository.setSelectedPdfFolderUri(treeUri.toString())
            val docs = app.pdfSmartReaderEngine.indexFolder(treeUri)
            if (docs.isNotEmpty()) {
                repository.savePdfDocuments(docs)
                _pdfUiState.value = _pdfUiState.value.copy(
                    isLoadingPage = false,
                    statusBanner = "Indexed ${docs.size} local PDF file(s). Say \"Meri PDF files ke naam batao\"."
                )
            } else {
                _pdfUiState.value = _pdfUiState.value.copy(
                    isLoadingPage = false,
                    statusBanner = "No .pdf files found in the selected folder."
                )
            }
        }
    }

    fun importSinglePdf(uri: Uri) {
        viewModelScope.launch {
            val doc = app.pdfSmartReaderEngine.inspectSinglePdf(uri) ?: return@launch
            repository.savePdfDocument(doc)
            openPdfDocument(doc, pageIndex = 0, autoReadAloud = false)
        }
    }

    fun openPdfDocument(doc: PdfDocumentEntity, pageIndex: Int = doc.lastReadPage, autoReadAloud: Boolean = false) {
        loadPdfPageByIndex(doc.uriString, doc.fileName, pageIndex, autoReadAloud)
    }

    fun loadPdfPageByIndex(uriString: String, fileName: String, pageIndex: Int, autoRead: Boolean = false) {
        viewModelScope.launch {
            app.audioTtsEngine.stopSpeaking()
            _pdfUiState.value = _pdfUiState.value.copy(
                isLoadingPage = true,
                isReadingAloud = false,
                isPaused = false,
                statusBanner = "Loading page ${pageIndex + 1} of $fileName..."
            )
            val content = app.pdfSmartReaderEngine.loadPage(uriString, fileName, pageIndex)
            if (content.errorMessage == null && content.totalPages > 0) {
                repository.updatePdfProgress(
                    uri = uriString,
                    page = content.pageIndex,
                    pageCount = content.totalPages,
                    isScanned = content.isScannedImagePage
                )
            }
            val banner = when {
                content.errorMessage != null -> content.errorMessage
                content.isScannedImagePage -> "Scanned / image-only PDF page detected — no embedded text layer available to read aloud."
                else -> "Page ${content.pageIndex + 1} of ${content.totalPages} ready."
            }
            _pdfUiState.value = _pdfUiState.value.copy(
                activePage = content,
                isLoadingPage = false,
                statusBanner = banner
            )
            if (autoRead && content.errorMessage == null) {
                startPdfReadingCurrentPage()
            }
        }
    }

    fun startPdfReadingCurrentPage() {
        val page = _pdfUiState.value.activePage ?: return
        if (page.isScannedImagePage || page.extractedText.isBlank()) {
            val msg = "This page is a scanned image without embedded text. BUDS AI cannot read scanned images without uploading, and keeps all PDFs strictly offline."
            _pdfUiState.value = _pdfUiState.value.copy(isReadingAloud = false, statusBanner = msg)
            app.audioTtsEngine.speak(msg, settings.value.voiceLanguage)
            return
        }
        _pdfUiState.value = _pdfUiState.value.copy(
            isReadingAloud = true,
            isPaused = false,
            statusBanner = "Reading page ${page.pageIndex + 1} aloud..."
        )
        // Speak in manageable chunks (first 3200 chars per utterance for Android TTS max length safety)
        val speakable = page.extractedText.take(3200)
        app.audioTtsEngine.speak(
            text = speakable,
            languageMode = settings.value.voiceLanguage,
            flushQueue = true,
            onDone = {
                _pdfUiState.value = _pdfUiState.value.copy(
                    isReadingAloud = false,
                    statusBanner = "Finished reading page ${page.pageIndex + 1}."
                )
            }
        )
    }

    fun pausePdfReading() {
        app.audioTtsEngine.stopSpeaking()
        _pdfUiState.value = _pdfUiState.value.copy(
            isReadingAloud = false,
            isPaused = true,
            statusBanner = "PDF reading paused."
        )
    }

    fun resumePdfReading() {
        startPdfReadingCurrentPage()
    }

    fun stopPdfReading() {
        app.audioTtsEngine.stopSpeaking()
        _pdfUiState.value = _pdfUiState.value.copy(
            isReadingAloud = false,
            isPaused = false,
            statusBanner = "PDF reading stopped."
        )
    }

    fun closeActivePdf() {
        stopPdfReading()
        _pdfUiState.value = _pdfUiState.value.copy(activePage = null)
    }

    fun setPdfSearchQuery(query: String) {
        _pdfUiState.value = _pdfUiState.value.copy(searchQuery = query)
    }

    fun setPdfSortOrder(order: PdfSortOrder) {
        _pdfUiState.value = _pdfUiState.value.copy(sortOrder = order)
    }

    fun speakPdfFileList() {
        viewModelScope.launch {
            val docs = repository.getPdfSnapshot()
            val msg = if (docs.isEmpty()) {
                "No PDF files are indexed yet."
            } else {
                "You have ${docs.size} PDF files: ${docs.take(8).joinToString(", ") { it.fileName.removeSuffix(".pdf") }}."
            }
            publishReply(msg, speak = true)
        }
    }

    // --- Settings, Feature Control, Aliases & Privacy ---

    fun setThemeMode(mode: AppThemeMode) = viewModelScope.launch { repository.setThemeMode(mode) }
    fun setVoiceLanguage(mode: VoiceLanguageMode) = viewModelScope.launch { repository.setVoiceLanguage(mode) }
    fun setTtsVoice(name: String) = viewModelScope.launch { repository.setTtsVoiceName(name) }
    fun setSpeechSpeed(speed: Float) = viewModelScope.launch { repository.setSpeechSpeed(speed) }
    fun setAssistantVolume(vol: Float) = viewModelScope.launch { repository.setAssistantVolume(vol) }
    fun setRequireConfirmation(enabled: Boolean) = viewModelScope.launch { repository.setRequireConfirmation(enabled) }
    fun setPreferBluetoothMic(enabled: Boolean) = viewModelScope.launch { repository.setPreferBluetoothMic(enabled) }
    fun setAutoReadNotifications(enabled: Boolean) = viewModelScope.launch { repository.setAutoReadNotifications(enabled) }
    fun setLowPowerMotion(enabled: Boolean) = viewModelScope.launch { repository.setLowPowerMinimalMotion(enabled) }
    fun toggleAllowedNotificationPackage(pkg: String) = viewModelScope.launch { repository.toggleAllowedNotificationPackage(pkg) }
    fun updateFeatureToggle(key: String, enabled: Boolean) = viewModelScope.launch { repository.updateFeatureToggle(key, enabled) }
    fun setWakeWordEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setWakeWordEnabled(enabled)
        if (!enabled) {
            wakeWordEngine.stopMonitoring()
            if (!speechState.value.isListening) BudsAiVoiceService.stop(app)
        }
    }
    fun setWakePhrase(phrase: String) = viewModelScope.launch { repository.setWakePhrase(phrase) }
    fun setAllowBareGamma(enabled: Boolean) = viewModelScope.launch { repository.setAllowBareGamma(enabled) }
    fun setWakeWordSensitivity(v: Float) = viewModelScope.launch { repository.setWakeWordSensitivity(v) }
    fun setVadSampleRateHz(hz: Int) = viewModelScope.launch { repository.setVadSampleRateHz(hz) }
    fun setWakeVoiceConfirmation(enabled: Boolean) = viewModelScope.launch { repository.setWakeVoiceConfirmation(enabled) }
    fun setWakeSoundChime(enabled: Boolean) = viewModelScope.launch { repository.setWakeSoundChime(enabled) }
    fun setWakeVibrationEnabled(enabled: Boolean) = viewModelScope.launch { repository.setWakeVibrationEnabled(enabled) }
    fun setWakeListeningIndicator(enabled: Boolean) = viewModelScope.launch { repository.setWakeListeningIndicator(enabled) }
    fun setWakeBatterySaving(enabled: Boolean) = viewModelScope.launch { repository.setWakeBatterySaving(enabled) }
    fun setMicSourcePreference(source: MicrophoneSourcePreference) = viewModelScope.launch {
        repository.setMicSourcePreference(source)
        if (source == MicrophoneSourcePreference.PHONE_ONLY) {
            app.bluetoothAudioManager.releaseBluetoothMicRouting()
        }
    }
    fun setAutoEnableOnBluetoothConnect(enabled: Boolean) = viewModelScope.launch { repository.setAutoEnableOnBluetoothConnect(enabled) }
    fun setAllowNetworkSpeechFallback(enabled: Boolean) = viewModelScope.launch {
        repository.setAllowNetworkSpeechFallback(enabled)
        wakeWordEngine.inspectCapability(enabled)
    }
    fun setSaveVoiceHistory(enabled: Boolean) = viewModelScope.launch { repository.setSaveVoiceHistory(enabled) }
    fun setAutoStartOnBootEnabled(enabled: Boolean) = viewModelScope.launch { repository.setAutoStartOnBootEnabled(enabled) }
    fun setShizukuAppCloseEnabled(enabled: Boolean) = viewModelScope.launch { repository.setShizukuAppCloseEnabled(enabled) }
    fun setShizukuDirectCallEnabled(enabled: Boolean) = viewModelScope.launch { repository.setShizukuDirectCallEnabled(enabled) }
    fun setAlwaysAskBeforeOpening(enabled: Boolean) = viewModelScope.launch { repository.setAlwaysAskBeforeOpening(enabled) }
    fun setPreferredVideoPlayer(player: PreferredVideoPlayer) = viewModelScope.launch { repository.setPreferredVideoPlayer(player) }
    fun setOpenPdfInBuiltInReader(enabled: Boolean) = viewModelScope.launch { repository.setOpenPdfInBuiltInReader(enabled) }
    fun setKeepNewPipeAlive(enabled: Boolean) = viewModelScope.launch {
        repository.setKeepNewPipeAlive(enabled)
        if (enabled && app.shizukuCommandRunner.state.value.isConnected) {
            app.smartPlaybackExecutor.findInstalledNewPipePackage()?.let { pkg ->
                app.shizukuCommandRunner.whitelistNewPipeFromDoze(pkg)
            }
        }
    }
    fun setShizukuFullPdfStorage(enabled: Boolean) = viewModelScope.launch { repository.setShizukuFullPdfStorage(enabled) }
    fun setShizukuAutoAllowNotificationListener(enabled: Boolean) = viewModelScope.launch {
        repository.setShizukuAutoAllowNotificationListener(enabled)
    }
    fun setWakeScreenForOfficialYouTube(enabled: Boolean) = viewModelScope.launch {
        repository.setWakeScreenForOfficialYouTube(enabled)
    }
    fun setSoftVoiceBoostEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setSoftVoiceBoostEnabled(enabled)
    }
    fun setSoftVoicePreset(preset: SoftVoicePreset) = viewModelScope.launch {
        repository.setSoftVoicePreset(preset)
        repository.setSoftVoiceGain(preset.defaultGain)
    }
    fun setSoftVoiceGain(gain: Float) = viewModelScope.launch {
        repository.setSoftVoiceGain(gain)
    }
    fun setMicAudioSource(option: MicAudioSourceOption) = viewModelScope.launch {
        repository.setMicAudioSource(option)
    }
    fun setQuickExecuteSafeControls(enabled: Boolean) = viewModelScope.launch {
        repository.setQuickExecuteSafeControls(enabled)
    }
    fun openAccessibilitySettings() {
        val opened = BudsAccessibilityAgentService.openAccessibilitySettings(app)
        if (!opened) {
            publishReply("Could not open Android Accessibility Settings.", speak = false)
        }
    }

    // --- System Default Assistant, Unrestricted Battery & Shizuku Power Actions ---

    fun createDefaultAssistantRoleIntent(): Intent = permissionManager.createRequestAssistantRoleIntent()
    fun createUnrestrictedBatteryIntent(): Intent = app.devicePowerMonitor.createUnrestrictedBatteryIntent()
    fun createOpenShizukuIntent(): Intent = app.shizukuBridge.createOpenShizukuIntent()

    fun launchSystemAssistantOverlay(): Boolean {
        val launched = BudsAiVoiceInteractionService.requestShowAssistantSession("BUDS AI Control Center")
        if (!launched) {
            publishReply(
                "Set BUDS AI as your Default Digital Assistant first so Android binds the system overlay.",
                speak = false
            )
        }
        return launched
    }

    fun requestShizukuPermission() {
        val launched = app.shizukuCommandRunner.requestAuthorization() || app.shizukuBridge.requestPermission()
        if (!launched) {
            publishReply(app.shizukuCommandRunner.state.value.statusDetail, speak = false)
        }
    }

    fun applyShizukuBackgroundRelief() {
        val outcome = app.shizukuBridge.applyBackgroundUnrestrictedAppOps()
        app.devicePowerMonitor.refresh()
        _permissions.value = permissionManager.inspect()
        publishReply(outcome.message, speak = false)
    }

    fun runShizukuAutoPermissionUnlock() {
        viewModelScope.launch(Dispatchers.IO) {
            val report = app.shizukuBridge.runAutoPermissionAndBackgroundUnlock()
            _shizukuAutoUnlockReport.value = report
            app.devicePowerMonitor.refresh()
            _permissions.value = permissionManager.inspect()
            publishReply(report.summary, speak = false)
        }
    }

    fun unblockAllViaShizukuPowerMode() {
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = repository.currentSettings()
            val result = app.shizukuCommandRunner.unblockAllPermissionsAndBackground(
                includeFullPdfStorage = cfg.shizukuFullPdfStorage,
                includeNotificationListener = cfg.shizukuAutoAllowNotificationListener,
                keepNewPipeAlive = cfg.keepNewPipeAlive
            )
            refreshSystemStates()
            if (cfg.shizukuFullPdfStorage) {
                reindexLocalFiles(silent = true)
            }
            publishReply(result.summary, speak = false)
        }
    }

    private fun navigateToHomeScreen() {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { app.startActivity(homeIntent) }
    }

    private fun openSafeDialer(digits: String) {
        val uri = if (digits.isNotEmpty()) Uri.parse("tel:$digits") else Uri.parse("tel:")
        val dialIntent = Intent(Intent.ACTION_DIAL, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { app.startActivity(dialIntent) }
    }

    fun addCustomAlias(alias: String, targetCommand: String) = viewModelScope.launch { repository.addCustomAlias(alias, targetCommand) }
    fun deleteCustomAlias(id: Long) = viewModelScope.launch { repository.deleteCustomAlias(id) }
    fun clearCommandHistory() = viewModelScope.launch { repository.clearCommandHistory() }

    fun clearAllLocalData() {
        viewModelScope.launch {
            repository.clearAllLocalUserData()
            CrashGuard.clearLastCrashReport(app)
            _assistantState.value = _assistantState.value.copy(
                lastCrashReport = null,
                assistantReply = "All local command history, notification logs, and custom aliases have been erased."
            )
        }
    }

    fun dismissCrashReport() {
        CrashGuard.clearLastCrashReport(app)
        _assistantState.value = _assistantState.value.copy(lastCrashReport = null)
    }

    fun testTtsVoice() {
        val sample = when (settings.value.voiceLanguage) {
            VoiceLanguageMode.HINDI -> "नमस्ते! मैं बड्स एआई हूँ, आपके ईयरबड्स के लिए तैयार।"
            VoiceLanguageMode.HINGLISH -> "Namaste! BUDS AI aapke Bluetooth earbuds ke saath ready hai."
            VoiceLanguageMode.ENGLISH -> "Hello! BUDS AI is ready on your Bluetooth earbuds."
        }
        app.audioTtsEngine.speak(sample, settings.value.voiceLanguage)
    }

    // =========================================================================
    // OMNI-AGENT HEADLESS DAEMON, CUSTOM SHORTCUTS, MACROS & ROUTINES ACTIONS
    // =========================================================================

    fun setActivationMode(mode: ActivationMode) {
        viewModelScope.launch {
            repository.setActivationMode(mode)
            if (mode == ActivationMode.WAKE_WORD_OPTIONAL && !settings.value.wakeWord.enabled) {
                repository.setWakeWordEnabled(true)
            } else if (mode == ActivationMode.ON_DEMAND_ZERO_MIC) {
                wakeWordEngine.stopMonitoring()
            }
        }
    }

    fun setHeadlessDaemonArmed(armed: Boolean) = viewModelScope.launch {
        repository.setHeadlessDaemonArmed(armed)
    }

    fun setExcludeFromRecents(exclude: Boolean) = viewModelScope.launch {
        repository.setExcludeFromRecents(exclude)
    }

    fun setVolumeKeyTriggerEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setVolumeKeyTriggerEnabled(enabled)
    }

    fun setShakeTriggerEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setShakeTriggerEnabled(enabled)
    }

    fun setProximityWaveTriggerEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setProximityWaveTriggerEnabled(enabled)
    }

    fun setPocketGuardEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setPocketGuardEnabled(enabled)
    }

    fun setLowBatteryGuardEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setLowBatteryGuardEnabled(enabled)
    }

    fun setFollowUpWindowSeconds(seconds: Int) = viewModelScope.launch {
        repository.setFollowUpWindowSeconds(seconds)
    }

    fun setFloatingHudEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setFloatingHudEnabled(enabled)
    }

    fun setHybridAiBrainEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setHybridAiBrainEnabled(enabled)
    }

    fun setHybridAiUserApiKey(key: String) = viewModelScope.launch {
        repository.setHybridAiUserApiKey(key)
    }

    fun setSmartVerifyEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.setSmartVerifyEnabled(enabled)
    }

    fun setSkipVerifyForInstantMedia(enabled: Boolean) = viewModelScope.launch {
        repository.setSkipVerifyForInstantMedia(enabled)
    }

    fun triggerHeadlessOnDemandNow() {
        app.headlessRuntime.triggerHeadlessOnDemandCapture(source = "Dashboard On-Demand")
    }

    fun instantStopOmniAgent() {
        app.headlessRuntime.instantStopAll("Stopped via instant barge-in.")
        stopAllListening()
    }

    fun startTeachShortcutListening(onCaptured: (List<String>) -> Unit) {
        app.headlessRuntime.startTeachShortcutListening(onCaptured)
    }

    fun saveVoiceShortcut(shortcut: VoiceShortcutEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val normalized = CustomVoiceShortcutEngine.normalizeTrigger(shortcut.triggerPhrase)
            if (normalized.isNotEmpty()) {
                repository.saveShortcut(shortcut.copy(normalizedTrigger = normalized))
            }
        }
    }

    fun deleteVoiceShortcut(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteShortcut(id)
        }
    }

    fun exportShortcutsJson(): String =
        CustomVoiceShortcutEngine.exportShortcutsToJson(voiceShortcuts.value)

    fun importShortcutsJson(json: String, onComplete: (Int) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val parsed = CustomVoiceShortcutEngine.importShortcutsFromJson(json)
            if (parsed.isNotEmpty()) {
                repository.saveShortcuts(parsed)
            }
            launch(Dispatchers.Main) { onComplete(parsed.size) }
        }
    }

    fun startMacroRecording(draftName: String) {
        app.macroAndRoutineEngine.startRecording(draftName)
    }

    fun stopAndSaveMacro(finalName: String) {
        val macro = app.macroAndRoutineEngine.stopAndBuildMacro(finalName) ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repository.saveMacro(macro)
        }
    }

    fun cancelMacroRecording() {
        app.macroAndRoutineEngine.cancelRecording()
    }

    fun replayMacro(macro: RecordedMacroEntity) {
        app.headlessRuntime.replayMacroNow(macro)
    }

    fun deleteMacro(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteMacro(id)
        }
    }

    fun runSmartRoutine(routineId: String) {
        app.headlessRuntime.runRoutineById(routineId)
    }

    fun toggleSmartRoutine(routineId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.setRoutineEnabled(routineId, enabled)
        }
    }

    fun saveSmartRoutine(routine: SmartRoutineEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.saveRoutine(routine)
        }
    }

    fun deleteCustomRoutine(routineId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteCustomRoutine(routineId)
        }
    }

    fun addQuickNote(title: String, body: String) {
        if (body.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            repository.addQuickNote(title, body)
        }
    }

    fun deleteQuickNote(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteQuickNote(id)
        }
    }

    fun copyWorkingMemoryOtp(): Boolean {
        val otp = app.workingContextMemory.snapshot.value.lastOtpCode
        if (otp.isBlank()) return false
        return app.dailyOsToolkit.copyToClipboard("BUDS AI OTP", otp).success
    }

    fun openOemAutoStartSettings(): Boolean = OemAutoStartHelper.openOemAutoStartSettings(app)

    override fun onCleared() {
        super.onCleared()
        // CRITICAL HEADLESS GUARANTEE: Closing MainActivity or swiping BUDS AI from Recents
        // must NEVER stop BudsAiVoiceService or tear down HeadlessAgentRuntime's service callbacks.
        confirmationTimerJob?.cancel()
        confirmationTimerJob = null
        app.bluetoothManager.stopDiscovery()
        wakeWordEngine.destroy()
        voiceEngine.destroy()
    }
}
