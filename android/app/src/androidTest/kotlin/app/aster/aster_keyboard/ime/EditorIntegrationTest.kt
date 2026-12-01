package app.aster.aster_keyboard.ime

import android.text.InputType
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorIntegrationTest {
    private class RecordingConnection : BaseInputConnection(
        View(InstrumentationRegistry.getInstrumentation().targetContext), true) {
        var reads = 0
        var committed: String? = null
        var editorAction = -1
        var deleted = 0
        var keys = 0
        var selected: CharSequence? = null
        var preceding = "hello"
        var following = ""
        var selection: Pair<Int, Int>? = null
        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence { reads++; return preceding.takeLast(n) }
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence { reads++; return following.take(n) }
        override fun setSelection(start: Int, end: Int): Boolean { selection = start to end; return true }
        override fun getSelectedText(flags: Int): CharSequence? { reads++; return selected }
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean { committed = text?.toString(); return true }
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean { deleted = beforeLength; return true }
        override fun performEditorAction(actionCode: Int): Boolean { editorAction = actionCode; return true }
        override fun sendKeyEvent(event: android.view.KeyEvent): Boolean { keys++; return true }
    }
    @Test fun passwordDeleteDoesNotReadEditorContents() {
        val connection = RecordingConnection()
        InputConnectionController { connection }.delete(true)
        assertEquals(0, connection.reads)
        assertEquals(2, connection.keys)
    }
    private val plain = EditorProfile(multiline = true)
    private val private = EditorProfile(sensitive = true, multiline = true)
    @Test fun cursorMovementStaysInsideTheFieldAndKeepsWholeCharacters() {
        val connection = RecordingConnection().apply { preceding = "hi😀"; following = "👍🏽x" }
        val editor = InputConnectionController { connection }
        editor.selection.reset(4, 4)
        editor.moveBy(1, plain); assertEquals(8 to 8, connection.selection)
        editor.selection.reset(4, 4)
        editor.moveBy(-1, plain); assertEquals(2 to 2, connection.selection)
        editor.selection.reset(4, 4)
        editor.moveBy(30, plain); assertEquals(9 to 9, connection.selection)
        editor.selection.reset(4, 4)
        editor.moveBy(-30, plain); assertEquals(0 to 0, connection.selection)
        editor.selection.reset(1, 3)
        editor.move(right = true, select = false, profile = plain); assertEquals(3 to 3, connection.selection)
        assertEquals("No arrow key may reach Android focus navigation", 0, connection.keys)
    }
    @Test fun cursorMovementAtAnEdgeOrUnknownPositionDoesNothing() {
        val connection = RecordingConnection()
        val editor = InputConnectionController { connection }
        editor.moveBy(1, plain)
        editor.selection.reset(5, 5)
        editor.moveBy(1, plain)
        editor.navigate("down", false, plain)
        editor.navigate("up", false, EditorProfile())
        assertNull(connection.selection); assertEquals(0, connection.keys)
        editor.navigate("up", false, plain); assertEquals(2, connection.keys)
    }
    @Test fun lineMovementCollapsesASelectionWithoutAnArrowKey() {
        val connection = RecordingConnection()
        val editor = InputConnectionController { connection }
        editor.selection.reset(0, 5)
        editor.navigate("up", false, plain); assertEquals(0 to 0, connection.selection)
        editor.selection.reset(0, 5)
        editor.navigate("down", false, plain); assertEquals(5 to 5, connection.selection)
        assertEquals(0, connection.keys)
    }
    @Test fun privateCursorMovementNeverReadsMovesOrSendsArrowKeys() {
        val connection = RecordingConnection()
        val editor = InputConnectionController { connection }
        editor.selection.reset(2, 2)
        editor.moveBy(-3, private); editor.moveBy(3, private)
        listOf("up", "down").forEach { editor.navigate(it, false, private) }
        assertEquals(0, connection.reads); assertEquals(0, connection.keys); assertNull(connection.selection)
        editor.move(right = true, select = true, profile = private)
        assertEquals(0, connection.reads); assertEquals(2, connection.keys)
    }
    @Test fun rawEditorsReceiveArrowAndDeleteKeysWithoutReads() {
        val connection = RecordingConnection()
        val editor = InputConnectionController { connection }
        val raw = EditorProfile.from(EditorInfo().apply { inputType = InputType.TYPE_NULL })
        assertTrue(raw.raw); assertFalse(raw.assistedTyping); assertTrue(raw.unreadable)
        editor.moveBy(-3, raw); editor.navigate("up", false, raw); editor.delete(raw.unreadable)
        assertEquals(0, connection.reads); assertEquals(10, connection.keys)
    }
    private fun realEditor(text: String, action: (android.widget.EditText, InputConnectionController) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val field = android.widget.EditText(instrumentation.targetContext)
            field.setText(text); field.setSelection(text.length)
            val connection = field.onCreateInputConnection(EditorInfo())!!
            val editor = InputConnectionController { connection }
            editor.selection.reset(text.length, text.length)
            action(field, editor)
        }
    }
    @Test fun heldKeysStayWithTheirWordWhenTheCursorMoves() = realEditor("one ") { field, editor ->
        val session = TypingSession(editor)
        "two".forEach { session.type(it.toString(), true, { null }, true, true, 0) }
        field.setSelection(1)
        editor.selection.update(1, 1, 4, 7)
        editor.deliverAt(7, session.word, 1, 1) { session.type(".", true, { null }, true, true, 0) }
        assertEquals("one two.", field.text.toString())
        assertEquals("The new cursor position must be kept", 1, field.selectionStart)
    }
    @Test fun heldKeysAreNotDeliveredAfterTheirWordIsGone() = realEditor("replaced") { field, editor ->
        editor.selection.reset(2, 2); field.setSelection(2)
        editor.deliverAt(8, "two", 2, 2) { fail("The word no longer exists") }
        assertEquals("replaced", field.text.toString()); assertEquals(2, field.selectionStart)
    }
    @Test fun dateAndTimeEditorsUseTheirOwnLayout() {
        listOf(InputType.TYPE_DATETIME_VARIATION_NORMAL, InputType.TYPE_DATETIME_VARIATION_DATE, InputType.TYPE_DATETIME_VARIATION_TIME).forEach {
            val profile = EditorProfile.from(EditorInfo().apply { inputType = InputType.TYPE_CLASS_DATETIME or it })
            assertEquals(EditorKind.DATETIME, profile.kind); assertFalse(profile.assistedTyping)
        }
    }
    @Test fun privateWordDeletionAndLineNavigationNeverReadContents() {
        val connection = RecordingConnection()
        val editor = InputConnectionController { connection }
        editor.deleteWord(true)
        listOf("home", "end", "up", "down").forEach { editor.navigate(it, select = true, profile = private) }
        assertEquals(0, connection.reads)
        assertEquals(10, connection.keys)
    }
    @Test fun deletionReplacesASelection() {
        val connection = RecordingConnection().apply { selected = "word" }
        InputConnectionController { connection }.delete(false)
        assertEquals("", connection.committed)
        assertEquals(0, connection.deleted)
    }
    @Test fun deletionPreservesUnicodeCodepoints() {
        val connection = RecordingConnection().apply { preceding = "hi😀" }
        InputConnectionController { connection }.delete(false)
        assertEquals(2, connection.deleted)
    }
    @Test fun actionAndNewlineAreDifferentOperations() {
        val connection = RecordingConnection()
        val editor = InputConnectionController { connection }
        editor.enter(EditorProfile(action = EditorInfo.IME_ACTION_SEARCH))
        assertEquals(EditorInfo.IME_ACTION_SEARCH, connection.editorAction)
        editor.enter(EditorProfile(multiline = true, action = EditorInfo.IME_ACTION_NONE))
        assertEquals("\n", connection.committed)
    }
    @Test fun editorFlagsChooseSafeLayouts() {
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val profile = EditorProfile.from(info)
        assertTrue(profile.sensitive)
        assertEquals(EditorKind.NUMBER, profile.kind)
        assertEquals(0, profile.caps)
        assertEquals("Done", profile.actionLabel)
    }
    @Test fun noEnterActionIsRespected() {
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        }
        assertEquals(EditorInfo.IME_ACTION_NONE, EditorProfile.from(info).action)
    }
    @Test fun assistedTypingIsDisabledForPrivateAndSpecializedEditors() {
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_PHONE,
        ).forEach { type ->
            assertFalse(EditorProfile.from(EditorInfo().apply { inputType = type }).assistedTyping)
        }
    }
}
