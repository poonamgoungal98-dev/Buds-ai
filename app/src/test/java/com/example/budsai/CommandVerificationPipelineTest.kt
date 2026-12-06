package com.example.budsai

import com.example.budsai.core.verification.ActiveScreenContext
import com.example.budsai.core.verification.CapabilityScopeValidator
import com.example.budsai.core.verification.CommandVerificationPipeline
import com.example.budsai.core.verification.DeviceReadinessSnapshot
import com.example.budsai.core.verification.DeviceVocabularySnapshot
import com.example.budsai.core.verification.IntentConfirmationGate
import com.example.budsai.core.verification.ScopeStatus
import com.example.budsai.core.verification.SetupActionType
import com.example.budsai.core.verification.SpellCorrectorAndIntentCompleter
import com.example.budsai.core.verification.VerificationGateDecision
import com.example.budsai.core.verification.VerifiedIntentKind
import com.example.budsai.core.verification.VocabAppEntry
import com.example.budsai.core.verification.VocabFileEntry
import com.example.budsai.data.preferences.UserSettings
import com.example.budsai.data.preferences.VoiceLanguageMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandVerificationPipelineTest {

    private val richVocab = DeviceVocabularySnapshot(
        installedApps = DeviceVocabularySnapshot.DEFAULT_KNOWN_APPS,
        indexedFiles = listOf(
            VocabFileEntry("Zoology_Unit_3_Notes.pdf", "zoology unit 3 notes", "pdf"),
            VocabFileEntry("Physics_Chapter_1.pdf", "physics chapter 1", "pdf")
        ),
        customShortcuts = listOf("z", "study")
    )

    private val readyDevice = DeviceReadinessSnapshot(
        isInternetAvailable = true,
        isAccessibilityEnabled = true,
        isShizukuConnected = true,
        hasStorageAccess = true,
        hasContactsPermission = true
    )

    // =========================================================================
    // STAGE 1A: SPELLING & PHONETIC CORRECTION
    // =========================================================================

    @Test
    fun stage1_repairsHinglishAndEnglishAsrTypos() {
        val (zooFixed, zooChanged) = SpellCorrectorAndIntentCompleter.correctSpelling("joology pdf adob", richVocab)
        assertTrue(zooChanged)
        assertEquals("zoology pdf adobe acrobat", zooFixed)

        val (chromeFixed, _) = SpellCorrectorAndIntentCompleter.correctSpelling("crome imej", richVocab)
        assertEquals("chrome image", chromeFixed)

        val (arijitFixed, _) = SpellCorrectorAndIntentCompleter.correctSpelling("arjit gane", richVocab)
        assertEquals("arijit gaane", arijitFixed)

        val (waFixed, _) = SpellCorrectorAndIntentCompleter.correctSpelling("watsap", richVocab)
        assertEquals("whatsapp", waFixed)

        val (waMultiFixed, _) = SpellCorrectorAndIntentCompleter.correctSpelling("what's up", richVocab)
        assertEquals("whatsapp", waMultiFixed)

        val (brightFixed, _) = SpellCorrectorAndIntentCompleter.correctSpelling("britnes", richVocab)
        assertEquals("brightness", brightFixed)

        val (hotspotFixed, _) = SpellCorrectorAndIntentCompleter.correctSpelling("hot spot", richVocab)
        assertEquals("hotspot", hotspotFixed)

        val (ytFixed, _) = SpellCorrectorAndIntentCompleter.correctSpelling("utube", richVocab)
        assertEquals("youtube", ytFixed)
    }

    @Test
    fun stage1_damerauLevenshteinAndHinglishSoundexMatchPhoneticVariants() {
        assertEquals(1, SpellCorrectorAndIntentCompleter.damerauLevenshteinDistance("opne", "open"))
        assertEquals(
            SpellCorrectorAndIntentCompleter.hinglishPhoneticKey("joology"),
            SpellCorrectorAndIntentCompleter.hinglishPhoneticKey("zoology")
        )
        assertEquals(
            SpellCorrectorAndIntentCompleter.hinglishPhoneticKey("fysics"),
            SpellCorrectorAndIntentCompleter.hinglishPhoneticKey("physics")
        )
        assertEquals(
            SpellCorrectorAndIntentCompleter.hinglishPhoneticKey("krome"),
            SpellCorrectorAndIntentCompleter.hinglishPhoneticKey("chrome")
        )
    }

    // =========================================================================
    // STAGE 1B: INCOMPLETE UTTERANCE ("ADHURI BAAT") AUTO-COMPLETION
    // =========================================================================

    @Test
    fun stage1_completesBrokenPdfTargetAppCommand() {
        val intent = SpellCorrectorAndIntentCompleter.processCandidates(
            candidates = listOf("joology pdf adob"),
            vocab = richVocab
        )
        assertEquals(VerifiedIntentKind.LOCAL_FILE_OPEN, intent.intentKind)
        assertEquals("Adobe Acrobat", intent.targetAppLabel)
        assertEquals("com.adobe.reader", intent.targetAppPackage)
        assertTrue(intent.wasSpellCorrected)
        assertTrue(intent.humanRestatement.contains("Adobe Acrobat", ignoreCase = true))
        assertTrue(intent.humanRestatement.contains("Zoology", ignoreCase = true))
    }

    @Test
    fun stage1_completesSingleWordStudyPdfAndSongsAndImages() {
        val zoo = SpellCorrectorAndIntentCompleter.processCandidates(
            candidates = listOf("zoology"),
            vocab = richVocab
        )
        assertEquals(VerifiedIntentKind.LOCAL_FILE_OPEN, zoo.intentKind)
        assertTrue(zoo.wasAutoCompleted)
        assertTrue(zoo.matchedFileName.contains("Zoology", ignoreCase = true))

        val song = SpellCorrectorAndIntentCompleter.processCandidates(
            candidates = listOf("tamma tamma"),
            vocab = richVocab
        )
        assertEquals(VerifiedIntentKind.YOUTUBE_MEDIA, song.intentKind)
        assertTrue(song.wasAutoCompleted)
        assertTrue(song.humanRestatement.contains("YouTube", ignoreCase = true))

        val imgMissingChrome = SpellCorrectorAndIntentCompleter.processCandidates(
            candidates = listOf("sunset image"),
            vocab = richVocab
        )
        assertEquals(VerifiedIntentKind.CHROME_IMAGE_SEARCH, imgMissingChrome.intentKind)
        assertEquals("Chrome", imgMissingChrome.targetAppLabel)
        assertTrue(imgMissingChrome.wasAutoCompleted)
    }

    @Test
    fun stage1_completesContextAwareFragmentsAndLiveHardwareToggles() {
        val chromeDl = SpellCorrectorAndIntentCompleter.processCandidates(
            candidates = listOf("2 down"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(activePackageName = "com.android.chrome")
        )
        assertEquals(VerifiedIntentKind.CHROME_IMAGE_DOWNLOAD, chromeDl.intentKind)
        assertEquals("Number 2 download karo", chromeDl.executableCommand)

        val adobeRead = SpellCorrectorAndIntentCompleter.processCandidates(
            candidates = listOf("padho"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(activePackageName = "com.adobe.reader")
        )
        assertEquals(VerifiedIntentKind.DEEP_READ, adobeRead.intentKind)
        assertEquals("Ise details mein padho", adobeRead.executableCommand)

        val torchOn = SpellCorrectorAndIntentCompleter.processCandidates(
            candidates = listOf("torch"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(isTorchOn = false)
        )
        assertEquals(VerifiedIntentKind.SYSTEM_SETTING, torchOn.intentKind)
        assertEquals("torch on karo", torchOn.executableCommand)

        val torchOff = SpellCorrectorAndIntentCompleter.processCandidates(
            candidates = listOf("torch"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(isTorchOn = true)
        )
        assertEquals("torch off karo", torchOff.executableCommand)

        val hotspot = SpellCorrectorAndIntentCompleter.processCandidates(
            candidates = listOf("hot spot"),
            vocab = richVocab
        )
        assertEquals(VerifiedIntentKind.SYSTEM_SETTING, hotspot.intentKind)
        assertEquals("open hotspot settings", hotspot.executableCommand)
    }

    @Test
    fun stage1_buildsTwoOptionAmbiguousInterpretationForUnreadWhatsApp() {
        val wa = SpellCorrectorAndIntentCompleter.processCandidates(
            candidates = listOf("watsap"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(
                hasUnreadAppNotification = true,
                unreadNotificationPackage = "com.whatsapp"
            )
        )
        assertEquals(VerifiedIntentKind.APP_OPEN, wa.intentKind)
        assertNotNull(wa.ambiguousAlternative)
        assertTrue(wa.ambiguousAlternative!!.option1Label.contains("open", ignoreCase = true))
        assertTrue(wa.ambiguousAlternative!!.option2Label.contains("notification", ignoreCase = true))
    }

    // =========================================================================
    // STAGE 2: CAPABILITY & SCOPE VALIDATOR (ALL 4 STATUSES)
    // =========================================================================

    @Test
    fun stage2_returnsInScopeReadyWhenAllCapabilitiesAvailable() {
        val eval = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("joology pdf adob"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice,
            settings = UserSettings()
        )
        assertEquals(ScopeStatus.IN_SCOPE_READY, eval.scopeResult.status)
        assertEquals("✓ Scope OK", eval.scopeResult.badgeText)
        assertEquals(0, eval.scopeResult.badgeTone)
    }

    @Test
    fun stage2_proposesGracefulFallbacksWhenAdobeOrShizukuMissing() {
        val vocabWithoutAdobe = richVocab.copy(
            installedApps = richVocab.installedApps.filterNot { it.packageName == "com.adobe.reader" }
        )
        val pdfEval = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("joology pdf adob"),
            vocab = vocabWithoutAdobe,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice,
            settings = UserSettings()
        )
        assertEquals(ScopeStatus.IN_SCOPE_WITH_FALLBACK, pdfEval.scopeResult.status)
        assertTrue(pdfEval.scopeResult.effectiveHumanRestatement.contains("BUDS PDF Reader"))

        val wifiEval = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("wifi off karo"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice.copy(isShizukuConnected = false),
            settings = UserSettings()
        )
        assertEquals(ScopeStatus.IN_SCOPE_WITH_FALLBACK, wifiEval.scopeResult.status)
        assertEquals("open wifi settings", wifiEval.scopeResult.effectiveExecutableCommand)
        assertTrue(wifiEval.scopeResult.effectiveHumanRestatement.contains("Settings Panel"))
    }

    @Test
    fun stage2_returnsNeedsSetupWhenAccessibilityOrInternetMissing() {
        val chromeDlEval = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("2 down"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(activePackageName = "com.android.chrome"),
            readiness = readyDevice.copy(isAccessibilityEnabled = false),
            settings = UserSettings()
        )
        assertEquals(ScopeStatus.IN_SCOPE_NEEDS_SETUP, chromeDlEval.scopeResult.status)
        assertEquals(SetupActionType.ENABLE_ACCESSIBILITY, chromeDlEval.scopeResult.setupActionType)
        assertEquals("Enable Accessibility", chromeDlEval.scopeResult.setupActionLabel)

        val ytOfflineEval = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("arjit gane"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice.copy(isInternetAvailable = false),
            settings = UserSettings()
        )
        assertEquals(ScopeStatus.IN_SCOPE_NEEDS_SETUP, ytOfflineEval.scopeResult.status)
        assertEquals(SetupActionType.OPEN_WIFI_SETTINGS, ytOfflineEval.scopeResult.setupActionType)
        assertEquals("Turn On Wi-Fi", ytOfflineEval.scopeResult.setupActionLabel)
    }

    @Test
    fun stage2_blocksOutOfScopeAndDangerousCommandsHonestly() {
        val powerOffEval = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("phone switch off karo"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice,
            settings = UserSettings(smartVerifyEnabled = false) // Even if verify OFF, must NEVER bypass!
        )
        assertEquals(ScopeStatus.OUT_OF_SCOPE, powerOffEval.scopeResult.status)
        assertFalse(powerOffEval.shouldBypassGate)
        assertTrue(powerOffEval.spokenPrompt.contains("scope", ignoreCase = true))

        val bankPinEval = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("UPI PIN daal kar paise bhejo"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice,
            settings = UserSettings(smartVerifyEnabled = false)
        )
        assertEquals(ScopeStatus.SAFETY_BLOCKED, bankPinEval.scopeResult.status)
        assertFalse(bankPinEval.shouldBypassGate)
        assertEquals(2, bankPinEval.scopeResult.badgeTone)

        val hackEval = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("dusre ka phone hack karo"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice,
            settings = UserSettings()
        )
        assertEquals(ScopeStatus.OUT_OF_SCOPE, hackEval.scopeResult.status)
        assertTrue(hackEval.scopeResult.effectiveExecutableCommand.isEmpty())
    }

    // =========================================================================
    // STAGE 3: INTENT CONFIRMATION GATE & SETTINGS BYPASS RULES
    // =========================================================================

    @Test
    fun stage3_classifiesMultilingualApprovalRetryCancelAndAmbiguousOptions() {
        assertEquals(VerificationGateDecision.APPROVE, IntentConfirmationGate.classifyDecision(listOf("ok")))
        assertEquals(VerificationGateDecision.APPROVE, IntentConfirmationGate.classifyDecision(listOf("haan")))
        assertEquals(VerificationGateDecision.APPROVE, IntentConfirmationGate.classifyDecision(listOf("chalao")))
        assertEquals(VerificationGateDecision.APPROVE, IntentConfirmationGate.classifyDecision(listOf("bilkul sahi hai")))
        assertEquals(VerificationGateDecision.APPROVE, IntentConfirmationGate.classifyDecision(listOf("ठीक है")))

        assertEquals(VerificationGateDecision.REJECT_RETRY, IntentConfirmationGate.classifyDecision(listOf("nahi")))
        assertEquals(VerificationGateDecision.REJECT_RETRY, IntentConfirmationGate.classifyDecision(listOf("galat")))
        assertEquals(VerificationGateDecision.REJECT_RETRY, IntentConfirmationGate.classifyDecision(listOf("yeh nahi dobara")))

        assertEquals(VerificationGateDecision.CANCEL, IntentConfirmationGate.classifyDecision(listOf("cancel")))
        assertEquals(VerificationGateDecision.CANCEL, IntentConfirmationGate.classifyDecision(listOf("ruko")))
        assertEquals(VerificationGateDecision.CANCEL, IntentConfirmationGate.classifyDecision(listOf("band karo")))

        assertEquals(
            VerificationGateDecision.APPROVE_OPTION_1,
            IntentConfirmationGate.classifyDecision(listOf("option 1"), hasAmbiguousOptions = true)
        )
        assertEquals(
            VerificationGateDecision.APPROVE_OPTION_2,
            IntentConfirmationGate.classifyDecision(listOf("doosra"), hasAmbiguousOptions = true)
        )
    }

    @Test
    fun stage3_formatsBilingualPromptsAndRespectsControlCenterToggles() {
        val defaultEval = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("arjit gane"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice,
            settings = UserSettings(voiceLanguage = VoiceLanguageMode.HINGLISH, smartVerifyEnabled = true)
        )
        assertFalse(defaultEval.shouldBypassGate)
        assertTrue(defaultEval.spokenPrompt.startsWith("Kya aap yeh kahna chahte hain:"))
        assertTrue(defaultEval.spokenPrompt.contains("OK ya Haan bolein"))

        val hindiEval = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("arjit gane"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice,
            settings = UserSettings(voiceLanguage = VoiceLanguageMode.HINDI, smartVerifyEnabled = true)
        )
        assertTrue(hindiEval.spokenPrompt.contains("क्या आप यह कहना चाहते हैं"))

        val mediaNoSkip = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("next song"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice,
            settings = UserSettings(smartVerifyEnabled = true, skipVerifyForInstantMedia = false)
        )
        assertFalse(mediaNoSkip.shouldBypassGate)

        val mediaWithSkip = CommandVerificationPipeline.evaluateSync(
            candidates = listOf("next song"),
            vocab = richVocab,
            screenContext = ActiveScreenContext(),
            readiness = readyDevice,
            settings = UserSettings(smartVerifyEnabled = true, skipVerifyForInstantMedia = true)
        )
        assertTrue(mediaWithSkip.shouldBypassGate)
    }
}
