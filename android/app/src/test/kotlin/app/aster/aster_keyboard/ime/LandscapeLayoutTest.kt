package app.aster.aster_keyboard.ime

import org.junit.Assert.*
import org.junit.Test

class LandscapeLayoutTest {
    @Test fun phonesKeepAboutHalfTheScreenForTheApp() {
        for (screen in listOf(384, 393, 411, 430)) {
            val height = LandscapeLayout.lettersHeight(screen, numberRow = true)
            assertTrue("$height of $screen dp", height <= screen * .53)
        }
        // The shortest phones stop at the smallest comfortable key.
        assertTrue(LandscapeLayout.lettersHeight(360, numberRow = true) <= 360 * .56)
    }
    @Test fun keysStayLargeEnoughForSecondaryLabels() {
        for (screen in 300..1200) assertTrue(LandscapeLayout.keyHeight(screen) in 35..42)
    }
    @Test fun onlyTallScreensKeepTheNumberRow() {
        assertFalse(LandscapeLayout.showsNumberRow(430)); assertTrue(LandscapeLayout.showsNumberRow(800))
        assertTrue(LandscapeLayout.lettersHeight(800, true) > LandscapeLayout.lettersHeight(800, false))
    }
}
