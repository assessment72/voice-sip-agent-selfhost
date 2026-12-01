package io.github.sparkcyf.voicesipagent.engine

import java.util.ArrayDeque

/**
 * Frames of model speech waiting to be played to the caller, plus the fractional-rate reader
 * that feeds the 20 ms telephony clock.
 *
 * Generations: every model response belongs to a generation. [interrupt] starts a new one and
 * discards everything queued, so audio of the old response that is still in flight from the
 * network (stamped with the old generation) is rejected by [offer] instead of being replayed.
 *
 * Overflow: [offer] keeps the original policy (when full, drop the whole stale backlog and keep
 * the newest frame); [offerDropOldest] drops just the oldest frame. [maxFrames] is a parameter
 * so the bound can be tightened later without touching this class.
 *
 * All methods are synchronized; the reader and writer run on different threads.
 */
class PlayoutBuffer(private val frameSamples: Int, private val maxFrames: Int) {
    init { require(frameSamples > 0 && maxFrames > 0) }

    private val queue = ArrayDeque<ShortArray>()
    private var current: ShortArray? = null
    private var next: ShortArray? = null
    private var position = 0.0

    @Volatile var generation = 0
        private set
    @Volatile var droppedFrames = 0L
        private set
    @Volatile var staleFrames = 0L
        private set
    @Volatile var queuePeak = 0
        private set

    /**
     * Queues [frame]. Returns the number of frames discarded by an overflow reset (0 normally).
     * A frame stamped with an old [frameGeneration] is dropped and counted in [staleFrames].
     */
    @Synchronized
    fun offer(frame: ShortArray, frameGeneration: Int = generation): Int {
        if (frameGeneration != generation) { staleFrames++; return 0 }
        var removed = 0
        if (queue.size >= maxFrames) {
            removed = queue.size
            queue.clear()
            next = null
            droppedFrames += removed
        }
        queue.addLast(frame)
        queuePeak = maxOf(queuePeak, queue.size)
        return removed
    }

    /** Queues [frame]; when full, drops the single oldest queued frame (counted as dropped). */
    @Synchronized
    fun offerDropOldest(frame: ShortArray, frameGeneration: Int = generation) {
        if (frameGeneration != generation) { staleFrames++; return }
        if (queue.size >= maxFrames) {
            queue.pollFirst()
            droppedFrames++
        }
        queue.addLast(frame)
        queuePeak = maxOf(queuePeak, queue.size)
    }

    /** Next 20 ms frame at playback [rate] (1.0 = natural), or null when nothing is queued. */
    @Synchronized
    fun read(rate: Double): ShortArray? {
        if (current == null) current = queue.pollFirst()
        if (next == null) next = queue.pollFirst()
        while (position >= frameSamples && next != null) {
            position -= frameSamples
            current = next
            next = queue.pollFirst()
        }
        if (current == null) return null
        val result = ShortArray(frameSamples)
        for (i in result.indices) {
            while (position >= frameSamples && next != null) {
                position -= frameSamples
                current = next
                next = queue.pollFirst()
            }
            val active = current ?: break
            val index = position.toInt().coerceIn(0, frameSamples - 1)
            val fraction = (position - index).coerceIn(0.0, 1.0)
            val a = active[index].toInt()
            val b = if (index + 1 < frameSamples) active[index + 1].toInt() else next?.get(0)?.toInt() ?: a
            result[i] = Math.round(a + (b - a) * fraction).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            position += rate
        }
        // Once the final frame has been fully consumed, clear it so a later read does not
        // replay the last frame indefinitely while the queue is empty.
        if (position >= frameSamples && next == null) {
            current = null
            position = 0.0
        }
        return result
    }

    /** Frames queued plus the (up to two) frames currently being read. */
    @Synchronized
    fun pendingFrames(): Int = queue.size + (if (current == null) 0 else 1) + (if (next == null) 0 else 1)

    @Synchronized
    fun isEmpty(): Boolean = pendingFrames() == 0

    /** Barge-in: start a new generation and discard everything pending. Returns frames discarded. */
    @Synchronized
    fun interrupt(): Int {
        val discarded = pendingFrames()
        generation++
        queue.clear()
        current = null
        next = null
        position = 0.0
        return discarded
    }
}
