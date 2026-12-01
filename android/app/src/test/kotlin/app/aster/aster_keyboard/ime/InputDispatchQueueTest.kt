package app.aster.aster_keyboard.ime

import org.junit.Assert.*
import org.junit.Test

class InputDispatchQueueTest {
    @Test fun delayedCorrectionPrecedesFollowingLettersDeletionAndEnter() {
        val queue = InputDispatchQueue(); val output = mutableListOf<String>()
        var token = 0L
        queue.submit { output.add("wrold"); token = queue.pause() }
        queue.submit { output.add("next letter") }
        queue.submit { output.add("backspace") }
        queue.submit { output.add("enter") }
        assertEquals(listOf("wrold"), output)
        queue.resume(token) { output.add("world ") }
        assertEquals(listOf("wrold", "world ", "next letter", "backspace", "enter"), output)
    }
    @Test fun editorChangeDiscardsOldKeysAndLateCorrection() {
        val queue = InputDispatchQueue(); var token = 0L; val output = mutableListOf<String>()
        queue.submit { token = queue.pause() }
        queue.submit { output.add("old field") }
        queue.clear()
        queue.submit { output.add("new field") }
        queue.resume(token) { output.add("stale correction") }
        assertEquals(listOf("new field"), output)
    }
    @Test fun consecutiveBoundariesAndReentrantEventsKeepOrder() {
        val queue = InputDispatchQueue(); val output = mutableListOf<Int>(); var first = 0L; var second = 0L
        queue.submit { first = queue.pause() }
        queue.submit { output.add(2); second = queue.pause() }
        queue.submit { output.add(4); queue.submit { output.add(5) } }
        queue.resume(first) { output.add(1) }
        assertEquals(listOf(1, 2), output)
        queue.resume(first) { fail("Duplicate completion must be ignored") }
        queue.resume(second) { output.add(3) }
        assertEquals(listOf(1, 2, 3, 4, 5), output)
    }
    @Test fun flushKeepsEveryPendingKeyInOrderAndIgnoresTheLateCorrection() {
        val queue = InputDispatchQueue(); val output = mutableListOf<String>(); var token = 0L
        queue.submit { token = queue.pause { output.add("uncorrected.") } }
        queue.submit { assertTrue(queue.flushing); output.add("h") }
        queue.submit { output.add("i") }
        assertTrue(queue.paused)
        queue.flush()
        assertEquals(listOf("uncorrected.", "h", "i"), output)
        assertFalse(queue.paused); assertFalse(queue.flushing)
        queue.resume(token) { fail("A late correction must not follow a flush") }
        queue.submit { output.add("next") }
        assertEquals(listOf("uncorrected.", "h", "i", "next"), output)
    }
    @Test fun settingsChangesInsideTheQueueKeepLaterKeys() {
        val queue = InputDispatchQueue(); val output = mutableListOf<String>(); var token = 0L
        queue.submit { token = queue.pause { fail("The correction arrived first") } }
        queue.submit { output.add("switch"); queue.flush() }
        queue.submit { output.add("h") }; queue.submit { output.add("i") }
        queue.resume(token) { output.add("space") }
        assertEquals(listOf("space", "switch", "h", "i"), output)
    }
    @Test fun clearDropsTheHeldBoundary() {
        val queue = InputDispatchQueue()
        queue.submit { queue.pause { fail("Cleared input must not run") } }
        queue.clear(); queue.flush()
        assertFalse(queue.paused)
    }
}
