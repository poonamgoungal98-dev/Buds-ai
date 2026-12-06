package com.example.budsai.services

import android.Manifest
import android.app.AlarmManager
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.budsai.BudsAiApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Android 14+ (API 34+) compliant Foreground Service managing the microphone recording state
 * and safe wake-word -> voice-command handoff.
 *
 * Key Android 14+ constraints enforced:
 * 1. Manifest declares `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, and
 *    `android:foregroundServiceType="microphone"`.
 * 2. Runtime `RECORD_AUDIO` permission is strictly verified BEFORE calling
 *    `ServiceCompat.startForeground(..., ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)`
 *    to avoid Android 14 `SecurityException`.
 * 3. `ForegroundServiceStartNotAllowedException` (Android 12+/14+ background start restriction)
 *    is caught cleanly and surfaced to the UI without prohibited restart workarounds.
 * 4. Once promoted in a legal user-visible flow, transitions between `WAKE_WORD_LISTENING`,
 *    `TRANSITIONING_TO_COMMAND`, `CAPTURING_COMMAND`, and `PROCESSING_RESPONSE` update the
 *    existing foreground notification in-place while sequencing exclusive microphone hardware
 *    release (`AudioRecord` -> brief HAL settle -> `SpeechRecognizer`).
 * 5. Handles `onTimeout` (Android 15+) and command capture watchdog timeouts cleanly.
 */
class BudsAiVoiceService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): BudsAiVoiceService = this@BudsAiVoiceService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var handoffJob: Job? = null
    private var commandWatchdogJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var earbudMediaSession: MediaSession? = null
    private var lastHeadsetClickMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureChannel()
        initEarbudMediaSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        val wakePhrase = intent.getStringExtra(EXTRA_WAKE_PHRASE) ?: _state.value.wakePhrase
        val returnToWakeWord = intent.getBooleanExtra(
            EXTRA_RETURN_TO_WAKE_WORD,
            _state.value.returnToWakeWordAfterCommand
        )

        when (action) {
            ACTION_STOP -> {
                applyTransition(MicrophoneTransitionEvent.StopAll)
                onStopRequested?.invoke()
                shutdownForegroundService()
            }

            ACTION_PAUSE -> {
                cancelPendingJobs()
                applyTransition(MicrophoneTransitionEvent.PauseListening)
                onPauseRequested?.invoke()
            }

            ACTION_RESUME -> {
                if (!hasRecordAudioPermission()) {
                    failWithConstraint("RECORD_AUDIO permission required to resume Hey Gamma listening.")
                    return START_NOT_STICKY
                }
                cancelPendingJobs()
                applyTransition(MicrophoneTransitionEvent.ResumeWakeWord(wakePhrase))
                onResumeRequested?.invoke()
            }

            ACTION_LISTEN_NOW, ACTION_ON_DEMAND_TRIGGER -> {
                // 100% Headless trigger: NEVER launch MainActivity!
                val source = intent.getStringExtra(EXTRA_TRIGGER_SOURCE) ?: "Notification / Background Trigger"
                val app = applicationContext as? BudsAiApplication
                if (onListenNowRequested != null) {
                    onListenNowRequested?.invoke()
                } else {
                    app?.headlessRuntime?.triggerHeadlessOnDemandCapture(source)
                }
            }

            ACTION_INSTANT_STOP -> {
                (applicationContext as? BudsAiApplication)?.headlessRuntime?.instantStopAll("Stopped immediately.")
                applyTransition(MicrophoneTransitionEvent.StopAll)
                onStopRequested?.invoke()
            }

            ACTION_START_WAKE_WORD -> {
                if (!hasRecordAudioPermission()) {
                    failWithConstraint("RECORD_AUDIO permission must be granted before starting Android 14+ microphone foreground service.")
                    return START_NOT_STICKY
                }
                cancelPendingJobs()
                applyTransition(MicrophoneTransitionEvent.StartWakeWord(wakePhrase))
            }

            ACTION_WAKE_WORD_DETECTED -> {
                val hasTrailing = intent.getBooleanExtra(EXTRA_HAS_TRAILING_COMMAND, false)
                handleWakeWordToCommandTransition(
                    wakePhrase = wakePhrase,
                    hasTrailingCommand = hasTrailing
                )
            }

            ACTION_START, ACTION_CAPTURE_COMMAND -> {
                if (!hasRecordAudioPermission()) {
                    failWithConstraint("RECORD_AUDIO permission is required to capture voice commands.")
                    return START_NOT_STICKY
                }
                cancelPendingJobs()
                applyTransition(
                    MicrophoneTransitionEvent.BeginCommandCapture(
                        returnToWakeWord = returnToWakeWord,
                        wakePhrase = wakePhrase
                    )
                )
                startCommandWatchdog()
            }

            ACTION_MARK_PROCESSING -> {
                commandWatchdogJob?.cancel()
                applyTransition(MicrophoneTransitionEvent.CommandCaptured)
            }

            ACTION_RETURN_TO_WAKE_WORD -> {
                if (!hasRecordAudioPermission()) {
                    failWithConstraint("Microphone permission revoked — stopping foreground service.")
                    return START_NOT_STICKY
                }
                cancelPendingJobs()
                applyTransition(MicrophoneTransitionEvent.ResumeWakeWord(wakePhrase))
            }

            ACTION_ENTER_CONFIRMATION -> {
                commandWatchdogJob?.cancel()
                val summary = intent.getStringExtra(EXTRA_CONFIRMATION_SUMMARY)
                    ?: "Confirm action before opening"
                applyTransition(MicrophoneTransitionEvent.EnterConfirmation(summary))
            }

            ACTION_CONFIRM_APPROVE -> {
                applyTransition(MicrophoneTransitionEvent.ConfirmationApproved)
                onConfirmationApproveRequested?.invoke()
            }

            ACTION_CONFIRM_NEXT -> {
                onConfirmationNextRequested?.invoke()
            }

            ACTION_CONFIRM_CANCEL -> {
                applyTransition(MicrophoneTransitionEvent.ConfirmationCancelled)
                onConfirmationCancelRequested?.invoke()
            }
        }

        return if (_state.value.isForegroundPromoted) START_STICKY else START_NOT_STICKY
    }

    /**
     * Survives swiping BUDS AI away from Recent Apps: persists armed state and schedules a
     * lightweight AlarmManager re-arm broadcast without EVER launching MainActivity.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val app = applicationContext as? BudsAiApplication
        serviceScope.launch {
            runCatching {
                app?.repository?.setHeadlessDaemonArmed(true)
            }
        }
        scheduleTaskRemovedRearm(applicationContext)
    }

    private fun initEarbudMediaSession() {
        runCatching {
            val session = MediaSession(this, "BudsAiEarbudTriggerSession")
            session.setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val keyEvent: KeyEvent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    if (keyEvent?.action == KeyEvent.ACTION_DOWN) {
                        val code = keyEvent.keyCode
                        if (code == KeyEvent.KEYCODE_VOICE_ASSIST || code == KeyEvent.KEYCODE_ASSIST) {
                            (applicationContext as? BudsAiApplication)?.headlessRuntime
                                ?.triggerHeadlessOnDemandCapture("Bluetooth Earbuds Voice Button")
                            return true
                        }
                        if (code == KeyEvent.KEYCODE_HEADSETHOOK) {
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastHeadsetClickMs <= 450L) {
                                lastHeadsetClickMs = 0L
                                (applicationContext as? BudsAiApplication)?.headlessRuntime
                                    ?.triggerHeadlessOnDemandCapture("Earbuds Double-Click")
                                return true
                            }
                            lastHeadsetClickMs = now
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
            })
            earbudMediaSession = session
        }
    }

    /**
     * Handles the exclusive microphone hardware transition from wake-word monitoring (`AudioRecord`)
     * to active voice command capture (`SpeechRecognizer`) without dropping the legal foreground
     * service session.
     */
    fun handleWakeWordToCommandTransition(
        wakePhrase: String,
        hasTrailingCommand: Boolean = false
    ) {
        if (!hasRecordAudioPermission()) {
            failWithConstraint("Microphone permission revoked during wake-word transition.")
            return
        }
        cancelPendingJobs()
        val decision = applyTransition(
            MicrophoneTransitionEvent.WakeWordDetected(
                wakePhrase = wakePhrase,
                hasTrailingCommand = hasTrailingCommand
            )
        )
        if (!decision.accepted) return

        // Release wake-word AudioRecord immediately so Android audio HAL frees the mic input.
        if (decision.shouldReleaseWakeMic) {
            onReleaseWakeMicRequested?.invoke()
        }

        if (hasTrailingCommand) return

        // Wait a short audio-HAL settle delay before confirming or starting command capture.
        handoffJob = serviceScope.launch {
            delay(AUDIO_HAL_HANDOFF_DELAY_MS)
            if (_state.value.state == MicrophoneRecordingState.TRANSITIONING_TO_COMMAND) {
                onHandoffReadyForCommand?.invoke(wakePhrase)
            }
        }
    }

    /**
     * Called by Android 15+ if a foreground service reaches a system-enforced time limit.
     * Stops cleanly within the grace window to prevent `RemoteServiceException`.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        super.onTimeout(startId, fgsType)
        onStopRequested?.invoke()
        failWithConstraint("Android stopped microphone foreground service after reaching its system timeout.")
    }

    override fun onDestroy() {
        cancelPendingJobs()
        releaseWakeLock()
        runCatching {
            earbudMediaSession?.isActive = false
            earbudMediaSession?.release()
        }
        earbudMediaSession = null
        serviceScope.cancel()
        if (_state.value.isForegroundPromoted) {
            _state.value = _state.value.copy(
                state = MicrophoneRecordingState.IDLE,
                isForegroundPromoted = false,
                statusMessage = "Microphone foreground service stopped.",
                updatedAtMs = System.currentTimeMillis()
            )
        }
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    private fun applyTransition(event: MicrophoneTransitionEvent): MicrophoneTransitionDecision {
        val decision = MicrophoneStateMachine.reduce(_state.value, event)
        if (!decision.accepted) return decision

        _state.value = decision.snapshot
        syncWakeLockForState(decision.snapshot.state)

        when {
            decision.shouldStopService -> shutdownForegroundService()
            decision.shouldPromoteForeground -> promoteToForeground(decision.snapshot)
            decision.shouldUpdateNotification -> refreshForegroundNotification(decision.snapshot)
        }
        return decision
    }

    private fun syncWakeLockForState(state: MicrophoneRecordingState) {
        if (shouldHoldWakeLock(state)) {
            acquireBoundedWakeLock()
        } else {
            releaseWakeLock()
        }
    }

    private fun acquireBoundedWakeLock() {
        runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return
            val existing = wakeLock ?: pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                WAKE_LOCK_TAG
            ).apply {
                setReferenceCounted(false)
                wakeLock = this
            }
            if (!existing.isHeld) {
                existing.acquire(WAKE_LOCK_CAPTURE_MAX_MS)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { lock ->
                if (lock.isHeld) lock.release()
            }
        }
        wakeLock = null
    }

    private fun promoteToForeground(snapshot: MicrophoneServiceSnapshot) {
        if (!hasRecordAudioPermission()) {
            failWithConstraint("Cannot promote microphone foreground service without RECORD_AUDIO permission.")
            return
        }
        ensureChannel()
        val notification = buildNotification(snapshot)
        try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (e: SecurityException) {
            failWithConstraint(
                "Android 14+ blocked microphone foreground service (${e.localizedMessage ?: "missing while-in-use eligibility or RECORD_AUDIO"})."
            )
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                failWithConstraint("Android 12+/14+ requires starting microphone listening from a visible screen, Quick Settings tile, or notification.")
            } else {
                failWithConstraint("Could not start microphone foreground service: ${e.localizedMessage ?: "system restriction"}")
            }
        }
    }

    private fun refreshForegroundNotification(snapshot: MicrophoneServiceSnapshot) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            manager.notify(NOTIFICATION_ID, buildNotification(snapshot))
        }
    }

    private fun startCommandWatchdog() {
        commandWatchdogJob?.cancel()
        commandWatchdogJob = serviceScope.launch {
            delay(COMMAND_CAPTURE_WATCHDOG_MS)
            if (_state.value.state == MicrophoneRecordingState.CAPTURING_COMMAND ||
                _state.value.state == MicrophoneRecordingState.TRANSITIONING_TO_COMMAND
            ) {
                val decision = applyTransition(MicrophoneTransitionEvent.CommandCaptureTimedOut)
                if (decision.snapshot.state == MicrophoneRecordingState.WAKE_WORD_LISTENING) {
                    onCommandWatchdogTimeout?.invoke(true)
                } else {
                    onCommandWatchdogTimeout?.invoke(false)
                }
            }
        }
    }

    private fun cancelPendingJobs() {
        handoffJob?.cancel()
        handoffJob = null
        commandWatchdogJob?.cancel()
        commandWatchdogJob = null
    }

    private fun failWithConstraint(reason: String) {
        cancelPendingJobs()
        _state.value = MicrophoneStateMachine.reduce(
            _state.value,
            MicrophoneTransitionEvent.ReportConstraintError(reason)
        ).snapshot
        shutdownForegroundService()
    }

    private fun shutdownForegroundService() {
        cancelPendingJobs()
        releaseWakeLock()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.voice_service_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.voice_service_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(snapshot: MicrophoneServiceSnapshot): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            101,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val listenNowIntent = PendingIntent.getService(
            this,
            103,
            Intent(this, BudsAiVoiceService::class.java).setAction(ACTION_LISTEN_NOW),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, BudsAiVoiceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val pauseOrResumeAction = if (snapshot.state == MicrophoneRecordingState.PAUSED) {
            val resumePi = PendingIntent.getService(
                this,
                104,
                Intent(this, BudsAiVoiceService::class.java).setAction(ACTION_RESUME),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            NotificationCompat.Action(0, getString(R.string.action_resume_listening), resumePi)
        } else {
            val pausePi = PendingIntent.getService(
                this,
                104,
                Intent(this, BudsAiVoiceService::class.java).setAction(ACTION_PAUSE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            NotificationCompat.Action(0, getString(R.string.action_pause_listening), pausePi)
        }

        val (title, subtitle) = when (snapshot.state) {
            MicrophoneRecordingState.WAKE_WORD_LISTENING ->
                "\"${snapshot.wakePhrase}\" Wake Word Active" to getString(R.string.wake_service_subtitle)
            MicrophoneRecordingState.PAUSED ->
                "\"${snapshot.wakePhrase}\" Paused" to "Microphone released • Tap Resume or Stop"
            MicrophoneRecordingState.TRANSITIONING_TO_COMMAND ->
                "\"${snapshot.wakePhrase}\" Detected" to "Switching microphone to capture your voice command..."
            MicrophoneRecordingState.CAPTURING_COMMAND ->
                getString(R.string.voice_service_title) to getString(R.string.voice_service_subtitle)
            MicrophoneRecordingState.PROCESSING_RESPONSE ->
                "BUDS AI Processing Command" to "Executing action and preparing spoken response..."
            MicrophoneRecordingState.AWAITING_CONFIRMATION ->
                "BUDS AI — Confirm Action" to snapshot.statusMessage
            else ->
                getString(R.string.voice_service_title) to snapshot.statusMessage
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(subtitle))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (snapshot.state == MicrophoneRecordingState.AWAITING_CONFIRMATION) {
            val approvePi = PendingIntent.getService(
                this,
                105,
                Intent(this, BudsAiVoiceService::class.java).setAction(ACTION_CONFIRM_APPROVE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val nextPi = PendingIntent.getService(
                this,
                106,
                Intent(this, BudsAiVoiceService::class.java).setAction(ACTION_CONFIRM_NEXT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val cancelPi = PendingIntent.getService(
                this,
                107,
                Intent(this, BudsAiVoiceService::class.java).setAction(ACTION_CONFIRM_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder
                .addAction(0, "Play / Open", approvePi)
                .addAction(0, "Next Match", nextPi)
                .addAction(0, "Cancel", cancelPi)
        } else {
            builder
                .addAction(pauseOrResumeAction)
                .addAction(0, getString(R.string.action_listen_now), listenNowIntent)
                .addAction(0, getString(R.string.action_stop_listening), stopIntent)
        }

        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "buds_ai_active_mic"
        const val NOTIFICATION_ID = 4091
        const val ACTION_START = "com.example.budsai.action.START_LISTENING"
        const val ACTION_START_WAKE_WORD = "com.example.budsai.action.START_WAKE_WORD"
        const val ACTION_WAKE_WORD_DETECTED = "com.example.budsai.action.WAKE_WORD_DETECTED"
        const val ACTION_CAPTURE_COMMAND = "com.example.budsai.action.CAPTURE_COMMAND"
        const val ACTION_MARK_PROCESSING = "com.example.budsai.action.MARK_PROCESSING"
        const val ACTION_RETURN_TO_WAKE_WORD = "com.example.budsai.action.RETURN_TO_WAKE_WORD"
        const val ACTION_LISTEN_NOW = "com.example.budsai.action.LISTEN_NOW"
        const val ACTION_ON_DEMAND_TRIGGER = "com.example.budsai.action.ON_DEMAND_TRIGGER"
        const val ACTION_INSTANT_STOP = "com.example.budsai.action.INSTANT_STOP"
        const val ACTION_PAUSE = "com.example.budsai.action.PAUSE_LISTENING"
        const val ACTION_RESUME = "com.example.budsai.action.RESUME_LISTENING"
        const val ACTION_STOP = "com.example.budsai.action.STOP_LISTENING"
        const val ACTION_ENTER_CONFIRMATION = "com.example.budsai.action.ENTER_CONFIRMATION"
        const val ACTION_CONFIRM_APPROVE = "com.example.budsai.action.CONFIRM_APPROVE"
        const val ACTION_CONFIRM_NEXT = "com.example.budsai.action.CONFIRM_NEXT"
        const val ACTION_CONFIRM_CANCEL = "com.example.budsai.action.CONFIRM_CANCEL"
        const val EXTRA_WAKE_PHRASE = "extra_wake_phrase"
        const val EXTRA_RETURN_TO_WAKE_WORD = "extra_return_to_wake_word"
        const val EXTRA_HAS_TRAILING_COMMAND = "extra_has_trailing_command"
        const val EXTRA_CONFIRMATION_SUMMARY = "extra_confirmation_summary"
        const val EXTRA_TRIGGER_SOURCE = "extra_trigger_source"

        private const val AUDIO_HAL_HANDOFF_DELAY_MS = 160L
        private const val COMMAND_CAPTURE_WATCHDOG_MS = 22_000L
        private const val WAKE_LOCK_TAG = "BudsAi:HeyGammaScreenOffWakeLock"
        const val WAKE_LOCK_CAPTURE_MAX_MS = 12_000L // Strictly bounded 12s screen-off command window

        fun scheduleTaskRemovedRearm(context: Context): Boolean = runCatching {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
            val rearmIntent = Intent(context, BootCompletedReceiver::class.java).apply {
                action = BootCompletedReceiver.ACTION_REARM_HEADLESS_DAEMON
            }
            val pi = PendingIntent.getBroadcast(
                context,
                4097,
                rearmIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            alarmManager.set(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + 2_500L,
                pi
            )
            true
        }.getOrDefault(false)

        /**
         * Pure policy deciding whether a bounded PARTIAL_WAKE_LOCK should be held for screen-off /
         * lock-screen reliability. Immediately false for PAUSED, IDLE, ERROR, and PROCESSING states.
         */
        fun shouldHoldWakeLock(state: MicrophoneRecordingState): Boolean =
            state == MicrophoneRecordingState.WAKE_WORD_LISTENING ||
                state == MicrophoneRecordingState.TRANSITIONING_TO_COMMAND ||
                state == MicrophoneRecordingState.CAPTURING_COMMAND ||
                state == MicrophoneRecordingState.AWAITING_CONFIRMATION

        private val _state = MutableStateFlow(MicrophoneServiceSnapshot())
        val state: StateFlow<MicrophoneServiceSnapshot> = _state.asStateFlow()

        @Volatile
        private var activeInstance: BudsAiVoiceService? = null

        @Volatile
        var onStopRequested: (() -> Unit)? = null

        @Volatile
        var onPauseRequested: (() -> Unit)? = null

        @Volatile
        var onResumeRequested: (() -> Unit)? = null

        @Volatile
        var onListenNowRequested: (() -> Unit)? = null

        @Volatile
        var onReleaseWakeMicRequested: (() -> Unit)? = null

        @Volatile
        var onHandoffReadyForCommand: ((wakePhrase: String) -> Unit)? = null

        @Volatile
        var onCommandWatchdogTimeout: ((resumedWakeWord: Boolean) -> Unit)? = null

        @Volatile
        var onConfirmationApproveRequested: (() -> Unit)? = null

        @Volatile
        var onConfirmationNextRequested: (() -> Unit)? = null

        @Volatile
        var onConfirmationCancelRequested: (() -> Unit)? = null

        fun start(context: Context, returnToWakeWord: Boolean = false, wakePhrase: String = "Hey Gamma"): Boolean {
            return startCommandCapture(context, returnToWakeWord, wakePhrase)
        }

        fun startWakeWordMode(context: Context, wakePhrase: String): Boolean {
            if (!hasMicPermission(context)) {
                reportStartError("Grant RECORD_AUDIO permission before starting Hey Gamma wake-word service.")
                return false
            }
            val intent = Intent(context, BudsAiVoiceService::class.java)
                .setAction(ACTION_START_WAKE_WORD)
                .putExtra(EXTRA_WAKE_PHRASE, wakePhrase)
            return dispatchForegroundOrUpdate(context, intent)
        }

        /**
         * Transitions an active wake-word foreground service into command-capture handoff
         * without violating Android 14+ background FGS start restrictions.
         */
        fun transitionWakeWordToCommand(
            context: Context,
            wakePhrase: String,
            hasTrailingCommand: Boolean = false
        ): Boolean {
            val running = activeInstance
            if (running != null && _state.value.isForegroundPromoted) {
                running.handleWakeWordToCommandTransition(wakePhrase, hasTrailingCommand)
                return true
            }
            val intent = Intent(context, BudsAiVoiceService::class.java)
                .setAction(ACTION_WAKE_WORD_DETECTED)
                .putExtra(EXTRA_WAKE_PHRASE, wakePhrase)
                .putExtra(EXTRA_HAS_TRAILING_COMMAND, hasTrailingCommand)
            return dispatchForegroundOrUpdate(context, intent)
        }

        fun startCommandCapture(
            context: Context,
            returnToWakeWord: Boolean = false,
            wakePhrase: String = "Hey Gamma"
        ): Boolean {
            if (!hasMicPermission(context)) {
                reportStartError("Grant RECORD_AUDIO permission before capturing voice commands.")
                return false
            }
            val intent = Intent(context, BudsAiVoiceService::class.java)
                .setAction(ACTION_CAPTURE_COMMAND)
                .putExtra(EXTRA_RETURN_TO_WAKE_WORD, returnToWakeWord)
                .putExtra(EXTRA_WAKE_PHRASE, wakePhrase)
            return dispatchForegroundOrUpdate(context, intent)
        }

        fun markCommandProcessing(context: Context) {
            if (!_state.value.isForegroundPromoted) return
            val intent = Intent(context, BudsAiVoiceService::class.java)
                .setAction(ACTION_MARK_PROCESSING)
            runCatching { context.startService(intent) }
        }

        fun enterConfirmationMode(context: Context, summary: String) {
            if (!_state.value.isForegroundPromoted) return
            val intent = Intent(context, BudsAiVoiceService::class.java)
                .setAction(ACTION_ENTER_CONFIRMATION)
                .putExtra(EXTRA_CONFIRMATION_SUMMARY, summary)
            runCatching { context.startService(intent) }
        }

        fun returnToWakeWordMode(context: Context, wakePhrase: String): Boolean {
            if (!hasMicPermission(context)) {
                stop(context)
                return false
            }
            val intent = Intent(context, BudsAiVoiceService::class.java)
                .setAction(ACTION_RETURN_TO_WAKE_WORD)
                .putExtra(EXTRA_WAKE_PHRASE, wakePhrase)
            return dispatchForegroundOrUpdate(context, intent)
        }

        fun pauseWakeWord(context: Context) {
            if (!_state.value.isForegroundPromoted) return
            val intent = Intent(context, BudsAiVoiceService::class.java).setAction(ACTION_PAUSE)
            runCatching { context.startService(intent) }
        }

        fun resumeWakeWord(context: Context, wakePhrase: String): Boolean {
            if (!hasMicPermission(context)) {
                reportStartError("Grant RECORD_AUDIO permission to resume Hey Gamma listening.")
                return false
            }
            val intent = Intent(context, BudsAiVoiceService::class.java)
                .setAction(ACTION_RESUME)
                .putExtra(EXTRA_WAKE_PHRASE, wakePhrase)
            return dispatchForegroundOrUpdate(context, intent)
        }

        fun stop(context: Context) {
            _state.value = MicrophoneStateMachine.reduce(
                _state.value,
                MicrophoneTransitionEvent.StopAll
            ).snapshot
            val intent = Intent(context, BudsAiVoiceService::class.java).setAction(ACTION_STOP)
            runCatching { context.stopService(intent) }
        }

        private fun dispatchForegroundOrUpdate(context: Context, intent: Intent): Boolean {
            return try {
                if (_state.value.isForegroundPromoted && activeInstance != null) {
                    context.startService(intent)
                } else {
                    ContextCompat.startForegroundService(context, intent)
                }
                true
            } catch (e: SecurityException) {
                reportStartError("Android 14+ denied microphone foreground service: ${e.localizedMessage ?: "permission required"}")
                false
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                    reportStartError("Android 12+/14+ blocked starting microphone listening in the background. Open BUDS AI or use the Quick Settings Tile.")
                } else {
                    reportStartError("Could not start microphone service: ${e.localizedMessage ?: "unavailable"}")
                }
                false
            }
        }

        private fun hasMicPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

        private fun reportStartError(reason: String) {
            _state.value = MicrophoneStateMachine.reduce(
                _state.value,
                MicrophoneTransitionEvent.ReportConstraintError(reason)
            ).snapshot
        }
    }
}
