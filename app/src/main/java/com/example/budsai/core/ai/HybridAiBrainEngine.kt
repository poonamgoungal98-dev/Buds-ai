package com.example.budsai.core.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class HybridAiQueryDecision(
    val allowed: Boolean,
    val reason: String,
    val sanitizedQuestion: String = "",
    val sanitizedScreenContext: String = ""
)

/**
 * 100% Opt-In Optional Pluggable Hybrid AI Brain (OFF by default).
 *
 * Strict privacy & cost rules:
 * 1. Never runs unless user explicitly toggled `hybridAiBrainEnabled = true` AND provided their own API key.
 * 2. Only eligible for low-confidence (`< 0.50f`) open-ended questions when local offline engines cannot handle them.
 * 3. NEVER transmits raw OTPs, passwords, PINs, card numbers, CVVs, or FLAG_SECURE/banking screen text —
 *    all sensitive patterns are automatically redacted before any network call.
 */
object HybridAiBrainEngine {

    const val LOW_CONFIDENCE_THRESHOLD = 0.50f

    private val bankingPackages = setOf(
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.csam.icici.bank.imobile",
        "com.sbi.lotusintouch",
        "com.snapwork.hdfc",
        "com.axis.mobile"
    )

    private val otpRedactionRegex = Regex(
        """(?i)(otp|pin|passcode|password|cvv|mpin|upi\s*pin|verification\s*code)([^\d\n]{0,16})(\d{3,8})"""
    )
    private val cardNumberRegex = Regex("""\b(?:\d[ -]*?){13,19}\b""")
    private val standaloneOtpDigitsRegex = Regex("""(?i)\b(\d{4,8})\b(?=[^.\n]{0,20}(?:otp|code|verify|pin))""")
    private val passwordLineRegex = Regex("""(?i)(password|passphrase|secret\s*key|api\s*key)\s*[:=]\s*\S+""")

    fun isSensitiveBankingContext(activePackage: String, screenText: String): Boolean {
        if (activePackage.lowercase() in bankingPackages) return true
        val lower = screenText.lowercase()
        val sensitiveSignals = listOf("enter upi pin", "confirm payment", "debit card", "credit card", "cvv", "netbanking", "bank balance")
        return sensitiveSignals.count { lower.contains(it) } >= 2
    }

    /**
     * Automatically redacts OTPs, PINs, passwords, card numbers, and secrets before optional cloud calls.
     */
    fun redactSensitiveText(input: String): String {
        if (input.isBlank()) return ""
        var out = otpRedactionRegex.replace(input) { m -> "${m.groupValues[1]}${m.groupValues[2]}[REDACTED]" }
        out = standaloneOtpDigitsRegex.replace(out, "[REDACTED_OTP]")
        out = cardNumberRegex.replace(out, "[REDACTED_CARD]")
        out = passwordLineRegex.replace(out) { m -> "${m.groupValues[1]}: [REDACTED]" }
        return out
    }

    fun evaluateEligibility(
        hybridBrainEnabled: Boolean,
        userApiKey: String,
        localCommandConfidence: Float,
        question: String,
        screenContext: String,
        activePackage: String = "",
        isSecureFlagWindow: Boolean = false
    ): HybridAiQueryDecision {
        if (!hybridBrainEnabled) {
            return HybridAiQueryDecision(false, "Hybrid AI Brain is OFF (100% local offline mode).")
        }
        if (userApiKey.isBlank()) {
            return HybridAiQueryDecision(false, "No user API key configured for optional Hybrid AI Brain.")
        }
        if (localCommandConfidence >= LOW_CONFIDENCE_THRESHOLD) {
            return HybridAiQueryDecision(false, "Handled locally (confidence $localCommandConfidence >= $LOW_CONFIDENCE_THRESHOLD).")
        }
        if (isSecureFlagWindow || isSensitiveBankingContext(activePackage, screenContext)) {
            return HybridAiQueryDecision(false, "Blocked by Privacy Guard on secure/banking screen.")
        }
        return HybridAiQueryDecision(
            allowed = true,
            reason = "Eligible for opt-in redacted Hybrid AI screen question.",
            sanitizedQuestion = redactSensitiveText(question).take(400),
            sanitizedScreenContext = redactSensitiveText(screenContext).take(1_200)
        )
    }

    /**
     * Executes an optional user-supplied Gemini REST call strictly with redacted screen context.
     */
    suspend fun askRedactedScreenQuestion(
        userApiKey: String,
        sanitizedQuestion: String,
        sanitizedScreenContext: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint =
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=${userApiKey.trim()}"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 7_000
                readTimeout = 10_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val promptText = buildString {
                append("Answer briefly in 1-2 spoken sentences (Hinglish/English matching user tone). ")
                if (sanitizedScreenContext.isNotBlank()) {
                    append("Redacted screen context: ").append(sanitizedScreenContext).append("\n")
                }
                append("User question: ").append(sanitizedQuestion)
            }

            val bodyJson = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", promptText))
                        )
                    )
                )
            }.toString()

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(bodyJson) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            conn.disconnect()

            if (code !in 200..299) {
                error("Hybrid AI endpoint returned HTTP $code")
            }
            val parsed = JSONObject(responseText)
            val answer = parsed
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text")
                .orEmpty()
                .trim()
            answer.ifBlank { "No answer returned." }
        }
    }
}
