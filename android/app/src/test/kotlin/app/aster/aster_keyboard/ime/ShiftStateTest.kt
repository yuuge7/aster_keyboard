package app.aster.aster_keyboard.ime

import org.junit.Assert.*
import org.junit.Test

class ShiftStateTest {
    @Test fun oneShotIsConsumed() {
        val state = ShiftState()
        state.tap(1000)
        assertTrue(state.uppercase)
        state.consume()
        assertEquals(ShiftMode.OFF, state.mode)
    }
    @Test fun doubleTapLocksUntilTappedAgain() {
        val state = ShiftState()
        state.tap(1000); state.tap(1200); state.consume()
        assertEquals(ShiftMode.LOCKED, state.mode)
        state.tap(1300)
        assertEquals(ShiftMode.OFF, state.mode)
    }
    @Test fun quickShiftTapsAroundALetterAreSeparateOneShots() {
        val state = ShiftState()
        state.tap(1000); state.consume(); state.tap(1150)
        assertEquals(ShiftMode.ONCE, state.mode)
        state.consume(); assertEquals(ShiftMode.OFF, state.mode)
    }
    @Test fun shiftedLettersIgnoreTheDeviceLocaleAndStayOneCharacter() {
        val locale = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr"))
            assertEquals("I", ShiftState.upper("i"))
            assertEquals("Ș", ShiftState.upper("ș"))
            assertEquals("Ă", ShiftState.upper("ă"))
            assertEquals("ß", ShiftState.upper("ß"))
        } finally { java.util.Locale.setDefault(locale) }
    }
    @Test fun aSlowSecondTapDisablesShift() {
        val state = ShiftState()
        state.tap(1000); state.tap(1600)
        assertEquals(ShiftMode.OFF, state.mode)
    }
    @Test fun changingEditorClearsLockAndTapHistory() {
        val state = ShiftState()
        state.lock(); state.reset(); state.tap(1300)
        assertEquals(ShiftMode.ONCE, state.mode)
    }
    @Test fun automaticCapitalizationPreservesCapsLock() {
        val state = ShiftState()
        state.lock(); state.autoCap(false)
        assertEquals(ShiftMode.LOCKED, state.mode)
    }
    @Test fun manualLowercaseOverridesAutomaticCapitalizationForOneCharacter() {
        val state = ShiftState()
        state.autoCap(true); state.tap(1000); state.autoCap(true)
        assertEquals(ShiftMode.OFF, state.mode)
        state.consume(); state.autoCap(true)
        assertEquals(ShiftMode.ONCE, state.mode)
    }
    @Test fun manualShiftStillWorksWithAutomaticCapitalizationDisabled() {
        val state = ShiftState()
        state.tap(1000); state.autoCap(false)
        assertEquals(ShiftMode.ONCE, state.mode)
        state.consume(); assertEquals(ShiftMode.OFF, state.mode)
    }
}
