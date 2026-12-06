package com.example.budsai.services

import android.Manifest
import android.app.KeyguardManager
import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.budsai.BudsAiApplication
import com.example.budsai.core.command.CommandCategory
import com.example.budsai.core.command.ParsedCommand
import com.example.budsai.data.preferences.MicrophoneSourcePreference
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.features.applications.AppMatchResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Official Android System Default Digital Assistant service ([VoiceInteractionService]).
 *
 * When selected as the device's Default Digital Assistant:
 * 1. Android binds this service across lock-screen, power-button, corner-swipe, and headset assist triggers.
 * 2. [onLaunchVoiceAssistFromKeyguard] opens [BudsAiVoiceInteractionSession] directly over the lock screen.
 * 3. Safe commands (Time, Date, Battery, Media Play/Pause/Next/Prev, Volume, Bluetooth Status) execute
 *    instantly in the floating assistant sheet without requiring unlock, while private commands safely
 *    prompt unlock and hand off to [MainActivity].
 */
class BudsAiVoiceInteractionService : VoiceInteractionService() {

    override fun onReady() {
        super.onReady()
        activeInstance = this
        _isAssistantServiceReady.value = true
        _assistantState.value = _assistantState.value.copy(
            isServiceBound = true,
            supportsKeyguardAssist = true
        )
    }

    override fun onShutdown() {
        if (activeInstance === this) {
            activeInstance = null
        }
        _isAssistantServiceReady.value = false
        _assistantState.value = _assistantState.value.copy(
            isServiceBound = false,
            isSessionShowing = false
        )
        super.onShutdown()
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        val args = Bundle().apply {
            putString(EXTRA_INVOCATION_SOURCE, "Lock Screen Voice Assist")
            putBoolean(EXTRA_FROM_KEYGUARD, true)
        }
        runCatching {
            showSession(args, VoiceInteractionSession.SHOW_SOURCE_ASSIST_GESTURE)
        }
    }

    companion object {
        const val EXTRA_PENDING_VOICE_COMMAND = "extra_pending_voice_command"
        const val EXTRA_INVOCATION_SOURCE = "extra_assistant_invocation_source"
        const val EXTRA_FROM_KEYGUARD = "extra_assistant_from_keyguard"

        @Volatile
        private var activeInstance: BudsAiVoiceInteractionService? = null

        private val _isAssistantServiceReady = MutableStateFlow(false)
        val isAssistantServiceReady: StateFlow<Boolean> = _isAssistantServiceReady.asStateFlow()

        private val _assistantState = MutableStateFlow(AssistantIntegrationState())
        val assistantState: StateFlow<AssistantIntegrationState> = _assistantState.asStateFlow()

        /**
         * Launches the native OS [BudsAiVoiceInteractionSession] overlay directly when BUDS AI is
         * bound as the device's active Default Digital Assistant.
         */
        fun requestShowAssistantSession(sourceLabel: String = "BUDS AI In-App Test"): Boolean {
            val service = activeInstance ?: return false
            val args = Bundle().apply {
                putString(EXTRA_INVOCATION_SOURCE, sourceLabel)
                putBoolean(EXTRA_FROM_KEYGUARD, false)
            }
            return runCatching {
                service.showSession(args, VoiceInteractionSession.SHOW_SOURCE_APPLICATION)
                true
            }.getOrDefault(false)
        }

        internal fun updateSessionState(transform: (AssistantIntegrationState) -> AssistantIntegrationState) {
            _assistantState.value = transform(_assistantState.value)
        }
    }
}

class BudsAiVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return BudsAiVoiceInteractionSession(this)
    }
}

/**
 * Floating System Assistant Overlay rendered directly by Android's VoiceInteraction framework,
 * supporting lock-screen-safe voice commands, on-screen app context awareness, Bluetooth earbuds
 * microphone routing, and clean unlock handoff to [MainActivity].
 */
class BudsAiVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var pausedWakeServiceForSession = false
    private var isKeyguardLockedNow = false
    private var currentContextAppLabel: String? = null

    private var contextBadgeView: TextView? = null
    private var statusTextView: TextView? = null
    private var transcriptTextView: TextView? = null
    private var replyTextView: TextView? = null
    private var speakButtonView: Button? = null

    private val budsApp: BudsAiApplication?
        get() = context.applicationContext as? BudsAiApplication

    override fun onCreateContentView(): View {
        val dp = context.resources.displayMetrics.density
        fun Int.dpPx(): Int = (this * dp).toInt()

        val root = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#66050914"))
            setOnClickListener { hide() }
        }

        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(20.dpPx(), 18.dpPx(), 20.dpPx(), 28.dpPx())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F50D1426"))
                setStroke(2.dpPx().coerceAtLeast(1), Color.parseColor("#6600E5FF"))
                cornerRadii = floatArrayOf(
                    24f * dp, 24f * dp,
                    24f * dp, 24f * dp,
                    0f, 0f,
                    0f, 0f
                )
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        // Handle pill
        val handle = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(42.dpPx(), 4.dpPx()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = 14.dpPx()
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#55A8C5E8"))
                cornerRadius = 4f * dp
            }
        }
        sheet.addView(handle)

        // Header row: BUDS AI Assistant + Lock/Context Badge
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val titleTv = TextView(context).apply {
            text = "BUDS AI Assistant"
            setTextColor(Color.parseColor("#E8F4FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val badgeTv = TextView(context).apply {
            text = "System Ready"
            setTextColor(Color.parseColor("#00E5FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(10.dpPx(), 5.dpPx(), 10.dpPx(), 5.dpPx())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2200E5FF"))
                cornerRadius = 12f * dp
                setStroke(1.dpPx(), Color.parseColor("#6600E5FF"))
            }
        }
        contextBadgeView = badgeTv

        headerRow.addView(titleTv)
        headerRow.addView(badgeTv)
        sheet.addView(headerRow)

        // Live status indicator
        val statusTv = TextView(context).apply {
            text = "Listening for your voice command..."
            setTextColor(Color.parseColor("#00E5FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 10.dpPx()
            }
        }
        statusTextView = statusTv
        sheet.addView(statusTv)

        // Live transcript preview
        val transcriptTv = TextView(context).apply {
            text = ""
            visibility = View.GONE
            setTextColor(Color.parseColor("#FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 8.dpPx()
            }
        }
        transcriptTextView = transcriptTv
        sheet.addView(transcriptTv)

        // Assistant response card
        val replyTv = TextView(context).apply {
            text = "Ask for Time, Battery, Media controls, Volume, or say any BUDS AI command."
            setTextColor(Color.parseColor("#B8D0EC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(12.dpPx(), 10.dpPx(), 12.dpPx(), 10.dpPx())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#18243E"))
                cornerRadius = 14f * dp
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 10.dpPx()
            }
        }
        replyTextView = replyTv
        sheet.addView(replyTv)

        // Lock-screen-safe quick action chips
        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 12.dpPx()
            }
        }
        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val quickActions = listOf(
            "Time" to "What time is it",
            "Battery" to "Check battery status",
            "Play/Pause" to "Pause music",
            "Next Track" to "Next song",
            "Vol -" to "Volume down",
            "Bluetooth" to "Bluetooth status"
        )
        quickActions.forEach { (label, commandText) ->
            val chip = Button(context).apply {
                text = label
                isAllCaps = false
                setTextColor(Color.parseColor("#D9EDFF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                minHeight = 40.dpPx()
                minimumHeight = 40.dpPx()
                setPadding(12.dpPx(), 6.dpPx(), 12.dpPx(), 6.dpPx())
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1A2B4C"))
                    cornerRadius = 20f * dp
                    setStroke(1.dpPx(), Color.parseColor("#4400E5FF"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = 8.dpPx()
                }
                setOnClickListener {
                    stopSessionListening()
                    executeVoiceCommand(commandText)
                }
            }
            chipRow.addView(chip)
        }
        chipScroll.addView(chipRow)
        sheet.addView(chipScroll)

        // Primary action controls row (48dp min touch targets)
        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 14.dpPx()
            }
        }

        val speakBtn = Button(context).apply {
            text = "Speak"
            isAllCaps = false
            contentDescription = "Start or stop assistant voice listening"
            setTextColor(Color.parseColor("#05101F"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            minHeight = 48.dpPx()
            minimumHeight = 48.dpPx()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E5FF"))
                cornerRadius = 24f * dp
            }
            layoutParams = LinearLayout.LayoutParams(0, 48.dpPx(), 1.3f).apply {
                marginEnd = 8.dpPx()
            }
            setOnClickListener {
                if (isListening) {
                    stopSessionListening()
                    updateStatus("Tap Speak or pick a quick command.")
                } else {
                    startSessionListening()
                }
            }
        }
        speakButtonView = speakBtn

        val openAppBtn = Button(context).apply {
            text = "Open App"
            isAllCaps = false
            contentDescription = "Open full BUDS AI application"
            setTextColor(Color.parseColor("#E8F4FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            minHeight = 48.dpPx()
            minimumHeight = 48.dpPx()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1D2E50"))
                cornerRadius = 24f * dp
                setStroke(1.dpPx(), Color.parseColor("#5500E5FF"))
            }
            layoutParams = LinearLayout.LayoutParams(0, 48.dpPx(), 1f).apply {
                marginEnd = 8.dpPx()
            }
            setOnClickListener {
                openFullBudsAi(pendingCommand = null)
            }
        }

        val closeBtn = Button(context).apply {
            text = "Close"
            isAllCaps = false
            contentDescription = "Dismiss assistant overlay"
            setTextColor(Color.parseColor("#9EC5E8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            minHeight = 48.dpPx()
            minimumHeight = 48.dpPx()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#141E36"))
                cornerRadius = 24f * dp
            }
            layoutParams = LinearLayout.LayoutParams(0, 48.dpPx(), 0.8f)
            setOnClickListener { hide() }
        }

        actionsRow.addView(speakBtn)
        actionsRow.addView(openAppBtn)
        actionsRow.addView(closeBtn)
        sheet.addView(actionsRow)

        root.addView(sheet)
        return root
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val fromKeyguardArg = args?.getBoolean(BudsAiVoiceInteractionService.EXTRA_FROM_KEYGUARD, false) ?: false
        isKeyguardLockedNow = fromKeyguardArg || (keyguardManager?.isKeyguardLocked == true)
        currentContextAppLabel = null

        val sourceLabel = args?.getString(BudsAiVoiceInteractionService.EXTRA_INVOCATION_SOURCE)
            ?: LockScreenCommandPolicy.describeShowFlags(showFlags, isKeyguardLockedNow)

        // Pause active wake-word mic briefly so Android audio HAL hands mic cleanly to this session
        if (BudsAiVoiceService.state.value.state == MicrophoneRecordingState.WAKE_WORD_LISTENING) {
            pausedWakeServiceForSession = true
            BudsAiVoiceService.pauseWakeWord(context)
        } else {
            pausedWakeServiceForSession = false
        }

        BudsAiVoiceInteractionService.updateSessionState { current ->
            current.copy(
                isServiceBound = true,
                isSessionShowing = true,
                lastInvocationSource = sourceLabel,
                wasKeyguardLocked = isKeyguardLockedNow,
                activeAssistAppLabel = null,
                invocationCount = current.invocationCount + 1
            )
        }

        refreshContextBadge()
        transcriptTextView?.visibility = View.GONE
        transcriptTextView?.text = ""

        if (isKeyguardLockedNow) {
            replyTextView?.text = "Lock Screen Assist active — Time, Battery, Media & Volume work without unlocking."
        } else {
            replyTextView?.text = "Listening in BUDS AI Assistant overlay — speak any command."
        }

        startSessionListening()
    }

    override fun onHandleAssist(state: AssistState) {
        super.onHandleAssist(state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            extractForegroundAppLabel(state.assistStructure)
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
        super.onHandleAssist(data, structure, content)
        extractForegroundAppLabel(structure)
    }

    override fun onHide() {
        stopSessionListening()
        budsApp?.bluetoothAudioManager?.releaseBluetoothMicRouting()
        BudsAiVoiceInteractionService.updateSessionState { it.copy(isSessionShowing = false) }
        resumeWakeServiceIfPaused()
        super.onHide()
    }

    override fun onDestroy() {
        stopSessionListening()
        budsApp?.bluetoothAudioManager?.releaseBluetoothMicRouting()
        BudsAiVoiceInteractionService.updateSessionState { it.copy(isSessionShowing = false) }
        resumeWakeServiceIfPaused()
        super.onDestroy()
    }

    private fun extractForegroundAppLabel(structure: AssistStructure?) {
        val pkg = structure?.activityComponent?.packageName ?: return
        if (pkg == context.packageName) return
        val label = runCatching {
            val appInfo = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(appInfo).toString().trim()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return

        currentContextAppLabel = label
        BudsAiVoiceInteractionService.updateSessionState { it.copy(activeAssistAppLabel = label) }
        mainHandler.post { refreshContextBadge() }
    }

    private fun refreshContextBadge() {
        val badge = when {
            isKeyguardLockedNow -> "Lock Screen Safe"
            !currentContextAppLabel.isNullOrBlank() -> "Over $currentContextAppLabel"
            else -> "System Assistant"
        }
        contextBadgeView?.text = badge
    }

    private fun startSessionListening() {
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMic) {
            isListening = false
            updateSpeakButton(listening = false)
            updateStatus("Microphone permission needed — tap Open App to grant.")
            return
        }

        stopSessionListening()

        val hasOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        val hasStandard = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

        if (!hasOnDevice && !hasStandard) {
            updateStatus("Speech recognizer unavailable — use quick actions below.")
            return
        }

        budsApp?.bluetoothAudioManager?.activatePreferredMicRouting(MicrophoneSourcePreference.AUTO_EARBUDS)

        val recognizer = runCatching {
            if (hasOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        }.getOrNull()

        if (recognizer == null) {
            updateStatus("Could not initialize speech recognizer.")
            return
        }

        speechRecognizer = recognizer
        isListening = true
        updateSpeakButton(listening = true)
        updateStatus(if (hasOnDevice) "Listening (On-Device)..." else "Listening...")

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                updateStatus("Speak now...")
            }

            override fun onBeginningOfSpeech() {
                updateStatus("Hearing voice...")
            }

            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                updateStatus("Processing command...")
            }

            override fun onError(error: Int) {
                isListening = false
                updateSpeakButton(listening = false)
                budsApp?.bluetoothAudioManager?.releaseBluetoothMicRouting()
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that — tap Speak to try again."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Offline — use quick actions or enable offline speech."
                    else -> "Tap Speak to try again."
                }
                updateStatus(msg)
                cleanupRecognizer()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) {
                    transcriptTextView?.visibility = View.VISIBLE
                    transcriptTextView?.text = "\"$partial\""
                }
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                updateSpeakButton(listening = false)
                budsApp?.bluetoothAudioManager?.releaseBluetoothMicRouting()
                val rawCandidates = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.distinct()
                    ?.take(5)
                    .orEmpty()
                val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                cleanupRecognizer()
                if (rawCandidates.isNotEmpty()) {
                    executeVoiceCandidates(rawCandidates, scores)
                } else {
                    updateStatus("No speech heard — tap Speak to try again.")
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val localeTag = budsApp?.languageManager?.state?.value?.activeLanguage?.localeTag
            ?: VoiceLanguageMode.HINGLISH.localeTag
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, hasOnDevice)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        }

        runCatching {
            recognizer.startListening(intent)
        }.onFailure {
            isListening = false
            updateSpeakButton(listening = false)
            updateStatus("Could not start microphone — tap Speak or Open App.")
            cleanupRecognizer()
        }
    }

    private fun executeVoiceCommand(rawText: String) {
        executeVoiceCandidates(listOf(rawText), null)
    }

    private fun executeVoiceCandidates(candidates: List<String>, confidenceScores: FloatArray?) {
        val primaryRaw = candidates.firstOrNull().orEmpty()
        val app = budsApp
        if (app == null) {
            openFullBudsAi(pendingCommand = primaryRaw)
            return
        }

        val parsed = app.commandEngine.parseBestCandidate(
            candidates = candidates,
            confidenceScores = confidenceScores
        )
        val rawText = parsed.rawText.ifBlank { primaryRaw }

        transcriptTextView?.visibility = View.VISIBLE
        transcriptTextView?.text = "\"$rawText\""

        val decision = LockScreenCommandPolicy.evaluate(parsed, isKeyguardLockedNow)
        val langMode = app.languageManager.state.value.activeLanguage

        when (decision.route) {
            AssistantSessionRoute.EXECUTE_IN_SESSION -> {
                val (reply, shouldAutoHide) = runInSessionCommand(app, parsed)
                updateStatus(if (isKeyguardLockedNow) "Executed on Lock Screen" else "Done")
                replyTextView?.text = reply
                BudsAiVoiceInteractionService.updateSessionState {
                    it.copy(lastTranscript = rawText, lastReply = reply)
                }
                app.audioTtsEngine.speak(reply, langMode)
                if (shouldAutoHide) {
                    mainHandler.postDelayed({ runCatching { hide() } }, 1_100L)
                }
            }

            AssistantSessionRoute.REQUIRE_UNLOCK_AND_HANDOFF -> {
                val unlockPrompt = "Please unlock your device to run \"$rawText\"."
                updateStatus("Unlock required for privacy")
                replyTextView?.text = unlockPrompt
                BudsAiVoiceInteractionService.updateSessionState {
                    it.copy(lastTranscript = rawText, lastReply = unlockPrompt)
                }
                app.audioTtsEngine.speak(unlockPrompt, langMode)
                mainHandler.postDelayed({ openFullBudsAi(pendingCommand = rawText) }, 650L)
            }

            AssistantSessionRoute.HANDOFF_TO_FULL_APP -> {
                val handoffMsg = "Executing \"$rawText\" headlessly..."
                updateStatus("Running headlessly")
                replyTextView?.text = handoffMsg
                BudsAiVoiceInteractionService.updateSessionState {
                    it.copy(lastTranscript = rawText, lastReply = handoffMsg)
                }
                app.headlessRuntime.processSpokenCandidates(
                    candidates = candidates,
                    confidenceScores = confidenceScores,
                    isPartial = false,
                    isHandsFreeMode = false,
                    source = "System Voice Assistant"
                )
                mainHandler.postDelayed({ runCatching { hide() } }, 750L)
            }
        }
    }

    private fun runInSessionCommand(app: BudsAiApplication, command: ParsedCommand): Pair<String, Boolean> {
        val hasNotifAccess = app.permissionManager.isNotificationListenerEnabled()
        return when (command.category) {
            CommandCategory.TELL_TIME -> {
                val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                "The current time is $timeStr." to false
            }

            CommandCategory.TELL_DATE -> {
                val dateStr = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date())
                "Today is $dateStr." to false
            }

            CommandCategory.BATTERY_STATUS -> {
                val power = app.devicePowerMonitor.refresh()
                val chargingNote = if (power.isCharging) "charging" else "on battery"
                "Battery is at ${power.batteryPercent} percent, $chargingNote." to false
            }

            CommandCategory.BLUETOOTH_STATUS -> {
                val bt = app.bluetoothAudioManager.refreshState()
                val status = if (bt.isConnected) {
                    "Connected to ${bt.connectedDeviceName}. Output: ${bt.activeOutputRoute.label}."
                } else {
                    "No Bluetooth earbuds connected. Output: ${bt.activeOutputRoute.label}."
                }
                status to false
            }

            CommandCategory.MEDIA_PLAY -> app.mediaAndSearchEngine.play(hasNotifAccess).message to false
            CommandCategory.MEDIA_PAUSE -> app.mediaAndSearchEngine.pause(hasNotifAccess).message to false
            CommandCategory.MEDIA_NEXT -> app.mediaAndSearchEngine.next(hasNotifAccess).message to false
            CommandCategory.MEDIA_PREVIOUS -> app.mediaAndSearchEngine.previous(hasNotifAccess).message to false
            CommandCategory.MEDIA_INFO -> {
                val info = app.mediaAndSearchEngine.inspectActiveMedia(hasNotifAccess)
                val reply = if (info.hasActiveSession && info.title.isNotBlank()) {
                    val artistPart = if (info.artist.isNotBlank()) " by ${info.artist}" else ""
                    "Currently playing ${info.title}$artistPart."
                } else {
                    "No active media track metadata detected."
                }
                reply to false
            }

            CommandCategory.VOLUME_UP -> app.mediaAndSearchEngine.volumeUp().message to false
            CommandCategory.VOLUME_DOWN -> app.mediaAndSearchEngine.volumeDown().message to false
            CommandCategory.STOP_LISTENING -> {
                app.audioTtsEngine.stopSpeaking()
                "Stopped." to true
            }

            CommandCategory.WAKE_ASSISTANT -> "Yes, BUDS AI is listening." to false
            CommandCategory.HELP -> "Try Time, Battery, Next song, Volume up, or open any app when unlocked." to false

            CommandCategory.APP_OPEN -> {
                val (outcome, _) = app.appLauncherEngine.launchByQuery(command.target)
                outcome.message to outcome.success
            }

            CommandCategory.APP_CLOSE -> {
                val target = command.target.trim()
                val match = if (target.isNotEmpty()) app.appLauncherEngine.findMatch(target) else null
                val exact = match as? AppMatchResult.ExactMatch
                val shizukuOutcome = if (exact != null && app.shizukuBridge.state.value.isAuthorized) {
                    app.shizukuBridge.forceStopUserApp(exact.app.packageName, exact.app.label)
                } else {
                    null
                }
                if (shizukuOutcome?.success == true) {
                    shizukuOutcome.message to true
                } else {
                    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(home) }
                    "Returned to Home screen." to true
                }
            }

            CommandCategory.YOUTUBE_SEARCH -> {
                val outcome = app.mediaAndSearchEngine.searchYouTube(command.target)
                outcome.message to outcome.success
            }

            CommandCategory.GOOGLE_SEARCH -> {
                val outcome = app.mediaAndSearchEngine.searchGoogle(command.target)
                outcome.message to outcome.success
            }

            CommandCategory.DIAL_CALL -> {
                val digits = command.target.filter { it.isDigit() || it == '+' }
                if (digits.isBlank()) {
                    "Please say a phone number to dial." to false
                } else {
                    val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(dialIntent) }
                    "Opening dialer for $digits." to true
                }
            }

            else -> "Opening BUDS AI to handle that command." to true
        }
    }

    private fun openFullBudsAi(pendingCommand: String?) {
        val assistIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_ASSIST
            putExtra(BudsAiWidgetProvider.EXTRA_AUTO_LISTEN, pendingCommand == null)
            if (!pendingCommand.isNullOrBlank()) {
                putExtra(BudsAiVoiceInteractionService.EXTRA_PENDING_VOICE_COMMAND, pendingCommand)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val launched = runCatching {
            startAssistantActivity(assistIntent)
            true
        }.getOrElse {
            runCatching {
                context.startActivity(assistIntent)
                true
            }.getOrDefault(false)
        }
        if (launched) {
            hide()
        }
    }

    private fun stopSessionListening() {
        isListening = false
        updateSpeakButton(listening = false)
        cleanupRecognizer()
    }

    private fun cleanupRecognizer() {
        mainHandler.post {
            runCatching {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            }
            speechRecognizer = null
        }
    }

    private fun resumeWakeServiceIfPaused() {
        if (!pausedWakeServiceForSession) return
        pausedWakeServiceForSession = false
        val wakePhrase = BudsAiVoiceService.state.value.wakePhrase
        BudsAiVoiceService.resumeWakeWord(context, wakePhrase)
    }

    private fun updateStatus(message: String) {
        mainHandler.post { statusTextView?.text = message }
    }

    private fun updateSpeakButton(listening: Boolean) {
        mainHandler.post {
            speakButtonView?.text = if (listening) "Listening..." else "Speak"
        }
    }
}
