package app.aster.aster_keyboard.ime

import org.junit.Assert.*
import org.junit.Test

class KeyGestureTest {
    private val slop = 8f
    private val step = 12f
    @Test fun onlyAMostlyHorizontalMoveOfAStepStartsADrag() {
        assertFalse(KeyGesture.startsDrag(11f, 0f, slop, step)) // Below one cursor step.
        assertTrue(KeyGesture.startsDrag(12f, 0f, slop, step))
        assertTrue(KeyGesture.startsDrag(-12f, 5f, slop, step))
        assertFalse(KeyGesture.startsDrag(20f, 20f, slop, step)) // Diagonal stays a key press.
        assertFalse(KeyGesture.startsDrag(14f, 0f, 16f, step)) // The touch slop also applies.
    }
    @Test fun dragStepsAreIncrementalAndBoundedPerEvent() {
        assertEquals(2, KeyGesture.dragSteps(25f, step, 0))
        assertEquals(1, KeyGesture.dragSteps(37f, step, 2))
        assertEquals(0, KeyGesture.dragSteps(37f, step, 3))
        assertEquals(-3, KeyGesture.dragSteps(-12f, step, 2)) // Reversing moves back.
        assertEquals(8, KeyGesture.dragSteps(1000f, step, 0))
        assertEquals(-8, KeyGesture.dragSteps(-1000f, step, 0))
    }
    @Test fun driftBeyondTheKeyAndSlopCancels() {
        assertFalse(KeyGesture.outside(-8f, 50f, 100, 100, slop))
        assertFalse(KeyGesture.outside(108f, 108f, 100, 100, slop))
        assertTrue(KeyGesture.outside(-8.5f, 50f, 100, 100, slop))
        assertTrue(KeyGesture.outside(50f, 108.5f, 100, 100, slop))
    }
}
