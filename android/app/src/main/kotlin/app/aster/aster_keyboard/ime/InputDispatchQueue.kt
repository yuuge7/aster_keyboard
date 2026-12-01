package app.aster.aster_keyboard.ime

/** Main-thread input ordering while a word-boundary correction runs off-thread. */
internal class InputDispatchQueue {
    private val events = ArrayDeque<() -> Unit>()
    private var uncorrected: () -> Unit = {}
    var paused = false
        private set
    /** True while held input is delivered immediately, without waiting for corrections. */
    var flushing = false
        private set
    private var draining = false
    private var revision = 0L

    fun submit(event: () -> Unit) { events.addLast(event); drain() }
    /** [boundary] delivers the held key uncorrected if the queue must be flushed. */
    fun pause(boundary: () -> Unit = {}): Long {
        check(!paused); paused = true; uncorrected = boundary; return ++revision
    }
    fun resume(token: Long, boundary: () -> Unit) {
        if (!paused || token != revision) return
        paused = false; uncorrected = {}
        events.addFirst(boundary)
        drain()
    }
    /** Deliver every held key in order now, and ignore the late worker reply. */
    fun flush() {
        if (!paused || draining) return
        revision++; paused = false
        events.addFirst(uncorrected); uncorrected = {}
        flushing = true
        try { drain() } finally { flushing = false }
    }
    /** A replaced editor invalidates both queued keys and worker replies. */
    fun clear() { revision++; paused = false; uncorrected = {}; events.clear() }
    private fun drain() {
        if (draining) return
        draining = true
        try { while (!paused && events.isNotEmpty()) events.removeFirst().invoke() }
        finally { draining = false }
    }
}
