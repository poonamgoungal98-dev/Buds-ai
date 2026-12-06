package com.example.budsai.core.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

data class OemKeepAliveInfo(
    val manufacturerDisplay: String,
    val autoStartStepGuide: String,
    val restrictedSettingsGuide: String
)

/**
 * OEM Background Keep-Alive & Android 13–16 Restricted Settings Unlock Helper.
 *
 * Launches vendor-specific Auto-Start / Background Keep-Alive screens for Vivo (OriginOS/FuntouchOS),
 * Xiaomi (MIUI/HyperOS), Oppo/Realme/OnePlus (ColorOS), and Samsung (One UI) with safe fallback
 * to App Details settings.
 */
object OemAutoStartHelper {

    private val oemAutoStartComponents: Map<String, List<Pair<String, String>>> = mapOf(
        "vivo" to listOf(
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
        ),
        "xiaomi" to listOf(
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity"
        ),
        "redmi" to listOf(
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity"
        ),
        "poco" to listOf(
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity"
        ),
        "oppo" to listOf(
            "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
            "com.oplus.battery" to "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"
        ),
        "realme" to listOf(
            "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity"
        ),
        "oneplus" to listOf(
            "com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
            "com.oplus.battery" to "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"
        ),
        "samsung" to listOf(
            "com.samsung.android.lool" to "com.samsung.android.sm.battery.ui.BatteryActivity",
            "com.samsung.android.sm" to "com.samsung.android.sm.battery.ui.BatteryActivity"
        )
    )

    fun detectDeviceKeepAliveInfo(manufacturer: String = Build.MANUFACTURER.orEmpty()): OemKeepAliveInfo {
        val m = manufacturer.trim().lowercase()
        val display = manufacturer.trim().ifBlank { "Android" }
        val autoStartGuide = when {
            m.contains("vivo") || m.contains("iqoo") ->
                "Vivo / OriginOS / FuntouchOS: Open iManager → App Manager → Autostart → Enable BUDS AI, and set Battery to High Background Power Consumption."
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ->
                "Xiaomi / HyperOS / MIUI: Open App Info → Enable Autostart → Battery Saver → No Restrictions → Lock BUDS AI in Recents."
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") ->
                "Oppo / ColorOS / OnePlus: Open App Info → Battery Usage → Allow Background Activity + Allow Auto Launch."
            m.contains("samsung") ->
                "Samsung One UI: Open Battery → Background Usage Limits → Add BUDS AI to 'Never Sleeping Apps'."
            else ->
                "Set Battery Optimization to Unrestricted and enable BUDS AI Accessibility Agent for full task-closed persistence."
        }
        val restrictedGuide =
            "Android 13–16 Restricted Settings Unlock: If Accessibility or Notification Access is greyed out after sideloading APK, open App Info (BUDS AI) → tap the 3-dot menu (⋮) in top-right → tap 'Allow restricted settings', then return and enable the toggle."
        return OemKeepAliveInfo(
            manufacturerDisplay = display,
            autoStartStepGuide = autoStartGuide,
            restrictedSettingsGuide = restrictedGuide
        )
    }

    fun openOemAutoStartSettings(context: Context): Boolean {
        val m = Build.MANUFACTURER.orEmpty().trim().lowercase()
        val matchingKey = oemAutoStartComponents.keys.firstOrNull { m.contains(it) }
        val candidates = if (matchingKey != null) oemAutoStartComponents[matchingKey].orEmpty() else emptyList()

        for ((pkg, cls) in candidates) {
            val intent = Intent().apply {
                component = ComponentName(pkg, cls)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent.resolveActivity(context.packageManager) != null) {
                val ok = runCatching {
                    context.startActivity(intent)
                    true
                }.getOrDefault(false)
                if (ok) return true
            }
        }

        // Safe fallback: App Details page where Battery / Auto-start / Restricted Settings live
        return runCatching {
            val fallback = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(fallback)
            true
        }.getOrDefault(false)
    }
}
