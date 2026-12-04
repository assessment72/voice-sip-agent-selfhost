package io.github.sparkcyf.voicesipagent.engine

import java.util.ArrayDeque
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Bounded source-audio queue with a streaming WSOLA reader for the fixed 20 ms telephony clock.
 *
 * WSOLA uses 40 ms windows, a 20 ms synthesis hop, and a 5 ms local correlation search. It
 * advances the analysis position according to [rate] while overlap-adding similar waveform
 * regions, so playback duration changes without the direct pitch shift caused by sample skipping.
 *
 * Generations: every model response belongs to a generation. [interrupt] starts a new generation
 * and discards everything queued, so old in-flight audio is rejected instead of being replayed.
 * Overflow: [offer] drops the stale backlog; [offerDropOldest] drops only its oldest frame.
 * All methods are synchronized because the reader and writer run on different threads.
 */
class PlayoutBuffer(private val frameSamples: Int, private val maxFrames: Int) {
    init { require(frameSamples > 0 && maxFrames > 0) }

    private val queue = ArrayDeque<ShortArray>()
    private val sampleScratch = ShortArray(frameSamples * minOf(maxFrames, WINDOW_FRAMES))
    private val searchRadius = maxOf(1, frameSamples / 4)
    /** Samples already discarded from the first queued telephony frame. */
    private var headOffset = 0
    /** Expected start of the next WSOLA analysis window, relative to the readable queue head. */
    private var nextSearchCenter = 0
    /** The second half of the last analysis window, overlap-added into the next output frame. */
    private var overlapTail: ShortArray? = null
    private var endOfInput = false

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
            resetReader()
            droppedFrames += removed
        }
        endOfInput = false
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
            resetReader()
            droppedFrames++
        }
        endOfInput = false
        queue.addLast(frame)
        queuePeak = maxOf(queuePeak, queue.size)
    }

    /** Marks the end of the current model turn so WSOLA can zero-pad its final look-ahead window. */
    @Synchronized
    fun finish() { endOfInput = true }

    /** Next 20 ms output frame at [rate], or null while starved or after the finished tail drains. */
    @Synchronized
    fun read(rate: Double): ShortArray? {
        if (queue.isEmpty()) {
            if (endOfInput) resetReader()
            return null
        }
        val effectiveRate = rate.coerceIn(0.80, 1.25)
        val sourceSize = snapshotSamples()
        val previousTail = overlapTail

        if (previousTail == null) {
            if (!endOfInput && sourceSize < frameSamples * 2) return null
            val output = ShortArray(frameSamples) { sampleAt(sourceSize, it) }
            overlapTail = ShortArray(frameSamples) { sampleAt(sourceSize, frameSamples + it) }
            nextSearchCenter = (effectiveRate * frameSamples).roundToInt()
            val discard = maxOf(0, nextSearchCenter - searchRadius)
            discardSamples(discard)
            nextSearchCenter -= discard
            return output
        }

        // The saved overlap was emitted in the previous hop; no further frame is needed once the
        // predicted source position reaches the true end of a completed model turn.
        if (endOfInput && nextSearchCenter >= sourceSize) {
            queue.clear()
            resetReader()
            endOfInput = false
            return null
        }

        val minCandidate = maxOf(0, nextSearchCenter - searchRadius)
        val maxCandidate = if (endOfInput) {
            minOf(nextSearchCenter + searchRadius, sourceSize - 1)
        } else {
            minOf(nextSearchCenter + searchRadius, sourceSize - frameSamples * 2)
        }
        if (maxCandidate < minCandidate) return null

        val bestStart = findBestCandidate(sourceSize, previousTail, minCandidate, maxCandidate, nextSearchCenter)
        val output = ShortArray(frameSamples)
        for (i in 0 until frameSamples) {
            val weight = i.toDouble() / frameSamples
            val oldSample = previousTail[i].toDouble()
            val newSample = sampleAt(sourceSize, bestStart + i).toDouble()
            output[i] = (oldSample * (1.0 - weight) + newSample * weight)
                .roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

        overlapTail = ShortArray(frameSamples) { i -> sampleAt(sourceSize, bestStart + frameSamples + i) }
        nextSearchCenter = bestStart + (effectiveRate * frameSamples).roundToInt()
        val discard = maxOf(0, nextSearchCenter - searchRadius)
        discardSamples(discard)
        nextSearchCenter -= discard
        return output
    }

    /** Number of queued source frames (includes at most one partial look-behind frame). */
    @Synchronized
    fun pendingFrames(): Int = queue.size

    @Synchronized
    fun isEmpty(): Boolean = queue.isEmpty()

    /** Barge-in: start a new generation and discard everything pending. Returns queued frame count. */
    @Synchronized
    fun interrupt(): Int {
        val discarded = queue.size
        generation++
        queue.clear()
        resetReader()
        endOfInput = false
        return discarded
    }

    private fun findBestCandidate(
        sourceSize: Int,
        tail: ShortArray,
        minCandidate: Int,
        maxCandidate: Int,
        expected: Int,
    ): Int {
        var best = expected.coerceIn(minCandidate, maxCandidate)
        var bestScore = candidateScore(sourceSize, tail, best, expected)
        for (candidate in minCandidate..maxCandidate) {
            if (candidate == best) continue
            val score = candidateScore(sourceSize, tail, candidate, expected)
            if (score > bestScore) {
                best = candidate
                bestScore = score
            }
        }
        return best
    }

    /** Favor the requested analysis hop; otherwise exact matches can repeatedly replay old audio. */
    private fun candidateScore(sourceSize: Int, tail: ShortArray, start: Int, expected: Int): Double {
        val distancePenalty = 2.5 * kotlin.math.abs(start - expected).toDouble() / searchRadius
        return normalizedCorrelation(sourceSize, tail, start) - distancePenalty
    }

    private fun normalizedCorrelation(sourceSize: Int, tail: ShortArray, start: Int): Double {
        var dot = 0.0
        var tailEnergy = 0.0
        var sourceEnergy = 0.0
        for (i in 0 until frameSamples) {
            val a = tail[i].toDouble()
            val b = sampleAt(sourceSize, start + i).toDouble()
            dot += a * b
            tailEnergy += a * a
            sourceEnergy += b * b
        }
        val denominator = sqrt(tailEnergy * sourceEnergy)
        return if (denominator < 1.0) 0.0 else dot / denominator
    }

    /** Reuses a bounded scratch array to avoid large allocations in the real-time 20 ms loop. */
    private fun snapshotSamples(): Int {
        var skipped = headOffset
        var written = 0
        for (frame in queue) {
            // The reader only looks a few frames ahead; never copy the whole backlog each tick.
            if (written + frameSamples > sampleScratch.size) break
            val start = skipped.coerceIn(0, frameSamples)
            val count = frameSamples - start
            if (count > 0) {
                frame.copyInto(sampleScratch, destinationOffset = written, startIndex = start, endIndex = frameSamples)
                written += count
            }
            skipped = 0
        }
        return written
    }

    private fun sampleAt(sourceSize: Int, index: Int): Short =
        if (index >= 0 && index < sourceSize) sampleScratch[index] else 0

    private fun discardSamples(count: Int) {
        var remaining = count
        while (remaining > 0 && queue.isNotEmpty()) {
            val available = frameSamples - headOffset
            if (remaining >= available) {
                queue.removeFirst()
                remaining -= available
                headOffset = 0
            } else {
                headOffset += remaining
                remaining = 0
            }
        }
    }

    private companion object {
        /** Covers the search centre at the fastest rate, the search radius and two frames of look-ahead. */
        const val WINDOW_FRAMES = 8
    }

    private fun resetReader() {
        headOffset = 0
        nextSearchCenter = 0
        overlapTail = null
    }
}
