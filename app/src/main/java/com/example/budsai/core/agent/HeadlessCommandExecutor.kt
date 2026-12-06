package com.example.budsai.core.agent

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.PowerManager
import android.view.KeyEvent
import com.example.budsai.core.ai.HybridAiBrainEngine
import com.example.budsai.core.command.CommandCategory
import com.example.budsai.core.command.CompoundCommandPlanner
import com.example.budsai.core.command.CustomVoiceShortcutEngine
import com.example.budsai.core.command.NaturalLanguageCommandEngine
import com.example.budsai.core.command.ParsedCommand
import com.example.budsai.core.command.PendingConfirmationTarget
import com.example.budsai.core.command.ShortcutMatchResult
import com.example.budsai.core.command.ShortcutTargetType
import com.example.budsai.core.command.WorkingContextMemory
import com.example.budsai.core.permissions.PermissionManager
import com.example.budsai.core.system.DevicePowerMonitor
import com.example.budsai.core.system.DeviceSettingsController
import com.example.budsai.core.system.ShizukuCommandRunner
import com.example.budsai.core.system.ShizukuSystemBridge
import com.example.budsai.data.database.RecordedMacroEntity
import com.example.budsai.data.database.SmartRoutineEntity
import com.example.budsai.data.database.VoiceShortcutEntity
import com.example.budsai.data.preferences.UserSettings
import com.example.budsai.data.repositories.BudsAiRepository
import com.example.budsai.features.applications.AppLauncherEngine
import com.example.budsai.features.applications.AppMatchResult
import com.example.budsai.features.applications.InstalledAppIndexer
import com.example.budsai.features.applications.InstalledAppInfo
import com.example.budsai.features.automation.AgentStepKind
import com.example.budsai.features.automation.AgentStepSpec
import com.example.budsai.features.automation.MacroAndRoutineEngine
import com.example.budsai.features.automation.RoutineActionType
import com.example.budsai.features.files.LocalSmartFileIndexer
import com.example.budsai.features.media.ActionOutcome
import com.example.budsai.features.media.MediaAndSearchEngine
import com.example.budsai.features.media.SmartPlaybackExecutor
import com.example.budsai.features.media.YouTubeSmartSearchEngine
import com.example.budsai.features.toolkit.DailyOsToolkit
import com.example.budsai.services.BudsAccessibilityAgentService
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface CoPilotLaunchPayload {
    data class YouTubeOptions(
        val query: String,
        val candidates: List<com.example.budsai.features.media.YouTubeVideoCandidate>
    ) : CoPilotLaunchPayload

    data class LocalFileOptions(
        val query: String,
        val matches: List<com.example.budsai.features.files.RankedLocalFileMatch>,
        val targetAppHint: String = ""
    ) : CoPilotLaunchPayload
}

data class HeadlessExecutionResult(
    val success: Boolean,
    val spokenReply: String,
    val pendingConfirmation: PendingConfirmationTarget? = null,
    val coPilotPayload: CoPilotLaunchPayload? = null,
    val shouldOpenFollowUp: Boolean = true,
    val categoryLabel: String = "OMNI_AGENT"
)

/**
 * Pure background headless command & shortcut executor.
 *
 * Strictly NEVER starts `MainActivity`. Dispatches:
 * - Priority #0 Custom Shortcuts (`VoiceShortcutEntity`)
 * - Screen & Notification Intelligence (OTP paste, copy, dial on-screen number)
 * - Daily OS Toolkit (Headless Alarms/Timers with `EXTRA_SKIP_UI`, Offline Math, Contacts, Quick Notes)
 * - Deep Per-App & OS Controls (Screen-off media keys, Split-screen, Force-stop, App Info, Shizuku appops, Location, Timeout, Ringer)
 * - Smart Routines & Seekho Recorded Macros (with Hard Safety Guardrails)
 * - Standard BUDS AI commands (YouTube/NewPipe Best-View Play, Smart Files/PDF, App Indexer, Compound Planner, Accessibility Agent)
 * - Opt-in Hybrid AI Brain (OFF by default, `<0.50` confidence only, auto OTP/password/banking redaction)
 */
class HeadlessCommandExecutor(
    context: Context,
    private val repository: BudsAiRepository,
    private val commandEngine: NaturalLanguageCommandEngine,
    private val workingContextMemory: WorkingContextMemory,
    private val dailyOsToolkit: DailyOsToolkit,
    private val appLauncherEngine: AppLauncherEngine,
    private val installedAppIndexer: InstalledAppIndexer,
    private val mediaAndSearchEngine: MediaAndSearchEngine,
    private val youTubeSmartSearchEngine: YouTubeSmartSearchEngine,
    private val localSmartFileIndexer: LocalSmartFileIndexer,
    private val smartPlaybackExecutor: SmartPlaybackExecutor,
    private val deviceSettingsController: DeviceSettingsController,
    private val devicePowerMonitor: DevicePowerMonitor,
    private val shizukuCommandRunner: ShizukuCommandRunner,
    private val shizukuBridge: ShizukuSystemBridge,
    private val permissionManager: PermissionManager,
    private val onStopMicAndVad: () -> Unit,
    private val onStepHudUpdate: (title: String, subtitle: String) -> Unit
) {
    private val appContext = context.applicationContext

    private fun isScreenOff(): Boolean {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return runCatching { !pm.isInteractive }.getOrDefault(false)
    }

    suspend fun executeShortcutMatch(
        match: ShortcutMatchResult,
        settings: UserSettings,
        bypassConfirmation: Boolean = false
    ): HeadlessExecutionResult {
        val shortcut = match.shortcut
        repository.incrementShortcutUsage(shortcut.id)

        if (shortcut.requireConfirmation && !bypassConfirmation) {
            val target = buildShortcutConfirmationTarget(shortcut)
            if (target != null) {
                return HeadlessExecutionResult(
                    success = true,
                    spokenReply = "",
                    pendingConfirmation = target,
                    shouldOpenFollowUp = false,
                    categoryLabel = "SHORTCUT_${shortcut.targetType}"
                )
            }
        }

        val targetType = ShortcutTargetType.fromString(shortcut.targetType)
        val outcome: ActionOutcome = when (targetType) {
            ShortcutTargetType.APP_LAUNCH -> {
                val appLabel = shortcut.targetLabel.ifBlank { shortcut.targetValue }
                val info = InstalledAppInfo(
                    label = appLabel,
                    packageName = shortcut.targetValue,
                    normalizedLabel = appLabel.lowercase()
                )
                workingContextMemory.recordAppInteraction(info.packageName, info.label)
                repository.recordAppLaunch(info.packageName, info.label)
                smartPlaybackExecutor.executeConfirmedAppLaunch(info, onStopMicAndVad)
            }

            ShortcutTargetType.APP_SEARCH -> {
                val query = shortcut.extraPayload.ifBlank { shortcut.targetLabel }
                val spec = InstalledAppIndexer.resolveDeepLinkSpec(shortcut.targetValue, query, installedAppIndexer.refreshNow())
                if (spec != null) {
                    workingContextMemory.recordAppInteraction(spec.targetPackage.orEmpty(), spec.appLabel)
                    workingContextMemory.recordSearchQuery(query)
                    installedAppIndexer.launchDeepLink(spec)
                } else {
                    mediaAndSearchEngine.searchGoogle(query)
                }
            }

            ShortcutTargetType.APP_FORCE_STOP -> {
                deviceSettingsController.forceStopApp(shortcut.targetValue, shortcut.targetLabel.ifBlank { shortcut.targetValue })
            }

            ShortcutTargetType.LOCAL_FILE -> {
                openLocalShortcutFile(shortcut)
            }

            ShortcutTargetType.SYSTEM_SETTING -> {
                executeSystemSettingKeyword(shortcut.targetValue, shortcut.extraPayload)
            }

            ShortcutTargetType.MACRO -> {
                val macro = repository.getMacrosSnapshot().firstOrNull {
                    it.id.toString() == shortcut.targetValue || it.name.equals(shortcut.targetValue, ignoreCase = true)
                }
                if (macro != null) {
                    replayMacro(macro)
                } else {
                    ActionOutcome(false, "Recorded macro '${shortcut.targetLabel}' not found.")
                }
            }

            ShortcutTargetType.ROUTINE -> {
                val routine = repository.getRoutinesSnapshot().firstOrNull {
                    it.id == shortcut.targetValue || it.name.equals(shortcut.targetValue, ignoreCase = true)
                }
                if (routine != null) {
                    executeRoutine(routine)
                } else {
                    ActionOutcome(false, "Smart routine '${shortcut.targetLabel}' not found.")
                }
            }

            ShortcutTargetType.CONTACT_CALL -> {
                workingContextMemory.recordContact(shortcut.targetLabel, shortcut.targetValue)
                dailyOsToolkit.openDialer(shortcut.targetValue, shortcut.targetLabel)
            }

            ShortcutTargetType.CONTACT_SMS -> {
                workingContextMemory.recordContact(shortcut.targetLabel, shortcut.targetValue)
                dailyOsToolkit.openSmsComposer(shortcut.targetValue, shortcut.extraPayload, shortcut.targetLabel)
            }

            ShortcutTargetType.YOUTUBE_PLAY -> {
                val query = shortcut.targetValue.ifBlank { shortcut.targetLabel }
                workingContextMemory.recordMediaPlay(query)
                val candidates = youTubeSmartSearchEngine.searchBestMatches(query).topCandidates
                if (candidates.isNotEmpty()) {
                    smartPlaybackExecutor.executeConfirmedVideoPlayback(
                        video = candidates.first(),
                        preferredPlayer = settings.preferredVideoPlayer,
                        keepNewPipeAlive = settings.keepNewPipeAlive,
                        wakeScreenForOfficialYouTube = settings.wakeScreenForOfficialYouTube,
                        onStopMicAndVad = onStopMicAndVad
                    )
                } else {
                    mediaAndSearchEngine.searchYouTube(query)
                }
            }
        }

        return HeadlessExecutionResult(
            success = outcome.success,
            spokenReply = outcome.message,
            shouldOpenFollowUp = outcome.success && targetType != ShortcutTargetType.YOUTUBE_PLAY,
            categoryLabel = "SHORTCUT_${targetType.name}"
        )
    }

    suspend fun executeSpokenUtterance(
        candidates: List<String>,
        confidenceScores: FloatArray?,
        settings: UserSettings,
        preParsedCommand: ParsedCommand? = null,
        bypassSingleTargetConfirm: Boolean = false
    ): HeadlessExecutionResult {
        val rawFirst = candidates.firstOrNull().orEmpty().trim()
        if (rawFirst.isEmpty()) {
            return HeadlessExecutionResult(false, "I didn't catch that.", shouldOpenFollowUp = false)
        }

        // Refresh screen context silently if Accessibility daemon is connected
        if (BudsAccessibilityAgentService.isConnected()) {
            BudsAccessibilityAgentService.executeAction { exec ->
                val screenText = exec.extractFullScreenText()
                if (screenText.isNotBlank()) {
                    workingContextMemory.ingestScreenText(screenText)
                }
                ActionOutcome(true, "")
            }
        }

        // Resolve working-memory anaphora ("wahi file", "dobara", "screen par jo number hai uspe call karo")
        val resolvedPrimary = workingContextMemory.resolveAnaphora(rawFirst)
        val resolvedCandidates = if (resolvedPrimary != rawFirst) {
            listOf(resolvedPrimary) + candidates
        } else {
            candidates
        }

        // 1. Check Daily OS Toolkit & Omni-Agent Extended Intents before standard parser
        tryExecuteOmniExtendedIntent(resolvedPrimary, settings)?.let { extended ->
            workingContextMemory.recordCommandTurn(resolvedPrimary, extended.spokenReply)
            return extended
        }

        // 2. Check Compound Multi-Step Commands ("Wi-Fi on karo aur Spotify kholo")
        val compoundSteps = CompoundCommandPlanner.splitCompoundCommand(resolvedPrimary)
        if (compoundSteps.size > 1) {
            val replies = mutableListOf<String>()
            var allOk = true
            for ((idx, step) in compoundSteps.withIndex()) {
                onStepHudUpdate("Step ${idx + 1}/${compoundSteps.size}", step)
                val parsedStep = commandEngine.parse(step)
                val res = executeParsedCommand(
                    command = parsedStep,
                    settings = settings,
                    forceBypassSingleTargetConfirm = bypassSingleTargetConfirm
                )
                if (res.pendingConfirmation != null) {
                    return res
                }
                if (!res.success) allOk = false
                if (res.spokenReply.isNotBlank()) replies += res.spokenReply
                delay(220L)
            }
            val joined = replies.joinToString(" ")
            workingContextMemory.recordCommandTurn(resolvedPrimary, joined)
            return HeadlessExecutionResult(allOk, joined, categoryLabel = "COMPOUND_COMMAND")
        }

        // 3. Standard NaturalLanguageCommandEngine parsing
        val parsed = preParsedCommand ?: commandEngine.parseBestCandidate(
            candidates = resolvedCandidates,
            confidenceScores = confidenceScores
        )

        // 4. Optional Opt-In Hybrid AI Brain fallback ONLY for low-confidence (<0.50) open questions
        if (parsed.category == CommandCategory.UNKNOWN_COMMAND || parsed.confidence < HybridAiBrainEngine.LOW_CONFIDENCE_THRESHOLD) {
            val mem = workingContextMemory.snapshot.value
            val activePkg = BudsAccessibilityAgentService.agentState.value.activePackageName
            val hybridDecision = HybridAiBrainEngine.evaluateEligibility(
                hybridBrainEnabled = settings.hybridAiBrainEnabled,
                userApiKey = settings.hybridAiUserApiKey,
                localCommandConfidence = if (parsed.category == CommandCategory.UNKNOWN_COMMAND) 0.1f else parsed.confidence,
                question = resolvedPrimary,
                screenContext = mem.lastScreenText,
                activePackage = activePkg
            )
            if (hybridDecision.allowed) {
                onStepHudUpdate("Hybrid AI Brain", "Analyzing redacted screen question...")
                val aiRes = HybridAiBrainEngine.askRedactedScreenQuestion(
                    userApiKey = settings.hybridAiUserApiKey,
                    sanitizedQuestion = hybridDecision.sanitizedQuestion,
                    sanitizedScreenContext = hybridDecision.sanitizedScreenContext
                )
                val answer = aiRes.getOrElse { "Hybrid AI unavailable offline: ${it.localizedMessage ?: "network error"}." }
                workingContextMemory.recordCommandTurn(resolvedPrimary, answer)
                return HeadlessExecutionResult(aiRes.isSuccess, answer, categoryLabel = "HYBRID_AI_BRAIN")
            }
        }

        val result = executeParsedCommand(
            command = parsed,
            settings = settings,
            forceBypassSingleTargetConfirm = bypassSingleTargetConfirm
        )
        workingContextMemory.recordCommandTurn(resolvedPrimary, result.spokenReply)
        return result
    }

    suspend fun executeConfirmedTarget(
        target: PendingConfirmationTarget,
        settings: UserSettings
    ): HeadlessExecutionResult {
        val outcome = when (target) {
            is PendingConfirmationTarget.YouTubeVideo -> {
                workingContextMemory.recordMediaPlay(target.activeCandidate.title)
                smartPlaybackExecutor.executeConfirmedVideoPlayback(
                    video = target.activeCandidate,
                    preferredPlayer = settings.preferredVideoPlayer,
                    keepNewPipeAlive = settings.keepNewPipeAlive,
                    wakeScreenForOfficialYouTube = settings.wakeScreenForOfficialYouTube,
                    onStopMicAndVad = onStopMicAndVad
                )
            }

            is PendingConfirmationTarget.YouTubeFallbackSearch -> {
                onStopMicAndVad()
                mediaAndSearchEngine.searchYouTube(target.query)
            }

            is PendingConfirmationTarget.LocalFile -> {
                val file = target.activeMatch.file
                workingContextMemory.recordFileAccess(file.displayName, file.uriString)
                val ok = localSmartFileIndexer.openExternalFileViewer(file)
                if (ok) ActionOutcome(true, "Opened ${file.displayName}.")
                else ActionOutcome(false, "Could not open ${file.displayName}.")
            }

            is PendingConfirmationTarget.AppLaunch -> {
                val app = target.activeApp
                workingContextMemory.recordAppInteraction(app.packageName, app.label)
                repository.recordAppLaunch(app.packageName, app.label)
                smartPlaybackExecutor.executeConfirmedAppLaunch(app, onStopMicAndVad)
            }

            is PendingConfirmationTarget.LocalSong -> {
                workingContextMemory.recordMediaPlay(target.activeSong.file.displayName)
                smartPlaybackExecutor.executeConfirmedLocalSongPlayback(target.activeSong.file, onStopMicAndVad)
            }

            is PendingConfirmationTarget.AppDeepLink -> {
                workingContextMemory.recordAppInteraction(target.spec.targetPackage.orEmpty(), target.spec.appLabel)
                workingContextMemory.recordSearchQuery(target.spec.query)
                installedAppIndexer.launchDeepLink(target.spec)
            }

            is PendingConfirmationTarget.GuidedMessageSend -> {
                val contact = dailyOsToolkit.findBestContact(target.contactName)
                if (contact != null) {
                    dailyOsToolkit.openSmsComposer(contact.phoneNumber, target.messageBody, contact.displayName)
                } else {
                    ActionOutcome(false, "Could not find contact ${target.contactName} to send message.")
                }
            }

            is PendingConfirmationTarget.SensitiveSettingChange -> {
                val res = executeParsedCommand(target.command, settings, forceBypassConfirmation = true)
                ActionOutcome(res.success, res.spokenReply)
            }
        }
        return HeadlessExecutionResult(
            success = outcome.success,
            spokenReply = outcome.message,
            shouldOpenFollowUp = outcome.success && target !is PendingConfirmationTarget.YouTubeVideo &&
                target !is PendingConfirmationTarget.LocalSong,
            categoryLabel = "CONFIRMED_ACTION"
        )
    }

    suspend fun replayMacro(macro: RecordedMacroEntity): ActionOutcome {
        val steps = MacroAndRoutineEngine.deserializeSteps(macro.stepsJson)
        if (steps.isEmpty()) return ActionOutcome(false, "Macro '${macro.name}' has no recorded steps.")
        if (macro.targetPackage.isNotBlank()) {
            appLauncherEngine.launchPackage(
                InstalledAppInfo(
                    label = macro.name,
                    packageName = macro.targetPackage,
                    normalizedLabel = macro.name.lowercase()
                )
            )
            delay(650L)
        }
        val res = BudsAccessibilityAgentService.runAutonomousPlan(steps) { idx, total, desc ->
            onStepHudUpdate("Macro: ${macro.name} ($idx/$total)", desc)
        }
        return ActionOutcome(res.success, res.message)
    }

    suspend fun executeRoutine(routine: SmartRoutineEntity): ActionOutcome {
        val actions = MacroAndRoutineEngine.deserializeRoutineActions(routine.actionsJson)
        if (actions.isEmpty()) return ActionOutcome(false, "Routine '${routine.name}' has no actions.")
        val notes = mutableListOf<String>()
        for ((idx, action) in actions.withIndex()) {
            onStepHudUpdate("Routine: ${routine.name}", "${idx + 1}/${actions.size}: ${action.type.label}")
            val out = when (action.type) {
                RoutineActionType.DND_ON -> deviceSettingsController.setDoNotDisturb(true)
                RoutineActionType.DND_OFF -> deviceSettingsController.setDoNotDisturb(false)
                RoutineActionType.DARK_MODE_ON -> deviceSettingsController.setDarkModeEnabled(true)
                RoutineActionType.DARK_MODE_OFF -> deviceSettingsController.setDarkModeEnabled(false)
                RoutineActionType.WIFI_ON -> deviceSettingsController.setWifiEnabled(true)
                RoutineActionType.WIFI_OFF -> deviceSettingsController.setWifiEnabled(false)
                RoutineActionType.BLUETOOTH_ON -> deviceSettingsController.setBluetoothEnabled(true)
                RoutineActionType.BRIGHTNESS_SET ->
                    deviceSettingsController.setBrightnessPercent(action.payload.toIntOrNull() ?: 50)
                RoutineActionType.VOLUME_SET ->
                    deviceSettingsController.setVolumePercent(action.payload.toIntOrNull() ?: 60)
                RoutineActionType.MEDIA_PAUSE ->
                    deviceSettingsController.dispatchScreenOffMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE, "Paused media.")
                RoutineActionType.OPEN_APP -> {
                    val (o, _) = appLauncherEngine.launchByQuery(action.payload)
                    o
                }
                RoutineActionType.RUN_MACRO -> {
                    val macro = repository.getMacrosSnapshot().firstOrNull {
                        it.name.equals(action.payload, ignoreCase = true) || it.id.toString() == action.payload
                    }
                    if (macro != null) replayMacro(macro) else ActionOutcome(false, "Macro '${action.payload}' missing.")
                }
                RoutineActionType.SPEAK_MESSAGE -> ActionOutcome(true, action.payload)
            }
            if (out.message.isNotBlank()) notes += out.message
            delay(180L)
        }
        repository.markRoutineTriggered(routine.id)
        return ActionOutcome(true, notes.lastOrNull() ?: "${routine.name} completed.")
    }

    private suspend fun tryExecuteOmniExtendedIntent(
        utterance: String,
        settings: UserSettings
    ): HeadlessExecutionResult? {
        val lower = utterance.lowercase().trim()

        // A. Headless Alarm & Timer
        DailyOsToolkit.parseAlarmSpec(utterance)?.let { spec ->
            val out = dailyOsToolkit.setAlarmHeadless(spec)
            return HeadlessExecutionResult(out.success, out.message, categoryLabel = "ALARM_SET")
        }
        DailyOsToolkit.parseTimerSpec(utterance)?.let { spec ->
            val out = dailyOsToolkit.setTimerHeadless(spec)
            return HeadlessExecutionResult(out.success, out.message, categoryLabel = "TIMER_SET")
        }

        // B. Offline Calculator
        DailyOsToolkit.evaluateOfflineMath(utterance)?.let { answer ->
            return HeadlessExecutionResult(true, "Answer is $answer.", categoryLabel = "OFFLINE_MATH")
        }

        // C. Quick Voice Note ("note likho ...", "remember ...")
        val noteMatch = Regex("^(?:note\\s+likho|save\\s+note|quick\\s+note|note\\s+karo|yaad\\s+rakhna|remember\\s+that|remember)\\s+(.+)$")
            .find(lower)
        if (noteMatch != null) {
            val body = utterance.substring(utterance.length - noteMatch.groupValues[1].length).trim()
            if (body.isNotBlank()) {
                repository.addQuickNote("Voice Note", body)
                return HeadlessExecutionResult(true, "Note saved: $body", categoryLabel = "QUICK_NOTE")
            }
        }

        // D. Last OTP Paste / Copy ("last otp paste karo", "otp copy karo")
        if (lower.contains("otp") && (lower.contains("paste") || lower.contains("type") || lower.contains("dal") || lower.contains("copy"))) {
            val otp = workingContextMemory.snapshot.value.lastOtpCode
            if (otp.isBlank()) {
                return HeadlessExecutionResult(false, "No recent OTP found in notifications or on screen.", categoryLabel = "OTP_INTEL")
            }
            dailyOsToolkit.copyToClipboard("BUDS AI OTP", otp)
            if (lower.contains("paste") || lower.contains("type") || lower.contains("dal")) {
                val typed = BudsAccessibilityAgentService.executeAction { it.typeText(otp) }
                val msg = if (typed.success) "Pasted OTP $otp into the active box." else "Copied OTP $otp to clipboard."
                return HeadlessExecutionResult(true, msg, categoryLabel = "OTP_INTEL")
            }
            return HeadlessExecutionResult(true, "Copied latest OTP $otp to clipboard.", categoryLabel = "OTP_INTEL")
        }

        // E. Copy screen entity / reply ("copy karo")
        if (lower == "copy karo" || lower == "copy it" || lower == "copy this") {
            val mem = workingContextMemory.snapshot.value
            val clipText = mem.lastOtpCode.ifBlank {
                mem.lastScreenEntities.urls.firstOrNull()
                    ?: mem.lastScreenEntities.phoneNumbers.firstOrNull()
                    ?: mem.lastScreenEntities.emails.firstOrNull()
                    ?: mem.lastAssistantReply
            }
            val out = dailyOsToolkit.copyToClipboard("BUDS AI", clipText)
            return HeadlessExecutionResult(out.success, out.message, categoryLabel = "CLIPBOARD_COPY")
        }

        // F. Split-screen toggle
        if (lower.contains("split screen") || lower.contains("split-screen")) {
            val out = BudsAccessibilityAgentService.executeAction { it.toggleSplitScreen() }
            return HeadlessExecutionResult(out.success, out.message, categoryLabel = "SPLIT_SCREEN")
        }

        // G. Deep OS settings: Location, Screen Timeout, Silent/Vibrate/Normal Ringer, App Info
        if (lower.contains("location") || lower.contains("gps")) {
            val turnOff = lower.contains("off") || lower.contains("band")
            val turnOn = lower.contains("on") || lower.contains("chalu")
            if (turnOff || turnOn) {
                val out = deviceSettingsController.setLocationEnabled(turnOn)
                return HeadlessExecutionResult(out.success, out.message, categoryLabel = "LOCATION_TOGGLE")
            }
        }
        if (lower.contains("screen timeout") || lower.contains("display timeout")) {
            val secs = Regex("(\\d+)\\s*(minute|min|second|sec)").find(lower)?.let { m ->
                val n = m.groupValues[1].toIntOrNull() ?: 60
                if (m.groupValues[2].startsWith("min")) n * 60 else n
            } ?: 60
            val out = deviceSettingsController.setScreenTimeoutSeconds(secs)
            return HeadlessExecutionResult(out.success, out.message, categoryLabel = "SCREEN_TIMEOUT")
        }
        if (lower.contains("silent mode") || lower == "phone silent karo" || lower == "silent karo") {
            val out = deviceSettingsController.setRingerMode(AudioManager.RINGER_MODE_SILENT)
            return HeadlessExecutionResult(out.success, out.message, categoryLabel = "RINGER_MODE")
        }
        if (lower.contains("vibrate mode") || lower == "phone vibrate karo") {
            val out = deviceSettingsController.setRingerMode(AudioManager.RINGER_MODE_VIBRATE)
            return HeadlessExecutionResult(out.success, out.message, categoryLabel = "RINGER_MODE")
        }
        if (lower.contains("ring mode") || lower.contains("normal mode")) {
            val out = deviceSettingsController.setRingerMode(AudioManager.RINGER_MODE_NORMAL)
            return HeadlessExecutionResult(out.success, out.message, categoryLabel = "RINGER_MODE")
        }
        if (lower.contains("app info") || lower.contains("permissions kholo")) {
            val appQuery = lower.replace(Regex("(open|kholo|app info|permissions|ka|ki|for)"), " ").trim()
            val match = appLauncherEngine.findTopMatches(appQuery, limit = 1).firstOrNull()
            if (match != null) {
                val out = deviceSettingsController.openAppInfoPage(match.packageName, match.label)
                return HeadlessExecutionResult(out.success, out.message, categoryLabel = "APP_INFO")
            }
        }
        if (lower.contains("force stop") || lower.contains("force close")) {
            val appQuery = lower.replace(Regex("(force stop|force close|karo|app)"), " ").trim()
            val match = appLauncherEngine.findTopMatches(appQuery, limit = 1).firstOrNull()
            if (match != null) {
                val out = deviceSettingsController.forceStopApp(match.packageName, match.label)
                return HeadlessExecutionResult(out.success, out.message, categoryLabel = "APP_FORCE_STOP")
            }
        }

        // H. Auto-Scroll Target Hunter ("find and click X" / "dhundo aur click karo X")
        val huntMatch = Regex("^(?:find and click|hunt and click|scroll and click|dhundo aur click karo)\\s+(.+)$").find(lower)
        if (huntMatch != null) {
            val label = huntMatch.groupValues[1].trim()
            val res = BudsAccessibilityAgentService.runAutonomousPlan(
                listOf(AgentStepSpec(kind = AgentStepKind.HUNT_AND_CLICK, targetLabel = label))
            ) { idx, total, desc -> onStepHudUpdate("UI Agent ($idx/$total)", desc) }
            return HeadlessExecutionResult(res.success, res.message, categoryLabel = "AUTONOMOUS_UI_HUNT")
        }

        // I. Match Smart Routine by spoken name (e.g. "Study Mode", "Sleep Mode")
        val routines = repository.getRoutinesSnapshot()
        val matchedRoutine = routines.firstOrNull { r ->
            r.isEnabled && (lower == r.name.lowercase() || lower.contains(r.name.lowercase()) ||
                (r.triggerValue.isNotBlank() && lower.contains(r.triggerValue.lowercase()) && r.triggerType == "MANUAL"))
        }
        if (matchedRoutine != null) {
            val out = executeRoutine(matchedRoutine)
            return HeadlessExecutionResult(out.success, out.message, categoryLabel = "SMART_ROUTINE")
        }

        // J. Match Recorded Macro by spoken name
        val macros = repository.getMacrosSnapshot()
        val matchedMacro = macros.firstOrNull { m ->
            lower == m.normalizedName || lower == "run ${m.normalizedName}" || lower == "${m.normalizedName} chalao"
        }
        if (matchedMacro != null) {
            val out = replayMacro(matchedMacro)
            return HeadlessExecutionResult(out.success, out.message, categoryLabel = "RECORDED_MACRO")
        }

        return null
    }

    private suspend fun executeParsedCommand(
        command: ParsedCommand,
        settings: UserSettings,
        forceBypassConfirmation: Boolean = false,
        forceBypassSingleTargetConfirm: Boolean = false
    ): HeadlessExecutionResult {
        val skipSingleTargetGate = forceBypassConfirmation || forceBypassSingleTargetConfirm
        val hasNotifAccess = permissionManager.isNotificationListenerEnabled()
        val screenOff = isScreenOff()

        return when (command.category) {
            // Screen-Off zero-wake Media Controls via AudioManager.dispatchMediaKeyEvent
            CommandCategory.MEDIA_NEXT -> {
                val out = if (screenOff) {
                    deviceSettingsController.dispatchScreenOffMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, "Next track.")
                } else {
                    mediaAndSearchEngine.next(hasNotifAccess)
                }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.MEDIA_PREVIOUS -> {
                val out = if (screenOff) {
                    deviceSettingsController.dispatchScreenOffMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Previous track.")
                } else {
                    mediaAndSearchEngine.previous(hasNotifAccess)
                }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.MEDIA_PAUSE -> {
                val out = if (screenOff) {
                    deviceSettingsController.dispatchScreenOffMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE, "Paused media.")
                } else {
                    mediaAndSearchEngine.pause(hasNotifAccess)
                }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.MEDIA_PLAY -> {
                val out = if (screenOff) {
                    deviceSettingsController.dispatchScreenOffMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY, "Resumed media.")
                } else {
                    mediaAndSearchEngine.play(hasNotifAccess)
                }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.VOLUME_UP -> {
                val out = mediaAndSearchEngine.volumeUp()
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.VOLUME_DOWN -> {
                val out = mediaAndSearchEngine.volumeDown()
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.VOLUME_SET -> {
                val pct = command.target.toIntOrNull() ?: 60
                val out = deviceSettingsController.setVolumePercent(pct)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.VOLUME_MUTE -> {
                val unmute = command.target.equals("unmute", ignoreCase = true)
                val out = deviceSettingsController.setMuted(!unmute)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }

            CommandCategory.TORCH_ON -> {
                val out = deviceSettingsController.setTorch(true)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.TORCH_OFF -> {
                val out = deviceSettingsController.setTorch(false)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.BRIGHTNESS_SET -> {
                val pct = command.target.toIntOrNull() ?: 60
                val out = deviceSettingsController.setBrightnessPercent(pct)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.WIFI_TOGGLE -> {
                val enable = !command.target.equals("off", ignoreCase = true)
                val out = deviceSettingsController.setWifiEnabled(enable)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.MOBILE_DATA_TOGGLE -> {
                val enable = !command.target.equals("off", ignoreCase = true)
                val out = deviceSettingsController.setMobileDataEnabled(enable)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.BLUETOOTH_TOGGLE -> {
                val enable = !command.target.equals("off", ignoreCase = true)
                val out = deviceSettingsController.setBluetoothEnabled(enable)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.DARK_MODE_TOGGLE -> {
                val enable = !command.target.equals("off", ignoreCase = true)
                val out = deviceSettingsController.setDarkModeEnabled(enable)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.DND_TOGGLE -> {
                val enable = !command.target.equals("off", ignoreCase = true)
                val out = deviceSettingsController.setDoNotDisturb(enable)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.AUTO_ROTATE_TOGGLE -> {
                val enable = !command.target.equals("off", ignoreCase = true)
                val out = deviceSettingsController.setAutoRotateEnabled(enable)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.OPEN_SETTINGS_PAGE -> {
                val out = deviceSettingsController.openSettingsPage(command.target)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }

            CommandCategory.APP_OPEN -> {
                val matches = appLauncherEngine.findTopMatches(command.target, limit = 3)
                if (matches.isEmpty()) {
                    return HeadlessExecutionResult(false, "App '${command.target}' not found on this phone.")
                }
                if (settings.alwaysAskBeforeOpening && !skipSingleTargetGate) {
                    return HeadlessExecutionResult(
                        success = true,
                        spokenReply = "",
                        pendingConfirmation = PendingConfirmationTarget.AppLaunch(matches, 0, command.target),
                        shouldOpenFollowUp = false,
                        categoryLabel = command.category.name
                    )
                }
                val top = matches.first()
                workingContextMemory.recordAppInteraction(top.packageName, top.label)
                repository.recordAppLaunch(top.packageName, top.label)
                val out = smartPlaybackExecutor.executeConfirmedAppLaunch(top, onStopMicAndVad)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }

            CommandCategory.APP_CLOSE -> {
                val match = appLauncherEngine.findMatch(command.target) as? AppMatchResult.ExactMatch
                val out = if (match != null) {
                    deviceSettingsController.forceStopApp(match.app.packageName, match.app.label)
                } else {
                    BudsAccessibilityAgentService.executeAction { it.performHome() }
                }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }

            CommandCategory.APP_DEEP_LINK_SEARCH -> {
                val spec = InstalledAppIndexer.resolveDeepLinkSpec(command.target, command.secondaryPayload, installedAppIndexer.refreshNow())
                if (spec == null) {
                    return HeadlessExecutionResult(false, "Could not resolve deep link for ${command.target}.")
                }
                if (settings.alwaysAskBeforeOpening && !skipSingleTargetGate) {
                    return HeadlessExecutionResult(
                        success = true,
                        spokenReply = "",
                        pendingConfirmation = PendingConfirmationTarget.AppDeepLink(spec),
                        shouldOpenFollowUp = false,
                        categoryLabel = command.category.name
                    )
                }
                val out = installedAppIndexer.launchDeepLink(spec)
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }

            CommandCategory.YOUTUBE_SEARCH -> {
                val query = command.target.ifBlank { command.rawText }
                val videos = youTubeSmartSearchEngine.searchBestMatches(query, limit = 6).topCandidates
                if (videos.isNotEmpty() && (videos.size > 1 || (settings.alwaysAskBeforeOpening && !skipSingleTargetGate)) && !forceBypassConfirmation) {
                    workingContextMemory.recordRankedYouTubeOptions(videos, selectedIndex = -1)
                    return HeadlessExecutionResult(
                        success = true,
                        spokenReply = "",
                        coPilotPayload = CoPilotLaunchPayload.YouTubeOptions(query, videos),
                        shouldOpenFollowUp = false,
                        categoryLabel = command.category.name
                    )
                }
                if (settings.alwaysAskBeforeOpening && !skipSingleTargetGate) {
                    return HeadlessExecutionResult(
                        success = true,
                        spokenReply = "",
                        pendingConfirmation = PendingConfirmationTarget.YouTubeFallbackSearch(query),
                        shouldOpenFollowUp = false,
                        categoryLabel = command.category.name
                    )
                }
                val out = if (videos.isNotEmpty()) {
                    workingContextMemory.recordRankedYouTubeOptions(videos, selectedIndex = 0)
                    workingContextMemory.recordMediaPlay(videos.first().title)
                    smartPlaybackExecutor.executeConfirmedVideoPlayback(
                        video = videos.first(),
                        preferredPlayer = settings.preferredVideoPlayer,
                        keepNewPipeAlive = settings.keepNewPipeAlive,
                        wakeScreenForOfficialYouTube = settings.wakeScreenForOfficialYouTube,
                        onStopMicAndVad = onStopMicAndVad
                    )
                } else {
                    mediaAndSearchEngine.searchYouTube(query)
                }
                HeadlessExecutionResult(out.success, out.message, shouldOpenFollowUp = false, categoryLabel = command.category.name)
            }

            CommandCategory.LOCAL_FILE_OPEN, CommandCategory.PDF_OPEN -> {
                val query = command.target.ifBlank { command.rawText }
                val matches = localSmartFileIndexer.findBestMatches(query, command.fileTypeHint, limit = 6)
                if (matches.isEmpty()) {
                    return HeadlessExecutionResult(false, "No local file matching '$query' found.")
                }
                if ((matches.size > 1 || (settings.alwaysAskBeforeOpening && !skipSingleTargetGate)) && !forceBypassConfirmation) {
                    return HeadlessExecutionResult(
                        success = true,
                        spokenReply = "",
                        coPilotPayload = CoPilotLaunchPayload.LocalFileOptions(query, matches),
                        shouldOpenFollowUp = false,
                        categoryLabel = command.category.name
                    )
                }
                val top = matches.first().file
                workingContextMemory.recordFoundLocalFile(top, pageIndex = 0)
                val ok = localSmartFileIndexer.openExternalFileViewer(top)
                HeadlessExecutionResult(ok, if (ok) "Opened ${top.displayName}." else "Could not open ${top.displayName}.")
            }

            CommandCategory.LOCAL_SONG_PLAY -> {
                val query = command.target.ifBlank { command.rawText }
                val songs = localSmartFileIndexer.findBestLocalSongs(query, limit = 3)
                if (songs.isEmpty()) {
                    return HeadlessExecutionResult(false, "No local song matching '$query' found.")
                }
                if (settings.alwaysAskBeforeOpening && !skipSingleTargetGate) {
                    return HeadlessExecutionResult(
                        success = true,
                        spokenReply = "",
                        pendingConfirmation = PendingConfirmationTarget.LocalSong(songs, 0, query),
                        shouldOpenFollowUp = false,
                        categoryLabel = command.category.name
                    )
                }
                val out = smartPlaybackExecutor.executeConfirmedLocalSongPlayback(songs.first().file, onStopMicAndVad)
                HeadlessExecutionResult(out.success, out.message, shouldOpenFollowUp = false)
            }

            CommandCategory.DIAL_CALL -> {
                val rawTarget = command.target.trim()
                val digits = rawTarget.filter { it.isDigit() || it == '+' }
                if (digits.length >= 3) {
                    val out = dailyOsToolkit.openDialer(digits)
                    HeadlessExecutionResult(out.success, out.message, shouldOpenFollowUp = false)
                } else {
                    val contact = dailyOsToolkit.findBestContact(rawTarget)
                    if (contact != null) {
                        workingContextMemory.recordContact(contact.displayName, contact.phoneNumber)
                        val out = dailyOsToolkit.openDialer(contact.phoneNumber, contact.displayName)
                        HeadlessExecutionResult(out.success, out.message, shouldOpenFollowUp = false)
                    } else {
                        HeadlessExecutionResult(false, "Contact '$rawTarget' not found (check Contacts permission).")
                    }
                }
            }

            // Accessibility UI actions
            CommandCategory.UI_CLICK -> {
                val res = BudsAccessibilityAgentService.runAutonomousPlan(
                    listOf(AgentStepSpec(kind = AgentStepKind.HUNT_AND_CLICK, targetLabel = command.target))
                ) { idx, total, desc -> onStepHudUpdate("UI Agent ($idx/$total)", desc) }
                HeadlessExecutionResult(res.success, res.message, categoryLabel = command.category.name)
            }
            CommandCategory.UI_TYPE -> {
                val out = BudsAccessibilityAgentService.executeAction { it.typeText(command.target) }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.UI_SCROLL_DOWN -> {
                val out = BudsAccessibilityAgentService.executeAction { it.scrollDown() }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.UI_SCROLL_UP -> {
                val out = BudsAccessibilityAgentService.executeAction { it.scrollUp() }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.UI_BACK -> {
                val out = BudsAccessibilityAgentService.executeAction { it.pressBack() }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.UI_HOME -> {
                val out = BudsAccessibilityAgentService.executeAction { it.performHome() }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.UI_RECENTS -> {
                val out = BudsAccessibilityAgentService.executeAction { it.openRecents() }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.UI_NOTIFICATIONS -> {
                val out = BudsAccessibilityAgentService.executeAction { it.openNotifications() }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.UI_SCREENSHOT -> {
                val out = BudsAccessibilityAgentService.executeAction { it.takeScreenshot() }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.UI_READ_SCREEN -> {
                val out = BudsAccessibilityAgentService.executeAction { it.readScreenSummary() }
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }

            CommandCategory.GOOGLE_SEARCH -> {
                val out = mediaAndSearchEngine.searchGoogle(command.target.ifBlank { command.rawText })
                HeadlessExecutionResult(out.success, out.message, categoryLabel = command.category.name)
            }
            CommandCategory.TELL_TIME -> {
                val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                HeadlessExecutionResult(true, "The time is $timeStr.", categoryLabel = command.category.name)
            }
            CommandCategory.TELL_DATE -> {
                val dateStr = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date())
                HeadlessExecutionResult(true, "Today is $dateStr.", categoryLabel = command.category.name)
            }
            CommandCategory.BATTERY_STATUS -> {
                val power = devicePowerMonitor.refresh()
                val mode = if (power.isCharging) "charging" else "on battery"
                HeadlessExecutionResult(true, "Battery is ${power.batteryPercent} percent, $mode.", categoryLabel = command.category.name)
            }

            else -> HeadlessExecutionResult(
                success = false,
                spokenReply = "Command '${command.rawText}' wasn't matched. Try a custom shortcut, app, file, setting, or media command.",
                categoryLabel = command.category.name
            )
        }
    }

    private fun buildShortcutConfirmationTarget(shortcut: VoiceShortcutEntity): PendingConfirmationTarget? {
        return when (ShortcutTargetType.fromString(shortcut.targetType)) {
            ShortcutTargetType.APP_LAUNCH -> {
                val label = shortcut.targetLabel.ifBlank { shortcut.targetValue }
                PendingConfirmationTarget.AppLaunch(
                    candidates = listOf(
                        InstalledAppInfo(
                            label = label,
                            packageName = shortcut.targetValue,
                            normalizedLabel = label.lowercase()
                        )
                    ),
                    activeIndex = 0,
                    spokenQuery = shortcut.triggerPhrase
                )
            }
            ShortcutTargetType.YOUTUBE_PLAY -> PendingConfirmationTarget.YouTubeFallbackSearch(shortcut.targetValue)
            else -> PendingConfirmationTarget.SensitiveSettingChange(
                settingLabel = "Shortcut '${shortcut.triggerPhrase}' -> ${shortcut.targetLabel}",
                command = ParsedCommand(CommandCategory.HELP, shortcut.triggerPhrase)
            )
        }
    }

    private suspend fun openLocalShortcutFile(shortcut: VoiceShortcutEntity): ActionOutcome {
        val rawVal = shortcut.targetValue.trim()
        if (rawVal.startsWith("content://") || rawVal.startsWith("file://")) {
            val ok = runCatching {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(rawVal), shortcut.extraPayload.ifBlank { "*/*" })
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                appContext.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) {
                workingContextMemory.recordFileAccess(shortcut.targetLabel, rawVal)
                return ActionOutcome(true, "Opened ${shortcut.targetLabel}.")
            }
        }
        val matches = localSmartFileIndexer.findBestMatches(rawVal, limit = 1)
        val first = matches.firstOrNull()?.file
            ?: return ActionOutcome(false, "File '${shortcut.targetLabel}' not found.")
        workingContextMemory.recordFileAccess(first.displayName, first.uriString)
        val ok = localSmartFileIndexer.openExternalFileViewer(first)
        return if (ok) ActionOutcome(true, "Opened ${first.displayName}.") else ActionOutcome(false, "Could not open ${first.displayName}.")
    }

    private suspend fun executeSystemSettingKeyword(keyword: String, payload: String): ActionOutcome {
        val k = keyword.trim().lowercase()
        return when (k) {
            "wifi_on" -> deviceSettingsController.setWifiEnabled(true)
            "wifi_off" -> deviceSettingsController.setWifiEnabled(false)
            "bluetooth_on" -> deviceSettingsController.setBluetoothEnabled(true)
            "bluetooth_off" -> deviceSettingsController.setBluetoothEnabled(false)
            "torch_on" -> deviceSettingsController.setTorch(true)
            "torch_off" -> deviceSettingsController.setTorch(false)
            "dnd_on" -> deviceSettingsController.setDoNotDisturb(true)
            "dnd_off" -> deviceSettingsController.setDoNotDisturb(false)
            "dark_mode_on" -> deviceSettingsController.setDarkModeEnabled(true)
            "dark_mode_off" -> deviceSettingsController.setDarkModeEnabled(false)
            "location_on" -> deviceSettingsController.setLocationEnabled(true)
            "location_off" -> deviceSettingsController.setLocationEnabled(false)
            "split_screen" -> BudsAccessibilityAgentService.executeAction { it.toggleSplitScreen() }
            "silent_mode" -> deviceSettingsController.setRingerMode(AudioManager.RINGER_MODE_SILENT)
            "vibrate_mode" -> deviceSettingsController.setRingerMode(AudioManager.RINGER_MODE_VIBRATE)
            "normal_mode" -> deviceSettingsController.setRingerMode(AudioManager.RINGER_MODE_NORMAL)
            "brightness" -> deviceSettingsController.setBrightnessPercent(payload.toIntOrNull() ?: 60)
            "volume" -> deviceSettingsController.setVolumePercent(payload.toIntOrNull() ?: 60)
            else -> deviceSettingsController.openSettingsPage(k)
        }
    }
}
