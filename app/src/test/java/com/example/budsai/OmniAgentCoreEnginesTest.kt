package com.example.budsai

import android.os.Build
import android.view.KeyEvent
import com.example.budsai.core.agent.HeadlessAgentRuntime
import com.example.budsai.core.ai.HybridAiBrainEngine
import com.example.budsai.core.command.CustomVoiceShortcutEngine
import com.example.budsai.core.command.DirectCommandShield
import com.example.budsai.core.command.NaturalLanguageCommandEngine
import com.example.budsai.core.command.ShortcutTargetType
import com.example.budsai.core.command.WorkingContextMemory
import com.example.budsai.core.system.OemAutoStartHelper
import com.example.budsai.data.database.VoiceShortcutEntity
import com.example.budsai.data.preferences.ActivationMode
import com.example.budsai.data.preferences.UserSettings
import com.example.budsai.features.automation.AgentStepKind
import com.example.budsai.features.automation.AgentStepSpec
import com.example.budsai.features.automation.AutonomousUiAgentLoop
import com.example.budsai.features.automation.MacroAndRoutineEngine
import com.example.budsai.features.automation.RoutineTriggerType
import com.example.budsai.features.automation.SafetyGuardrailPolicy
import com.example.budsai.features.automation.ScreenGraphSnapshot
import com.example.budsai.features.automation.UiAgentDriver
import com.example.budsai.features.automation.UiNodeSnapshot
import com.example.budsai.features.media.ActionOutcome
import com.example.budsai.features.toolkit.DailyOsToolkit
import com.example.budsai.services.BootRecoveryAction
import com.example.budsai.services.BootRecoveryPolicy
import com.example.budsai.services.VolumeKeyTriggerDetector
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Comprehensive JVM unit tests verifying all BUDS AI Omni-Agent subsystems:
 * - Zero-Wake-Word defaults & bounded WakeLock invariants
 * - Priority #0 Custom Voice Shortcuts (A-Z / 0-9 English+Hindi phonetics, Isolated Utterance Guard,
 *   Speak-to-Teach aliases, conflict warnings, JSON backup/restore)
 * - Mode 2 DirectCommandShield (instant barge-in, >=0.82 confidence, Pocket & Low Battery <=15% Guards)
 * - Volume Key hardware trigger detector (long-press & double-press)
 * - Autonomous UI Agent Loop (Observe->Think->Act->Verify, Auto-Scroll Target Hunter, loop-breaker,
 *   and Hard Safety Guardrails blocking Pay/UPI/Delete/Uninstall/Reset/Banking/FLAG_SECURE)
 * - WorkingContextMemory anaphora & OTP/phone/URL/email extraction
 * - DailyOsToolkit (alarms, timers, fuzzy contacts, offline math)
 * - Seekho Macro Recorder & Event-Driven Smart Routines
 * - Optional Hybrid AI Brain (OFF by default, <0.50 gate, OTP/password/card/banking redaction)
 * - OEM Auto-Start Keep-Alive & Android 14+ BootRecoveryPolicy
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OmniAgentCoreEnginesTest {

    private val commandEngine = NaturalLanguageCommandEngine()

    private fun sampleShortcut(
        id: Long = 1L,
        trigger: String,
        targetType: ShortcutTargetType = ShortcutTargetType.APP_LAUNCH,
        targetValue: String = "com.whatsapp",
        targetLabel: String = "WhatsApp",
        learnedAliasesCsv: String = "",
        allowInHandsFreeMode: Boolean = true,
        requireConfirmation: Boolean = false
    ) = VoiceShortcutEntity(
        id = id,
        triggerPhrase = trigger,
        normalizedTrigger = CustomVoiceShortcutEngine.normalizeTrigger(trigger),
        learnedAliasesCsv = learnedAliasesCsv,
        targetType = targetType.name,
        targetValue = targetValue,
        targetLabel = targetLabel,
        requireConfirmation = requireConfirmation,
        allowInHandsFreeMode = allowInHandsFreeMode
    )

    @Test
    fun defaults_areZeroIdleMic_headlessArmed_hybridBrainOff_wakeLockBounded12s() {
        val defaults = UserSettings()
        assertEquals(ActivationMode.ON_DEMAND_ZERO_MIC, defaults.activationMode)
        assertTrue(defaults.headlessDaemonArmed)
        assertFalse(defaults.excludeFromRecents)
        assertFalse(defaults.shakeTriggerEnabled)
        assertFalse(defaults.proximityWaveTriggerEnabled)
        assertFalse(defaults.hybridAiBrainEnabled)
        assertTrue(defaults.pocketGuardEnabled)
        assertTrue(defaults.lowBatteryGuardEnabled)
        assertTrue(HeadlessAgentRuntime.CAPTURE_WAKE_LOCK_MAX_MS <= 12_000L)
    }

    @Test
    fun priorityZeroShortcuts_phoneticExpansion_andIsolatedUtteranceGuard() {
        val shortcuts = listOf(
            sampleShortcut(id = 1L, trigger = "W", targetValue = "com.whatsapp", targetLabel = "WhatsApp"),
            sampleShortcut(id = 2L, trigger = "Z", targetType = ShortcutTargetType.LOCAL_FILE, targetValue = "Zoology.pdf", targetLabel = "Zoology PDF"),
            sampleShortcut(id = 3L, trigger = "1", targetType = ShortcutTargetType.ROUTINE, targetValue = "routine_study_mode", targetLabel = "Study Mode")
        )

        // Exact & English/Hindi phonetic forms fire when isolated
        assertEquals("WhatsApp", CustomVoiceShortcutEngine.matchPriorityZero(listOf("W"), shortcuts)?.shortcut?.targetLabel)
        assertEquals("WhatsApp", CustomVoiceShortcutEngine.matchPriorityZero(listOf("Double U"), shortcuts)?.shortcut?.targetLabel)
        assertEquals("WhatsApp", CustomVoiceShortcutEngine.matchPriorityZero(listOf("डब्ल्यू"), shortcuts)?.shortcut?.targetLabel)
        assertEquals("WhatsApp", CustomVoiceShortcutEngine.matchPriorityZero(listOf("W kholo"), shortcuts)?.shortcut?.targetLabel)
        assertEquals("WhatsApp", CustomVoiceShortcutEngine.matchPriorityZero(listOf("open w"), shortcuts)?.shortcut?.targetLabel)
        assertEquals("Zoology PDF", CustomVoiceShortcutEngine.matchPriorityZero(listOf("Zed"), shortcuts)?.shortcut?.targetLabel)
        assertEquals("Study Mode", CustomVoiceShortcutEngine.matchPriorityZero(listOf("एक"), shortcuts)?.shortcut?.targetLabel)

        // Isolated Utterance Guard: NEVER fire mid-sentence or on partial results for <=2-char triggers
        assertNull(CustomVoiceShortcutEngine.matchPriorityZero(listOf("Weather today"), shortcuts))
        assertNull(CustomVoiceShortcutEngine.matchPriorityZero(listOf("What time is it"), shortcuts))
        assertNull(CustomVoiceShortcutEngine.matchPriorityZero(listOf("Where is my phone"), shortcuts))
        assertNull(CustomVoiceShortcutEngine.matchPriorityZero(listOf("W"), shortcuts, isPartialResult = true))
        assertNull(CustomVoiceShortcutEngine.matchPriorityZero(listOf("Double U"), shortcuts, isPartialResult = true))
    }

    @Test
    fun shortcuts_speakToTeachAliases_conflictWarnings_handsFreeFilter_andJsonRoundTrip() {
        val merged = CustomVoiceShortcutEngine.mergeLearnedAliases("dablu", listOf("Dablu", "Wapp", "waap"))
        assertEquals("dablu,wapp,waap", merged)

        val s1 = sampleShortcut(id = 10L, trigger = "W", learnedAliasesCsv = merged, allowInHandsFreeMode = false)
        val s2 = sampleShortcut(id = 11L, trigger = "Bio", targetLabel = "Biology Notes", allowInHandsFreeMode = true)

        // Learned alias matches on-demand, blocked in hands-free when allowInHandsFreeMode=false
        val onDemandMatch = CustomVoiceShortcutEngine.matchPriorityZero(listOf("waap"), listOf(s1), isHandsFreeMode = false)
        assertNotNull(onDemandMatch)
        assertTrue(onDemandMatch!!.viaLearnedAlias)
        assertNull(CustomVoiceShortcutEngine.matchPriorityZero(listOf("waap"), listOf(s1), isHandsFreeMode = true))

        // Conflict detection catches phonetic collision ("double u" vs "W") and reserved word ("stop")
        val phoneticConflict = CustomVoiceShortcutEngine.detectConflicts("double u", existingShortcuts = listOf(s1))
        assertTrue(phoneticConflict.isNotEmpty())
        val reservedConflict = CustomVoiceShortcutEngine.detectConflicts("stop", existingShortcuts = emptyList())
        assertTrue(reservedConflict.isNotEmpty())

        // JSON backup/restore round-trip
        val json = CustomVoiceShortcutEngine.exportShortcutsToJson(listOf(s1, s2))
        val restored = CustomVoiceShortcutEngine.importShortcutsFromJson(json)
        assertEquals(2, restored.size)
        assertEquals("W", restored[0].triggerPhrase)
        assertEquals("dablu,wapp,waap", restored[0].learnedAliasesCsv)
        assertFalse(restored[0].allowInHandsFreeMode)
        assertEquals("Bio", restored[1].triggerPhrase)
    }

    @Test
    fun directCommandShield_instantBargeIn_strictConfidence_andPocketBatteryGuards() {
        // Instant Barge-In Stop works immediately
        assertTrue(DirectCommandShield.isInstantBargeInStop(listOf("Ruko")))
        assertTrue(DirectCommandShield.isInstantBargeInStop(listOf("stop")))
        assertTrue(DirectCommandShield.isInstantBargeInStop(listOf("Cancel")))
        val stopDecision = DirectCommandShield.evaluateDirectUtterance(
            candidates = listOf("ruko"),
            confidenceScores = floatArrayOf(0.95f),
            shortcuts = emptyList(),
            commandEngine = commandEngine
        )
        assertTrue(stopDecision.accepted)
        assertTrue(stopDecision.isBargeInStop)

        // Casual speech is silently rejected
        val casual = DirectCommandShield.evaluateDirectUtterance(
            candidates = listOf("hey bro actually kal dinner ka kya plan hai"),
            confidenceScores = floatArrayOf(0.92f),
            shortcuts = emptyList(),
            commandEngine = commandEngine
        )
        assertFalse(casual.accepted)

        // Clear OS command passes >= 0.82
        val validCmd = DirectCommandShield.evaluateDirectUtterance(
            candidates = listOf("next song"),
            confidenceScores = floatArrayOf(0.95f),
            shortcuts = emptyList(),
            commandEngine = commandEngine
        )
        assertTrue(validCmd.accepted)

        // Pocket Guard suppresses mic when covered & no earbuds, allows when earbuds connected
        val (pocketSuppressed, _) = DirectCommandShield.shouldSuppressHandsFreeMic(
            pocketGuardEnabled = true,
            isProximityNear = true,
            isBluetoothEarbudsConnected = false,
            lowBatteryGuardEnabled = true,
            batteryPercent = 80,
            isCharging = false
        )
        assertTrue(pocketSuppressed)

        val (earbudsOverride, _) = DirectCommandShield.shouldSuppressHandsFreeMic(
            pocketGuardEnabled = true,
            isProximityNear = true,
            isBluetoothEarbudsConnected = true,
            lowBatteryGuardEnabled = true,
            batteryPercent = 80,
            isCharging = false
        )
        assertFalse(earbudsOverride)

        // Low Battery Guard suppresses <=15% when not charging, allows when charging
        val (lowBatSuppressed, _) = DirectCommandShield.shouldSuppressHandsFreeMic(
            pocketGuardEnabled = true,
            isProximityNear = false,
            isBluetoothEarbudsConnected = false,
            lowBatteryGuardEnabled = true,
            batteryPercent = 14,
            isCharging = false
        )
        assertTrue(lowBatSuppressed)

        val (chargingAllowed, _) = DirectCommandShield.shouldSuppressHandsFreeMic(
            pocketGuardEnabled = true,
            isProximityNear = false,
            isBluetoothEarbudsConnected = false,
            lowBatteryGuardEnabled = true,
            batteryPercent = 14,
            isCharging = true
        )
        assertFalse(chargingAllowed)
    }

    @Test
    fun volumeKeyTriggerDetector_detectsLongPressAndDoublePress() {
        val detector = VolumeKeyTriggerDetector(longPressThresholdMs = 500L, doublePressWindowMs = 380L)

        // Long press >= 500ms
        detector.onKeyDown(KeyEvent.KEYCODE_VOLUME_UP, nowMs = 1_000L)
        assertFalse(detector.checkLongPressElapsed(KeyEvent.KEYCODE_VOLUME_UP, nowMs = 1_300L))
        assertTrue(detector.checkLongPressElapsed(KeyEvent.KEYCODE_VOLUME_UP, nowMs = 1_520L))
        // Key up after consumed long-press does NOT re-trigger
        assertFalse(detector.onKeyUp(KeyEvent.KEYCODE_VOLUME_UP, nowMs = 1_600L))

        // Quick double press <= 380ms
        detector.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, nowMs = 3_000L)
        assertFalse(detector.onKeyUp(KeyEvent.KEYCODE_VOLUME_DOWN, nowMs = 3_100L))
        detector.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, nowMs = 3_220L)
        assertTrue(detector.onKeyUp(KeyEvent.KEYCODE_VOLUME_DOWN, nowMs = 3_320L))
    }

    @Test
    fun safetyGuardrails_neverAutoClickPaymentsDeleteUninstallResetOrBankingScreens() {
        assertTrue(SafetyGuardrailPolicy.inspectTarget("Pay ₹500").isBlocked)
        assertTrue(SafetyGuardrailPolicy.inspectTarget("Confirm Payment").isBlocked)
        assertTrue(SafetyGuardrailPolicy.inspectTarget("UPI Transfer").isBlocked)
        assertTrue(SafetyGuardrailPolicy.inspectTarget("Delete Account").isBlocked)
        assertTrue(SafetyGuardrailPolicy.inspectTarget("Uninstall").isBlocked)
        assertTrue(SafetyGuardrailPolicy.inspectTarget("Factory Reset").isBlocked)
        assertTrue(SafetyGuardrailPolicy.inspectTarget("Continue", activePackage = "com.phonepe.app").isBlocked)
        assertTrue(SafetyGuardrailPolicy.inspectTarget("Submit", isFlagSecureWindow = true).isBlocked)

        // Normal safe targets pass
        assertFalse(SafetyGuardrailPolicy.inspectTarget("Search", activePackage = "com.whatsapp").isBlocked)
        assertFalse(SafetyGuardrailPolicy.inspectTarget("Download PDF", activePackage = "com.android.chrome").isBlocked)
    }

    @Test
    fun autonomousUiAgentLoop_autoScrollHunterFindsTarget_breaksLoops_andPausesOnSafety() = runTest {
        var scrollIndex = 0
        var clickedLabel = ""
        val driver = object : UiAgentDriver {
            override fun observeScreen(): ScreenGraphSnapshot {
                val nodes = when (scrollIndex) {
                    0 -> listOf(UiNodeSnapshot(id = 1, text = "Header", viewIdResourceName = "id/header", className = "TextView", isClickable = false))
                    1 -> listOf(UiNodeSnapshot(id = 2, text = "Middle Item", viewIdResourceName = "id/mid", className = "TextView", isClickable = false))
                    else -> listOf(UiNodeSnapshot(id = 3, text = "Open Notes", viewIdResourceName = "id/notes", className = "Button", isClickable = true))
                }
                return ScreenGraphSnapshot("com.example.study", nodes, AutonomousUiAgentLoop.computeTreeHash(nodes))
            }
            override fun clickNode(targetLabel: String): ActionOutcome {
                clickedLabel = targetLabel
                return ActionOutcome(true, "Clicked $targetLabel")
            }
            override fun typeIntoField(text: String, submitSearch: Boolean) = ActionOutcome(true, "Typed $text")
            override fun scrollDown(): ActionOutcome {
                scrollIndex++
                return ActionOutcome(true, "Scrolled")
            }
            override fun scrollUp() = ActionOutcome(true, "Scrolled up")
            override fun pressBack() = ActionOutcome(true, "Back")
        }

        val loop = AutonomousUiAgentLoop(driver)
        val huntResult = loop.executePlan(
            steps = listOf(AgentStepSpec(kind = AgentStepKind.HUNT_AND_CLICK, targetLabel = "Open Notes")),
            stepDelayMs = 0L
        )
        assertTrue(huntResult.success)
        assertEquals("Open Notes", clickedLabel)
        assertEquals(2, scrollIndex)

        // Loop-breaker stops immediately when screen hash does not change
        val stuckDriver = object : UiAgentDriver {
            private val staticNodes = listOf(UiNodeSnapshot(id = 1, text = "Bottom End", viewIdResourceName = "id/end", className = "TextView", isClickable = false))
            var scrolls = 0
            override fun observeScreen() = ScreenGraphSnapshot("com.example.app", staticNodes, AutonomousUiAgentLoop.computeTreeHash(staticNodes))
            override fun clickNode(targetLabel: String) = ActionOutcome(false, "Not found")
            override fun typeIntoField(text: String, submitSearch: Boolean) = ActionOutcome(true, "ok")
            override fun scrollDown(): ActionOutcome { scrolls++; return ActionOutcome(true, "scrolled") }
            override fun scrollUp() = ActionOutcome(true, "ok")
            override fun pressBack() = ActionOutcome(true, "ok")
        }
        val stuckOutcome = AutonomousUiAgentLoop(stuckDriver).huntAndClickTarget("Missing Button", stepDelayMs = 0L)
        assertFalse(stuckOutcome.success)
        assertEquals(1, stuckDriver.scrolls) // Stopped immediately once hash repeated

        // Safety guardrail halts autonomous plan before clicking "Pay Now"
        val safetyResult = loop.executePlan(
            steps = listOf(AgentStepSpec(kind = AgentStepKind.CLICK_TARGET, targetLabel = "Pay Now")),
            stepDelayMs = 0L
        )
        assertFalse(safetyResult.success)
        assertTrue(safetyResult.pausedForSafetyConfirmation)
    }

    @Test
    fun workingContextMemory_dailyOsToolkit_macrosRoutines_andHybridAiPrivacyGuard() {
        // Working Context Memory: OTP/Phone/URL/Email extraction + anaphora resolution
        val memory = WorkingContextMemory()
        memory.recordCommandTurn("play Kesariya on YouTube", "Playing Kesariya")
        memory.recordFileAccess("Zoology_Chapter_4.pdf", "content://zoology")
        val entities = memory.ingestScreenText("Your OTP is 482910. Call +91 9876543210 or visit https://example.org test@mail.com")
        assertTrue(entities.otps.contains("482910"))
        assertTrue(entities.phoneNumbers.isNotEmpty())
        assertTrue(entities.urls.contains("https://example.org"))
        assertTrue(entities.emails.contains("test@mail.com"))
        assertEquals("482910", memory.snapshot.value.lastOtpCode)

        assertEquals("play Kesariya on YouTube", memory.resolveAnaphora("dobara"))
        assertEquals("open Zoology_Chapter_4.pdf", memory.resolveAnaphora("wahi file kholo"))
        assertTrue(memory.resolveAnaphora("screen par jo number hai uspe call karo").startsWith("call "))

        // DailyOsToolkit: Alarm, Timer, Offline Math, Fuzzy Contacts
        val alarm = DailyOsToolkit.parseAlarmSpec("subah 6:30 baje ka alarm lagao")
        assertNotNull(alarm)
        assertEquals(6, alarm!!.hour24)
        assertEquals(30, alarm.minute)

        val timer = DailyOsToolkit.parseTimerSpec("10 minute ka timer lagao")
        assertNotNull(timer)
        assertEquals(600, timer!!.durationSeconds)

        assertEquals("75", DailyOsToolkit.evaluateOfflineMath("500 ka 15 percent"))
        assertEquals("43", DailyOsToolkit.evaluateOfflineMath("25 plus 18"))
        assertEquals("96", DailyOsToolkit.evaluateOfflineMath("12 times 8"))

        val contact = DailyOsToolkit.rankBestContact("Rahool", listOf("Rahul Sharma" to "+919999000011", "Amit" to "+919999000022"))
        assertEquals("Rahul Sharma", contact?.displayName)

        // Seekho Macro Recorder & Routines
        val macroEngine = MacroAndRoutineEngine()
        macroEngine.startRecording("Open Bio")
        macroEngine.recordClickEvent("com.example.reader", "Library")
        macroEngine.recordTypeEvent("com.example.reader", "Biology")
        macroEngine.recordScrollEvent("com.example.reader", isDown = true)
        val savedMacro = macroEngine.stopAndBuildMacro("Open Bio")
        assertNotNull(savedMacro)
        assertEquals(3, savedMacro!!.stepCount)
        assertEquals(3, MacroAndRoutineEngine.deserializeSteps(savedMacro.stepsJson).size)

        val builtIns = MacroAndRoutineEngine.defaultBuiltInRoutines()
        assertTrue(builtIns.size >= 3)
        val btMatches = MacroAndRoutineEngine.findMatchingRoutinesForEvent(builtIns, RoutineTriggerType.EARBUDS_CONNECT, "Buds")
        assertTrue(btMatches.isNotEmpty())

        // Hybrid AI Brain Privacy & Confidence Gate
        assertFalse(
            HybridAiBrainEngine.evaluateEligibility(
                hybridBrainEnabled = false,
                userApiKey = "test-key",
                localCommandConfidence = 0.2f,
                question = "Explain photosynthesis",
                screenContext = "Biology notes"
            ).allowed
        )
        assertFalse(
            HybridAiBrainEngine.evaluateEligibility(
                hybridBrainEnabled = true,
                userApiKey = "test-key",
                localCommandConfidence = 0.85f,
                question = "Open WhatsApp",
                screenContext = ""
            ).allowed
        )
        assertFalse(
            HybridAiBrainEngine.evaluateEligibility(
                hybridBrainEnabled = true,
                userApiKey = "test-key",
                localCommandConfidence = 0.1f,
                question = "Summarize screen",
                screenContext = "Enter UPI PIN for bank balance",
                activePackage = "com.phonepe.app"
            ).allowed
        )
        val allowedDecision = HybridAiBrainEngine.evaluateEligibility(
            hybridBrainEnabled = true,
            userApiKey = "test-key",
            localCommandConfidence = 0.2f,
            question = "My OTP is 987654 and password: secret123, explain this",
            screenContext = "Card 4111 2222 3333 4444"
        )
        assertTrue(allowedDecision.allowed)
        assertFalse(allowedDecision.sanitizedQuestion.contains("987654"))
        assertFalse(allowedDecision.sanitizedQuestion.contains("secret123"))
        assertFalse(allowedDecision.sanitizedScreenContext.contains("4111 2222 3333 4444"))

        // OEM Keep-Alive & Boot Recovery Policy
        assertTrue(OemAutoStartHelper.detectDeviceKeepAliveInfo("vivo").autoStartStepGuide.contains("Vivo"))
        assertTrue(OemAutoStartHelper.detectDeviceKeepAliveInfo("Xiaomi").restrictedSettingsGuide.contains("restricted settings"))
        assertEquals(
            BootRecoveryAction.POST_ONE_TAP_RESUME_NOTIFICATION,
            BootRecoveryPolicy.decide(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                autoStartOnBootEnabled = true,
                wakeWordEnabled = true,
                recordAudioGranted = true,
                isDefaultAssistantActive = false,
                isShizukuAuthorized = false
            )
        )
    }
}
