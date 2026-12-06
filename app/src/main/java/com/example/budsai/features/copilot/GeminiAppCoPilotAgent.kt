package com.example.budsai.features.copilot

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.budsai.core.command.WorkingContextMemory
import com.example.budsai.core.copilot.CoPilotOptionItem
import com.example.budsai.core.copilot.CoPilotOptionPayload
import com.example.budsai.features.applications.InstalledAppIndexer
import com.example.budsai.features.applications.InstalledAppInfo
import com.example.budsai.features.media.ActionOutcome
import com.example.budsai.services.BudsAccessibilityAgentService
import kotlinx.coroutines.delay
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class AiAppSearchIntent(
    val targetAppName: String,
    val preferredPackage: String,
    val query: String
)

enum class GeminiAutomationPhase {
    IDLE,
    LAUNCHING_APP,
    TYPING_PROMPT,
    WAITING_STREAM_COMPLETE,
    ANSWER_READY,
    FAILED
}

data class GeminiCoPilotResult(
    val success: Boolean,
    val phase: GeminiAutomationPhase,
    val extractedAnswer: String,
    val spokenMessage: String,
    val followUpOptions: List<CoPilotOptionItem> = emptyList()
)

/**
 * Driver abstraction so the Gemini Observe-Think-Act streaming-stabilization state machine
 * is 100% deterministic and JVM unit-testable without an Android emulator.
 */
interface GeminiAutomationDriver {
    fun launchTargetAiApp(preferredPackage: String, fallbackAppName: String, query: String): Boolean
    fun typeAndSendPrompt(query: String): ActionOutcome
    fun readCurrentScreenBlocks(): List<String>
}

/**
 * Headless Gemini & AI App Interactive Search Co-Pilot (`"Gemini par <query> search karo"`,
 * `"Gemini se <query> puchho"`, `"ChatGPT par <query> search karo"`).
 *
 * Flow:
 * 1. Launch Gemini (`com.google.android.apps.bard` / installed fallback) headlessly.
 * 2. Locate prompt `EditText` (`Ask Gemini`, `Enter a prompt`, `Message`) via Accessibility,
 *    insert query via `ACTION_SET_TEXT`, and tap Send.
 * 3. Poll Accessibility text every 600ms; detect streaming completion once answer text grows beyond
 *    the prompt and remains unchanged for ~1.8s (3 consecutive polls, max timeout 20s).
 * 4. Extract clean generated answer, store in [WorkingContextMemory], and present interactive
 *    post-answer options (`Follow-up`, `Copy`, `Save to Quick Note`).
 */
class GeminiAppCoPilotAgent(
    private val driver: GeminiAutomationDriver,
    private val workingContextMemory: WorkingContextMemory
) {
    suspend fun runSearchAndReadFlow(
        intent: AiAppSearchIntent,
        launchDelayMs: Long = 1_100L,
        pollIntervalMs: Long = 600L,
        stablePollsRequired: Int = 3,
        maxWaitMs: Long = 20_000L,
        onStatusUpdate: ((String) -> Unit)? = null
    ): GeminiCoPilotResult {
        onStatusUpdate?.invoke("Opening ${intent.targetAppName}...")
        val launched = driver.launchTargetAiApp(intent.preferredPackage, intent.targetAppName, intent.query)
        if (!launched) {
            return GeminiCoPilotResult(
                success = false,
                phase = GeminiAutomationPhase.FAILED,
                extractedAnswer = "",
                spokenMessage = "Could not open ${intent.targetAppName} on this phone."
            )
        }
        if (launchDelayMs > 0L) delay(launchDelayMs)

        // Capture baseline screen blocks before submitting prompt
        val baselineBlocks = driver.readCurrentScreenBlocks()

        onStatusUpdate?.invoke("Asking ${intent.targetAppName}: ${intent.query.take(36)}")
        val typed = driver.typeAndSendPrompt(intent.query)
        if (!typed.success) {
            return GeminiCoPilotResult(
                success = false,
                phase = GeminiAutomationPhase.FAILED,
                extractedAnswer = "",
                spokenMessage = "${intent.targetAppName} khul gaya hai, par prompt box auto-type nahi ho paya. ${typed.message}"
            )
        }

        // Streaming stabilization loop: poll every 600ms, complete when answer text grows & stays stable ~1.8s
        onStatusUpdate?.invoke("Waiting for ${intent.targetAppName} response...")
        var elapsedMs = 0L
        var lastCandidateAnswer = ""
        var stablePolls = 0

        while (elapsedMs < maxWaitMs) {
            if (pollIntervalMs > 0L) delay(pollIntervalMs)
            elapsedMs += pollIntervalMs.coerceAtLeast(1L)

            val currentBlocks = driver.readCurrentScreenBlocks()
            val extracted = extractCleanAiAnswer(
                currentBlocks = currentBlocks,
                baselineBlocks = baselineBlocks,
                submittedQuery = intent.query
            )

            if (extracted.length >= MIN_MEANINGFUL_ANSWER_CHARS) {
                if (extracted == lastCandidateAnswer) {
                    stablePolls++
                    if (stablePolls >= stablePollsRequired) {
                        workingContextMemory.recordAiAnswer(extracted)
                        return GeminiCoPilotResult(
                            success = true,
                            phase = GeminiAutomationPhase.ANSWER_READY,
                            extractedAnswer = extracted,
                            spokenMessage = extracted,
                            followUpOptions = buildPostAnswerFollowUpOptions(extracted)
                        )
                    }
                } else {
                    lastCandidateAnswer = extracted
                    stablePolls = 0
                }
            }
        }

        // Timeout fallback: if partial/final answer was already extracted, still return it cleanly!
        if (lastCandidateAnswer.length >= MIN_MEANINGFUL_ANSWER_CHARS) {
            workingContextMemory.recordAiAnswer(lastCandidateAnswer)
            return GeminiCoPilotResult(
                success = true,
                phase = GeminiAutomationPhase.ANSWER_READY,
                extractedAnswer = lastCandidateAnswer,
                spokenMessage = lastCandidateAnswer,
                followUpOptions = buildPostAnswerFollowUpOptions(lastCandidateAnswer)
            )
        }

        return GeminiCoPilotResult(
            success = false,
            phase = GeminiAutomationPhase.FAILED,
            extractedAnswer = "",
            spokenMessage = "${intent.targetAppName} ka jawab abhi screen par load ho raha hai. Thodi der baad 'Ise details mein padho' bolein."
        )
    }

    companion object {
        const val GEMINI_PACKAGE = "com.google.android.apps.bard"
        const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
        const val CHATGPT_PACKAGE = "com.openai.chatgpt"
        private const val MIN_MEANINGFUL_ANSWER_CHARS = 24

        private val UI_CHROME_NOISE = setOf(
            "ask gemini", "enter a prompt here", "enter a prompt", "gemini", "send", "stop",
            "new chat", "listen", "copy", "share", "good response", "bad response", "more",
            "modify response", "double-check response", "message chatgpt", "chatgpt",
            "menu", "account", "search", "microphone", "camera", "add image", "upload"
        )

        /**
         * Parses AI app search voice commands:
         * - `"Gemini par photosynthesis search karo"`
         * - `"Gemini se black hole kya hota hai puchho"`
         * - `"ChatGPT par Kotlin coroutines search karo"`
         */
        fun parseAiSearchIntent(rawUtterance: String): AiAppSearchIntent? {
            val trimmed = rawUtterance.trim()
            if (trimmed.isEmpty()) return null
            val lower = trimmed.lowercase().replace(Regex("\\s+"), " ")

            val (appName, pkg, appRegex) = when {
                lower.contains("gemini") || lower.contains("जेमिनी") ->
                    Triple("Gemini", GEMINI_PACKAGE, Regex("""\b(gemini|जेमिनी)\b""", RegexOption.IGNORE_CASE))
                lower.contains("chatgpt") || lower.contains("chat gpt") ->
                    Triple("ChatGPT", CHATGPT_PACKAGE, Regex("""\b(chatgpt|chat\s+gpt)\b""", RegexOption.IGNORE_CASE))
                else -> return null
            }

            val hasQuestionOrSearchVerb = lower.contains("search") || lower.contains("puchh") ||
                lower.contains("puch") || lower.contains("ask") || lower.contains("batao") ||
                lower.contains("par ") || lower.contains("se ") || lower.contains("mein ") ||
                lower.contains("on ") || lower.contains("pe ")
            if (!hasQuestionOrSearchVerb) return null

            val query = trimmed
                .replace(appRegex, " ")
                .replace(Regex("""(?i)\b(par|pe|se|mein|me|on|in|search|karo|kare|kar|do|puchho|pucho|poochho|ask|about|please)\b"""), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

            if (query.length < 2) return null
            return AiAppSearchIntent(
                targetAppName = appName,
                preferredPackage = pkg,
                query = query
            )
        }

        /**
         * Extracts the newly generated AI response text cleanly while excluding UI chrome,
         * toolbar buttons, baseline pre-submission text, and the user's own prompt echo.
         */
        fun extractCleanAiAnswer(
            currentBlocks: List<String>,
            baselineBlocks: List<String>,
            submittedQuery: String
        ): String {
            val baselineSet = baselineBlocks.map { it.trim().lowercase() }.toSet()
            val queryLower = submittedQuery.trim().lowercase()
            val kept = LinkedHashSet<String>()

            for (raw in currentBlocks) {
                val clean = raw.replace(Regex("\\s+"), " ").trim()
                if (clean.length < 4) continue
                val lower = clean.lowercase()
                if (lower in UI_CHROME_NOISE) continue
                if (lower in baselineSet) continue
                if (lower == queryLower || (queryLower.length >= 6 && lower == "you said $queryLower")) continue
                if (lower.startsWith("gemini can make mistakes") || lower.startsWith("chatgpt can make mistakes")) continue
                kept += clean
            }

            return kept.joinToString(". ")
        }

        fun buildPostAnswerFollowUpOptions(answerText: String): List<CoPilotOptionItem> = listOf(
            CoPilotOptionItem(
                globalIndex = 0,
                id = "ai_followup",
                title = "Follow-up sawal puchho",
                subtitle = "Ask next question in AI app",
                payload = CoPilotOptionPayload.ActionPayload("AI_FOLLOW_UP", "")
            ),
            CoPilotOptionItem(
                globalIndex = 1,
                id = "ai_copy",
                title = "Jawab copy karo",
                subtitle = "Copy answer to clipboard",
                payload = CoPilotOptionPayload.ActionPayload("AI_COPY_ANSWER", answerText)
            ),
            CoPilotOptionItem(
                globalIndex = 2,
                id = "ai_save_note",
                title = "Quick Note mein save karo",
                subtitle = "Save offline note",
                payload = CoPilotOptionPayload.ActionPayload("AI_SAVE_NOTE", answerText)
            )
        )
    }
}

/**
 * Live Android Accessibility + InstalledAppIndexer implementation of [GeminiAutomationDriver].
 */
class LiveAccessibilityGeminiDriver(
    context: Context,
    private val installedAppIndexer: InstalledAppIndexer
) : GeminiAutomationDriver {
    private val appContext = context.applicationContext

    override fun launchTargetAiApp(preferredPackage: String, fallbackAppName: String, query: String): Boolean {
        val pm = appContext.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(preferredPackage)
            ?: installedAppIndexer.refreshNow()
                .firstOrNull { it.normalizedLabel.contains(fallbackAppName.lowercase()) }
                ?.let { pm.getLaunchIntentForPackage(it.packageName) }
            ?: pm.getLaunchIntentForPackage(GeminiAppCoPilotAgent.GOOGLE_APP_PACKAGE)

        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { appContext.startActivity(launchIntent); true }.getOrDefault(false)) {
                return true
            }
        }

        // Final fallback: open Gemini web in Chrome
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { appContext.startActivity(webIntent); true }.getOrDefault(false)
    }

    override fun typeAndSendPrompt(query: String): ActionOutcome {
        return BudsAccessibilityAgentService.executeAction { it.typeAndSubmitAiPrompt(query) }
    }

    override fun readCurrentScreenBlocks(): List<String> {
        return BudsAccessibilityAgentService.runWithExecutor { it.extractDetailedScreenBlocks().second }.orEmpty()
    }
}
