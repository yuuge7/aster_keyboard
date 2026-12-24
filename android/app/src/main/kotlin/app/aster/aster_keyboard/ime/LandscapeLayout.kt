package app.aster.aster_keyboard.ime

/**
 * Landscape sizes in dp. A phone on its side is only about 360-430 dp tall, so the
 * letters use about half of it and leave the app's text field visible.
 */
internal object LandscapeLayout {
    const val TOOLBAR = 36
    const val KEY_MARGIN = 2
    const val NUMBER_ROW = 34
    /** The keyboard's own top and bottom padding. */
    private const val PADDING = 9
    /** Shorter keys would hide their secondary labels and be hard to hit. */
    private const val MIN_KEY = 35
    private const val MAX_KEY = 42
    /** Phones keep digits on hold in the top letter row; only tablets have height for another row. */
    fun showsNumberRow(screenHeight: Int) = screenHeight >= 600
    fun keyHeight(screenHeight: Int): Int =
        ((screenHeight / 2 - TOOLBAR - PADDING) / 4 - KEY_MARGIN * 2).coerceIn(MIN_KEY, MAX_KEY)
    /** Full height of the letters page, with the toolbar and any number row. */
    fun lettersHeight(screenHeight: Int, numberRow: Boolean): Int = TOOLBAR + PADDING +
        4 * (keyHeight(screenHeight) + KEY_MARGIN * 2) +
        if (numberRow && showsNumberRow(screenHeight)) NUMBER_ROW + KEY_MARGIN * 2 else 0
}
