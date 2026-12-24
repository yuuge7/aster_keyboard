package app.aster.aster_keyboard.ime

/** Only cursor offsets are tracked. No field contents are read or retained. */
class SelectionTracker {
    private data class Position(val start: Int, val end: Int, val composingStart: Int = -1, val composingEnd: Int = -1)
    private var cursor = Position(-1, -1)
    private val pending = ArrayDeque<Position>()
    private val acknowledged = ArrayDeque<Position>()
    /** Last offsets reported by the editor; used when a raw key makes [cursor] unknown. */
    private var reported = Position(-1, -1)
    /** True once after the editor reported our cursor position without its composing text. */
    private var compositionLost = false
    fun takeCompositionLost() = compositionLost.also { compositionLost = false }
    val composingEnd get() = cursor.composingEnd
    fun reset(start: Int = -1, end: Int = -1) {
        cursor = Position(start, end); reported = cursor; pending.clear(); acknowledged.clear()
    }
    /** The editor reports a key's movement only if something moved. */
    fun keyEvent() {
        if (cursor.start >= 0) reported = cursor
        cursor = Position(-1, -1); pending.clear(); acknowledged.clear()
    }
    /** Predicted selection offsets, or null when the editor has never reported them. */
    fun position(): Pair<Int, Int>? = (if (cursor.start >= 0) cursor else reported)
        .takeIf { it.start >= 0 && it.end >= 0 }?.let { it.start to it.end }
    fun select(start: Int, end: Int) {
        cursor = Position(start, end, cursor.composingStart, cursor.composingEnd); record()
    }
    private fun record() {
        if (cursor.start < 0 || cursor.end < 0) return
        if (pending.lastOrNull() != cursor) pending.addLast(cursor)
        while (pending.size > 256) pending.removeFirst()
    }
    fun compose(length: Int) {
        if (cursor.start < 0 || cursor.end < 0) return
        val start = cursor.composingStart.takeIf { it >= 0 } ?: minOf(cursor.start, cursor.end)
        cursor = Position(start + length, start + length, start, start + length); record()
    }
    fun commit(length: Int) {
        if (cursor.start < 0 || cursor.end < 0) return
        val start = cursor.composingStart.takeIf { it >= 0 } ?: minOf(cursor.start, cursor.end)
        cursor = Position(start + length, start + length); record()
    }
    fun finishComposition() { cursor = cursor.copy(composingStart = -1, composingEnd = -1); record() }
    fun deleteBefore(length: Int) {
        if (cursor.start < 0 || cursor.start != cursor.end) { keyEvent(); return }
        val start = (cursor.start - length).coerceAtLeast(0)
        cursor = Position(start, start); record()
    }
    /** Acknowledgements may be delayed/coalesced across several words. */
    fun update(start: Int, end: Int, candidatesStart: Int, candidatesEnd: Int): Boolean {
        val position = Position(start, end, candidatesStart, candidatesEnd)
        reported = position
        compositionLost = false
        val index = pending.indexOfLast { it == position }
        if (index >= 0) {
            repeat(index + 1) { acknowledged.addLast(pending.removeFirst()) }
            while (acknowledged.size > 32) acknowledged.removeFirst()
            return true
        }
        if (position == cursor || pending.isNotEmpty() && position in acknowledged) return true
        if (candidatesStart < 0 && cursor.composingStart >= 0 && start == end) {
            val typed = pending.indexOfLast { it.start == start && it.end == end && it.composingStart >= 0 }
            if (typed >= 0 || cursor.start == start && cursor.end == end) {
                repeat(typed + 1) { pending.removeFirst() }
                compositionLost = true
                return true
            }
        }
        reset(start, end); cursor = position
        return false
    }
}
