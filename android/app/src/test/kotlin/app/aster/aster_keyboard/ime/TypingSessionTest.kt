package app.aster.aster_keyboard.ime

import org.junit.Assert.*
import org.junit.Test

class TypingSessionTest {
    private class Editor : TextEditor {
        var text = ""; var following = ""; private var start = -1
        override fun compose(text: String) { if (start < 0) start = this.text.length; this.text = this.text.take(start) + text }
        override fun commit(text: String) { if (start >= 0) this.text = this.text.take(start); this.text += text; start = -1 }
        override fun finish() { start = -1 }
        override fun before(length: Int) = text.takeLast(length)
        override fun after(length: Int) = following.take(length)
        override fun replaceBefore(length: Int, text: String) { finish(); this.text = this.text.dropLast(length) + text }
    }
    private fun type(session: TypingSession, text: String, punctuation: Boolean = true, doubleSpace: Boolean = true, correction: (String) -> String? = { null }) {
        text.forEachIndexed { index, char -> session.type(char.toString(), true, correction, punctuation, doubleSpace, index * 100L) }
    }
    @Test fun correctsAtWordBoundaryAndBackspaceRestoresOriginal() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "teh ", correction = { if (it == "teh") "the" else null })
        assertEquals("the ", editor.text); assertTrue(session.backspace()); assertEquals("teh", editor.text)
        assertEquals("teh", session.word)
    }
    @Test fun punctuationInsertsOneSpaceWithoutDuplicatingManualSpace() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "hello, world")
        assertEquals("hello, world", editor.text)
    }
    @Test fun spaceAfterUndoKeepsOriginalAndDoesNotCreateAnotherUndo() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "teh ", correction = { "the" })
        assertTrue(session.backspace())
        type(session, " ", correction = { fail("An undone correction must not be retried"); null })
        assertEquals("teh ", editor.text)
        assertEquals("", session.word)
        assertFalse(session.backspace())
    }
    @Test fun punctuationAndEnterAfterUndoKeepOriginalSpelling() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "teh,", correction = { "the" }); assertTrue(session.backspace())
        type(session, "!", correction = { "the" })
        assertEquals("teh! ", editor.text)

        type(session, "teh ", correction = { "the" }); assertTrue(session.backspace())
        assertNull(session.finishWord { "the" })
        assertEquals("teh! teh", editor.text)
    }
    @Test fun undoOnlyProtectsCurrentOccurrence() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "teh ", correction = { if (it == "teh") "the" else null })
        assertTrue(session.backspace())
        type(session, " teh ", correction = { if (it == "teh") "the" else null })
        assertEquals("teh the ", editor.text)
    }
    @Test fun editingAnUndoneWordAllowsCorrectionAgain() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "teh ", correction = { "the" }); assertTrue(session.backspace())
        type(session, "x ", correction = { if (it == "tehx") "text" else null })
        assertEquals("text ", editor.text)
        assertTrue(session.backspace()); assertEquals("tehx", editor.text)
        assertTrue(session.backspace())
        type(session, " ", correction = { if (it == "teh") "the" else null })
        assertEquals("the ", editor.text)
    }
    @Test fun acceptingASuggestionAfterUndoStillReplacesTheWord() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "teh ", correction = { "the" }); assertTrue(session.backspace())
        session.accept("the")
        assertEquals("the ", editor.text)
        type(session, "teh ", correction = { "the" })
        assertEquals("the the ", editor.text)
    }
    @Test fun punctuationSpacingCanBeDisabled() {
        val editor = Editor(); type(TypingSession(editor), "hello,world!", punctuation = false)
        assertEquals("hello,world!", editor.text)
    }
    @Test fun punctuationSequencesDoNotAccumulateSpaces() {
        val editor = Editor(); type(TypingSession(editor), "what!?")
        assertEquals("what!? ", editor.text)
    }
    @Test fun fastDoubleSpaceInsertsPeriod() {
        val editor = Editor(); type(TypingSession(editor), "hello  ")
        assertEquals("hello. ", editor.text)
    }
    @Test fun slowDoubleSpaceAndDisabledSettingPreserveSpaces() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "hello ")
        session.type(" ", true, { null }, true, true, 2000)
        assertEquals("hello  ", editor.text)
        val other = Editor(); type(TypingSession(other), "hello  ", doubleSpace = false)
        assertEquals("hello  ", other.text)
    }
    @Test fun numbersAndExistingPunctuationDoNotBecomePeriods() {
        val editor = Editor(); type(TypingSession(editor), "hello.  ")
        assertEquals("hello.  ", editor.text)
    }
    @Test fun deletingCompositionPreservesSurroundingText() {
        val editor = Editor().apply { text = "before " }; val session = TypingSession(editor)
        type(session, "română"); assertTrue(session.backspace()); assertEquals("before român", editor.text)
    }
    @Test fun resetClearsUndoWhenCursorOrEditorChanges() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "teh ", correction = { "the" }); session.reset()
        assertFalse(session.backspace()); assertEquals("the ", editor.text); assertEquals("", session.word)
    }
    @Test fun acceptingSuggestionReplacesCompositionAndAddsSpace() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "mul"); session.accept("mulțumesc")
        assertEquals("mulțumesc ", editor.text); assertEquals("", session.word)
    }
    @Test fun disablingCompositionCommitsOrdinaryText() {
        val editor = Editor(); val session = TypingSession(editor)
        session.type("a", false, { "b" }, false, false, 0)
        assertEquals("a", editor.text); assertEquals("", session.word)
    }
    @Test fun enterCanFinishAndCorrectTheWordWithoutInsertingANewline() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "teh"); session.finishWord { "the" }
        assertEquals("the", editor.text); assertEquals("", session.word)
    }
    @Test fun punctuationSpacingPreservesDecimalCommasAndTimes() {
        val editor = Editor(); type(TypingSession(editor), "1,5 lei 12:30")
        assertEquals("1,5 lei 12:30", editor.text)
    }
    @Test fun acceptedSuggestionsAttachPunctuationAndAvoidDuplicateSpaces() {
        for ((punctuation, expected) in listOf("," to "hello, ", "." to "hello.", "!" to "hello! ", ")" to "hello)")) {
            val editor = Editor(); val session = TypingSession(editor)
            type(session, "hel"); session.accept("hello"); type(session, punctuation)
            assertEquals(expected, editor.text)
        }
        val editor = Editor(); val session = TypingSession(editor)
        session.accept("hello"); type(session, " world")
        assertEquals("hello world", editor.text)
    }
    @Test fun punctuationAfterASuggestionStillAttachesWithSpacingDisabled() {
        val editor = Editor(); val session = TypingSession(editor)
        session.accept("hello"); type(session, ",world", punctuation = false)
        assertEquals("hello,world", editor.text)
    }
    @Test fun wordFragmentsAreNeverCorrected() {
        val correct = { word: String -> if (word == "teh") "the" else null }
        for (before in listOf("inter", "20", "adn_", "@", "#", "x/", "don'")) {
            val editor = Editor().apply { text = before }; val session = TypingSession(editor)
            type(session, "teh ", correction = correct)
            assertEquals("${before}teh ", editor.text)
            type(session, "teh ", correction = correct)
            assertEquals("The next whole word is still corrected", "${before}teh the ", editor.text)
        }
        for (before in listOf("", "hello ", "(", "\"", "'", "\n")) {
            val editor = Editor().apply { text = before }; val session = TypingSession(editor)
            type(session, "teh ", correction = correct)
            assertEquals("${before}the ", editor.text)
        }
    }
    @Test fun editingAFragmentDoesNotEnableCorrection() {
        val editor = Editor().apply { text = "20" }; val session = TypingSession(editor)
        type(session, "tehx"); assertTrue(session.backspace())
        assertFalse(session.correctionAllowed)
        type(session, " ", correction = { "the" })
        assertEquals("20teh ", editor.text)
    }
    @Test fun suggestionsNeverReplaceOnlyTheEndOfAnExistingWord() {
        for (before in listOf("20", "www.hell", "@hell")) {
            val editor = Editor().apply { text = before }; val session = TypingSession(editor)
            type(session, "o")
            assertFalse(before, session.suggestionsAllowed)
        }
        for (before in listOf("", "hello ", "@", "#", "snake_", "x/", "(")) {
            val editor = Editor().apply { text = before }; val session = TypingSession(editor)
            type(session, "jo")
            assertTrue(before, session.suggestionsAllowed)
        }
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "a".repeat(41))
        assertFalse("Past the composition limit only a fragment is composing", session.suggestionsAllowed)
        type(session, " hi")
        assertTrue("The next whole word is suggested again", session.suggestionsAllowed)
    }
    @Test fun wordsLongerThanTheCompositionLimitStayFragments() {
        val editor = Editor(); val session = TypingSession(editor); val word = "a".repeat(40) + "teh"
        type(session, "$word ", correction = { if (it == "teh") "the" else null })
        assertEquals("$word ", editor.text)
    }
    @Test fun onlySpacesAndSentencePunctuationTriggerCorrection() {
        for (text in listOf(" ", ".", ",", "!", "?", ":", ";", ")", "\"", "”", "…", "—")) assertTrue(text, TypingSession.correctsAt(text))
        for (text in listOf("2", "_", "@", "/", "#", "-", "\\", "=", "(", "+", "€", "SS")) assertFalse(text, TypingSession.correctsAt(text))
    }
    @Test fun automaticSpacesDoNotBreakAddressesEmoticonsOrQuotes() {
        for ((input, expected) in listOf(
            "http://x" to "http://x", ":d" to ":d", "hello :d" to "hello :d", ";d" to ";d", "note:this" to "note: this",
            "\"hello!\" " to "\"hello!\" ", "'hello!' " to "'hello!' ", "don't go! 'ok" to "don't go! 'ok",
            "he said,\"hi" to "he said, \"hi", "„bună!” " to "„bună!” ", "a!=b" to "a!=b", "hello,world" to "hello, world",
        )) {
            val editor = Editor(); type(TypingSession(editor), input)
            assertEquals(expected, editor.text)
        }
    }
    @Test fun continuingAWholeWordCorrectsTheWholeWord() {
        val correct = { word: String -> if (word == "keyboarf") "keyboard" else null }
        for (before in listOf("", "my ", "(", "\"", "❤️ ")) {
            val editor = Editor().apply { text = "${before}keybo" }; val session = TypingSession(editor)
            type(session, "arf ", correction = correct)
            assertEquals("${before}keyboard ", editor.text)
            assertTrue(session.backspace()); assertEquals("${before}keyboarf", editor.text)
        }
    }
    @Test fun addressesTagsAndWordMiddlesAreNotResumed() {
        for (before in listOf("www.te", "@te", "#te", "a_te", "x/te", "20te", "well-te")) {
            val editor = Editor().apply { text = before }; val session = TypingSession(editor)
            type(session, "h ", correction = { "wrong" })
            assertEquals("${before}h ", editor.text)
        }
        val editor = Editor().apply { text = "te"; following = "llo" }; val session = TypingSession(editor)
        type(session, "h")
        assertFalse(session.correctionAllowed)
    }
    @Test fun emojiDirectlyBeforeAWordDoesNotStopCorrection() {
        val editor = Editor().apply { text = "❤️" }; val session = TypingSession(editor)
        type(session, "teh ", correction = { if (it == "teh") "the" else null })
        assertEquals("❤️the ", editor.text)
    }
    @Test fun editorsThatEndTheCompositionAfterEveryKeyStillGetCorrections() {
        val editor = Editor().apply { text = "see " }; val session = TypingSession(editor)
        val correct = { word: String -> if (word == "teh") "the" else null }
        "teh".forEach { type(session, it.toString()); session.detach() }
        assertEquals("see teh", editor.text); assertEquals("teh", session.word)
        type(session, " ", correction = correct)
        assertEquals("see the ", editor.text)
        assertTrue(session.backspace()); assertEquals("see teh", editor.text)
        session.detach(); type(session, " ", correction = correct)
        assertEquals("Undo still holds after the editor detaches the word", "see teh ", editor.text)
    }
    @Test fun aDetachedWordIsForgottenWhenTheTextChanged() {
        val editor = Editor(); val session = TypingSession(editor)
        type(session, "teh"); session.detach(); editor.text = "sent"
        type(session, " ", correction = { "the" })
        assertEquals("sent ", editor.text)
        type(session, "teh"); session.detach(); editor.text = ""
        session.accept("the")
        assertEquals("", editor.text)
        type(session, "ok"); session.detach()
        assertTrue(session.backspace()); assertEquals("o", editor.text)
    }
}
