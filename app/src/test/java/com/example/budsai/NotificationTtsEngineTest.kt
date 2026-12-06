package com.example.budsai

import android.app.Application
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import com.example.budsai.data.preferences.VoiceLanguageMode
import com.example.budsai.features.notifications.NotificationTtsBackend
import com.example.budsai.features.notifications.NotificationTtsCallbacks
import com.example.budsai.features.notifications.NotificationTtsEngine
import com.example.budsai.features.notifications.NotificationTtsPreparer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationTtsEngineTest {

    private data class SpokenCall(
        val text: String,
        val utteranceId: String,
        val localeTag: String,
        val speechRate: Float,
        val pitch: Float,
        val volume: Float
    )

    private class FakeTtsBackend : NotificationTtsBackend {
        var callbacks: NotificationTtsCallbacks? = null
        val spokenCalls = mutableListOf<SpokenCall>()
        var initCount = 0
        var stopCount = 0
        var shutdownCount = 0

        override fun initialize(callbacks: NotificationTtsCallbacks) {
            this.callbacks = callbacks
            initCount += 1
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
            spokenCalls += SpokenCall(text, utteranceId, localeTag, speechRate, pitch, volume)
            return true
        }

        override fun stop() {
            stopCount += 1
        }

        override fun shutdown() {
            shutdownCount += 1
        }

        fun completeInit(success: Boolean = true) {
            callbacks?.onEngineReady(
                success = success,
                hasHindiVoice = success,
                hasEnglishVoice = success,
                activeVoiceName = if (success) "en-in-default" else "",
                statusCode = if (success) TextToSpeech.SUCCESS else TextToSpeech.ERROR
            )
        }
    }

    @Test
    fun buffersColdStartNotificationUntilTextToSpeechInitializes() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val backend = FakeTtsBackend()
        val spokenKeys = mutableListOf<String>()
        val engine = NotificationTtsEngine(context, backend) { spokenKeys += it }

        val prepared = NotificationTtsPreparer.prepareForTts(
            notificationKey = "cold_1",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            sender = "Aarav",
            rawMessage = "Meeting starts in 5 minutes",
            preferredLanguage = VoiceLanguageMode.ENGLISH,
            timestamp = 1_000L
        )

        // Spoken before OnInitListener fires -> safely buffered
        engine.speak(prepared)
        assertTrue(backend.spokenCalls.isEmpty())
        assertEquals(1, engine.state.value.pendingQueueSize)
        assertFalse(engine.state.value.isSpeaking)

        // Android TextToSpeech completes initialization -> immediately drains queue
        backend.completeInit(success = true)
        assertTrue(engine.state.value.isInitialized)
        assertEquals(1, backend.spokenCalls.size)
        assertEquals("en-US", backend.spokenCalls.first().localeTag)
        assertTrue(engine.state.value.isSpeaking)

        backend.callbacks?.onUtteranceDone(backend.spokenCalls.first().utteranceId)
        assertFalse(engine.state.value.isSpeaking)
        assertEquals(listOf("cold_1"), spokenKeys)
        assertEquals(1, engine.state.value.totalSpokenCount)
    }

    @Test
    fun speakBatch_switchesLocalePerNotificationAndAdvancesSequentially() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val backend = FakeTtsBackend()
        val spokenKeys = mutableListOf<String>()
        val engine = NotificationTtsEngine(context, backend) { spokenKeys += it }
        backend.completeInit(success = true)
        engine.configure(speechRate = 1.25f, pitch = 1.1f, volume = 0.85f)

        val enItem = NotificationTtsPreparer.prepareForTts(
            notificationKey = "k_en",
            packageName = "com.slack",
            appName = "Slack",
            sender = "Alex",
            rawMessage = "Build is green",
            preferredLanguage = VoiceLanguageMode.ENGLISH,
            timestamp = 100L
        )
        val hiItem = NotificationTtsPreparer.prepareForTts(
            notificationKey = "k_hi",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            sender = "माँ",
            rawMessage = "खाना तैयार है",
            preferredLanguage = VoiceLanguageMode.ENGLISH,
            timestamp = 200L
        )
        val hinglishItem = NotificationTtsPreparer.prepareForTts(
            notificationKey = "k_hi_en",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            sender = "Rohan",
            rawMessage = "Ghar kab aa rahe ho bhai",
            preferredLanguage = VoiceLanguageMode.HINGLISH,
            timestamp = 300L
        )

        engine.speakBatch(listOf(enItem, hiItem, hinglishItem))

        // First utterance starts immediately with en-US locale; 2 remain queued
        assertEquals(1, backend.spokenCalls.size)
        assertEquals("en-US", backend.spokenCalls[0].localeTag)
        assertEquals(1.25f, backend.spokenCalls[0].speechRate, 0.001f)
        assertEquals(1.1f, backend.spokenCalls[0].pitch, 0.001f)
        assertEquals(0.85f, backend.spokenCalls[0].volume, 0.001f)
        assertEquals(2, engine.state.value.pendingQueueSize)

        // Complete utterance 1 -> starts Hindi utterance with hi-IN locale
        backend.callbacks?.onUtteranceDone(backend.spokenCalls[0].utteranceId)
        assertEquals(2, backend.spokenCalls.size)
        assertEquals("hi-IN", backend.spokenCalls[1].localeTag)
        assertEquals(1, engine.state.value.pendingQueueSize)

        // Complete utterance 2 -> starts Hinglish utterance with en-IN locale
        backend.callbacks?.onUtteranceDone(backend.spokenCalls[1].utteranceId)
        assertEquals(3, backend.spokenCalls.size)
        assertEquals("en-IN", backend.spokenCalls[2].localeTag)
        assertEquals(0, engine.state.value.pendingQueueSize)

        // Complete utterance 3 -> idle and all 3 marked spoken
        backend.callbacks?.onUtteranceDone(backend.spokenCalls[2].utteranceId)
        assertFalse(engine.state.value.isSpeaking)
        assertNull(engine.state.value.activeSpeech)
        assertEquals(listOf("k_en", "k_hi", "k_hi_en"), spokenKeys)
    }

    @Test
    fun skipAndStop_controlPlaybackAndShutdownReinitializesCleanly() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val backend = FakeTtsBackend()
        val engine = NotificationTtsEngine(context, backend) {}
        backend.completeInit(success = true)

        val item1 = NotificationTtsPreparer.prepareForTts(
            notificationKey = "s1",
            packageName = "pkg",
            appName = "Mail",
            sender = "Team",
            rawMessage = "First update",
            preferredLanguage = VoiceLanguageMode.ENGLISH,
            timestamp = 1L
        )
        val item2 = NotificationTtsPreparer.prepareForTts(
            notificationKey = "s2",
            packageName = "pkg",
            appName = "Mail",
            sender = "Boss",
            rawMessage = "Second update",
            preferredLanguage = VoiceLanguageMode.ENGLISH,
            timestamp = 2L
        )

        engine.speakBatch(listOf(item1, item2))
        assertEquals("s1", engine.state.value.activeSpeech?.notificationKey)

        // Skip immediately moves to item2
        engine.skipCurrent()
        assertEquals("s2", engine.state.value.activeSpeech?.notificationKey)
        assertEquals(2, backend.spokenCalls.size)

        // Stop halts playback and clears queue
        engine.stop()
        assertFalse(engine.state.value.isSpeaking)
        assertNull(engine.state.value.activeSpeech)
        assertEquals(0, engine.state.value.pendingQueueSize)

        // Shutdown and re-use triggers clean re-initialization
        engine.shutdown()
        assertEquals(1, backend.shutdownCount)
        assertFalse(engine.state.value.isInitialized)

        engine.speak(item1)
        assertEquals(2, backend.initCount)
        backend.completeInit(success = true)
        assertEquals(3, backend.spokenCalls.size)
    }
}
