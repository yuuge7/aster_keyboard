package app.aster.aster_keyboard.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.*
import org.junit.Test

/** The Android constants are compile-time values, so these run on the JVM without a device. */
class EditorProfileTest {
    private val text = InputType.TYPE_CLASS_TEXT
    @Test fun passwordsAndIncognitoEditorsArePrivate() {
        listOf(text or InputType.TYPE_TEXT_VARIATION_PASSWORD, text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD).forEach { type ->
            val profile = EditorProfile.from(type, EditorInfo.IME_ACTION_DONE)
            assertTrue(profile.sensitive); assertTrue(profile.unreadable); assertFalse(profile.assistedTyping)
            assertEquals(0, profile.caps)
        }
        val incognito = EditorProfile.from(text, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertTrue(incognito.sensitive); assertFalse(incognito.assistedTyping)
    }
    @Test fun specializedEditorsChooseTheirLayoutWithoutAssistance() {
        assertEquals(EditorKind.EMAIL, EditorProfile.from(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 0).kind)
        assertEquals(EditorKind.EMAIL, EditorProfile.from(text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, 0).kind)
        assertEquals(EditorKind.URL, EditorProfile.from(text or InputType.TYPE_TEXT_VARIATION_URI, 0).kind)
        assertEquals(EditorKind.PHONE, EditorProfile.from(InputType.TYPE_CLASS_PHONE, 0).kind)
        assertEquals(EditorKind.DATETIME, EditorProfile.from(InputType.TYPE_CLASS_DATETIME, 0).kind)
        // NUMBER_VARIATION_PASSWORD shares URI's variation bits; the class must win.
        assertEquals(EditorKind.NUMBER, EditorProfile.from(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 0).kind)
        listOf(text or InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_CLASS_NUMBER, text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            .forEach { assertFalse(EditorProfile.from(it, 0).assistedTyping) }
        assertTrue(EditorProfile.from(text or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 0).assistedTyping)
    }
    @Test fun rawEditorsAreUnreadableAndNumberFlagsAreKept() {
        val raw = EditorProfile.from(InputType.TYPE_NULL, 0)
        assertTrue(raw.raw); assertTrue(raw.unreadable); assertFalse(raw.sensitive); assertFalse(raw.assistedTyping)
        val number = EditorProfile.from(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL, 0)
        assertTrue(number.signed); assertTrue(number.decimal); assertFalse(number.multiline)
    }
    @Test fun actionsMultilineAndCapitalizationFollowTheEditor() {
        val message = EditorProfile.from(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            EditorInfo.IME_ACTION_SEND)
        assertTrue(message.multiline); assertEquals(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, message.caps)
        assertEquals(EditorInfo.IME_ACTION_SEND, message.action); assertEquals("Send", message.actionLabel)
        val noAction = EditorProfile.from(text, EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_ENTER_ACTION)
        assertEquals(EditorInfo.IME_ACTION_NONE, noAction.action); assertEquals("↵", noAction.actionLabel)
    }
}
