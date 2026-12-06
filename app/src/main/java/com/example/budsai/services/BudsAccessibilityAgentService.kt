package com.example.budsai.services

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.example.budsai.BudsAiApplication
import com.example.budsai.core.copilot.CoPilotOptionItem
import com.example.budsai.features.automation.AgentLoopResult
import com.example.budsai.features.automation.AgentStepSpec
import com.example.budsai.features.automation.AutonomousUiAgentLoop
import com.example.budsai.features.automation.UiActionExecutor
import com.example.budsai.features.media.ActionOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AccessibilityAgentState(
    val isConnected: Boolean = false,
    val activePackageName: String = "",
    val lastActionSummary: String = "Opt-in OFF — enable in Android Accessibility Settings to control inside apps & unlock Volume Key headless trigger."
)

/**
 * Pure, testable Volume Key hardware trigger detector (works Screen ON & OFF):
 * - Detects a 500ms long-press on Volume Up or Volume Down
 * - OR a quick double-press within 380ms
 */
class VolumeKeyTriggerDetector(
    private val longPressThresholdMs: Long = 500L,
    private val doublePressWindowMs: Long = 380L
) {
    private var lastKeyDownTimeMs = 0L
    private var lastKeyUpTimeMs = 0L
    private var lastKeyCode = -1
    private var longPressConsumed = false

    fun onKeyDown(keyCode: Int, nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false
        }
        if (lastKeyCode != keyCode || (nowMs - lastKeyDownTimeMs) > 1_200L) {
            lastKeyDownTimeMs = nowMs
            longPressConsumed = false
        }
        lastKeyCode = keyCode
        return false
    }

    fun checkLongPressElapsed(keyCode: Int, nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (keyCode != lastKeyCode || longPressConsumed || lastKeyDownTimeMs == 0L) return false
        if ((nowMs - lastKeyDownTimeMs) >= longPressThresholdMs) {
            longPressConsumed = true
            return true
        }
        return false
    }

    fun onKeyUp(keyCode: Int, nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false
        }
        if (longPressConsumed) {
            longPressConsumed = false
            lastKeyUpTimeMs = 0L
            return false
        }
        val heldDuration = nowMs - lastKeyDownTimeMs
        if (heldDuration >= longPressThresholdMs) {
            lastKeyUpTimeMs = 0L
            return true
        }
        val isDoublePress = (keyCode == lastKeyCode && lastKeyUpTimeMs > 0L && (nowMs - lastKeyUpTimeMs) <= doublePressWindowMs)
        lastKeyUpTimeMs = if (isDoublePress) 0L else nowMs
        lastKeyCode = keyCode
        return isDoublePress
    }
}

/**
 * 100% opt-in Co-Host Headless Trigger Daemon & In-App UI Automation Agent (`AccessibilityService`).
 *
 * Because Android OS binds and restarts enabled Accessibility Services independently of the app's
 * Activity task, hardware button triggers (Volume key), the `TYPE_ACCESSIBILITY_OVERLAY` Floating HUD,
 * Seekho Macro recording, and autonomous Observe->Think->Act->Verify UI execution stay alive even
 * when BUDS AI is completely swiped away from Recent Apps.
 */
class BudsAccessibilityAgentService : AccessibilityService() {

    private var actionExecutor: UiActionExecutor? = null
    private var floatingHud: HeadlessFloatingHud? = null
    private var setOfMarkOverlay: SetOfMarkOverlayManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val volumeTriggerDetector = VolumeKeyTriggerDetector()
    private var pendingLongPressRunnable: Runnable? = null

    private val budsApp: BudsAiApplication?
        get() = applicationContext as? BudsAiApplication

    override fun onServiceConnected() {
        super.onServiceConnected()
        actionExecutor = UiActionExecutor(this)
        floatingHud = HeadlessFloatingHud(this)
        setOfMarkOverlay = SetOfMarkOverlayManager(this)
        activeService = this
        _agentState.value = _agentState.value.copy(
            isConnected = true,
            lastActionSummary = "Headless Accessibility Daemon active — Volume Key trigger, Set-of-Mark Overlays, Floating HUD & UI Agent ready."
        )
        budsApp?.headlessRuntime?.onAccessibilityDaemonConnected()
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return super.onKeyEvent(event)
        val keyCode = event.keyCode
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyEvent(event)
        }

        val runtime = budsApp?.headlessRuntime ?: return super.onKeyEvent(event)
        if (!runtime.isVolumeKeyTriggerArmed()) return super.onKeyEvent(event)

        val now = SystemClock.elapsedRealtime()
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    volumeTriggerDetector.onKeyDown(keyCode, now)
                    cancelPendingLongPress()
                    val runnable = Runnable {
                        if (volumeTriggerDetector.checkLongPressElapsed(keyCode, SystemClock.elapsedRealtime())) {
                            runtime.triggerHeadlessOnDemandCapture(source = "Volume Key Long-Press")
                        }
                    }
                    pendingLongPressRunnable = runnable
                    mainHandler.postDelayed(runnable, 510L)
                }
            }
            KeyEvent.ACTION_UP -> {
                cancelPendingLongPress()
                if (volumeTriggerDetector.onKeyUp(keyCode, now)) {
                    runtime.triggerHeadlessOnDemandCapture(source = "Volume Key Double-Press")
                    return true
                }
            }
        }
        return super.onKeyEvent(event)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }.orEmpty()
        if (pkg.isNotEmpty() && pkg != _agentState.value.activePackageName) {
            _agentState.value = _agentState.value.copy(activePackageName = pkg)
            // Zero-leak guarantee: auto-clear Set-of-Mark badges whenever switching foreground apps
            if (setOfMarkOverlay?.activeBadgeCount ?: 0 > 0) {
                setOfMarkOverlay?.clear()
            }
            if (pkg != packageName) {
                budsApp?.headlessRuntime?.onForegroundAppChanged(pkg)
            }
        }
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED && (setOfMarkOverlay?.activeBadgeCount ?: 0) > 0) {
            setOfMarkOverlay?.clear()
        }

        // Feed Seekho Macro Recorder when user is actively demonstrating a workflow
        val macroEngine = budsApp?.macroAndRoutineEngine
        if (macroEngine != null && macroEngine.recorderState.value.isRecording && pkg != packageName) {
            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                    val label = event.text?.joinToString(" ")?.trim().orEmpty()
                        .ifBlank { event.contentDescription?.toString()?.trim().orEmpty() }
                    if (label.isNotEmpty()) {
                        macroEngine.recordClickEvent(pkg, label)
                    }
                }
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                    val typed = event.text?.joinToString(" ")?.trim().orEmpty()
                    if (typed.isNotEmpty()) {
                        macroEngine.recordTypeEvent(pkg, typed)
                    }
                }
                AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                    macroEngine.recordScrollEvent(pkg, isDown = true)
                }
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        clearInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearInstance()
        super.onDestroy()
    }

    private fun cancelPendingLongPress() {
        pendingLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingLongPressRunnable = null
    }

    private fun clearInstance() {
        cancelPendingLongPress()
        setOfMarkOverlay?.clear()
        setOfMarkOverlay = null
        floatingHud?.dismiss()
        floatingHud = null
        if (activeService === this) {
            activeService = null
        }
        actionExecutor = null
        _agentState.value = _agentState.value.copy(
            isConnected = false,
            lastActionSummary = "In-App Accessibility Agent disabled."
        )
    }

    companion object {
        @Volatile
        private var activeService: BudsAccessibilityAgentService? = null

        private val _agentState = MutableStateFlow(AccessibilityAgentState())
        val agentState: StateFlow<AccessibilityAgentState> = _agentState.asStateFlow()

        fun isConnected(): Boolean = activeService != null

        fun executeAction(block: (UiActionExecutor) -> ActionOutcome): ActionOutcome {
            val svc = activeService
            val exec = svc?.actionExecutor
            if (svc == null || exec == null) {
                return ActionOutcome(
                    success = false,
                    message = "In-App Accessibility Agent is OFF. Enable 'BUDS AI In-App Voice Agent' in Control Center to click, type, or scroll inside apps."
                )
            }
            val outcome = runCatching { block(exec) }.getOrElse {
                ActionOutcome(false, "In-app action interrupted: ${it.localizedMessage ?: "Window unavailable"}")
            }
            _agentState.value = _agentState.value.copy(lastActionSummary = outcome.message)
            return outcome
        }

        suspend fun runAutonomousPlan(
            steps: List<AgentStepSpec>,
            onStepProgress: ((stepIndex: Int, total: Int, description: String) -> Unit)? = null
        ): AgentLoopResult {
            val exec = activeService?.actionExecutor ?: return AgentLoopResult(
                success = false,
                completedSteps = 0,
                totalSteps = steps.size,
                message = "In-App Accessibility Agent is OFF. Enable it in Accessibility Settings for autonomous multi-step execution."
            )
            val loop = AutonomousUiAgentLoop(exec)
            val result = loop.executePlan(steps = steps, onStepProgress = onStepProgress)
            _agentState.value = _agentState.value.copy(lastActionSummary = result.message)
            return result
        }

        fun showFloatingHud(
            payload: FloatingHudPayload,
            autoDismissAfterMs: Long = 0L,
            onApprove: (() -> Unit)? = null,
            onNext: (() -> Unit)? = null,
            onStop: (() -> Unit)? = null,
            onSelectOption: ((Int) -> Unit)? = null,
            onReaderPauseResume: (() -> Unit)? = null,
            onReaderNextPage: (() -> Unit)? = null,
            onReaderCopy: (() -> Unit)? = null,
            onRetry: (() -> Unit)? = null,
            onSetupAction: (() -> Unit)? = null
        ): Boolean {
            val hud = activeService?.floatingHud ?: return false
            hud.show(
                payload = payload,
                autoDismissAfterMs = autoDismissAfterMs,
                onApprove = onApprove,
                onNext = onNext,
                onStop = onStop,
                onSelectOption = onSelectOption,
                onReaderPauseResume = onReaderPauseResume,
                onReaderNextPage = onReaderNextPage,
                onReaderCopy = onReaderCopy,
                onRetry = onRetry,
                onSetupAction = onSetupAction
            )
            return true
        }

        fun dismissFloatingHud() {
            activeService?.floatingHud?.dismiss()
        }

        fun showSetOfMarkBadges(options: List<CoPilotOptionItem>): Boolean {
            val overlay = activeService?.setOfMarkOverlay ?: return false
            overlay.showBadges(options)
            return true
        }

        fun clearSetOfMarkBadges() {
            activeService?.setOfMarkOverlay?.clear()
        }

        fun <T> runWithExecutor(block: (UiActionExecutor) -> T): T? {
            val exec = activeService?.actionExecutor ?: return null
            return runCatching { block(exec) }.getOrNull()
        }

        fun openAccessibilitySettings(context: Context): Boolean = runCatching {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
