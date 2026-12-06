package com.example.budsai.core.system

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import com.example.BuildConfig
import com.example.budsai.services.BudsAiNotificationListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

enum class ShizukuConnectionState(val label: String) {
    NOT_INSTALLED("Not Installed"),
    SERVICE_NOT_RUNNING("Not Running"),
    PERMISSION_REQUIRED("Permission Needed"),
    CONNECTED("Connected")
}

data class ShizukuPowerCapabilities(
    val micGranted: Boolean = false,
    val notificationsGranted: Boolean = false,
    val bluetoothGranted: Boolean = false,
    val dozeExempt: Boolean = false,
    val backgroundLaunchReady: Boolean = false,
    val pdfStorageUnlocked: Boolean = false,
    val notificationListenerAllowed: Boolean = false
)

data class ShizukuPowerState(
    val connectionState: ShizukuConnectionState = ShizukuConnectionState.NOT_INSTALLED,
    val isUserServiceBound: Boolean = false,
    val serviceUid: Int = -1,
    val capabilities: ShizukuPowerCapabilities = ShizukuPowerCapabilities(),
    val statusDetail: String = "Optional — install Shizuku for screen-off NewPipe/YouTube playback & one-tap unblocking.",
    val lastActionSummary: String? = null,
    val lastStepResults: List<Pair<String, Boolean>> = emptyList()
) {
    val isConnected: Boolean get() = connectionState == ShizukuConnectionState.CONNECTED
}

data class ShizukuPowerUnblockResult(
    val succeededCount: Int,
    val totalCount: Int,
    val summary: String,
    val stepResults: List<Pair<String, Boolean>>,
    val capabilities: ShizukuPowerCapabilities
)

data class ShizukuLaunchResult(
    val success: Boolean,
    val usedShizuku: Boolean,
    val message: String
)

/**
 * Modern, crash-safe Shizuku Power Mode runner backed by official `Shizuku.bindUserService(...)`
 * and [IShizukuShellService] (shell UID 2000).
 *
 * 100% optional: when Shizuku is uninstalled, stopped, or denied, all calls degrade cleanly
 * without throwing exceptions so BUDS AI keeps operating through standard Android APIs.
 */
class ShizukuCommandRunner(context: Context) {

    private val appContext = context.applicationContext
    private val _state = MutableStateFlow(ShizukuPowerState())
    val state: StateFlow<ShizukuPowerState> = _state.asStateFlow()

    @Volatile
    private var shellService: IShizukuShellService? = null

    private var listenersRegistered = false
    private var bindRequested = false

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(appContext.packageName, ShizukuShellUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("budsai_shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = service?.let { IShizukuShellService.Stub.asInterface(it) }
            shellService = stub
            val uid = runCatching { stub?.serviceUid ?: -1 }.getOrDefault(-1)
            refreshConnectionState(
                actionSummary = _state.value.lastActionSummary
                    ?: if (stub != null) "Shizuku UserService connected (UID $uid)." else null
            )
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            bindRequested = false
            refreshConnectionState()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshConnectionState()
        bindUserServiceIfAuthorized()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shellService = null
        bindRequested = false
        refreshConnectionState()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_POWER_REQUEST_CODE) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    bindUserServiceIfAuthorized()
                }
                refreshConnectionState(
                    actionSummary = if (granted) {
                        "Shizuku Power Mode authorized — UserService binding..."
                    } else {
                        "Shizuku denied — standard Android mode remains active."
                    }
                )
            }
        }

    fun startMonitoring() {
        if (!listenersRegistered) {
            runCatching {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionResultListener)
                listenersRegistered = true
            }
        }
        refreshConnectionState()
        bindUserServiceIfAuthorized()
    }

    fun stopMonitoring() {
        if (listenersRegistered) {
            runCatching {
                Shizuku.removeBinderReceivedListener(binderReceivedListener)
                Shizuku.removeBinderDeadListener(binderDeadListener)
                Shizuku.removeRequestPermissionResultListener(permissionResultListener)
            }
            listenersRegistered = false
        }
        unbindUserServiceSafely()
    }

    fun refreshConnectionState(actionSummary: String? = _state.value.lastActionSummary): ShizukuPowerState {
        val installed = isShizukuInstalled()
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val authorized = binderAlive && runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        val connection = computeConnectionState(
            isInstalled = installed,
            isBinderAlive = binderAlive,
            isPermissionGranted = authorized
        )
        if (connection == ShizukuConnectionState.CONNECTED && shellService == null) {
            bindUserServiceIfAuthorized()
        }

        val bound = shellService != null
        val uid = if (bound) runCatching { shellService?.serviceUid ?: -1 }.getOrDefault(-1) else -1
        val detail = when (connection) {
            ShizukuConnectionState.CONNECTED ->
                if (bound) "Shizuku UserService active (UID $uid) — screen-off NewPipe/YouTube & one-tap unblocker ready."
                else "Shizuku authorized — connecting shell UserService..."
            ShizukuConnectionState.PERMISSION_REQUIRED ->
                "Shizuku service is running. Tap Authorize Shizuku to unlock Power Mode."
            ShizukuConnectionState.SERVICE_NOT_RUNNING ->
                "Shizuku is installed but stopped. Start it in the Shizuku app via Wireless Debugging."
            ShizukuConnectionState.NOT_INSTALLED ->
                "Optional — install Shizuku for zero-root screen-off playback & one-tap permission unblocking."
        }

        val currentCaps = _state.value.capabilities
        val updatedCaps = currentCaps.copy(
            backgroundLaunchReady = connection == ShizukuConnectionState.CONNECTED
        )

        val next = _state.value.copy(
            connectionState = connection,
            isUserServiceBound = bound,
            serviceUid = uid,
            capabilities = updatedCaps,
            statusDetail = detail,
            lastActionSummary = actionSummary
        )
        _state.value = next
        return next
    }

    fun requestAuthorization(): Boolean {
        val snapshot = refreshConnectionState()
        if (snapshot.connectionState == ShizukuConnectionState.CONNECTED) {
            bindUserServiceIfAuthorized()
            return true
        }
        if (snapshot.connectionState != ShizukuConnectionState.PERMISSION_REQUIRED) return false
        return runCatching {
            if (Shizuku.isPreV11()) false
            else {
                Shizuku.requestPermission(SHIZUKU_POWER_REQUEST_CODE)
                true
            }
        }.getOrDefault(false)
    }

    fun syncCapabilityBadges(
        micGranted: Boolean,
        notificationsGranted: Boolean,
        bluetoothGranted: Boolean,
        dozeExempt: Boolean,
        notificationListenerAllowed: Boolean,
        pdfStorageUnlocked: Boolean
    ) {
        _state.value = _state.value.copy(
            capabilities = _state.value.capabilities.copy(
                micGranted = micGranted,
                notificationsGranted = notificationsGranted,
                bluetoothGranted = bluetoothGranted,
                dozeExempt = dozeExempt,
                backgroundLaunchReady = _state.value.isConnected,
                notificationListenerAllowed = notificationListenerAllowed,
                pdfStorageUnlocked = pdfStorageUnlocked
            )
        )
    }

    suspend fun unblockAllPermissionsAndBackground(
        includeFullPdfStorage: Boolean,
        includeNotificationListener: Boolean,
        keepNewPipeAlive: Boolean
    ): ShizukuPowerUnblockResult = withContext(Dispatchers.IO) {
        val current = refreshConnectionState()
        if (!current.isConnected) {
            val msg = "Shizuku is not connected — use standard Android permissions in Setup Wizard."
            return@withContext ShizukuPowerUnblockResult(
                succeededCount = 0,
                totalCount = 0,
                summary = msg,
                stepResults = emptyList(),
                capabilities = current.capabilities
            )
        }

        val pkg = appContext.packageName
        val listenerComponent = "$pkg/${BudsAiNotificationListenerService::class.java.name}"
        val plan = buildPowerUnblockPlan(
            packageName = pkg,
            notificationListenerComponent = listenerComponent,
            sdkInt = Build.VERSION.SDK_INT,
            includeFullPdfStorage = includeFullPdfStorage,
            includeNotificationListener = includeNotificationListener,
            keepNewPipeAlive = keepNewPipeAlive
        )

        val results = plan.map { (label, args) ->
            val ok = executeWhitelistedArgs(args)
            label to ok
        }

        val resultMap = results.toMap()
        val updatedCaps = current.capabilities.copy(
            micGranted = resultMap["Microphone (RECORD_AUDIO)"] ?: current.capabilities.micGranted,
            notificationsGranted = resultMap["Notifications (POST_NOTIFICATIONS)"] ?: current.capabilities.notificationsGranted,
            bluetoothGranted = resultMap["Bluetooth Connect"] ?: current.capabilities.bluetoothGranted,
            dozeExempt = resultMap["Doze Battery Whitelist"] ?: current.capabilities.dozeExempt,
            backgroundLaunchReady = true,
            pdfStorageUnlocked = if (includeFullPdfStorage) {
                resultMap["Full Local PDF Storage"] ?: false
            } else {
                current.capabilities.pdfStorageUnlocked
            },
            notificationListenerAllowed = if (includeNotificationListener) {
                resultMap["Notification Listener Access"] ?: current.capabilities.notificationListenerAllowed
            } else {
                current.capabilities.notificationListenerAllowed
            }
        )

        val okCount = results.count { it.second }
        val summary = when {
            okCount == results.size && results.isNotEmpty() ->
                "Shizuku Power Unblock succeeded ($okCount/${results.size}): permissions, background AppOps & Doze exempt active."
            okCount > 0 ->
                "Shizuku applied $okCount/${results.size} power unlocks. Standard Android controls remain ready for any remaining step."
            else ->
                "Shizuku UserService is binding or ROM blocked shell ops — retry in a moment or use Android settings."
        }

        _state.value = _state.value.copy(
            capabilities = updatedCaps,
            lastActionSummary = summary,
            lastStepResults = results
        )

        ShizukuPowerUnblockResult(
            succeededCount = okCount,
            totalCount = results.size,
            summary = summary,
            stepResults = results,
            capabilities = updatedCaps
        )
    }

    suspend fun launchVideoUrlViaShizuku(
        videoUrl: String,
        targetPackage: String?,
        wakeScreenFirst: Boolean
    ): ShizukuLaunchResult = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) {
            return@withContext ShizukuLaunchResult(
                success = false,
                usedShizuku = false,
                message = "Shizuku disconnected — falling back to standard Android intent."
            )
        }
        if (wakeScreenFirst) {
            executeWhitelistedArgs(listOf("input", "keyevent", "KEYCODE_WAKEUP"))
        }
        val args = buildList {
            add("am")
            add("start")
            add("--user")
            add("0")
            add("-a")
            add("android.intent.action.VIEW")
            add("-d")
            add(videoUrl)
            if (!targetPackage.isNullOrBlank()) {
                add("-p")
                add(targetPackage)
            }
        }
        val ok = executeWhitelistedArgs(args)
        ShizukuLaunchResult(
            success = ok,
            usedShizuku = true,
            message = if (ok) {
                "Launched background playback via Shizuku (${targetPackage ?: "default player"})."
            } else {
                "Shizuku am start failed — falling back to standard Android launch."
            }
        )
    }

    suspend fun launchAppViaShizuku(
        packageName: String,
        launchComponentName: String? = null
    ): ShizukuLaunchResult = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) {
            return@withContext ShizukuLaunchResult(
                success = false,
                usedShizuku = false,
                message = "Shizuku disconnected — using standard Android app launcher."
            )
        }
        val args = if (!launchComponentName.isNullOrBlank()) {
            listOf("am", "start", "--user", "0", "-n", launchComponentName)
        } else {
            listOf(
                "am", "start", "--user", "0",
                "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER",
                "-p", packageName
            )
        }
        val ok = executeWhitelistedArgs(args)
        ShizukuLaunchResult(
            success = ok,
            usedShizuku = true,
            message = if (ok) "Launched $packageName via Shizuku." else "Shizuku app launch unavailable; using standard Intent."
        )
    }

    suspend fun whitelistNewPipeFromDoze(newPipePackage: String = "org.schabi.newpipe"): Boolean =
        withContext(Dispatchers.IO) {
            if (!refreshConnectionState().isConnected) return@withContext false
            executeWhitelistedArgs(listOf("dumpsys", "deviceidle", "whitelist", "+$newPipePackage"))
        }

    suspend fun setWifiEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        executeWhitelistedArgs(listOf("svc", "wifi", if (enabled) "enable" else "disable"))
    }

    suspend fun setMobileDataEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        executeWhitelistedArgs(listOf("svc", "data", if (enabled) "enable" else "disable"))
    }

    suspend fun setBluetoothEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        executeWhitelistedArgs(listOf("svc", "bluetooth", if (enabled) "enable" else "disable"))
    }

    suspend fun setScreenBrightness(level0To255: Int): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        val clamped = level0To255.coerceIn(5, 255)
        executeWhitelistedArgs(listOf("settings", "put", "system", "screen_brightness_mode", "0"))
        executeWhitelistedArgs(listOf("settings", "put", "system", "screen_brightness", clamped.toString()))
    }

    suspend fun setAutoRotateEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        executeWhitelistedArgs(
            listOf("settings", "put", "system", "accelerometer_rotation", if (enabled) "1" else "0")
        )
    }

    suspend fun setDarkModeEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        executeWhitelistedArgs(listOf("cmd", "uimode", "night", if (enabled) "yes" else "no"))
    }

    suspend fun forceStopPackage(packageName: String): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        if (!ShizukuSystemBridge.isSafePackageToStop(packageName, appContext.packageName)) return@withContext false
        executeWhitelistedArgs(listOf("am", "force-stop", packageName))
    }

    suspend fun setPerAppBackgroundAllowed(packageName: String, allowed: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        val mode = if (allowed) "allow" else "ignore"
        val r1 = executeWhitelistedArgs(listOf("appops", "set", packageName, "RUN_IN_BACKGROUND", mode))
        val r2 = executeWhitelistedArgs(listOf("appops", "set", packageName, "RUN_ANY_IN_BACKGROUND", mode))
        r1 || r2
    }

    suspend fun setPerAppNotificationsAllowed(packageName: String, allowed: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        val mode = if (allowed) "allow" else "ignore"
        executeWhitelistedArgs(listOf("appops", "set", packageName, "POST_NOTIFICATION", mode))
    }

    suspend fun setLocationEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        executeWhitelistedArgs(listOf("settings", "put", "secure", "location_mode", if (enabled) "3" else "0"))
    }

    suspend fun setScreenTimeoutMs(timeoutMs: Int): Boolean = withContext(Dispatchers.IO) {
        if (!refreshConnectionState().isConnected) return@withContext false
        val safe = timeoutMs.coerceIn(15_000, 1_800_000)
        executeWhitelistedArgs(listOf("settings", "put", "system", "screen_off_timeout", safe.toString()))
    }

    private fun executeWhitelistedArgs(args: List<String>): Boolean {
        val pkg = appContext.packageName
        if (!ShizukuCommandWhitelist.isCommandAllowed(args, pkg)) return false
        val service = shellService
        if (service != null) {
            val exitCode = runCatching {
                service.executeWhitelisted(args.toTypedArray(), pkg)
            }.getOrDefault(ShizukuShellUserService.EXIT_CODE_ERROR)
            return exitCode == 0
        }
        // Trigger lazy UserService bind if connected but not yet bound
        bindUserServiceIfAuthorized()
        return false
    }

    private fun bindUserServiceIfAuthorized() {
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) return
        val authorized = runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!authorized || shellService != null || bindRequested) return

        runCatching {
            bindRequested = true
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        }.onFailure {
            bindRequested = false
        }
    }

    private fun unbindUserServiceSafely() {
        if (!bindRequested && shellService == null) return
        runCatching {
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
        }
        shellService = null
        bindRequested = false
    }

    private fun isShizukuInstalled(): Boolean = runCatching {
        appContext.packageManager.getPackageInfo(ShizukuSystemBridge.SHIZUKU_PACKAGE, 0)
        true
    }.getOrDefault(false)

    companion object {
        const val SHIZUKU_POWER_REQUEST_CODE = 9421

        fun computeConnectionState(
            isInstalled: Boolean,
            isBinderAlive: Boolean,
            isPermissionGranted: Boolean
        ): ShizukuConnectionState = when {
            isBinderAlive && isPermissionGranted -> ShizukuConnectionState.CONNECTED
            isBinderAlive -> ShizukuConnectionState.PERMISSION_REQUIRED
            isInstalled -> ShizukuConnectionState.SERVICE_NOT_RUNNING
            else -> ShizukuConnectionState.NOT_INSTALLED
        }

        fun buildPowerUnblockPlan(
            packageName: String,
            notificationListenerComponent: String,
            sdkInt: Int,
            includeFullPdfStorage: Boolean,
            includeNotificationListener: Boolean,
            keepNewPipeAlive: Boolean
        ): List<Pair<String, List<String>>> {
            val pkg = packageName.trim()
            if (pkg.isBlank()) return emptyList()
            val plan = mutableListOf<Pair<String, List<String>>>()

            plan += "Microphone (RECORD_AUDIO)" to listOf("pm", "grant", pkg, "android.permission.RECORD_AUDIO")
            if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
                plan += "Notifications (POST_NOTIFICATIONS)" to listOf("pm", "grant", pkg, "android.permission.POST_NOTIFICATIONS")
                plan += "Media Audio (READ_MEDIA_AUDIO)" to listOf("pm", "grant", pkg, "android.permission.READ_MEDIA_AUDIO")
            }
            if (sdkInt >= Build.VERSION_CODES.S) {
                plan += "Bluetooth Connect" to listOf("pm", "grant", pkg, "android.permission.BLUETOOTH_CONNECT")
                plan += "Bluetooth Scan" to listOf("pm", "grant", pkg, "android.permission.BLUETOOTH_SCAN")
            }

            plan += "AppOps: RUN_IN_BACKGROUND" to listOf("appops", "set", pkg, "RUN_IN_BACKGROUND", "allow")
            plan += "AppOps: RUN_ANY_IN_BACKGROUND" to listOf("appops", "set", pkg, "RUN_ANY_IN_BACKGROUND", "allow")
            plan += "AppOps: START_FOREGROUND" to listOf("appops", "set", pkg, "START_FOREGROUND", "allow")
            plan += "AppOps: SYSTEM_ALERT_WINDOW" to listOf("appops", "set", pkg, "SYSTEM_ALERT_WINDOW", "allow")
            plan += "Doze Battery Whitelist" to listOf("dumpsys", "deviceidle", "whitelist", "+$pkg")

            if (includeFullPdfStorage) {
                plan += "Full Local PDF Storage" to listOf("appops", "set", pkg, "MANAGE_EXTERNAL_STORAGE", "allow")
            }
            if (includeNotificationListener && notificationListenerComponent.isNotBlank()) {
                plan += "Notification Listener Access" to listOf("cmd", "notification", "allow_listener", notificationListenerComponent)
            }
            if (keepNewPipeAlive) {
                plan += "Keep NewPipe Alive (Doze)" to listOf("dumpsys", "deviceidle", "whitelist", "+org.schabi.newpipe")
            }
            return plan
        }
    }
}
