package io.github.sparkcyf.voicesipagent.engine

/**
 * Bounded holding area for caller audio while the model transport cannot accept it yet (session
 * still being set up, or reconnecting). It keeps the start of the caller's speech and hands the
 * frames back strictly in order, so nothing is reordered or sent twice.
 *
 * Until speech is seen only the last [preRollFrames] frames are kept, so a long silent wait does not
 * fill the buffer and push the real beginning out. Once speech has started everything is kept up to
 * [maxFrames]; past that the oldest frames are dropped and counted. Memory is therefore bounded by
 * [maxFrames] frames whatever the outage length.
 *
 * Not thread-safe: the engine guards it with its uplink lock.
 */
class PreReadyAudioBuffer(private val maxFrames: Int, private val preRollFrames: Int) {
    init {
        require(maxFrames > 0)
        require(preRollFrames in 0..maxFrames)
    }

    private val frames = ArrayDeque<ShortArray>()
    private var speechSeen = false

    @Volatile var droppedFrames = 0L
        private set

    val size: Int get() = frames.size

    fun isEmpty(): Boolean = frames.isEmpty()

    /** Stores a copy of [frame]; [speech] marks frames the caller was actually speaking in. */
    fun offer(frame: ShortArray, speech: Boolean) {
        if (speech) speechSeen = true
        frames.addLast(frame.copyOf())
        val limit = if (speechSeen) maxFrames else preRollFrames
        while (frames.size > limit) {
            frames.removeFirst()
            // Trimmed leading silence is not lost speech, so only count drops after speech began.
            if (speechSeen) droppedFrames++
        }
    }

    fun peek(): ShortArray? = frames.firstOrNull()

    fun removeHead() {
        frames.removeFirstOrNull()
        if (frames.isEmpty()) speechSeen = false
    }

    fun clear() {
        frames.clear()
        speechSeen = false
    }
}
