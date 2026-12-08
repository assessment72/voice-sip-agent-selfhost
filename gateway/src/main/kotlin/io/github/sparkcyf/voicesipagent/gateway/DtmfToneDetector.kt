package io.github.sparkcyf.voicesipagent.gateway

import kotlin.math.PI
import kotlin.math.cos

/** Decodes in-band telephone keypad tones from caller PCM frames (Android SIM calls lack DTMF events). */
internal class DtmfToneDetector(private val sampleRate: Int) {
    private val rowFrequencies = doubleArrayOf(697.0, 770.0, 852.0, 941.0)
    private val columnFrequencies = doubleArrayOf(1209.0, 1336.0, 1477.0, 1633.0)
    private val keypad = arrayOf(
        charArrayOf('1', '2', '3', 'A'),
        charArrayOf('4', '5', '6', 'B'),
        charArrayOf('7', '8', '9', 'C'),
        charArrayOf('*', '0', '#', 'D'),
    )
    private var candidate: Char? = null
    private var candidateFrames = 0
    private var quietFrames = 0
    private var reported = false

    /** Emits each sustained digit once; at least two adjacent frames are needed to reject speech. */
    @Synchronized
    fun accept(frame: ShortArray): Char? {
        val digit = decode(frame)
        if (digit == null) {
            if (candidate != null && ++quietFrames >= RELEASE_FRAMES) reset()
            return null
        }
        quietFrames = 0
        if (candidate == digit) {
            candidateFrames++
        } else {
            candidate = digit
            candidateFrames = 1
            reported = false
        }
        if (candidateFrames >= MIN_TONE_FRAMES && !reported) {
            reported = true
            return digit
        }
        return null
    }

    private fun decode(frame: ShortArray): Char? {
        if (frame.size < 80 || sampleRate <= 0) return null
        var energy = 0.0
        var peak = 0
        for (sample in frame) {
            val value = sample.toInt()
            energy += value.toDouble() * value
            peak = maxOf(peak, kotlin.math.abs(value))
        }
        if (peak < MIN_PEAK || energy / frame.size < MIN_MEAN_SQUARE) return null

        val lows = rowFrequencies.map { it to goertzelPower(frame, it) }.sortedByDescending { it.second }
        val highs = columnFrequencies.map { it to goertzelPower(frame, it) }.sortedByDescending { it.second }
        val low = lows[0]
        val high = highs[0]
        if (low.second < MIN_TONE_POWER || high.second < MIN_TONE_POWER) return null
        if (low.second / (lows[1].second + 1.0) < MIN_DOMINANCE ||
            high.second / (highs[1].second + 1.0) < MIN_DOMINANCE) return null
        val twist = low.second / (high.second + 1.0)
        if (twist !in MIN_TWIST..MAX_TWIST) return null
        val row = rowFrequencies.indexOfFirst { it == low.first }
        val column = columnFrequencies.indexOfFirst { it == high.first }
        return keypad[row][column]
    }

    private fun goertzelPower(frame: ShortArray, frequency: Double): Double {
        val coefficient = 2.0 * cos(2.0 * PI * frequency / sampleRate)
        var previous = 0.0
        var beforePrevious = 0.0
        for (sample in frame) {
            val current = sample.toDouble() + coefficient * previous - beforePrevious
            beforePrevious = previous
            previous = current
        }
        return previous * previous + beforePrevious * beforePrevious - coefficient * previous * beforePrevious
    }

    private fun reset() {
        candidate = null
        candidateFrames = 0
        quietFrames = 0
        reported = false
    }

    private companion object {
        const val MIN_TONE_FRAMES = 2
        const val RELEASE_FRAMES = 2
        const val MIN_PEAK = 200
        const val MIN_MEAN_SQUARE = 40_000.0
        const val MIN_TONE_POWER = 100_000.0
        const val MIN_DOMINANCE = 2.5
        const val MIN_TWIST = 0.08
        const val MAX_TWIST = 12.5
    }
}
