package app.aster.aster_keyboard.ime

import android.icu.text.BreakIterator
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.util.Locale

/** Does not retain editor contents; always resolves the focused connection. */
class InputConnectionController(private val connection: () -> InputConnection?) : TextEditor {
    val selection = SelectionTracker()
    fun batch(action: () -> Unit) {
        val ic = connection()
        ic?.beginBatchEdit()
        try { action() } finally { ic?.endBatchEdit() }
    }
    override fun commit(text: String) { connection()?.let { selection.commit(text.length); if (!it.commitText(text, 1)) selection.reset() } }
    override fun compose(text: String) { connection()?.let { selection.compose(text.length); if (!it.setComposingText(text, 1)) selection.reset() } }
    override fun finish() { connection()?.let { selection.finishComposition(); it.finishComposingText() } }
    override fun before(length: Int): String = connection()?.getTextBeforeCursor(length, 0)?.toString().orEmpty()
    override fun after(length: Int): String = connection()?.getTextAfterCursor(length, 0)?.toString().orEmpty()
    override fun replaceBefore(length: Int, text: String) {
        connection()?.let { ic ->
            ic.beginBatchEdit()
            try {
                selection.deleteBefore(length); ic.deleteSurroundingText(length, 0)
                if (text.isNotEmpty()) { selection.commit(text.length); ic.commitText(text, 1) }
            }
            finally { ic.endBatchEdit() }
        }
    }
    fun delete(sensitive: Boolean) {
        val ic = connection() ?: return
        // Never ask the editor for password contents, even transiently.
        if (sensitive) { key(KeyEvent.KEYCODE_DEL); return }
        if (!ic.getSelectedText(0).isNullOrEmpty()) { selection.commit(0); ic.commitText("", 1); return }
        val before = ic.getTextBeforeCursor(128, 0)?.toString().orEmpty()
        if (before.isEmpty()) { key(KeyEvent.KEYCODE_DEL); return }
        val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
        breaks.setText(before)
        val boundary = breaks.preceding(before.length)
        if (boundary >= 0) { selection.deleteBefore(before.length - boundary); ic.deleteSurroundingText(before.length - boundary, 0) }
        else { selection.keyEvent(); ic.deleteSurroundingTextInCodePoints(1, 0) }
    }
    fun enter(profile: EditorProfile) {
        val ic = connection() ?: return
        if (profile.action in setOf(EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEARCH,
                EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_NEXT,
                EditorInfo.IME_ACTION_PREVIOUS, EditorInfo.IME_ACTION_DONE)) {
            selection.keyEvent()
            if (ic.performEditorAction(profile.action)) return
        }
        if (profile.multiline) commit("\n") else key(KeyEvent.KEYCODE_ENTER)
    }
    /** Android only moves focus for unmodified arrows, so Shift+arrow selection is always safe. */
    fun move(right: Boolean, select: Boolean, profile: EditorProfile) {
        if (select) key(if (right) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_SHIFT_ON)
        else moveBy(if (right) 1 else -1, profile)
    }
    fun navigate(direction: String, select: Boolean, profile: EditorProfile) {
        if (direction in listOf("up", "down") && !select && !profile.raw) {
            if (profile.sensitive || !profile.multiline) return
            val (start, end) = selection.position() ?: return
            // Android leaves an arrow unhandled when the whole text is selected.
            if (start != end) { (if (direction == "down") maxOf(start, end) else minOf(start, end)).let { select(it, it) }; return }
            if (!hasText(after = direction == "down")) return
        }
        val code = when (direction) {
            "up" -> KeyEvent.KEYCODE_DPAD_UP; "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "home" -> KeyEvent.KEYCODE_MOVE_HOME; "end" -> KeyEvent.KEYCODE_MOVE_END
            else -> return
        }
        key(code, if (select) KeyEvent.META_SHIFT_ON else 0)
    }
    /** An arrow the editor cannot use would move focus, sending typing to another field. */
    private fun hasText(after: Boolean): Boolean {
        val ic = connection() ?: return false
        return !(if (after) ic.getTextAfterCursor(1, 0) else ic.getTextBeforeCursor(1, 0)).isNullOrEmpty()
    }
    fun deleteWord(sensitive: Boolean) {
        if (sensitive) { key(KeyEvent.KEYCODE_DEL); return }
        val ic = connection() ?: return
        if (!ic.getSelectedText(0).isNullOrEmpty()) { selection.commit(0); ic.commitText("", 1); return }
        val before = before(256)
        val length = WordDeletion.length(before)
        if (length > 0) { selection.deleteBefore(length); ic.deleteSurroundingText(length, 0) }
    }
    /**
     * Moves by whole characters with setSelection, which cannot leave the field.
     * Finding a character edge needs a short transient read, so private fields are
     * never moved. Raw editors, such as terminals, handle arrow keys themselves.
     */
    fun moveBy(steps: Int, profile: EditorProfile) {
        val forward = steps > 0
        var remaining = kotlin.math.abs(steps).coerceAtMost(32)
        if (remaining == 0 || profile.sensitive) return
        if (profile.raw) {
            batch { repeat(remaining) { key(if (forward) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT) } }
            return
        }
        val (start, end) = selection.position() ?: return
        val ic = connection() ?: return
        var target = if (forward) maxOf(start, end) else minOf(start, end)
        if (start != end) remaining-- // Like an arrow key, the first step collapses a selection.
        if (remaining > 0) {
            val text = (if (forward) ic.getTextAfterCursor(256, 0) else ic.getTextBeforeCursor(256, 0))?.toString() ?: return
            val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
            breaks.setText(text)
            var offset = if (forward) breaks.first() else breaks.last()
            while (remaining-- > 0) {
                val next = if (forward) breaks.next() else breaks.previous()
                if (next == BreakIterator.DONE) break
                offset = next
            }
            target += if (forward) offset else offset - text.length
        }
        if (target >= 0 && (start != end || target != start)) select(target, target)
    }
    private fun select(start: Int, end: Int) {
        if (connection()?.setSelection(start, end) == true) selection.select(start, end)
    }
    /**
     * Delivers held keys after their own [word] ending at [anchor], then restores
     * the person's new selection. Does nothing if that word is no longer there.
     */
    fun deliverAt(anchor: Int, word: String, start: Int, end: Int, deliver: () -> Unit) {
        if (anchor < 0 || word.isEmpty()) return
        batch {
            select(anchor, anchor)
            var moved = 0
            if (before(word.length) == word) {
                deliver()
                moved = (selection.position()?.first ?: anchor) - anchor
            }
            fun shifted(offset: Int) = if (offset > anchor) maxOf(anchor + moved, offset + moved) else offset
            select(shifted(start), shifted(end))
        }
    }
    fun selectAll() { selection.keyEvent(); connection()?.performContextMenuAction(android.R.id.selectAll) }
    fun contextAction(action: Int) { selection.keyEvent(); connection()?.performContextMenuAction(action) }
    fun caps(flags: Int): Boolean = flags != 0 && (connection()?.getCursorCapsMode(flags) ?: 0) != 0
    /**
     * Like InputMethodService.sendDownUpKeyEvents: marked as soft-keyboard keys so
     * arrows, Home, End and Enter do not take the app out of touch mode.
     */
    private fun key(code: Int, meta: Int = 0) {
        val ic = connection() ?: return
        selection.keyEvent()
        val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
        val down = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags))
        ic.sendKeyEvent(KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags))
    }
}
