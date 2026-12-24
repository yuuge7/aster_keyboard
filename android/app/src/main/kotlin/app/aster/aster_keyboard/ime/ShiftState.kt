package app.aster.aster_keyboard.ime

enum class ShiftMode { OFF, ONCE, LOCKED }

class ShiftState {
    var mode = ShiftMode.OFF
        private set
    private var lastTap = -1000L
    private var manual = false
    val uppercase get() = mode != ShiftMode.OFF
    fun tap(now: Long) {
        manual = true
        mode = when {
            mode == ShiftMode.LOCKED -> ShiftMode.OFF
            now - lastTap in 0..350 -> ShiftMode.LOCKED
            mode == ShiftMode.ONCE -> ShiftMode.OFF
            else -> ShiftMode.ONCE
        }
        lastTap = now
    }
    fun lock() { mode = ShiftMode.LOCKED; manual = true }
    /** Typing between two Shift taps makes them separate taps, never a double tap. */
    fun consume() { if (mode == ShiftMode.ONCE) mode = ShiftMode.OFF; if (mode != ShiftMode.LOCKED) manual = false; lastTap = -1000L }
    fun reset() { mode = ShiftMode.OFF; lastTap = -1000L; manual = false }
    fun autoCap(enabled: Boolean) { if (mode != ShiftMode.LOCKED && !manual) mode = if (enabled) ShiftMode.ONCE else ShiftMode.OFF }
    companion object {
        /**
         * Shifted form of one typed key, independent of the device locale (a Turkish
         * locale would turn i into İ). Letters without a one-character capital, such as ß, stay as typed.
         */
        fun upper(text: String): String = if (text.length == 1) text[0].uppercaseChar().toString()
            else text.uppercase(java.util.Locale.ROOT)
    }
}
