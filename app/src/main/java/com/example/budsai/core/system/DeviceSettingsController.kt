package com.example.budsai.core.system

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import com.example.budsai.features.media.ActionOutcome

/**
 * Full System Settings & Hardware Controller.
 *
 * Uses standard Android APIs first (CameraManager Torch, AudioManager Volume, Settings.System,
 * NotificationManager DND, Settings.Panel) and seamlessly upgrades via [ShizukuCommandRunner]
 * (strictly whitelisted shell commands) whenever Shizuku Power Mode is connected.
 */
class DeviceSettingsController(
    context: Context,
    private val shizukuCommandRunner: ShizukuCommandRunner
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    @Volatile
    private var lastKnownTorchOn: Boolean = false

    fun isTorchCurrentlyOn(): Boolean = lastKnownTorchOn

    fun setTorch(enable: Boolean): ActionOutcome {
        val cm = cameraManager
            ?: return ActionOutcome(false, "Flashlight hardware is unavailable on this device.")
        val backFlashCameraId = runCatching {
            cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull() ?: return ActionOutcome(false, "No camera flash found on this device.")

        return runCatching {
            cm.setTorchMode(backFlashCameraId, enable)
            lastKnownTorchOn = enable
            ActionOutcome(true, if (enable) "Flashlight turned ON." else "Flashlight turned OFF.")
        }.getOrElse { err ->
            ActionOutcome(
                false,
                "Could not toggle flashlight: ${err.localizedMessage ?: "Camera in use"}."
            )
        }
    }

    fun setVolumePercent(percent: Int): ActionOutcome {
        val clamped = percent.coerceIn(0, 100)
        return runCatching {
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val targetIndex = ((clamped / 100f) * maxVol).toInt().coerceIn(0, maxVol)
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetIndex, AudioManager.FLAG_SHOW_UI)
            ActionOutcome(true, "Media volume set to $clamped%.")
        }.getOrElse {
            ActionOutcome(false, "Could not adjust media volume.")
        }
    }

    fun setMuted(mute: Boolean): ActionOutcome {
        return runCatching {
            val direction = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
            ActionOutcome(true, if (mute) "Media volume muted." else "Media volume unmuted.")
        }.getOrElse {
            ActionOutcome(false, "Could not change mute state.")
        }
    }

    suspend fun setBrightnessPercent(percent: Int): ActionOutcome {
        val clamped = percent.coerceIn(5, 100)
        val rawValue = percentToBrightnessByte(clamped)

        // 1. Standard Android API when WRITE_SETTINGS is granted
        if (runCatching { Settings.System.canWrite(appContext) }.getOrDefault(false)) {
            val ok = runCatching {
                Settings.System.putInt(
                    appContext.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                Settings.System.putInt(
                    appContext.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                    rawValue
                )
                true
            }.getOrDefault(false)
            if (ok) return ActionOutcome(true, "Screen brightness set to $clamped%.")
        }

        // 2. Seamless Shizuku upgrade if connected
        if (shizukuCommandRunner.setScreenBrightness(rawValue)) {
            return ActionOutcome(true, "Screen brightness set to $clamped% via Shizuku.")
        }

        // 3. Graceful fallback: open Display settings
        openSettingsPage("display")
        return ActionOutcome(
            success = false,
            message = "Opened Display Settings to adjust brightness to $clamped% (grant Modify System Settings or connect Shizuku for hands-free control)."
        )
    }

    suspend fun setWifiEnabled(enable: Boolean): ActionOutcome {
        if (shizukuCommandRunner.setWifiEnabled(enable)) {
            return ActionOutcome(true, if (enable) "Wi-Fi turned ON via Shizuku." else "Wi-Fi turned OFF via Shizuku.")
        }
        // Play-compliant Android 10+ Settings Panel fallback
        val opened = runCatching {
            val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_WIFI
            } else {
                Settings.ACTION_WIFI_SETTINGS
            }
            appContext.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
        return ActionOutcome(
            success = opened,
            message = if (opened) {
                "Opened Android Wi-Fi Panel to turn Wi-Fi ${if (enable) "ON" else "OFF"} (connect Shizuku for 1-tap silent toggle)."
            } else {
                "Could not open Wi-Fi settings."
            }
        )
    }

    suspend fun setMobileDataEnabled(enable: Boolean): ActionOutcome {
        if (shizukuCommandRunner.setMobileDataEnabled(enable)) {
            return ActionOutcome(
                true,
                if (enable) "Mobile Data turned ON via Shizuku." else "Mobile Data turned OFF via Shizuku."
            )
        }
        val opened = runCatching {
            val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            } else {
                Settings.ACTION_DATA_ROAMING_SETTINGS
            }
            appContext.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
        return ActionOutcome(
            success = opened,
            message = if (opened) {
                "Opened Internet Connectivity Panel for Mobile Data (connect Shizuku for direct toggle)."
            } else {
                "Could not open Mobile Data settings."
            }
        )
    }

    suspend fun setBluetoothEnabled(enable: Boolean): ActionOutcome {
        if (shizukuCommandRunner.setBluetoothEnabled(enable)) {
            return ActionOutcome(
                true,
                if (enable) "Bluetooth turned ON via Shizuku." else "Bluetooth turned OFF via Shizuku."
            )
        }
        val opened = runCatching {
            appContext.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
        return ActionOutcome(
            success = opened,
            message = if (opened) {
                "Opened Bluetooth Settings to turn Bluetooth ${if (enable) "ON" else "OFF"}."
            } else {
                "Could not open Bluetooth settings."
            }
        )
    }

    suspend fun setDarkModeEnabled(enable: Boolean): ActionOutcome {
        if (shizukuCommandRunner.setDarkModeEnabled(enable)) {
            return ActionOutcome(
                true,
                if (enable) "System Dark Mode enabled via Shizuku." else "System Light Mode enabled via Shizuku."
            )
        }
        openSettingsPage("display")
        return ActionOutcome(
            success = false,
            message = "Opened Display Settings to switch Dark Mode (connect Shizuku for direct OS toggle)."
        )
    }

    fun setDoNotDisturb(enable: Boolean): ActionOutcome {
        if (notificationManager.isNotificationPolicyAccessGranted) {
            return runCatching {
                notificationManager.setInterruptionFilter(
                    if (enable) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                    else NotificationManager.INTERRUPTION_FILTER_ALL
                )
                ActionOutcome(true, if (enable) "Do Not Disturb turned ON." else "Do Not Disturb turned OFF.")
            }.getOrElse {
                ActionOutcome(false, "Could not update Do Not Disturb mode.")
            }
        }
        runCatching {
            appContext.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        return ActionOutcome(
            success = false,
            message = "Opened Do Not Disturb access settings — allow BUDS AI once for hands-free DND control."
        )
    }

    suspend fun setAutoRotateEnabled(enable: Boolean): ActionOutcome {
        if (runCatching { Settings.System.canWrite(appContext) }.getOrDefault(false)) {
            val ok = runCatching {
                Settings.System.putInt(
                    appContext.contentResolver,
                    Settings.System.ACCELEROMETER_ROTATION,
                    if (enable) 1 else 0
                )
                true
            }.getOrDefault(false)
            if (ok) {
                return ActionOutcome(true, if (enable) "Auto-Rotate turned ON." else "Auto-Rotate turned OFF.")
            }
        }
        if (shizukuCommandRunner.setAutoRotateEnabled(enable)) {
            return ActionOutcome(
                true,
                if (enable) "Auto-Rotate turned ON via Shizuku." else "Auto-Rotate turned OFF via Shizuku."
            )
        }
        openSettingsPage("display")
        return ActionOutcome(
            success = false,
            message = "Opened Display Settings to toggle Auto-Rotate."
        )
    }

    fun openSettingsPage(pageKeyword: String): ActionOutcome {
        val action = resolveSettingsAction(pageKeyword)
        val launched = runCatching {
            appContext.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)

        return if (launched) {
            ActionOutcome(true, "Opened ${pageKeyword.replaceFirstChar { it.uppercase() }} settings.")
        } else {
            runCatching {
                appContext.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            ActionOutcome(true, "Opened Android Settings.")
        }
    }

    fun openAppInfoPage(packageName: String, appLabel: String = packageName): ActionOutcome {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            android.net.Uri.fromParts("package", packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            appContext.startActivity(intent)
            ActionOutcome(true, "Opened App Info & Permissions for $appLabel.")
        }.getOrElse {
            ActionOutcome(false, "Could not open App Info for $appLabel.")
        }
    }

    suspend fun forceStopApp(packageName: String, appLabel: String): ActionOutcome {
        if (!ShizukuSystemBridge.isSafePackageToStop(packageName, appContext.packageName)) {
            return ActionOutcome(false, "Protected system package or BUDS AI cannot be force-stopped.")
        }
        if (shizukuCommandRunner.forceStopPackage(packageName)) {
            return ActionOutcome(true, "Force stopped $appLabel via Shizuku.")
        }
        openAppInfoPage(packageName, appLabel)
        return ActionOutcome(
            success = false,
            message = "Opened App Info for $appLabel — connect Shizuku for hands-free force stop."
        )
    }

    suspend fun setPerAppBackgroundAllowed(packageName: String, appLabel: String, allowed: Boolean): ActionOutcome {
        if (shizukuCommandRunner.setPerAppBackgroundAllowed(packageName, allowed)) {
            return ActionOutcome(
                true,
                "Background execution ${if (allowed) "allowed" else "restricted"} for $appLabel via Shizuku."
            )
        }
        openAppInfoPage(packageName, appLabel)
        return ActionOutcome(false, "Opened App Info for $appLabel to adjust background permissions.")
    }

    suspend fun setPerAppNotificationsAllowed(packageName: String, appLabel: String, allowed: Boolean): ActionOutcome {
        if (shizukuCommandRunner.setPerAppNotificationsAllowed(packageName, allowed)) {
            return ActionOutcome(
                true,
                "Notifications ${if (allowed) "enabled" else "muted"} for $appLabel via Shizuku."
            )
        }
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(intent) }
        return ActionOutcome(false, "Opened notification settings for $appLabel.")
    }

    suspend fun setLocationEnabled(enable: Boolean): ActionOutcome {
        if (shizukuCommandRunner.setLocationEnabled(enable)) {
            return ActionOutcome(true, if (enable) "Location turned ON via Shizuku." else "Location turned OFF via Shizuku.")
        }
        openSettingsPage("location")
        return ActionOutcome(false, "Opened Location Settings (connect Shizuku for silent toggle).")
    }

    suspend fun setScreenTimeoutSeconds(seconds: Int): ActionOutcome {
        val clampedMs = (seconds.coerceIn(15, 1800)) * 1000
        if (runCatching { Settings.System.canWrite(appContext) }.getOrDefault(false)) {
            val ok = runCatching {
                Settings.System.putInt(appContext.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, clampedMs)
                true
            }.getOrDefault(false)
            if (ok) return ActionOutcome(true, "Screen timeout set to ${seconds.coerceIn(15, 1800)} seconds.")
        }
        if (shizukuCommandRunner.setScreenTimeoutMs(clampedMs)) {
            return ActionOutcome(true, "Screen timeout set to ${seconds.coerceIn(15, 1800)} seconds via Shizuku.")
        }
        openSettingsPage("display")
        return ActionOutcome(false, "Opened Display Settings to change screen timeout.")
    }

    fun setRingerMode(mode: Int): ActionOutcome {
        val label = when (mode) {
            AudioManager.RINGER_MODE_SILENT -> "Silent"
            AudioManager.RINGER_MODE_VIBRATE -> "Vibrate"
            else -> "Normal"
        }
        return runCatching {
            audioManager.ringerMode = mode
            ActionOutcome(true, "Ringer mode set to $label.")
        }.getOrElse {
            openSettingsPage("sound")
            ActionOutcome(false, "Opened Sound Settings — grant Do Not Disturb access to switch ringer to $label.")
        }
    }

    fun dispatchScreenOffMediaKey(keyCode: Int, label: String): ActionOutcome {
        return runCatching {
            val now = android.os.SystemClock.uptimeMillis()
            audioManager.dispatchMediaKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, keyCode, 0))
            audioManager.dispatchMediaKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_UP, keyCode, 0))
            ActionOutcome(true, label)
        }.getOrElse {
            ActionOutcome(false, "Could not dispatch media key ($label).")
        }
    }

    companion object {
        fun percentToBrightnessByte(percent: Int): Int {
            val clamped = percent.coerceIn(5, 100)
            return ((clamped / 100f) * 255f).toInt().coerceIn(12, 255)
        }

        fun resolveSettingsAction(keyword: String): String {
            val k = keyword.trim().lowercase()
            return when {
                k.contains("battery") || k.contains("power") -> Intent.ACTION_POWER_USAGE_SUMMARY
                k.contains("storage") || k.contains("memory") -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
                k.contains("wifi") || k.contains("wi-fi") -> Settings.ACTION_WIFI_SETTINGS
                k.contains("hotspot") || k.contains("tether") -> Settings.ACTION_WIRELESS_SETTINGS
                k.contains("bluetooth") -> Settings.ACTION_BLUETOOTH_SETTINGS
                k.contains("display") || k.contains("brightness") || k.contains("dark") -> Settings.ACTION_DISPLAY_SETTINGS
                k.contains("sound") || k.contains("volume") || k.contains("ring") -> Settings.ACTION_SOUND_SETTINGS
                k.contains("accessibility") -> Settings.ACTION_ACCESSIBILITY_SETTINGS
                k.contains("permission") || k.contains("app") -> Settings.ACTION_APPLICATION_SETTINGS
                k.contains("notification") -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                k.contains("assistant") -> Settings.ACTION_VOICE_INPUT_SETTINGS
                k.contains("location") || k.contains("gps") -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                else -> Settings.ACTION_SETTINGS
            }
        }
    }
}
