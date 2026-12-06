package com.example.budsai.features.automation

import com.example.budsai.features.media.ActionOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

data class SafetyCheckResult(
    val isBlocked: Boolean,
    val matchedRule: String = "",
    val reason: String = ""
)

/**
 * Hard Safety Guardrails (NEVER Bypassed).
 *
 * Detects sensitive/destructive UI targets (payments, UPI, delete, uninstall, reset, format)
 * and FLAG_SECURE / banking apps. Whenever triggered, autonomous execution MUST pause and
 * require explicit user confirmation before any click is dispatched.
 */
object SafetyGuardrailPolicy {

    private val destructiveKeywords = listOf(
        "pay now", "confirm payment", "send money", "transfer", "pay", "upi",
        "proceed to pay", "complete payment", "make payment", "authorize",
        "delete", "delete all", "permanently delete", "uninstall", "erase",
        "factory reset", "reset", "format", "wipe", "clear all data",
        "buy now", "place order", "confirm order", "remove account",
        "download apk", "install apk", ".apk", "apk download", "install unknown",
        "पैसे भेजें", "पेमेंट", "डिलीट", "अनइंस्टॉल", "रीसेट"
    )

    private val secureBankingPackages = setOf(
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.csam.icici.bank.imobile",
        "com.sbi.lotusintouch",
        "com.snapwork.hdfc",
        "com.axis.mobile",
        "com.kotak811mobilebankingapp.instantsavings"
    )

    fun inspectTarget(
        targetLabel: String,
        activePackage: String = "",
        isFlagSecureWindow: Boolean = false
    ): SafetyCheckResult {
        if (isFlagSecureWindow) {
            return SafetyCheckResult(
                isBlocked = true,
                matchedRule = "FLAG_SECURE",
                reason = "Hard Safety Guardrail: FLAG_SECURE protected screen detected — explicit user confirmation required."
            )
        }
        val pkgLower = activePackage.trim().lowercase()
        if (pkgLower in secureBankingPackages) {
            return SafetyCheckResult(
                isBlocked = true,
                matchedRule = "BANKING_APP",
                reason = "Hard Safety Guardrail: Banking/UPI app ($activePackage) detected — never auto-clicks without explicit confirmation."
            )
        }

        val norm = targetLabel.trim().lowercase()
        if (norm.isEmpty()) return SafetyCheckResult(false)

        val tokens = norm.split(Regex("[\\s,.;:!?()/_-]+")).filter { it.isNotBlank() }
        for (rule in destructiveKeywords) {
            val matched = if (rule.contains(" ") || rule.startsWith(".")) {
                norm.contains(rule)
            } else {
                rule in tokens || norm == rule
            }
            if (matched) {
                return SafetyCheckResult(
                    isBlocked = true,
                    matchedRule = rule,
                    reason = "Hard Safety Guardrail blocked auto-click on sensitive action \"$targetLabel\" (matched \"$rule\"). Explicit confirmation required."
                )
            }
        }
        return SafetyCheckResult(false)
    }
}

data class ScreenGraphSnapshot(
    val packageName: String,
    val nodes: List<UiNodeSnapshot>,
    val treeHash: Int,
    val isFlagSecure: Boolean = false
)

enum class AgentStepKind {
    CLICK_TARGET,
    HUNT_AND_CLICK,
    TYPE_TEXT,
    SCROLL_DOWN,
    SCROLL_UP,
    BACK,
    WAIT_MS
}

data class AgentStepSpec(
    val kind: AgentStepKind,
    val targetLabel: String = "",
    val textPayload: String = "",
    val submitSearch: Boolean = false,
    val delayAfterMs: Long = 260L,
    val allowConfirmedSensitive: Boolean = false
)

data class AgentLoopResult(
    val success: Boolean,
    val completedSteps: Int,
    val totalSteps: Int,
    val pausedForSafetyConfirmation: Boolean = false,
    val safetyReason: String = "",
    val blockedStep: AgentStepSpec? = null,
    val loopBroken: Boolean = false,
    val timedOut: Boolean = false,
    val message: String
)

/**
 * Interface abstracting Accessibility window observation & actions so [AutonomousUiAgentLoop]
 * is 100% deterministic and JVM unit-testable without an Android emulator.
 */
interface UiAgentDriver {
    fun observeScreen(): ScreenGraphSnapshot
    fun clickNode(targetLabel: String): ActionOutcome
    fun typeIntoField(text: String, submitSearch: Boolean): ActionOutcome
    fun scrollDown(): ActionOutcome
    fun scrollUp(): ActionOutcome
    fun pressBack(): ActionOutcome
}

/**
 * Autonomous "Observe -> Think -> Act -> Verify" Headless UI Agent Loop.
 *
 * Guarantees:
 * - Hard cap of [MAX_STEPS] (8) steps per plan.
 * - Auto-Scroll Target Hunter performs up to [MAX_HUNT_SWIPES] (6) swipes and stops immediately
 *   when the live Screen Graph `treeHash` stops changing (loop-breaker).
 * - Hard Safety Guardrails checked BEFORE every click/hunt step (never bypassed).
 * - Strict plan timeout ([DEFAULT_TIMEOUT_MS]) and cancellation support for Instant Barge-In.
 */
class AutonomousUiAgentLoop(
    private val driver: UiAgentDriver
) {
    suspend fun executePlan(
        steps: List<AgentStepSpec>,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        stepDelayMs: Long = 180L,
        onStepProgress: ((stepIndex: Int, total: Int, description: String) -> Unit)? = null
    ): AgentLoopResult {
        if (steps.isEmpty()) {
            return AgentLoopResult(
                success = false,
                completedSteps = 0,
                totalSteps = 0,
                message = "No steps in agent plan."
            )
        }

        val cappedSteps = steps.take(MAX_STEPS)
        var completed = 0
        var lastHash = 0
        var repeatedHashCount = 0

        val result = withTimeoutOrNull(timeoutMs) {
            for ((index, step) in cappedSteps.withIndex()) {
                // 1. OBSERVE
                val screen = driver.observeScreen()

                // 2. THINK — Hard Safety Guardrail check before any click/hunt action
                if ((step.kind == AgentStepKind.CLICK_TARGET || step.kind == AgentStepKind.HUNT_AND_CLICK) &&
                    !step.allowConfirmedSensitive
                ) {
                    val safety = SafetyGuardrailPolicy.inspectTarget(
                        targetLabel = step.targetLabel,
                        activePackage = screen.packageName,
                        isFlagSecureWindow = screen.isFlagSecure
                    )
                    if (safety.isBlocked) {
                        return@withTimeoutOrNull AgentLoopResult(
                            success = false,
                            completedSteps = completed,
                            totalSteps = cappedSteps.size,
                            pausedForSafetyConfirmation = true,
                            safetyReason = safety.reason,
                            blockedStep = step,
                            message = safety.reason
                        )
                    }
                }

                onStepProgress?.invoke(
                    index + 1,
                    cappedSteps.size,
                    describeStep(step)
                )

                // 3. ACT
                val outcome = when (step.kind) {
                    AgentStepKind.CLICK_TARGET -> driver.clickNode(step.targetLabel)
                    AgentStepKind.HUNT_AND_CLICK -> huntAndClickTarget(
                        targetLabel = step.targetLabel,
                        allowConfirmedSensitive = step.allowConfirmedSensitive,
                        stepDelayMs = stepDelayMs
                    )
                    AgentStepKind.TYPE_TEXT -> driver.typeIntoField(step.textPayload, step.submitSearch)
                    AgentStepKind.SCROLL_DOWN -> driver.scrollDown()
                    AgentStepKind.SCROLL_UP -> driver.scrollUp()
                    AgentStepKind.BACK -> driver.pressBack()
                    AgentStepKind.WAIT_MS -> {
                        delay(step.delayAfterMs.coerceIn(0L, 3_000L))
                        ActionOutcome(true, "Waited.")
                    }
                }

                if (!outcome.success) {
                    return@withTimeoutOrNull AgentLoopResult(
                        success = false,
                        completedSteps = completed,
                        totalSteps = cappedSteps.size,
                        message = outcome.message
                    )
                }

                completed++

                // 4. VERIFY & Loop-breaker
                if (stepDelayMs > 0L && step.kind != AgentStepKind.WAIT_MS) {
                    delay(stepDelayMs)
                }
                val afterScreen = driver.observeScreen()
                if (afterScreen.treeHash != 0 && afterScreen.treeHash == lastHash &&
                    (step.kind == AgentStepKind.SCROLL_DOWN || step.kind == AgentStepKind.SCROLL_UP)
                ) {
                    repeatedHashCount++
                    if (repeatedHashCount >= LOOP_BREAKER_THRESHOLD) {
                        return@withTimeoutOrNull AgentLoopResult(
                            success = completed > 0,
                            completedSteps = completed,
                            totalSteps = cappedSteps.size,
                            loopBroken = true,
                            message = "Stopped scrolling — reached end of screen content."
                        )
                    }
                } else {
                    repeatedHashCount = 0
                }
                lastHash = afterScreen.treeHash
            }

            AgentLoopResult(
                success = true,
                completedSteps = completed,
                totalSteps = cappedSteps.size,
                message = "Completed $completed/${cappedSteps.size} autonomous UI steps."
            )
        }

        return result ?: AgentLoopResult(
            success = false,
            completedSteps = completed,
            totalSteps = cappedSteps.size,
            timedOut = true,
            message = "Autonomous agent stopped safely after timeout."
        )
    }

    /**
     * Auto-Scroll Target Hunter:
     * Inspects the live Screen Graph, clicks target if visible, otherwise scrolls down up to
     * [MAX_HUNT_SWIPES] (6) times and stops immediately if the tree hash stops changing.
     */
    suspend fun huntAndClickTarget(
        targetLabel: String,
        allowConfirmedSensitive: Boolean = false,
        stepDelayMs: Long = 180L
    ): ActionOutcome {
        var previousHash: Int? = null

        for (attempt in 0..MAX_HUNT_SWIPES) {
            val screen = driver.observeScreen()
            if (!allowConfirmedSensitive) {
                val safety = SafetyGuardrailPolicy.inspectTarget(
                    targetLabel = targetLabel,
                    activePackage = screen.packageName,
                    isFlagSecureWindow = screen.isFlagSecure
                )
                if (safety.isBlocked) {
                    return ActionOutcome(false, safety.reason)
                }
            }

            val found = UiNodeMatcher.findBestClickableMatch(targetLabel, screen.nodes)
            if (found != null) {
                if (!allowConfirmedSensitive) {
                    val matchedSafety = SafetyGuardrailPolicy.inspectTarget(
                        targetLabel = found.matchedText,
                        activePackage = screen.packageName,
                        isFlagSecureWindow = screen.isFlagSecure
                    )
                    if (matchedSafety.isBlocked) {
                        return ActionOutcome(false, matchedSafety.reason)
                    }
                }
                return driver.clickNode(found.matchedText)
            }

            // Stop immediately if scrolling produced no tree change
            if (previousHash != null && screen.treeHash == previousHash) {
                return ActionOutcome(
                    success = false,
                    message = "Reached bottom of screen; \"$targetLabel\" was not found."
                )
            }
            previousHash = screen.treeHash

            if (attempt == MAX_HUNT_SWIPES) break

            val scrolled = driver.scrollDown()
            if (!scrolled.success) return scrolled
            if (stepDelayMs > 0L) delay(stepDelayMs)
        }

        return ActionOutcome(
            success = false,
            message = "Could not find \"$targetLabel\" after $MAX_HUNT_SWIPES scroll attempts."
        )
    }

    private fun describeStep(step: AgentStepSpec): String = when (step.kind) {
        AgentStepKind.CLICK_TARGET -> "Tap \"${step.targetLabel}\""
        AgentStepKind.HUNT_AND_CLICK -> "Find & tap \"${step.targetLabel}\""
        AgentStepKind.TYPE_TEXT -> "Type \"${step.textPayload.take(24)}\""
        AgentStepKind.SCROLL_DOWN -> "Scroll down"
        AgentStepKind.SCROLL_UP -> "Scroll up"
        AgentStepKind.BACK -> "Go back"
        AgentStepKind.WAIT_MS -> "Wait"
    }

    companion object {
        const val MAX_STEPS = 8
        const val MAX_HUNT_SWIPES = 6
        const val LOOP_BREAKER_THRESHOLD = 2
        const val DEFAULT_TIMEOUT_MS = 16_000L

        fun computeTreeHash(nodes: List<UiNodeSnapshot>): Int {
            var h = 17
            for (n in nodes.take(80)) {
                if (!n.isVisibleToUser) continue
                h = 31 * h + n.text.hashCode()
                h = 31 * h + n.contentDescription.hashCode()
                h = 31 * h + n.viewIdResourceName.hashCode()
            }
            return h
        }
    }
}
