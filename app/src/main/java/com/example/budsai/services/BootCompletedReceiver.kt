package com.example.budsai.services

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.R
import com.example.budsai.core.permissions.PermissionManager
import com.example.budsai.core.system.ShizukuSystemBridge
import com.example.budsai.data.preferences.ActivationMode
import com.example.budsai.data.preferences.BudsAiPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

enum class BootRecoveryAction {
    DO_NOTHING,
    START_WAKE_SERVICE_DIRECTLY,
    POST_ONE_TAP_RESUME_NOTIFICATION
}

/**
 * Pure, testable Android 12-16 boot recovery policy.
 *
 * On Android 14+ (API 34+), `BOOT_COMPLETED` receivers are blocked from starting
 * `foregroundServiceType="microphone"` directly unless the app holds an OS exemption
 * such as active Default Digital Assistant (`VoiceInteractionService`). Falling back to
 * a silent one-tap resume notification guarantees zero crashes (`ForegroundServiceStartNotAllowedException`).
 */
object BootRecoveryPolicy {
    fun decide(
        sdkInt: Int,
        autoStartOnBootEnabled: Boolean,
        wakeWordEnabled: Boolean,
        recordAudioGranted: Boolean,
        isDefaultAssistantActive: Boolean,
        isShizukuAuthorized: Boolean
    ): BootRecoveryAction {
        if (!autoStartOnBootEnabled || !wakeWordEnabled || !recordAudioGranted) {
            return BootRecoveryAction.DO_NOTHING
        }
        if (sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return BootRecoveryAction.START_WAKE_SERVICE_DIRECTLY
        }
        return if (isDefaultAssistantActive || isShizukuAuthorized) {
            BootRecoveryAction.START_WAKE_SERVICE_DIRECTLY
        } else {
            BootRecoveryAction.POST_ONE_TAP_RESUME_NOTIFICATION
        }
    }
}

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != ACTION_REARM_HEADLESS_DAEMON
        ) {
            return
        }

        // During Direct Boot (before first unlock), credential-encrypted DataStore is unavailable;
        // wait safely for ACTION_BOOT_COMPLETED after user unlocks.
        val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        if (userManager != null && !userManager.isUserUnlocked) {
            return
        }

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = BudsAiPreferences(appContext)
                val settings = prefs.settingsFlow.first()

                // Mode 1 (Zero-Idle-Mic On-Demand): hardware triggers (Earbuds / Volume Key / Accessibility)
                // are ready immediately after boot with 0% mic usage and zero Activity launch!
                if (settings.activationMode == ActivationMode.ON_DEMAND_ZERO_MIC) {
                    return@launch
                }

                val hasMic = ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                val permManager = PermissionManager(appContext)
                val isDefaultAssistant = permManager.isDefaultAssistantRoleHeld() ||
                    BudsAiVoiceInteractionService.isAssistantServiceReady.value
                val shizukuAuthorized = runCatching {
                    ShizukuSystemBridge(appContext).refreshStatus().isAuthorized
                }.getOrDefault(false)

                val wantsContinuousMic = settings.activationMode == ActivationMode.DIRECT_HANDS_FREE ||
                    settings.wakeWord.enabled

                when (
                    BootRecoveryPolicy.decide(
                        sdkInt = Build.VERSION.SDK_INT,
                        autoStartOnBootEnabled = settings.wakeWord.autoStartOnBootEnabled || settings.headlessDaemonArmed,
                        wakeWordEnabled = wantsContinuousMic,
                        recordAudioGranted = hasMic,
                        isDefaultAssistantActive = isDefaultAssistant,
                        isShizukuAuthorized = shizukuAuthorized
                    )
                ) {
                    BootRecoveryAction.DO_NOTHING -> Unit
                    BootRecoveryAction.START_WAKE_SERVICE_DIRECTLY -> {
                        val started = runCatching {
                            BudsAiVoiceService.startWakeWordMode(
                                context = appContext,
                                wakePhrase = settings.wakeWord.wakePhrase
                            )
                        }.getOrDefault(false)
                        if (!started) {
                            postOneTapResumeNotification(appContext)
                        }
                    }
                    BootRecoveryAction.POST_ONE_TAP_RESUME_NOTIFICATION -> {
                        postOneTapResumeNotification(appContext)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    /**
     * Posts a silent 1-tap **"Resume Background Listening"** notification routed to
     * [HeadlessTriggerReceiver] so tapping it resumes headlessly WITHOUT opening `MainActivity`.
     */
    fun postOneTapResumeNotification(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }

        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val channel = NotificationChannel(
            BOOT_CHANNEL_ID,
            context.getString(R.string.boot_resume_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.boot_resume_channel_desc)
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)

        val resumeBroadcast = Intent(context, HeadlessTriggerReceiver::class.java).apply {
            action = HeadlessTriggerReceiver.ACTION_RESUME_HEADLESS
            putExtra(HeadlessTriggerReceiver.EXTRA_TRIGGER_SOURCE, "Boot 1-Tap Resume")
        }
        val pi = PendingIntent.getBroadcast(
            context,
            4099,
            resumeBroadcast,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, BOOT_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(context.getString(R.string.boot_resume_title))
            .setContentText(context.getString(R.string.boot_resume_body))
            .setContentIntent(pi)
            .addAction(0, "Resume Background Listening", pi)
            .setSilent(true)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        return runCatching {
            manager.notify(BOOT_NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
    }

    companion object {
        const val ACTION_REARM_HEADLESS_DAEMON = "com.example.budsai.action.REARM_HEADLESS_DAEMON"
        const val BOOT_CHANNEL_ID = "buds_ai_boot_resume"
        const val BOOT_NOTIFICATION_ID = 4092
        const val EXTRA_RESUME_HEY_GAMMA = "extra_resume_hey_gamma"
    }
}
