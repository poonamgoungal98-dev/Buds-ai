package com.example.budsai.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.budsai.core.audio.MicAudioSourceOption
import com.example.budsai.core.audio.SoftVoicePreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.budsAiDataStore: DataStore<Preferences> by preferencesDataStore(name = "buds_ai_prefs")

enum class AppThemeMode {
    AMOLED_DARK,
    LIGHT,
    SYSTEM
}

enum class VoiceLanguageMode(val localeTag: String, val displayName: String, val nativeLabel: String) {
    HINGLISH("en-IN", "Hinglish", "Hindi + English"),
    HINDI("hi-IN", "Hindi", "हिन्दी"),
    ENGLISH("en-US", "English", "English (US)")
}

enum class MicrophoneSourcePreference(val label: String) {
    AUTO_EARBUDS("Auto (Earbuds First)"),
    EARBUDS_ONLY("Earbuds Mic"),
    PHONE_ONLY("Phone Mic")
}

enum class PreferredVideoPlayer(val label: String) {
    AUTO_NEWPIPE_FIRST("Auto (NewPipe)"),
    NEWPIPE("NewPipe"),
    YOUTUBE("YouTube"),
    SYSTEM_CHOOSER("System Chooser")
}

enum class ActivationMode(val label: String, val badgeText: String, val description: String) {
    ON_DEMAND_ZERO_MIC(
        label = "On-Demand (0% Mic)",
        badgeText = "DAEMON READY • MIC OFF 0%",
        description = "Mic stays 100% OFF when idle. Trigger via Earbuds button, Volume key, Quick Tile, or optional Shake/Wave."
    ),
    DIRECT_HANDS_FREE(
        label = "Direct Hands-Free",
        badgeText = "DIRECT HANDS-FREE • SMART VAD",
        description = "Speak commands directly without any wake word. Duty-cycled soft-voice VAD + strict false-trigger shield + pocket guard."
    ),
    WAKE_WORD_OPTIONAL(
        label = "Wake Word (Optional)",
        badgeText = "WAKE WORD ARMED",
        description = "Optional classic 'Hey Gamma' wake-word mode (OFF by default)."
    )
}

data class FeatureToggles(
    val voiceRecognition: Boolean = true,
    val bluetoothEngine: Boolean = true,
    val notificationReader: Boolean = true,
    val messageReply: Boolean = true,
    val voiceKeyboard: Boolean = true,
    val musicControl: Boolean = true,
    val videoControl: Boolean = true,
    val googleSearch: Boolean = true,
    val pdfReader: Boolean = true,
    val offlineModeOnly: Boolean = false,
    val privacyMode: Boolean = false
)

data class WakeWordSettings(
    val enabled: Boolean = false,
    val wakePhrase: String = "Hey Gamma",
    val allowBareGamma: Boolean = false,
    val sensitivity: Float = 0.65f,
    val vadSampleRateHz: Int = 8_000,
    val voiceConfirmationEnabled: Boolean = true,
    val soundChimeEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
    val showListeningIndicator: Boolean = true,
    val batterySavingMode: Boolean = true,
    val micSourcePreference: MicrophoneSourcePreference = MicrophoneSourcePreference.AUTO_EARBUDS,
    val autoEnableOnBluetoothConnect: Boolean = false,
    val allowNetworkSpeechFallback: Boolean = false,
    val saveVoiceHistory: Boolean = false,
    val autoStartOnBootEnabled: Boolean = false,
    val shizukuAppCloseEnabled: Boolean = false,
    val shizukuDirectCallEnabled: Boolean = false,
    val softVoiceBoostEnabled: Boolean = true,
    val softVoiceGain: Float = 2.0f,
    val softVoicePreset: SoftVoicePreset = SoftVoicePreset.SENSITIVE,
    val micAudioSource: MicAudioSourceOption = MicAudioSourceOption.VOICE_RECOGNITION
)

data class UserSettings(
    val themeMode: AppThemeMode = AppThemeMode.AMOLED_DARK,
    val voiceLanguage: VoiceLanguageMode = VoiceLanguageMode.HINGLISH,
    val ttsVoiceName: String = "",
    val speechSpeed: Float = 1.08f,
    val assistantVolume: Float = 0.9f,
    val requireConfirmationForActions: Boolean = true,
    val quickExecuteSafeControls: Boolean = false,
    val preferBluetoothMic: Boolean = true,
    val autoReadIncomingNotifications: Boolean = false,
    val lowPowerMinimalMotion: Boolean = false,
    val onboardingSeen: Boolean = false,
    val selectedPdfFolderUri: String = "",
    val studyFolderUris: Set<String> = emptySet(),
    val alwaysAskBeforeOpening: Boolean = true,
    val preferredVideoPlayer: PreferredVideoPlayer = PreferredVideoPlayer.AUTO_NEWPIPE_FIRST,
    val openPdfInBuiltInReader: Boolean = true,
    val keepNewPipeAlive: Boolean = false,
    val shizukuFullPdfStorage: Boolean = false,
    val shizukuAutoAllowNotificationListener: Boolean = true,
    val wakeScreenForOfficialYouTube: Boolean = false,
    val allowedNotificationPackages: Set<String> = DEFAULT_NOTIFICATION_PACKAGES,
    val features: FeatureToggles = FeatureToggles(),
    val wakeWord: WakeWordSettings = WakeWordSettings(),
    // Omni-Agent Headless Daemon & Zero-Wake-Word settings
    val activationMode: ActivationMode = ActivationMode.ON_DEMAND_ZERO_MIC,
    val headlessDaemonArmed: Boolean = true,
    val excludeFromRecents: Boolean = false,
    val volumeKeyTriggerEnabled: Boolean = true,
    val shakeTriggerEnabled: Boolean = false,
    val proximityWaveTriggerEnabled: Boolean = false,
    val pocketGuardEnabled: Boolean = true,
    val lowBatteryGuardEnabled: Boolean = true,
    val followUpWindowSeconds: Int = 6,
    val floatingHudEnabled: Boolean = true,
    val hybridAiBrainEnabled: Boolean = false,
    val hybridAiUserApiKey: String = "",
    // 3-Stage Command Intelligence & Verification Pipeline settings
    val smartVerifyEnabled: Boolean = true,
    val skipVerifyForInstantMedia: Boolean = false
) {
    companion object {
        val DEFAULT_NOTIFICATION_PACKAGES = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "org.telegram.messenger",
            "com.instagram.android",
            "com.facebook.orca"
        )
    }
}

class BudsAiPreferences(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val VOICE_LANGUAGE = stringPreferencesKey("voice_language")
        val TTS_VOICE_NAME = stringPreferencesKey("tts_voice_name")
        val SPEECH_SPEED = floatPreferencesKey("speech_speed")
        val ASSISTANT_VOLUME = floatPreferencesKey("assistant_volume")
        val REQUIRE_CONFIRMATION = booleanPreferencesKey("require_confirmation")
        val PREFER_BT_MIC = booleanPreferencesKey("prefer_bt_mic")
        val AUTO_READ_NOTIFICATIONS = booleanPreferencesKey("auto_read_notifications")
        val LOW_POWER_MOTION = booleanPreferencesKey("low_power_motion")
        val ONBOARDING_SEEN = booleanPreferencesKey("onboarding_seen")
        val PDF_FOLDER_URI = stringPreferencesKey("pdf_folder_uri")
        val STUDY_FOLDER_URIS = stringSetPreferencesKey("study_folder_uris")
        val ALWAYS_ASK_BEFORE_OPENING = booleanPreferencesKey("always_ask_before_opening")
        val PREFERRED_VIDEO_PLAYER = stringPreferencesKey("preferred_video_player")
        val OPEN_PDF_BUILT_IN = booleanPreferencesKey("open_pdf_built_in")
        val KEEP_NEWPIPE_ALIVE = booleanPreferencesKey("keep_newpipe_alive")
        val SHIZUKU_FULL_PDF_STORAGE = booleanPreferencesKey("shizuku_full_pdf_storage")
        val SHIZUKU_AUTO_NOTIF_LISTENER = booleanPreferencesKey("shizuku_auto_notif_listener")
        val WAKE_SCREEN_OFFICIAL_YOUTUBE = booleanPreferencesKey("wake_screen_official_youtube")
        val ALLOWED_NOTIF_PACKAGES = stringSetPreferencesKey("allowed_notif_packages")

        val FEAT_VOICE = booleanPreferencesKey("feat_voice")
        val FEAT_BT = booleanPreferencesKey("feat_bt")
        val FEAT_NOTIF = booleanPreferencesKey("feat_notif")
        val FEAT_REPLY = booleanPreferencesKey("feat_reply")
        val FEAT_KEYBOARD = booleanPreferencesKey("feat_keyboard")
        val FEAT_MUSIC = booleanPreferencesKey("feat_music")
        val FEAT_VIDEO = booleanPreferencesKey("feat_video")
        val FEAT_SEARCH = booleanPreferencesKey("feat_search")
        val FEAT_PDF = booleanPreferencesKey("feat_pdf")
        val FEAT_OFFLINE = booleanPreferencesKey("feat_offline")
        val FEAT_PRIVACY = booleanPreferencesKey("feat_privacy")

        val WAKE_ENABLED = booleanPreferencesKey("wake_enabled")
        val WAKE_PHRASE = stringPreferencesKey("wake_phrase")
        val WAKE_ALLOW_BARE_GAMMA = booleanPreferencesKey("wake_allow_bare_gamma")
        val WAKE_SENSITIVITY = floatPreferencesKey("wake_sensitivity")
        val WAKE_VAD_SAMPLE_RATE = intPreferencesKey("wake_vad_sample_rate")
        val WAKE_VOICE_CONFIRM = booleanPreferencesKey("wake_voice_confirm")
        val WAKE_SOUND_CHIME = booleanPreferencesKey("wake_sound_chime")
        val WAKE_VIBRATION = booleanPreferencesKey("wake_vibration")
        val WAKE_INDICATOR = booleanPreferencesKey("wake_indicator")
        val WAKE_BATTERY_SAVER = booleanPreferencesKey("wake_battery_saver")
        val WAKE_MIC_SOURCE = stringPreferencesKey("wake_mic_source")
        val WAKE_AUTO_ENABLE_BT = booleanPreferencesKey("wake_auto_enable_bt")
        val WAKE_ALLOW_NETWORK = booleanPreferencesKey("wake_allow_network")
        val WAKE_SAVE_HISTORY = booleanPreferencesKey("wake_save_history")
        val WAKE_AUTO_START_BOOT = booleanPreferencesKey("wake_auto_start_boot")
        val WAKE_SHIZUKU_APP_CLOSE = booleanPreferencesKey("wake_shizuku_app_close")
        val WAKE_SHIZUKU_DIRECT_CALL = booleanPreferencesKey("wake_shizuku_direct_call")
        val WAKE_SOFT_VOICE_BOOST = booleanPreferencesKey("wake_soft_voice_boost")
        val WAKE_SOFT_VOICE_GAIN = floatPreferencesKey("wake_soft_voice_gain")
        val WAKE_SOFT_VOICE_PRESET = stringPreferencesKey("wake_soft_voice_preset")
        val WAKE_MIC_AUDIO_SOURCE = stringPreferencesKey("wake_mic_audio_source")
        val QUICK_EXECUTE_SAFE_CONTROLS = booleanPreferencesKey("quick_execute_safe_controls")

        val ACTIVATION_MODE = stringPreferencesKey("omni_activation_mode")
        val HEADLESS_DAEMON_ARMED = booleanPreferencesKey("omni_headless_daemon_armed")
        val EXCLUDE_FROM_RECENTS = booleanPreferencesKey("omni_exclude_from_recents")
        val VOLUME_KEY_TRIGGER = booleanPreferencesKey("omni_volume_key_trigger")
        val SHAKE_TRIGGER = booleanPreferencesKey("omni_shake_trigger")
        val PROXIMITY_WAVE_TRIGGER = booleanPreferencesKey("omni_proximity_wave_trigger")
        val POCKET_GUARD = booleanPreferencesKey("omni_pocket_guard")
        val LOW_BATTERY_GUARD = booleanPreferencesKey("omni_low_battery_guard")
        val FOLLOW_UP_WINDOW_SEC = intPreferencesKey("omni_follow_up_window_sec")
        val FLOATING_HUD_ENABLED = booleanPreferencesKey("omni_floating_hud_enabled")
        val HYBRID_AI_BRAIN_ENABLED = booleanPreferencesKey("omni_hybrid_ai_brain_enabled")
        val HYBRID_AI_USER_API_KEY = stringPreferencesKey("omni_hybrid_ai_user_api_key")
        val SMART_VERIFY_ENABLED = booleanPreferencesKey("omni_smart_verify_enabled")
        val SKIP_VERIFY_INSTANT_MEDIA = booleanPreferencesKey("omni_skip_verify_instant_media")
    }

    val settingsFlow: Flow<UserSettings> = context.budsAiDataStore.data.map { prefs ->
        val rawRate = prefs[Keys.WAKE_VAD_SAMPLE_RATE] ?: 8_000
        val safeRate = if (rawRate == 16_000) 16_000 else 8_000
        UserSettings(
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { AppThemeMode.valueOf(it) }.getOrNull() }
                ?: AppThemeMode.AMOLED_DARK,
            voiceLanguage = prefs[Keys.VOICE_LANGUAGE]?.let { runCatching { VoiceLanguageMode.valueOf(it) }.getOrNull() }
                ?: VoiceLanguageMode.HINGLISH,
            ttsVoiceName = prefs[Keys.TTS_VOICE_NAME] ?: "",
            speechSpeed = (prefs[Keys.SPEECH_SPEED] ?: 1.08f).coerceIn(0.6f, 2.0f),
            assistantVolume = (prefs[Keys.ASSISTANT_VOLUME] ?: 0.9f).coerceIn(0.1f, 1.0f),
            requireConfirmationForActions = prefs[Keys.REQUIRE_CONFIRMATION] ?: true,
            quickExecuteSafeControls = prefs[Keys.QUICK_EXECUTE_SAFE_CONTROLS] ?: false,
            preferBluetoothMic = prefs[Keys.PREFER_BT_MIC] ?: true,
            autoReadIncomingNotifications = prefs[Keys.AUTO_READ_NOTIFICATIONS] ?: false,
            lowPowerMinimalMotion = prefs[Keys.LOW_POWER_MOTION] ?: false,
            onboardingSeen = prefs[Keys.ONBOARDING_SEEN] ?: false,
            selectedPdfFolderUri = prefs[Keys.PDF_FOLDER_URI] ?: "",
            studyFolderUris = prefs[Keys.STUDY_FOLDER_URIS] ?: emptySet(),
            alwaysAskBeforeOpening = prefs[Keys.ALWAYS_ASK_BEFORE_OPENING] ?: true,
            preferredVideoPlayer = prefs[Keys.PREFERRED_VIDEO_PLAYER]?.let {
                runCatching { PreferredVideoPlayer.valueOf(it) }.getOrNull()
            } ?: PreferredVideoPlayer.AUTO_NEWPIPE_FIRST,
            openPdfInBuiltInReader = prefs[Keys.OPEN_PDF_BUILT_IN] ?: true,
            keepNewPipeAlive = prefs[Keys.KEEP_NEWPIPE_ALIVE] ?: false,
            shizukuFullPdfStorage = prefs[Keys.SHIZUKU_FULL_PDF_STORAGE] ?: false,
            shizukuAutoAllowNotificationListener = prefs[Keys.SHIZUKU_AUTO_NOTIF_LISTENER] ?: true,
            wakeScreenForOfficialYouTube = prefs[Keys.WAKE_SCREEN_OFFICIAL_YOUTUBE] ?: false,
            allowedNotificationPackages = prefs[Keys.ALLOWED_NOTIF_PACKAGES]
                ?: UserSettings.DEFAULT_NOTIFICATION_PACKAGES,
            features = FeatureToggles(
                voiceRecognition = prefs[Keys.FEAT_VOICE] ?: true,
                bluetoothEngine = prefs[Keys.FEAT_BT] ?: true,
                notificationReader = prefs[Keys.FEAT_NOTIF] ?: true,
                messageReply = prefs[Keys.FEAT_REPLY] ?: true,
                voiceKeyboard = prefs[Keys.FEAT_KEYBOARD] ?: true,
                musicControl = prefs[Keys.FEAT_MUSIC] ?: true,
                videoControl = prefs[Keys.FEAT_VIDEO] ?: true,
                googleSearch = prefs[Keys.FEAT_SEARCH] ?: true,
                pdfReader = prefs[Keys.FEAT_PDF] ?: true,
                offlineModeOnly = prefs[Keys.FEAT_OFFLINE] ?: false,
                privacyMode = prefs[Keys.FEAT_PRIVACY] ?: false
            ),
            wakeWord = WakeWordSettings(
                enabled = prefs[Keys.WAKE_ENABLED] ?: false,
                wakePhrase = (prefs[Keys.WAKE_PHRASE] ?: "Hey Gamma").ifBlank { "Hey Gamma" },
                allowBareGamma = prefs[Keys.WAKE_ALLOW_BARE_GAMMA] ?: false,
                sensitivity = (prefs[Keys.WAKE_SENSITIVITY] ?: 0.65f).coerceIn(0.3f, 0.95f),
                vadSampleRateHz = safeRate,
                voiceConfirmationEnabled = prefs[Keys.WAKE_VOICE_CONFIRM] ?: true,
                soundChimeEnabled = prefs[Keys.WAKE_SOUND_CHIME] ?: true,
                vibrationEnabled = prefs[Keys.WAKE_VIBRATION] ?: true,
                showListeningIndicator = prefs[Keys.WAKE_INDICATOR] ?: true,
                batterySavingMode = prefs[Keys.WAKE_BATTERY_SAVER] ?: true,
                micSourcePreference = prefs[Keys.WAKE_MIC_SOURCE]?.let {
                    runCatching { MicrophoneSourcePreference.valueOf(it) }.getOrNull()
                } ?: MicrophoneSourcePreference.AUTO_EARBUDS,
                autoEnableOnBluetoothConnect = prefs[Keys.WAKE_AUTO_ENABLE_BT] ?: false,
                allowNetworkSpeechFallback = prefs[Keys.WAKE_ALLOW_NETWORK] ?: false,
                saveVoiceHistory = prefs[Keys.WAKE_SAVE_HISTORY] ?: false,
                autoStartOnBootEnabled = prefs[Keys.WAKE_AUTO_START_BOOT] ?: false,
                shizukuAppCloseEnabled = prefs[Keys.WAKE_SHIZUKU_APP_CLOSE] ?: false,
                shizukuDirectCallEnabled = prefs[Keys.WAKE_SHIZUKU_DIRECT_CALL] ?: false,
                softVoiceBoostEnabled = prefs[Keys.WAKE_SOFT_VOICE_BOOST] ?: true,
                softVoiceGain = (prefs[Keys.WAKE_SOFT_VOICE_GAIN] ?: 2.0f).coerceIn(1.0f, 3.5f),
                softVoicePreset = prefs[Keys.WAKE_SOFT_VOICE_PRESET]?.let {
                    runCatching { SoftVoicePreset.valueOf(it) }.getOrNull()
                } ?: SoftVoicePreset.SENSITIVE,
                micAudioSource = prefs[Keys.WAKE_MIC_AUDIO_SOURCE]?.let {
                    runCatching { MicAudioSourceOption.valueOf(it) }.getOrNull()
                } ?: MicAudioSourceOption.VOICE_RECOGNITION
            ),
            activationMode = prefs[Keys.ACTIVATION_MODE]?.let {
                runCatching { ActivationMode.valueOf(it) }.getOrNull()
            } ?: ActivationMode.ON_DEMAND_ZERO_MIC,
            headlessDaemonArmed = prefs[Keys.HEADLESS_DAEMON_ARMED] ?: true,
            excludeFromRecents = prefs[Keys.EXCLUDE_FROM_RECENTS] ?: false,
            volumeKeyTriggerEnabled = prefs[Keys.VOLUME_KEY_TRIGGER] ?: true,
            shakeTriggerEnabled = prefs[Keys.SHAKE_TRIGGER] ?: false,
            proximityWaveTriggerEnabled = prefs[Keys.PROXIMITY_WAVE_TRIGGER] ?: false,
            pocketGuardEnabled = prefs[Keys.POCKET_GUARD] ?: true,
            lowBatteryGuardEnabled = prefs[Keys.LOW_BATTERY_GUARD] ?: true,
            followUpWindowSeconds = (prefs[Keys.FOLLOW_UP_WINDOW_SEC] ?: 6).coerceIn(4, 8),
            floatingHudEnabled = prefs[Keys.FLOATING_HUD_ENABLED] ?: true,
            hybridAiBrainEnabled = prefs[Keys.HYBRID_AI_BRAIN_ENABLED] ?: false,
            hybridAiUserApiKey = prefs[Keys.HYBRID_AI_USER_API_KEY] ?: "",
            smartVerifyEnabled = prefs[Keys.SMART_VERIFY_ENABLED] ?: true,
            skipVerifyForInstantMedia = prefs[Keys.SKIP_VERIFY_INSTANT_MEDIA] ?: false
        )
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.budsAiDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setVoiceLanguage(mode: VoiceLanguageMode) {
        context.budsAiDataStore.edit { it[Keys.VOICE_LANGUAGE] = mode.name }
    }

    suspend fun setTtsVoiceName(name: String) {
        context.budsAiDataStore.edit { it[Keys.TTS_VOICE_NAME] = name }
    }

    suspend fun setSpeechSpeed(speed: Float) {
        context.budsAiDataStore.edit { it[Keys.SPEECH_SPEED] = speed.coerceIn(0.6f, 2.0f) }
    }

    suspend fun setAssistantVolume(volume: Float) {
        context.budsAiDataStore.edit { it[Keys.ASSISTANT_VOLUME] = volume.coerceIn(0.1f, 1.0f) }
    }

    suspend fun setRequireConfirmation(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.REQUIRE_CONFIRMATION] = enabled }
    }

    suspend fun setPreferBluetoothMic(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.PREFER_BT_MIC] = enabled }
    }

    suspend fun setAutoReadNotifications(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.AUTO_READ_NOTIFICATIONS] = enabled }
    }

    suspend fun setLowPowerMinimalMotion(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.LOW_POWER_MOTION] = enabled }
    }

    suspend fun setOnboardingSeen(seen: Boolean) {
        context.budsAiDataStore.edit { it[Keys.ONBOARDING_SEEN] = seen }
    }

    suspend fun setSelectedPdfFolderUri(uri: String) {
        context.budsAiDataStore.edit { it[Keys.PDF_FOLDER_URI] = uri }
    }

    suspend fun toggleAllowedNotificationPackage(packageName: String) {
        context.budsAiDataStore.edit { prefs ->
            val current = prefs[Keys.ALLOWED_NOTIF_PACKAGES] ?: UserSettings.DEFAULT_NOTIFICATION_PACKAGES
            prefs[Keys.ALLOWED_NOTIF_PACKAGES] = if (packageName in current) {
                current - packageName
            } else {
                current + packageName
            }
        }
    }

    suspend fun updateFeatureToggle(key: String, enabled: Boolean) {
        context.budsAiDataStore.edit { prefs ->
            when (key) {
                "voice" -> prefs[Keys.FEAT_VOICE] = enabled
                "bluetooth" -> prefs[Keys.FEAT_BT] = enabled
                "notifications" -> prefs[Keys.FEAT_NOTIF] = enabled
                "reply" -> prefs[Keys.FEAT_REPLY] = enabled
                "keyboard" -> prefs[Keys.FEAT_KEYBOARD] = enabled
                "music" -> prefs[Keys.FEAT_MUSIC] = enabled
                "video" -> prefs[Keys.FEAT_VIDEO] = enabled
                "search" -> prefs[Keys.FEAT_SEARCH] = enabled
                "pdf" -> prefs[Keys.FEAT_PDF] = enabled
                "offline" -> prefs[Keys.FEAT_OFFLINE] = enabled
                "privacy" -> prefs[Keys.FEAT_PRIVACY] = enabled
            }
        }
    }

    suspend fun setWakeWordEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_ENABLED] = enabled }
    }

    suspend fun setWakePhrase(phrase: String) {
        val clean = phrase.trim().ifBlank { "Hey Gamma" }.take(32)
        context.budsAiDataStore.edit { it[Keys.WAKE_PHRASE] = clean }
    }

    suspend fun setAllowBareGamma(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_ALLOW_BARE_GAMMA] = enabled }
    }

    suspend fun setWakeWordSensitivity(sensitivity: Float) {
        context.budsAiDataStore.edit { it[Keys.WAKE_SENSITIVITY] = sensitivity.coerceIn(0.3f, 0.95f) }
    }

    suspend fun setVadSampleRateHz(sampleRateHz: Int) {
        val normalized = if (sampleRateHz == 16_000) 16_000 else 8_000
        context.budsAiDataStore.edit { it[Keys.WAKE_VAD_SAMPLE_RATE] = normalized }
    }

    suspend fun setWakeVoiceConfirmation(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_VOICE_CONFIRM] = enabled }
    }

    suspend fun setWakeSoundChime(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_SOUND_CHIME] = enabled }
    }

    suspend fun setWakeVibrationEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_VIBRATION] = enabled }
    }

    suspend fun setWakeListeningIndicator(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_INDICATOR] = enabled }
    }

    suspend fun setWakeBatterySaving(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_BATTERY_SAVER] = enabled }
    }

    suspend fun setMicSourcePreference(source: MicrophoneSourcePreference) {
        context.budsAiDataStore.edit {
            it[Keys.WAKE_MIC_SOURCE] = source.name
            it[Keys.PREFER_BT_MIC] = source != MicrophoneSourcePreference.PHONE_ONLY
        }
    }

    suspend fun setAutoEnableOnBluetoothConnect(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_AUTO_ENABLE_BT] = enabled }
    }

    suspend fun setAllowNetworkSpeechFallback(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_ALLOW_NETWORK] = enabled }
    }

    suspend fun setSaveVoiceHistory(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_SAVE_HISTORY] = enabled }
    }

    suspend fun setAutoStartOnBootEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_AUTO_START_BOOT] = enabled }
    }

    suspend fun setShizukuAppCloseEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_SHIZUKU_APP_CLOSE] = enabled }
    }

    suspend fun setShizukuDirectCallEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_SHIZUKU_DIRECT_CALL] = enabled }
    }

    suspend fun setAlwaysAskBeforeOpening(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.ALWAYS_ASK_BEFORE_OPENING] = enabled }
    }

    suspend fun setPreferredVideoPlayer(player: PreferredVideoPlayer) {
        context.budsAiDataStore.edit { it[Keys.PREFERRED_VIDEO_PLAYER] = player.name }
    }

    suspend fun setOpenPdfInBuiltInReader(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.OPEN_PDF_BUILT_IN] = enabled }
    }

    suspend fun setKeepNewPipeAlive(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.KEEP_NEWPIPE_ALIVE] = enabled }
    }

    suspend fun setShizukuFullPdfStorage(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.SHIZUKU_FULL_PDF_STORAGE] = enabled }
    }

    suspend fun setShizukuAutoAllowNotificationListener(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.SHIZUKU_AUTO_NOTIF_LISTENER] = enabled }
    }

    suspend fun setWakeScreenForOfficialYouTube(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_SCREEN_OFFICIAL_YOUTUBE] = enabled }
    }

    suspend fun addStudyFolderUri(uri: String) {
        if (uri.isBlank()) return
        context.budsAiDataStore.edit { prefs ->
            val current = prefs[Keys.STUDY_FOLDER_URIS] ?: emptySet()
            prefs[Keys.STUDY_FOLDER_URIS] = current + uri
        }
    }

    suspend fun removeStudyFolderUri(uri: String) {
        context.budsAiDataStore.edit { prefs ->
            val current = prefs[Keys.STUDY_FOLDER_URIS] ?: emptySet()
            prefs[Keys.STUDY_FOLDER_URIS] = current - uri
        }
    }

    suspend fun setSoftVoiceBoostEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.WAKE_SOFT_VOICE_BOOST] = enabled }
    }

    suspend fun setSoftVoiceGain(gain: Float) {
        context.budsAiDataStore.edit { it[Keys.WAKE_SOFT_VOICE_GAIN] = gain.coerceIn(1.0f, 3.5f) }
    }

    suspend fun setSoftVoicePreset(preset: SoftVoicePreset) {
        context.budsAiDataStore.edit {
            it[Keys.WAKE_SOFT_VOICE_PRESET] = preset.name
            it[Keys.WAKE_SOFT_VOICE_GAIN] = preset.defaultGain
        }
    }

    suspend fun setMicAudioSource(option: MicAudioSourceOption) {
        context.budsAiDataStore.edit { it[Keys.WAKE_MIC_AUDIO_SOURCE] = option.name }
    }

    suspend fun setQuickExecuteSafeControls(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.QUICK_EXECUTE_SAFE_CONTROLS] = enabled }
    }

    suspend fun setActivationMode(mode: ActivationMode) {
        context.budsAiDataStore.edit {
            it[Keys.ACTIVATION_MODE] = mode.name
            it[Keys.WAKE_ENABLED] = (mode == ActivationMode.WAKE_WORD_OPTIONAL)
        }
    }

    suspend fun setHeadlessDaemonArmed(armed: Boolean) {
        context.budsAiDataStore.edit { it[Keys.HEADLESS_DAEMON_ARMED] = armed }
    }

    suspend fun setExcludeFromRecents(exclude: Boolean) {
        context.budsAiDataStore.edit { it[Keys.EXCLUDE_FROM_RECENTS] = exclude }
    }

    suspend fun setVolumeKeyTriggerEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.VOLUME_KEY_TRIGGER] = enabled }
    }

    suspend fun setShakeTriggerEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.SHAKE_TRIGGER] = enabled }
    }

    suspend fun setProximityWaveTriggerEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.PROXIMITY_WAVE_TRIGGER] = enabled }
    }

    suspend fun setPocketGuardEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.POCKET_GUARD] = enabled }
    }

    suspend fun setLowBatteryGuardEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.LOW_BATTERY_GUARD] = enabled }
    }

    suspend fun setFollowUpWindowSeconds(seconds: Int) {
        context.budsAiDataStore.edit { it[Keys.FOLLOW_UP_WINDOW_SEC] = seconds.coerceIn(4, 8) }
    }

    suspend fun setFloatingHudEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.FLOATING_HUD_ENABLED] = enabled }
    }

    suspend fun setHybridAiBrainEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.HYBRID_AI_BRAIN_ENABLED] = enabled }
    }

    suspend fun setHybridAiUserApiKey(apiKey: String) {
        context.budsAiDataStore.edit { it[Keys.HYBRID_AI_USER_API_KEY] = apiKey.trim() }
    }

    suspend fun setSmartVerifyEnabled(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.SMART_VERIFY_ENABLED] = enabled }
    }

    suspend fun setSkipVerifyForInstantMedia(enabled: Boolean) {
        context.budsAiDataStore.edit { it[Keys.SKIP_VERIFY_INSTANT_MEDIA] = enabled }
    }
}
