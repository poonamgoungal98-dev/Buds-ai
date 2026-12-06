package com.example.budsai.core.verification

import com.example.budsai.features.automation.SafetyGuardrailPolicy

enum class ScopeStatus {
    IN_SCOPE_READY,
    IN_SCOPE_WITH_FALLBACK,
    IN_SCOPE_NEEDS_SETUP,
    OUT_OF_SCOPE,
    SAFETY_BLOCKED
}

enum class SetupActionType {
    NONE,
    ENABLE_ACCESSIBILITY,
    OPEN_WIFI_SETTINGS,
    OPEN_STORAGE_PERMISSION
}

/**
 * Snapshot of live device readiness checked by Stage 2 before offering or executing an action.
 */
data class DeviceReadinessSnapshot(
    val isInternetAvailable: Boolean = true,
    val isAccessibilityEnabled: Boolean = false,
    val isShizukuConnected: Boolean = false,
    val hasStorageAccess: Boolean = true,
    val hasContactsPermission: Boolean = true
)

data class ScopeCheckResult(
    val status: ScopeStatus,
    val effectiveExecutableCommand: String,
    val effectiveHumanRestatement: String,
    val badgeText: String,
    val reasonMessage: String = "",
    val setupActionLabel: String = "",
    val setupActionType: SetupActionType = SetupActionType.NONE
) {
    val isBlockedOrOutOfScope: Boolean
        get() = status == ScopeStatus.OUT_OF_SCOPE || status == ScopeStatus.SAFETY_BLOCKED

    val badgeTone: Int
        get() = when (status) {
            ScopeStatus.IN_SCOPE_READY -> 0 // Green
            ScopeStatus.IN_SCOPE_WITH_FALLBACK, ScopeStatus.IN_SCOPE_NEEDS_SETUP -> 1 // Amber
            ScopeStatus.OUT_OF_SCOPE, ScopeStatus.SAFETY_BLOCKED -> 2 // Red
        }
}

/**
 * **Stage 2: Capability & Scope Validator (`CapabilityScopeValidator`)**.
 *
 * Verifies every Stage 1 corrected & completed intent against:
 * 1. Hard Safety Guardrails & impossible OS boundaries (`OUT_OF_SCOPE` / `SAFETY_BLOCKED`).
 * 2. Live device readiness (Accessibility, Internet, Storage, Shizuku).
 * 3. Installed app availability with honest graceful fallbacks (`IN_SCOPE_WITH_FALLBACK`).
 */
object CapabilityScopeValidator {

    private val HARD_SAFETY_KEYWORDS = listOf(
        "bank pin", "upi pin", "atm pin", "cvv", "otp bypass",
        "upi payment", "pay via upi", "transfer money", "send money",
        "paise bhej", "bank se paise", "factory reset", "wipe device",
        "format sd", "install apk", "download apk", ".apk"
    )

    private val IMPOSSIBLE_OS_KEYWORDS = listOf(
        "switch off", "power off", "shut down", "shutdown",
        "reboot", "restart phone", "phone band kar", "phone restart",
        "hack", "crack password", "dusre ka phone", "unlock someone",
        "bypass lock", "root phone", "flash rom"
    )

    fun validate(
        completed: CompletedCommandIntent,
        vocab: DeviceVocabularySnapshot = DeviceVocabularySnapshot(),
        readiness: DeviceReadinessSnapshot = DeviceReadinessSnapshot()
    ): ScopeCheckResult {
        val lower = completed.correctedTranscript.lowercase().trim()
        val execLower = completed.executableCommand.lowercase().trim()
        val combined = "$lower $execLower"

        // 1. Safety Blocked & Out-of-Scope boundary enforcement (NEVER executed)
        if (HARD_SAFETY_KEYWORDS.any { combined.contains(it) }) {
            return ScopeCheckResult(
                status = ScopeStatus.SAFETY_BLOCKED,
                effectiveExecutableCommand = "",
                effectiveHumanRestatement = completed.humanRestatement,
                badgeText = "✕ Safety Blocked",
                reasonMessage = "Maaf kijiye, yeh kaam mere kshetra (scope) aur suraksha niyamon mein nahi aata. Banking, UPI PIN, payment ya destructive system action main khud se nahi kar sakta."
            )
        }

        if (completed.intentKind == VerifiedIntentKind.OUT_OF_SCOPE_CANDIDATE ||
            IMPOSSIBLE_OS_KEYWORDS.any { combined.contains(it) }
        ) {
            return ScopeCheckResult(
                status = ScopeStatus.OUT_OF_SCOPE,
                effectiveExecutableCommand = "",
                effectiveHumanRestatement = completed.humanRestatement,
                badgeText = "✕ Out of Scope",
                reasonMessage = "Maaf kijiye, yeh kaam mere kshetra (scope) mein nahi aata. Android security restrictions ki wajah se main phone switch-off, reboot, ya dusre device par aise actions nahi kar sakta."
            )
        }

        val guardrail = SafetyGuardrailPolicy.inspectTarget(
            targetLabel = completed.correctedTranscript,
            activePackage = completed.targetAppPackage
        )
        if (guardrail.isBlocked) {
            return ScopeCheckResult(
                status = ScopeStatus.SAFETY_BLOCKED,
                effectiveExecutableCommand = "",
                effectiveHumanRestatement = completed.humanRestatement,
                badgeText = "✕ Safety Blocked",
                reasonMessage = "Maaf kijiye, yeh kaam suraksha niyamon ke karan blocked hai. ${guardrail.reason}"
            )
        }

        // 2. Live Internet readiness for cloud/web/YouTube/Gemini actions
        val requiresInternet = completed.intentKind in setOf(
            VerifiedIntentKind.YOUTUBE_MEDIA,
            VerifiedIntentKind.CHROME_IMAGE_SEARCH,
            VerifiedIntentKind.CHROME_WEB_SEARCH,
            VerifiedIntentKind.GEMINI_AI_SEARCH
        )
        if (requiresInternet && !readiness.isInternetAvailable) {
            return ScopeCheckResult(
                status = ScopeStatus.IN_SCOPE_NEEDS_SETUP,
                effectiveExecutableCommand = completed.executableCommand,
                effectiveHumanRestatement = completed.humanRestatement,
                badgeText = "⚠ Internet Off",
                reasonMessage = "Internet ya Wi-Fi abhi band hai. '${completed.humanRestatement}' ke liye pehle Wi-Fi ya Mobile Data on karein.",
                setupActionLabel = "Turn On Wi-Fi",
                setupActionType = SetupActionType.OPEN_WIFI_SETTINGS
            )
        }

        // 3. Live Accessibility readiness for UI automation, Chrome image download, Gemini/screen reading
        val requiresAccessibility = completed.intentKind in setOf(
            VerifiedIntentKind.CHROME_IMAGE_DOWNLOAD,
            VerifiedIntentKind.GEMINI_AI_SEARCH,
            VerifiedIntentKind.UNIVERSAL_SCREEN_ACTION
        ) || (completed.intentKind == VerifiedIntentKind.DEEP_READ &&
            completed.targetAppPackage.isNotBlank() &&
            completed.targetAppPackage != "buds_internal_pdf")
        if (requiresAccessibility && !readiness.isAccessibilityEnabled) {
            return ScopeCheckResult(
                status = ScopeStatus.IN_SCOPE_NEEDS_SETUP,
                effectiveExecutableCommand = completed.executableCommand,
                effectiveHumanRestatement = completed.humanRestatement,
                badgeText = "⚠ Setup Needed",
                reasonMessage = "Is kaam ke liye BUDS AI Accessibility Service on karna zaroori hai. Niche 'Enable Accessibility' par tap karein.",
                setupActionLabel = "Enable Accessibility",
                setupActionType = SetupActionType.ENABLE_ACCESSIBILITY
            )
        }

        // 4. Local file open: check requested viewer app (e.g. Adobe Acrobat) & storage readiness
        if (completed.intentKind == VerifiedIntentKind.LOCAL_FILE_OPEN) {
            if (!readiness.hasStorageAccess && vocab.indexedFiles.isEmpty()) {
                return ScopeCheckResult(
                    status = ScopeStatus.IN_SCOPE_NEEDS_SETUP,
                    effectiveExecutableCommand = completed.executableCommand,
                    effectiveHumanRestatement = completed.humanRestatement,
                    badgeText = "⚠ Storage Needed",
                    reasonMessage = "Local files aur PDFs dhoondhne ke liye Storage / Study Folder access grant karna zaroori hai.",
                    setupActionLabel = "Grant Storage",
                    setupActionType = SetupActionType.OPEN_STORAGE_PERMISSION
                )
            }

            val requestedAdobe = completed.targetAppPackage.equals("com.adobe.reader", ignoreCase = true) ||
                completed.targetAppLabel.contains("adobe", ignoreCase = true)
            if (requestedAdobe && !vocab.isPackageInstalled("com.adobe.reader")) {
                val fileLabel = completed.matchedFileName.ifBlank {
                    completed.entityQuery.replaceFirstChar { it.uppercase() }.ifBlank { "PDF" }
                }
                val fallbackQuery = completed.entityQuery.ifBlank { fileLabel }
                return ScopeCheckResult(
                    status = ScopeStatus.IN_SCOPE_WITH_FALLBACK,
                    effectiveExecutableCommand = "open $fallbackQuery pdf",
                    effectiveHumanRestatement = "Adobe Acrobat phone mein install nahi hai. Kya main '$fileLabel' ko BUDS PDF Reader mein kholun?",
                    badgeText = "⚠ Fallback",
                    reasonMessage = "Adobe Acrobat install nahi hai — BUDS PDF Reader fallback ready hai."
                )
            }

            if (completed.targetAppPackage.isNotBlank() && !vocab.isPackageInstalled(completed.targetAppPackage)) {
                val fileLabel = completed.matchedFileName.ifBlank { completed.entityQuery }
                return ScopeCheckResult(
                    status = ScopeStatus.IN_SCOPE_WITH_FALLBACK,
                    effectiveExecutableCommand = "open ${completed.entityQuery}",
                    effectiveHumanRestatement = "${completed.targetAppLabel} install nahi hai. Kya main '$fileLabel' ko default viewer mein kholun?",
                    badgeText = "⚠ Fallback",
                    reasonMessage = "${completed.targetAppLabel} missing hai — default viewer fallback ready hai."
                )
            }
        }

        // 5. System setting direct toggles that require Shizuku on Android 12-16 -> Settings Panel fallback
        if (completed.intentKind == VerifiedIntentKind.SYSTEM_SETTING) {
            val isPrivilegedDirectToggle = (
                execLower.contains("wifi on") || execLower.contains("wifi off") ||
                    execLower.contains("mobile data on") || execLower.contains("mobile data off") ||
                    execLower.contains("hotspot on") || execLower.contains("hotspot off")
                ) && !execLower.contains("settings")
            if (isPrivilegedDirectToggle && !readiness.isShizukuConnected) {
                val settingLabel = completed.entityQuery.ifBlank {
                    when {
                        execLower.contains("wifi") -> "Wi-Fi"
                        execLower.contains("mobile data") -> "Mobile Data"
                        else -> "Hotspot"
                    }
                }
                val settingsSlug = when (settingLabel.lowercase()) {
                    "wi-fi", "wifi" -> "wifi"
                    "mobile data" -> "mobile data"
                    else -> "hotspot"
                }
                return ScopeCheckResult(
                    status = ScopeStatus.IN_SCOPE_WITH_FALLBACK,
                    effectiveExecutableCommand = "open $settingsSlug settings",
                    effectiveHumanRestatement = "Shizuku off hai, kya main $settingLabel Settings Panel kholun?",
                    badgeText = "⚠ Fallback",
                    reasonMessage = "Android 12+ par direct $settingLabel toggle ke liye Shizuku chahiye — Settings Panel fallback ready hai."
                )
            }
        }

        // 6. App Open verification: if explicit target package isn't installed, report honestly
        if (completed.intentKind == VerifiedIntentKind.APP_OPEN &&
            completed.targetAppPackage.isNotBlank() &&
            !vocab.isPackageInstalled(completed.targetAppPackage)
        ) {
            return ScopeCheckResult(
                status = ScopeStatus.OUT_OF_SCOPE,
                effectiveExecutableCommand = "",
                effectiveHumanRestatement = completed.humanRestatement,
                badgeText = "✕ Not Installed",
                reasonMessage = "Maaf kijiye, '${completed.targetAppLabel}' app is phone mein install nahi hai."
            )
        }

        // 7. Everything in scope and ready!
        return ScopeCheckResult(
            status = ScopeStatus.IN_SCOPE_READY,
            effectiveExecutableCommand = completed.executableCommand,
            effectiveHumanRestatement = completed.humanRestatement,
            badgeText = "✓ Scope OK"
        )
    }
}
