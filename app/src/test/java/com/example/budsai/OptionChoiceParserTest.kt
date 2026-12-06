package com.example.budsai

import com.example.budsai.core.copilot.CoPilotChoiceAction
import com.example.budsai.core.copilot.OptionChoiceParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Core Unit Test suite for [OptionChoiceParser] validating multilingual English, Hinglish,
 * and Devanagari Hindi option choices, combined actions, partial-result safety, and edge cases.
 */
class OptionChoiceParserTest {

    @Test
    fun parse_englishOrdinalsAndCardinals_mapsOptions1Through6() {
        val cases = listOf(
            "1" to 1, "one" to 1, "first" to 1, "1st" to 1, "option 1" to 1, "number one" to 1,
            "2" to 2, "two" to 2, "second" to 2, "2nd" to 2, "option 2" to 2, "no. 2" to 2,
            "3" to 3, "three" to 3, "third" to 3, "3rd" to 3, "number 3" to 3, "option three" to 3,
            "4" to 4, "four" to 4, "fourth" to 4, "4th" to 4, "option 4" to 4,
            "5" to 5, "five" to 5, "fifth" to 5, "5th" to 5, "number 5" to 5,
            "6" to 6, "six" to 6, "sixth" to 6, "6th" to 6, "option 6" to 6
        )

        for ((utterance, expectedNum) in cases) {
            val parsed = OptionChoiceParser.parse(utterance)
            assertNotNull("Expected match for '$utterance'", parsed)
            assertEquals("Wrong optionNumber for '$utterance'", expectedNum, parsed!!.optionNumber)
            assertEquals("Wrong zeroBasedIndex for '$utterance'", expectedNum - 1, parsed.zeroBasedIndex)
            assertEquals(CoPilotChoiceAction.SELECT_DEFAULT, parsed.action)
        }
    }

    @Test
    fun parse_hinglishOrdinalsAndCardinals_mapsOptions1Through6() {
        val cases = listOf(
            "pehla" to 1, "pahla" to 1, "pehli" to 1, "ek" to 1,
            "doosra" to 2, "dusra" to 2, "doosri" to 2, "do" to 2, "do number" to 2, "option do" to 2,
            "teesra" to 3, "tisra" to 3, "teesri" to 3, "teen" to 3,
            "chautha" to 4, "chauthi" to 4, "char" to 4, "chaar" to 4,
            "panchwa" to 5, "paanchwa" to 5, "paanch" to 5, "panch" to 5,
            "chhatha" to 6, "chatha" to 6, "chhah" to 6, "chhe" to 6
        )

        for ((utterance, expectedNum) in cases) {
            val parsed = OptionChoiceParser.parse(utterance)
            assertNotNull("Expected Hinglish match for '$utterance'", parsed)
            assertEquals("Wrong optionNumber for '$utterance'", expectedNum, parsed!!.optionNumber)
        }
    }

    @Test
    fun parse_devanagariHindiOrdinals_mapsOptions1Through6() {
        val cases = listOf(
            "पहला" to 1, "ऑप्शन 1" to 1, "नंबर एक" to 1, "एक" to 1,
            "दूसरा" to 2, "ऑप्शन दो" to 2, "नंबर 2" to 2, "दो" to 2,
            "तीसरा" to 3, "ऑप्शन तीन" to 3, "तीन" to 3,
            "चौथा" to 4, "नंबर 4" to 4, "चार" to 4,
            "पांचवा" to 5, "ऑप्शन 5" to 5, "पांच" to 5,
            "छठा" to 6, "नंबर 6" to 6, "छह" to 6
        )

        for ((utterance, expectedNum) in cases) {
            val parsed = OptionChoiceParser.parse(utterance)
            assertNotNull("Expected Hindi match for '$utterance'", parsed)
            assertEquals("Wrong optionNumber for '$utterance'", expectedNum, parsed!!.optionNumber)
        }
    }

    @Test
    fun parse_combinedChoiceAndActionVerbs_extractsNumberActionAndTargetApp() {
        val play = OptionChoiceParser.parse("Option 2 play karo")
        assertNotNull(play)
        assertEquals(2, play!!.optionNumber)
        assertEquals(CoPilotChoiceAction.PLAY, play.action)

        val download = OptionChoiceParser.parse("Number 3 download karo")
        assertNotNull(download)
        assertEquals(3, download!!.optionNumber)
        assertEquals(CoPilotChoiceAction.DOWNLOAD, download.action)

        val adobe = OptionChoiceParser.parse("1 Adobe mein kholo")
        assertNotNull(adobe)
        assertEquals(1, adobe!!.optionNumber)
        assertEquals(CoPilotChoiceAction.OPEN_IN_APP, adobe.action)
        assertEquals("Adobe Acrobat", adobe.targetAppHint)

        val budsPdf = OptionChoiceParser.parse("Option 2 BUDS Reader mein kholo")
        assertNotNull(budsPdf)
        assertEquals(2, budsPdf!!.optionNumber)
        assertEquals(CoPilotChoiceAction.OPEN_IN_APP, budsPdf.action)
        assertEquals("BUDS AI PDF", budsPdf.targetAppHint)

        val mx = OptionChoiceParser.parse("teesra MX Player mein chalao")
        assertNotNull(mx)
        assertEquals(3, mx!!.optionNumber)
        assertEquals(CoPilotChoiceAction.OPEN_IN_APP, mx.action)
        assertEquals("MX Player", mx.targetAppHint)

        val details = OptionChoiceParser.parse("Option 1 details mein padho")
        assertNotNull(details)
        assertEquals(1, details!!.optionNumber)
        assertEquals(CoPilotChoiceAction.READ_DETAILS, details.action)

        val share = OptionChoiceParser.parse("dusra share karo")
        assertNotNull(share)
        assertEquals(2, share!!.optionNumber)
        assertEquals(CoPilotChoiceAction.SHARE, share.action)

        val copy = OptionChoiceParser.parse("number 4 copy karo")
        assertNotNull(copy)
        assertEquals(4, copy!!.optionNumber)
        assertEquals(CoPilotChoiceAction.COPY, copy.action)

        val open = OptionChoiceParser.parse("पहला खोलो")
        assertNotNull(open)
        assertEquals(1, open!!.optionNumber)
        assertEquals(CoPilotChoiceAction.OPEN, open.action)
    }

    @Test
    fun parse_hindiDoAuxiliaryGuard_preventsFalseOptionTwoMatches() {
        val downloadVerb = OptionChoiceParser.parse("download kar do")
        assertNotNull(downloadVerb)
        assertNull("Verb 'kar do' must never parse as Option 2", downloadVerb!!.optionNumber)
        assertEquals(CoPilotChoiceAction.DOWNLOAD, downloadVerb.action)

        val shareVerb = OptionChoiceParser.parse("share kar do")
        assertNotNull(shareVerb)
        assertNull("Verb 'share kar do' must never parse as Option 2", shareVerb!!.optionNumber)
        assertEquals(CoPilotChoiceAction.SHARE, shareVerb.action)

        val copyVerb = OptionChoiceParser.parse("copy kar do")
        assertNotNull(copyVerb)
        assertNull(copyVerb!!.optionNumber)
        assertEquals(CoPilotChoiceAction.COPY, copyVerb.action)

        // Explicit "do" standalone or with option/number MUST still map to 2
        assertEquals(2, OptionChoiceParser.parse("do")?.optionNumber)
        assertEquals(2, OptionChoiceParser.parse("number do")?.optionNumber)
        assertEquals(2, OptionChoiceParser.parse("do option")?.optionNumber)
    }

    @Test
    fun parse_navigationCancelReaderAndFollowUpControls_mapsExactActions() {
        // Next / Previous / Back
        assertEquals(CoPilotChoiceAction.NEXT_BATCH, OptionChoiceParser.parse("Next")?.action)
        assertEquals(CoPilotChoiceAction.NEXT_BATCH, OptionChoiceParser.parse("Aur dikhao")?.action)
        assertEquals(CoPilotChoiceAction.NEXT_BATCH, OptionChoiceParser.parse("और दिखाओ")?.action)
        assertEquals(CoPilotChoiceAction.PREVIOUS_BATCH, OptionChoiceParser.parse("Pichhla")?.action)
        assertEquals(CoPilotChoiceAction.PREVIOUS_BATCH, OptionChoiceParser.parse("पिछला")?.action)
        assertEquals(CoPilotChoiceAction.BACK, OptionChoiceParser.parse("Wapas")?.action)
        assertEquals(CoPilotChoiceAction.BACK, OptionChoiceParser.parse("Back")?.action)

        // Scroll
        assertEquals(CoPilotChoiceAction.SCROLL_DOWN, OptionChoiceParser.parse("Neeche scroll karo")?.action)
        assertEquals(CoPilotChoiceAction.SCROLL_DOWN, OptionChoiceParser.parse("scroll down")?.action)
        assertEquals(CoPilotChoiceAction.SCROLL_UP, OptionChoiceParser.parse("Upar scroll karo")?.action)

        // Cancel / Stop
        listOf("Cancel", "Band karo", "Stop", "Ruko", "Rehne do", "Chhodo", "कैंसल", "बंद करो", "रुको").forEach { phrase ->
            assertEquals("Expected CANCEL for '$phrase'", CoPilotChoiceAction.CANCEL, OptionChoiceParser.parse(phrase)?.action)
        }

        // Deep Reader & AI Follow-up controls
        assertEquals(CoPilotChoiceAction.PAUSE, OptionChoiceParser.parse("Pause")?.action)
        assertEquals(CoPilotChoiceAction.PAUSE, OptionChoiceParser.parse("Ruk jao")?.action)
        assertEquals(CoPilotChoiceAction.RESUME, OptionChoiceParser.parse("Aage padho")?.action)
        assertEquals(CoPilotChoiceAction.REPEAT, OptionChoiceParser.parse("Dobara padho")?.action)
        assertEquals(CoPilotChoiceAction.SHOW_OPTIONS, OptionChoiceParser.parse("Options batao")?.action)
        assertEquals(CoPilotChoiceAction.FOLLOW_UP, OptionChoiceParser.parse("Follow-up sawal puchho")?.action)
        assertEquals(CoPilotChoiceAction.SAVE_NOTE, OptionChoiceParser.parse("Note save karo")?.action)
    }

    @Test
    fun parse_wallpaperTargetsAndWhatsAppShare_extractsTargetsAndRecipient() {
        assertEquals(CoPilotChoiceAction.SET_WALLPAPER, OptionChoiceParser.parse("Wallpaper lagao")?.action)
        assertEquals(CoPilotChoiceAction.WALLPAPER_HOME, OptionChoiceParser.parse("Home screen")?.action)
        assertEquals(CoPilotChoiceAction.WALLPAPER_HOME, OptionChoiceParser.parse("Home screen wallpaper lagao")?.action)
        assertEquals(CoPilotChoiceAction.WALLPAPER_LOCK, OptionChoiceParser.parse("Lock screen")?.action)
        assertEquals(CoPilotChoiceAction.WALLPAPER_BOTH, OptionChoiceParser.parse("Dono")?.action)
        assertEquals(CoPilotChoiceAction.WALLPAPER_BOTH, OptionChoiceParser.parse("Both screens wallpaper")?.action)

        val hinglishWa = OptionChoiceParser.parse("WhatsApp par Rahul Sharma ko bhejo")
        assertNotNull(hinglishWa)
        assertEquals(CoPilotChoiceAction.WHATSAPP_SEND, hinglishWa!!.action)
        assertEquals("Rahul Sharma", hinglishWa.extraPayload)
        assertFalse("WhatsApp recipient send should wait for final result, not fire on partial", hinglishWa.isPartialSafe)

        val englishWa = OptionChoiceParser.parse("Send to Mom on WhatsApp")
        assertNotNull(englishWa)
        assertEquals(CoPilotChoiceAction.WHATSAPP_SEND, englishWa!!.action)
        assertEquals("Mom", englishWa.extraPayload)
    }

    @Test
    fun parseBest_handlesMultiCandidatesPunctuationPartialSafetyAndUnrelatedNoise() {
        // Multi-candidate fallback picks the first valid Hinglish option
        val best = OptionChoiceParser.parseBest(
            candidates = listOf("uh hmm", "Option 3, download karo!", "option 2"),
            isPartial = true
        )
        assertNotNull(best)
        assertEquals(3, best!!.optionNumber)
        assertEquals(CoPilotChoiceAction.DOWNLOAD, best.action)
        assertTrue(best.isPartialSafe)

        // Standalone non-priority action on partial is marked isPartialSafe = false
        val partialOpen = OptionChoiceParser.parse("kholo", isPartial = true)
        assertNotNull(partialOpen)
        assertEquals(CoPilotChoiceAction.OPEN, partialOpen!!.action)
        assertFalse(partialOpen.isPartialSafe)

        // Empty, blank, and conversational chatter must return null
        assertNull(OptionChoiceParser.parse(""))
        assertNull(OptionChoiceParser.parse("   "))
        assertNull(OptionChoiceParser.parse("Aaj mausam kaisa hai"))
        assertNull(OptionChoiceParser.parseBest(listOf("hello world", "good morning")))
    }
}
