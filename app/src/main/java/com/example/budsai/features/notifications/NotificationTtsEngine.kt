package com.example.budsai.features.notifications

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.example.budsai.data.preferences.VoiceLanguageMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

/**
 * Live state snapshot of [NotificationTtsEngine] for UI indicators, status badges, and controls.
 */
data class NotificationTtsState(
    val isInitialized: Boolean = false,
    val isSpeaking: Boolean = false,
    val activeSpeech: PreparedNotificationSpeech? = null,
    val pendingQueueSize: Int = 0,
    val totalSpokenCount: Int = 0,
    val speechRate: Float = 1.05f,
    val pitch: Float = 1.0f,
    val volume: Float = 0.9f,
    val activeLocaleTag: String = "en-IN",
    val statusMessage: String = "Initializing Android Text-to-Speech engine...",
    val lastError: String? = null
)

/**
 * Callbacks emitted by the underlying Android [TextToSpeech] synthesizer.
 */
interface NotificationTtsCallbacks {
    fun onEngineReady(
        success: Boolean,
        hasHindiVoice: Boolean,
        hasEnglishVoice: Boolean,
        activeVoiceName: String,
        statusCode: Int
    )
    fun onUtteranceStart(utteranceId: String)
    fun onUtteranceDone(utteranceId: String)
    fun onUtteranceError(utteranceId: String, errorCode: Int)
    fun onUtteranceStopped(utteranceId: String)
}

/**
 * Thin abstraction over Android's [TextToSpeech] so production runs on the real system
 * synthesizer while JVM/Robolectric tests can deterministically drive callbacks.
 */
interface NotificationTtsBackend {
    fun initialize(callbacks: NotificationTtsCallbacks)
    fun speak(
        text: String,
        utteranceId: String,
        localeTag: String,
        speechRate: Float,
        pitch: Float,
        volume: Float,
        preferredVoiceName: String
    ): Boolean
    fun stop()
    fun shutdown()
}

/**
 * Production implementation backed directly by Android's [android.speech.tts.TextToSpeech].
 */
class AndroidTextToSpeechBackend(
    context: Context
) : NotificationTtsBackend {

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null

    override fun initialize(callbacks: NotificationTtsCallbacks) {
        shutdown()
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (utteranceId != null) callbacks.onUtteranceStart(utteranceId)
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId != null) callbacks.onUtteranceDone(utteranceId)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId != null) callbacks.onUtteranceError(utteranceId, TextToSpeech.ERROR)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId != null) callbacks.onUtteranceError(utteranceId, errorCode)
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        if (utteranceId != null) callbacks.onUtteranceStopped(utteranceId)
                    }
                })

                val hiLocale = Locale.forLanguageTag("hi-IN")
                val enInLocale = Locale.forLanguageTag("en-IN")
                val hasHindi = engine.isLanguageAvailable(hiLocale) >= TextToSpeech.LANG_AVAILABLE
                val hasEnglish = engine.isLanguageAvailable(enInLocale) >= TextToSpeech.LANG_AVAILABLE ||
                    engine.isLanguageAvailable(Locale.US) >= TextToSpeech.LANG_AVAILABLE

                callbacks.onEngineReady(
                    success = true,
                    hasHindiVoice = hasHindi,
                    hasEnglishVoice = hasEnglish,
                    activeVoiceName = runCatching { engine.voice?.name.orEmpty() }.getOrDefault(""),
                    statusCode = status
                )
            } else {
                callbacks.onEngineReady(
                    success = false,
                    hasHindiVoice = false,
                    hasEnglishVoice = false,
                    activeVoiceName = "",
                    statusCode = status
                )
            }
        }
    }

    override fun speak(
        text: String,
        utteranceId: String,
        localeTag: String,
        speechRate: Float,
        pitch: Float,
        volume: Float,
        preferredVoiceName: String
    ): Boolean {
        val engine = tts ?: return false
        val maxLen = runCatching { TextToSpeech.getMaxSpeechInputLength() }.getOrDefault(3900)
        val safeText = if (text.length > maxLen) text.take(maxLen - 3) + "..." else text

        val requestedLocale = Locale.forLanguageTag(localeTag)
        val resolvedLocale = when {
            engine.isLanguageAvailable(requestedLocale) >= TextToSpeech.LANG_AVAILABLE -> requestedLocale
            engine.isLanguageAvailable(Locale.forLanguageTag("en-IN")) >= TextToSpeech.LANG_AVAILABLE ->
                Locale.forLanguageTag("en-IN")
            engine.isLanguageAvailable(Locale.US) >= TextToSpeech.LANG_AVAILABLE -> Locale.US
            else -> Locale.getDefault()
        }
        engine.language = resolvedLocale
        engine.setSpeechRate(speechRate)
        engine.setPitch(pitch)

        if (preferredVoiceName.isNotBlank()) {
            val match: Voice? = runCatching {
                engine.voices?.firstOrNull { it.name == preferredVoiceName }
            }.getOrNull()
            if (match != null && match.locale.language == resolvedLocale.language) {
                engine.voice = match
            }
        }

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume)
        }
        val result = engine.speak(safeText, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        return result == TextToSpeech.SUCCESS
    }

    override fun stop() {
        runCatching { tts?.stop() }
    }

    override fun shutdown() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}

/**
 * Dedicated Android [TextToSpeech] playback engine for captured app notifications.
 *
 * Key guarantees:
 * - Queues incoming [PreparedNotificationSpeech] items safely even while [TextToSpeech] is still
 *   initializing asynchronously (no cold-start dropped notifications).
 * - Plays queued notifications sequentially one utterance at a time using
 *   [UtteranceProgressListener], applying each notification's exact language locale (`hi-IN`,
 *   `en-IN`, `en-US`) right before speaking.
 * - Ducks background media with transient audio focus (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`) for
 *   the entire playback session and releases focus automatically once the queue completes or stops.
 */
class NotificationTtsEngine(
    context: Context,
    private val backend: NotificationTtsBackend = AndroidTextToSpeechBackend(context),
    private val onNotificationSpoken: (String) -> Unit = { key -> NotificationBridge.markSpoken(key) }
) : NotificationTtsCallbacks {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val lock = Any()
    private val pendingQueue = ArrayDeque<PreparedNotificationSpeech>()

    private var activeItem: PreparedNotificationSpeech? = null
    private var activeUtteranceId: String? = null
    private var isInitialized = false
    private var isShutdown = false
    private var speechRate: Float = 1.05f
    private var pitch: Float = 1.0f
    private var volume: Float = 0.9f
    private var preferredVoiceName: String = ""
    private var totalSpokenCount: Int = 0
    private var currentFocusRequest: AudioFocusRequest? = null

    private val _state = MutableStateFlow(NotificationTtsState())
    val state: StateFlow<NotificationTtsState> = _state.asStateFlow()

    init {
        backend.initialize(this)
    }

    fun configure(
        speechRate: Float = this.speechRate,
        pitch: Float = this.pitch,
        volume: Float = this.volume,
        preferredVoiceName: String = this.preferredVoiceName
    ) {
        synchronized(lock) {
            this.speechRate = speechRate.coerceIn(0.6f, 2.0f)
            this.pitch = pitch.coerceIn(0.6f, 1.5f)
            this.volume = volume.coerceIn(0.1f, 1.0f)
            this.preferredVoiceName = preferredVoiceName
            emitStateLocked()
        }
    }

    /**
     * Enqueues a [PreparedNotificationSpeech] for immediate or sequential TTS playback.
     * If [interruptCurrent] is true, cancels any active speech and speaks this notification next.
     */
    fun speak(
        prepared: PreparedNotificationSpeech,
        interruptCurrent: Boolean = false
    ) {
        if (prepared.preparedSpeechText.isBlank()) return
        synchronized(lock) {
            ensureInitializedLocked()
            if (interruptCurrent) {
                pendingQueue.clear()
                activeItem = null
                activeUtteranceId = null
                backend.stop()
            } else {
                // Avoid duplicate consecutive entries for the same notification key
                pendingQueue.removeAll { it.notificationKey == prepared.notificationKey }
            }
            pendingQueue.addLast(prepared)
            emitStateLocked()
            if (isInitialized && activeItem == null) {
                playNextLocked()
            }
        }
    }

    /**
     * Speaks a list of [PreparedNotificationSpeech] notifications sequentially in order.
     */
    fun speakBatch(
        items: List<PreparedNotificationSpeech>,
        interruptCurrent: Boolean = true
    ) {
        val valid = items.filter { it.preparedSpeechText.isNotBlank() }
        if (valid.isEmpty()) return
        synchronized(lock) {
            ensureInitializedLocked()
            if (interruptCurrent) {
                pendingQueue.clear()
                activeItem = null
                activeUtteranceId = null
                backend.stop()
            }
            valid.forEach { item ->
                pendingQueue.removeAll { it.notificationKey == item.notificationKey }
                pendingQueue.addLast(item)
            }
            emitStateLocked()
            if (isInitialized && activeItem == null) {
                playNextLocked()
            }
        }
    }

    /**
     * Skips the currently spoken notification and immediately advances to the next queued item.
     */
    fun skipCurrent() {
        synchronized(lock) {
            if (activeItem == null && pendingQueue.isEmpty()) return
            activeItem = null
            activeUtteranceId = null
            backend.stop()
            if (pendingQueue.isNotEmpty() && isInitialized) {
                playNextLocked()
            } else {
                abandonAudioFocus()
                emitStateLocked(statusOverride = "Notification TTS ready")
            }
        }
    }

    /**
     * Stops active speech immediately, clears pending utterances, and releases audio focus.
     */
    fun stop() {
        synchronized(lock) {
            pendingQueue.clear()
            activeItem = null
            activeUtteranceId = null
            backend.stop()
            abandonAudioFocus()
            emitStateLocked(statusOverride = if (isInitialized) "Speech stopped" else _state.value.statusMessage)
        }
    }

    /**
     * Releases all Android [TextToSpeech] and audio focus resources cleanly.
     */
    fun shutdown() {
        synchronized(lock) {
            isShutdown = true
            isInitialized = false
            pendingQueue.clear()
            activeItem = null
            activeUtteranceId = null
            backend.shutdown()
            abandonAudioFocus()
            emitStateLocked(statusOverride = "Notification TTS shut down")
        }
    }

    // --- NotificationTtsCallbacks ---

    override fun onEngineReady(
        success: Boolean,
        hasHindiVoice: Boolean,
        hasEnglishVoice: Boolean,
        activeVoiceName: String,
        statusCode: Int
    ) {
        synchronized(lock) {
            if (isShutdown) return
            isInitialized = success
            if (success) {
                val summary = when {
                    hasHindiVoice && hasEnglishVoice -> "Android TTS ready (English, Hindi & Hinglish)"
                    hasEnglishVoice -> "Android TTS ready (English & Hinglish)"
                    hasHindiVoice -> "Android TTS ready (Hindi)"
                    else -> "Android TTS ready (system default voice)"
                }
                emitStateLocked(statusOverride = summary, errorOverride = null)
                if (activeItem == null && pendingQueue.isNotEmpty()) {
                    playNextLocked()
                }
            } else {
                pendingQueue.clear()
                activeItem = null
                activeUtteranceId = null
                abandonAudioFocus()
                emitStateLocked(
                    statusOverride = "Android Text-to-Speech unavailable",
                    errorOverride = "TTS init failed (status $statusCode)"
                )
            }
        }
    }

    override fun onUtteranceStart(utteranceId: String) {
        synchronized(lock) {
            if (utteranceId != activeUtteranceId) return
            val current = activeItem
            emitStateLocked(
                isSpeakingOverride = true,
                statusOverride = current?.let { "Speaking ${it.appName} • ${it.sender}" } ?: "Speaking notification..."
            )
        }
    }

    override fun onUtteranceDone(utteranceId: String) {
        val completedKey: String?
        synchronized(lock) {
            if (utteranceId != activeUtteranceId) return
            completedKey = activeItem?.notificationKey
            totalSpokenCount += 1
            activeItem = null
            activeUtteranceId = null
            if (pendingQueue.isNotEmpty() && isInitialized) {
                playNextLocked()
            } else {
                abandonAudioFocus()
                emitStateLocked(isSpeakingOverride = false, statusOverride = "Android TTS ready")
            }
        }
        if (completedKey != null) {
            onNotificationSpoken(completedKey)
        }
    }

    override fun onUtteranceError(utteranceId: String, errorCode: Int) {
        synchronized(lock) {
            if (utteranceId != activeUtteranceId) return
            activeItem = null
            activeUtteranceId = null
            if (pendingQueue.isNotEmpty() && isInitialized) {
                playNextLocked()
            } else {
                abandonAudioFocus()
                emitStateLocked(
                    isSpeakingOverride = false,
                    statusOverride = "TTS playback error",
                    errorOverride = "Utterance failed (code $errorCode)"
                )
            }
        }
    }

    override fun onUtteranceStopped(utteranceId: String) {
        synchronized(lock) {
            if (utteranceId != activeUtteranceId) return
            activeItem = null
            activeUtteranceId = null
            if (pendingQueue.isEmpty()) {
                abandonAudioFocus()
                emitStateLocked(isSpeakingOverride = false)
            }
        }
    }

    // --- Internal Playback Helpers ---

    private fun ensureInitializedLocked() {
        if (isShutdown) {
            isShutdown = false
            isInitialized = false
            backend.initialize(this)
        }
    }

    private fun playNextLocked() {
        while (pendingQueue.isNotEmpty()) {
            val next = pendingQueue.removeFirst()
            val localeTag = resolveLocaleTag(next.preparedSpeechText, next.languageMode)
            val utteranceId = "notif_tts_${UUID.randomUUID()}"

            requestTransientAudioFocus()
            activeItem = next
            activeUtteranceId = utteranceId

            val started = backend.speak(
                text = next.preparedSpeechText,
                utteranceId = utteranceId,
                localeTag = localeTag,
                speechRate = speechRate,
                pitch = pitch,
                volume = volume,
                preferredVoiceName = preferredVoiceName
            )
            if (started) {
                emitStateLocked(
                    isSpeakingOverride = true,
                    localeOverride = localeTag,
                    statusOverride = "Speaking ${next.appName} • ${next.sender}",
                    errorOverride = null
                )
                return
            } else {
                activeItem = null
                activeUtteranceId = null
                emitStateLocked(
                    isSpeakingOverride = false,
                    errorOverride = "Failed to queue utterance for ${next.appName}"
                )
            }
        }
        abandonAudioFocus()
        emitStateLocked(isSpeakingOverride = false)
    }

    private fun requestTransientAudioFocus() {
        if (currentFocusRequest != null) return
        val manager = audioManager ?: return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    stop()
                }
            }
            .build()
        currentFocusRequest = request
        runCatching { manager.requestAudioFocus(request) }
    }

    private fun abandonAudioFocus() {
        val manager = audioManager ?: return
        val req = currentFocusRequest ?: return
        currentFocusRequest = null
        runCatching { manager.abandonAudioFocusRequest(req) }
    }

    private fun emitStateLocked(
        isSpeakingOverride: Boolean? = null,
        localeOverride: String? = null,
        statusOverride: String? = null,
        errorOverride: String? = _state.value.lastError
    ) {
        val prev = _state.value
        _state.value = prev.copy(
            isInitialized = isInitialized,
            isSpeaking = isSpeakingOverride ?: (activeItem != null),
            activeSpeech = activeItem,
            pendingQueueSize = pendingQueue.size,
            totalSpokenCount = totalSpokenCount,
            speechRate = speechRate,
            pitch = pitch,
            volume = volume,
            activeLocaleTag = localeOverride ?: prev.activeLocaleTag,
            statusMessage = statusOverride ?: prev.statusMessage,
            lastError = errorOverride
        )
    }

    companion object {
        /**
         * Resolves the best BCP-47 locale tag for Android [TextToSpeech] based on script and language mode.
         */
        fun resolveLocaleTag(text: String, languageMode: VoiceLanguageMode): String {
            val containsDevanagari = text.any { it in '\u0900'..'\u097F' }
            return when {
                containsDevanagari || languageMode == VoiceLanguageMode.HINDI -> "hi-IN"
                languageMode == VoiceLanguageMode.HINGLISH -> "en-IN"
                else -> "en-US"
            }
        }
    }
}
