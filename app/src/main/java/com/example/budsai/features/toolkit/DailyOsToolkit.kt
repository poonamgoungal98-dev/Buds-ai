package com.example.budsai.features.toolkit

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.example.budsai.core.command.FuzzyPhoneticMatcher
import com.example.budsai.features.media.ActionOutcome
import kotlin.math.abs
import kotlin.math.roundToLong

data class ContactMatch(
    val displayName: String,
    val phoneNumber: String,
    val score: Float
)

data class AlarmSpec(
    val hour24: Int,
    val minute: Int,
    val label: String = "BUDS AI Alarm"
)

data class TimerSpec(
    val durationSeconds: Int,
    val label: String = "BUDS AI Timer"
)

/**
 * 100% Offline Daily OS Toolkit:
 * - Alarms & Timers via `AlarmClock` intents with `EXTRA_SKIP_UI = true` (headless execution).
 * - Fuzzy Contact Finder via `ContactsContract` (graceful permission handling).
 * - Offline Calculator supporting English & Hinglish spoken arithmetic & percentages.
 * - Clipboard helper for instant `"copy karo"` / `"Last OTP paste karo"`.
 */
class DailyOsToolkit(context: Context) {

    private val appContext = context.applicationContext

    fun setAlarmHeadless(spec: AlarmSpec): ActionOutcome {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, spec.hour24.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, spec.minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_MESSAGE, spec.label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(intent)
            val hh = spec.hour24.toString().padStart(2, '0')
            val mm = spec.minute.toString().padStart(2, '0')
            ActionOutcome(true, "Alarm set for $hh:$mm (${spec.label}).")
        }.getOrElse {
            ActionOutcome(false, "No Clock app found to set alarm for ${spec.hour24}:${spec.minute}.")
        }
    }

    fun setTimerHeadless(spec: TimerSpec): ActionOutcome {
        val safeSec = spec.durationSeconds.coerceIn(1, 86_400)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, safeSec)
            putExtra(AlarmClock.EXTRA_MESSAGE, spec.label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(intent)
            val mins = safeSec / 60
            val secs = safeSec % 60
            val formatted = when {
                mins > 0 && secs > 0 -> "$mins min $secs sec"
                mins > 0 -> "$mins minutes"
                else -> "$secs seconds"
            }
            ActionOutcome(true, "Timer started for $formatted.")
        }.getOrElse {
            ActionOutcome(false, "No Clock app found to start a timer.")
        }
    }

    fun findBestContact(query: String): ContactMatch? {
        val clean = query.trim().lowercase()
        if (clean.isEmpty()) return null
        val hasPerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return null

        val contacts = mutableListOf<Pair<String, String>>()
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                var count = 0
                while (cursor.moveToNext() && count < 600) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().trim() else ""
                    if (name.isNotEmpty() && num.isNotEmpty()) {
                        contacts += name to num
                        count++
                    }
                }
            }
        }
        return rankBestContact(clean, contacts)
    }

    fun openDialer(phoneNumber: String, displayName: String = ""): ActionOutcome {
        val digits = phoneNumber.filter { it.isDigit() || it == '+' }
        if (digits.isBlank()) return ActionOutcome(false, "No valid phone number to dial.")
        return runCatching {
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
            val label = if (displayName.isNotBlank()) "$displayName ($digits)" else digits
            ActionOutcome(true, "Dialing $label.")
        }.getOrElse {
            ActionOutcome(false, "Could not open phone dialer.")
        }
    }

    fun openSmsComposer(phoneNumber: String, body: String, displayName: String = ""): ActionOutcome {
        val digits = phoneNumber.filter { it.isDigit() || it == '+' }
        if (digits.isBlank()) return ActionOutcome(false, "No valid phone number for SMS.")
        return runCatching {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$digits")).apply {
                if (body.isNotBlank()) putExtra("sms_body", body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            val label = if (displayName.isNotBlank()) displayName else digits
            ActionOutcome(true, "Opened SMS composer for $label.")
        }.getOrElse {
            ActionOutcome(false, "Could not open SMS app.")
        }
    }

    fun copyToClipboard(label: String, text: String): ActionOutcome {
        if (text.isBlank()) return ActionOutcome(false, "Nothing to copy.")
        return runCatching {
            val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return ActionOutcome(false, "Clipboard service unavailable.")
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            ActionOutcome(true, "Copied \"$text\" to clipboard.")
        }.getOrElse {
            ActionOutcome(false, "Could not copy text to clipboard.")
        }
    }

    companion object {
        private fun normalizeContactPhonetics(s: String): String = s
            .lowercase()
            .replace("oo", "u")
            .replace("ee", "i")
            .replace("aa", "a")
            .replace("ph", "f")
            .trim()

        fun rankBestContact(query: String, contacts: List<Pair<String, String>>): ContactMatch? {
            val q = query.trim().lowercase()
            val qPhon = normalizeContactPhonetics(q)
            if (q.isEmpty() || contacts.isEmpty()) return null
            var best: ContactMatch? = null
            for ((name, phone) in contacts) {
                val n = name.lowercase()
                val nPhon = normalizeContactPhonetics(n)
                val tokenBest = n.split(Regex("\\s+"))
                    .filter { it.isNotBlank() }
                    .maxOfOrNull { token ->
                        maxOf(
                            FuzzyPhoneticMatcher.similarity(q, token),
                            FuzzyPhoneticMatcher.similarity(qPhon, normalizeContactPhonetics(token))
                        )
                    }
                    ?: 0f
                val score = when {
                    n == q || nPhon == qPhon -> 1.0f
                    n.startsWith(q) || nPhon.startsWith(qPhon) -> 0.94f
                    n.contains(q) || nPhon.contains(qPhon) -> 0.88f
                    else -> maxOf(
                        FuzzyPhoneticMatcher.similarity(q, n),
                        FuzzyPhoneticMatcher.similarity(qPhon, nPhon),
                        tokenBest * 0.96f
                    )
                }
                if (score >= 0.72f && (best == null || score > best.score)) {
                    best = ContactMatch(displayName = name, phoneNumber = phone, score = score)
                }
            }
            return best
        }

        /**
         * Parses spoken English/Hinglish alarm queries like:
         * - `"set alarm for 6:30 am"`
         * - `"subah 7 baje ka alarm lagao"`
         * - `"alarm 18:45"`
         */
        fun parseAlarmSpec(utterance: String): AlarmSpec? {
            val lower = utterance.lowercase()
            if (!lower.contains("alarm") && !lower.contains("अलार्म")) return null

            val timeMatch = Regex("""(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?""").find(lower)
                ?: return null
            var hour = timeMatch.groupValues[1].toIntOrNull() ?: return null
            val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
            val amPm = timeMatch.groupValues[3].replace(".", "")

            val isEveningHint = lower.contains("sham") || lower.contains("shaam") || lower.contains("raat") || lower.contains("night")
            val isMorningHint = lower.contains("subah") || lower.contains("morning")

            when {
                amPm == "pm" && hour in 1..11 -> hour += 12
                amPm == "am" && hour == 12 -> hour = 0
                amPm.isEmpty() && isEveningHint && hour in 1..11 -> hour += 12
                amPm.isEmpty() && isMorningHint && hour == 12 -> hour = 0
            }
            if (hour !in 0..23 || minute !in 0..59) return null
            return AlarmSpec(hour24 = hour, minute = minute)
        }

        /**
         * Parses spoken timer queries like:
         * - `"set timer for 5 minutes"`
         * - `"10 minute ka timer lagao"`
         * - `"30 seconds timer"`
         */
        fun parseTimerSpec(utterance: String): TimerSpec? {
            val lower = utterance.lowercase()
            if (!lower.contains("timer") && !lower.contains("टाइमर")) return null

            val hrMatch = Regex("""(\d+)\s*(?:hour|hours|hr|hrs|ghanta|ghante)""").find(lower)
            val minMatch = Regex("""(\d+)\s*(?:minute|minutes|min|mins|minat)""").find(lower)
            val secMatch = Regex("""(\d+)\s*(?:second|seconds|sec|secs)""").find(lower)

            val hours = hrMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val mins = minMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val secs = secMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val totalSeconds = hours * 3600 + mins * 60 + secs
            if (totalSeconds <= 0) return null
            return TimerSpec(durationSeconds = totalSeconds)
        }

        /**
         * Offline deterministic math evaluator supporting English & Hinglish spoken queries:
         * - `"25 plus 18"` -> `"43"`
         * - `"500 ka 15 percent"` -> `"75"`
         * - `"12 times 8"` -> `"96"`
         * - `"100 divided by 4"` -> `"25"`
         */
        fun evaluateOfflineMath(utterance: String): String? {
            val lower = utterance.lowercase().trim()
            // Percentage pattern: "500 ka 15 percent" or "15 percent of 500"
            Regex("""(\d+(?:\.\d+)?)\s*(?:ka|of)\s*(\d+(?:\.\d+)?)\s*(?:percent|%|pratishat)""").find(lower)?.let { m ->
                val base = m.groupValues[1].toDoubleOrNull() ?: return null
                val pct = m.groupValues[2].toDoubleOrNull() ?: return null
                return formatNumber((base * pct) / 100.0)
            }
            Regex("""(\d+(?:\.\d+)?)\s*(?:percent|%|pratishat)\s*(?:of|ka)\s*(\d+(?:\.\d+)?)""").find(lower)?.let { m ->
                val pct = m.groupValues[1].toDoubleOrNull() ?: return null
                val base = m.groupValues[2].toDoubleOrNull() ?: return null
                return formatNumber((base * pct) / 100.0)
            }

            // Normalize spoken operators
            val expr = lower
                .replace(Regex("^(calculate|what is|kitna hota hai|kitna hoga|calc)\\s+"), "")
                .replace("divided by", "/")
                .replace("divide by", "/")
                .replace("multiplied by", "*")
                .replace("multiply by", "*")
                .replace("times", "*")
                .replace("into", "*")
                .replace("guna", "*")
                .replace("plus", "+")
                .replace("jod", "+")
                .replace("minus", "-")
                .replace("ghata", "-")
                .replace("x", "*")
                .replace(Regex("\\s+"), "")

            val binaryMatch = Regex("""^(-?\d+(?:\.\d+)?)([+\-*/])(-?\d+(?:\.\d+)?)$""").matchEntire(expr)
                ?: return null
            val left = binaryMatch.groupValues[1].toDoubleOrNull() ?: return null
            val op = binaryMatch.groupValues[2]
            val right = binaryMatch.groupValues[3].toDoubleOrNull() ?: return null

            val result = when (op) {
                "+" -> left + right
                "-" -> left - right
                "*" -> left * right
                "/" -> if (abs(right) < 1e-9) return "Cannot divide by zero" else left / right
                else -> return null
            }
            return formatNumber(result)
        }

        private fun formatNumber(value: Double): String {
            val rounded = value.roundToLong()
            return if (abs(value - rounded.toDouble()) < 1e-6) {
                rounded.toString()
            } else {
                String.format(java.util.Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
            }
        }
    }
}
