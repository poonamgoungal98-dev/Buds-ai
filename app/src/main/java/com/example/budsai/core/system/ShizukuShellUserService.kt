package com.example.budsai.core.system

import android.os.Process
import androidx.annotation.Keep
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Pure, unit-testable strict command allowlist enforced inside [ShizukuShellUserService].
 * Never permits arbitrary shell execution (`sh -c`, pipes, redirects, `rm`, `su`, etc.).
 */
object ShizukuCommandWhitelist {

    private val ALLOWED_SELF_PERMISSIONS = setOf(
        "android.permission.RECORD_AUDIO",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.BLUETOOTH_CONNECT",
        "android.permission.BLUETOOTH_SCAN",
        "android.permission.READ_MEDIA_AUDIO"
    )

    private val ALLOWED_SELF_APPOPS = setOf(
        "RUN_IN_BACKGROUND",
        "RUN_ANY_IN_BACKGROUND",
        "START_FOREGROUND",
        "SYSTEM_ALERT_WINDOW",
        "MANAGE_EXTERNAL_STORAGE"
    )

    private val ALLOWED_NEWPIPE_PACKAGES = setOf(
        "org.schabi.newpipe",
        "org.schabi.newpipe.debug"
    )

    private val ALLOWED_VIDEO_PACKAGES = setOf(
        "org.schabi.newpipe",
        "org.schabi.newpipe.debug",
        "com.google.android.youtube"
    )

    private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    private val COMPONENT_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+/[a-zA-Z0-9_.$]+$")
    private val YOUTUBE_URL_REGEX = Regex("^https://(www\\.|m\\.)?youtube\\.com/(watch\\?v=[a-zA-Z0-9_-]{6,20}|results\\?search_query=[a-zA-Z0-9%+._-]+)$")
    private val SHELL_METACHAR_REGEX = Regex("[;|&`><\\r\\n\\$]")

    fun isCommandAllowed(args: List<String>, callerPackage: String): Boolean {
        if (args.isEmpty()) return false
        val pkg = callerPackage.trim()
        if (!PACKAGE_NAME_REGEX.matches(pkg)) return false
        if (args.any { it.isBlank() || SHELL_METACHAR_REGEX.containsMatchIn(it) }) return false

        return when (args[0]) {
            "pm" -> {
                // pm grant <callerPkg> <allowedPermission>
                args.size == 4 &&
                    args[1] == "grant" &&
                    args[2] == pkg &&
                    args[3] in ALLOWED_SELF_PERMISSIONS
            }

            "appops" -> {
                // 1. Self appops: appops set <callerPkg> <allowedOp> allow
                val isSelfOp = args.size == 5 &&
                    args[1] == "set" &&
                    args[2] == pkg &&
                    args[3] in ALLOWED_SELF_APPOPS &&
                    args[4] == "allow"
                // 2. Per-app user control: appops set <safeUserPkg> <RUN_IN_BACKGROUND|RUN_ANY_IN_BACKGROUND|POST_NOTIFICATION> <allow|ignore>
                val isPerAppControl = args.size == 5 &&
                    args[1] == "set" &&
                    ShizukuSystemBridge.isSafePackageToStop(args[2], pkg) &&
                    args[3] in setOf("RUN_IN_BACKGROUND", "RUN_ANY_IN_BACKGROUND", "POST_NOTIFICATION") &&
                    args[4] in setOf("allow", "ignore")
                isSelfOp || isPerAppControl
            }

            "dumpsys" -> {
                // dumpsys deviceidle whitelist +<callerPkg | NewPipe>
                if (args.size != 4 || args[1] != "deviceidle" || args[2] != "whitelist") return false
                val target = args[3]
                if (!target.startsWith("+")) return false
                val targetPkg = target.removePrefix("+")
                targetPkg == pkg || targetPkg in ALLOWED_NEWPIPE_PACKAGES
            }

            "cmd" -> {
                // 1. cmd notification allow_listener <callerPkg>/<component>
                val isNotifAllow = args.size == 4 &&
                    args[1] == "notification" &&
                    args[2] == "allow_listener" &&
                    args[3].startsWith("$pkg/") &&
                    COMPONENT_REGEX.matches(args[3])
                // 2. cmd uimode night <yes|no>
                val isUiMode = args.size == 4 &&
                    args[1] == "uimode" &&
                    args[2] == "night" &&
                    args[3] in setOf("yes", "no")
                isNotifAllow || isUiMode
            }

            "svc" -> {
                // svc <wifi|data|bluetooth> <enable|disable>
                args.size == 3 &&
                    args[1] in setOf("wifi", "data", "bluetooth") &&
                    args[2] in setOf("enable", "disable")
            }

            "settings" -> {
                // settings put <system|secure> <key> <bounded value>
                if (args.size != 5 || args[1] != "put") return false
                when (args[2]) {
                    "system" -> when (args[3]) {
                        "screen_brightness" -> args[4].toIntOrNull()?.let { it in 0..255 } == true
                        "screen_brightness_mode" -> args[4] in setOf("0", "1")
                        "accelerometer_rotation" -> args[4] in setOf("0", "1")
                        "screen_off_timeout" -> args[4].toIntOrNull()?.let { it in 15_000..1_800_000 } == true
                        else -> false
                    }
                    "secure" -> when (args[3]) {
                        "location_mode" -> args[4] in setOf("0", "3")
                        else -> false
                    }
                    else -> false
                }
            }

            "am" -> validateAmCommand(args, pkg)

            "input" -> {
                // Strictly only KEYCODE_WAKEUP when user opts in for Official YouTube
                args.size == 3 &&
                    args[1] == "keyevent" &&
                    args[2] == "KEYCODE_WAKEUP"
            }

            else -> false
        }
    }

    private fun validateAmCommand(args: List<String>, callerPkg: String): Boolean {
        if (args.size < 3) return false
        if (args[1] == "force-stop" && args.size == 3) {
            return ShizukuSystemBridge.isSafePackageToStop(args[2], callerPkg)
        }
        if (args[1] != "start") return false

        // Form 1: am start --user 0 -a android.intent.action.VIEW -d <youtubeUrl> [-p <videoPkg>]
        if (args.size == 8 || args.size == 10) {
            val baseOk = args[2] == "--user" &&
                args[3] == "0" &&
                args[4] == "-a" &&
                args[5] == "android.intent.action.VIEW" &&
                args[6] == "-d" &&
                YOUTUBE_URL_REGEX.matches(args[7])
            if (baseOk) {
                return if (args.size == 8) true
                else args[8] == "-p" && args[9] in ALLOWED_VIDEO_PACKAGES
            }
        }

        // Form 2: am start --user 0 -n <pkg/activity> (launching any installed user app)
        if (args.size == 6 &&
            args[2] == "--user" &&
            args[3] == "0" &&
            args[4] == "-n" &&
            COMPONENT_REGEX.matches(args[5])
        ) {
            return true
        }

        // Form 3: am start --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p <pkg>
        if (args.size == 10 &&
            args[2] == "--user" &&
            args[3] == "0" &&
            args[4] == "-a" &&
            args[5] == "android.intent.action.MAIN" &&
            args[6] == "-c" &&
            args[7] == "android.intent.category.LAUNCHER" &&
            args[8] == "-p" &&
            PACKAGE_NAME_REGEX.matches(args[9])
        ) {
            return true
        }

        return false
    }
}

/**
 * Official Shizuku UserService implementation bound via `Shizuku.bindUserService(...)`.
 * Runs in an isolated Shizuku-managed process (shell UID 2000) and executes ONLY commands
 * approved by [ShizukuCommandWhitelist].
 */
@Keep
class ShizukuShellUserService : IShizukuShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun getServiceUid(): Int = Process.myUid()

    override fun executeWhitelisted(commandArgs: Array<String>?, callerPackage: String?): Int {
        val args = commandArgs?.toList().orEmpty()
        val pkg = callerPackage.orEmpty()
        if (!ShizukuCommandWhitelist.isCommandAllowed(args, pkg)) {
            return EXIT_CODE_FORBIDDEN
        }
        return runCatching {
            val process = ProcessBuilder(args)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                EXIT_CODE_TIMEOUT
            } else {
                process.exitValue()
            }
        }.getOrDefault(EXIT_CODE_ERROR)
    }

    companion object {
        const val EXIT_CODE_FORBIDDEN = -403
        const val EXIT_CODE_TIMEOUT = -408
        const val EXIT_CODE_ERROR = -500
        private const val COMMAND_TIMEOUT_SECONDS = 5L
    }
}
