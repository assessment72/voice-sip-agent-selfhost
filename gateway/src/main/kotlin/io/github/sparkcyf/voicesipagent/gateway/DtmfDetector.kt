package io.github.sparkcyf.voicesipagent.gateway

import kotlin.math.PI
import kotlin.math.cos

/**
 * In-band DTMF detector (Goertzel) for caller key presses that arrive as ordinary audio, which is how a
 * cellular caller's keypad reaches the gateway. Feed it consecutive PCM frames; [feed] returns a digit once
 * per key press, after two consecutive matching blocks, and not again until the tone has ended.
 *
 * Calling it from the media thread is safe: it only does arithmetic on a few preallocated arrays.
 */
class DtmfDetector(private val sampleRate: Int = 8_000) {
    private val blockSize = sampleRate * 25 / 1000 // 25 ms
    private val block = ShortArray(blockSize)
    private var filled = 0
    private var candidate: Char? = null
    private var candidateBlocks = 0
    private var reported = false

    fun feed(frame: ShortArray): Char? {
        var result: Char? = null
        for (sample in frame) {
            block[filled++] = sample
            if (filled == blockSize) {
                filled = 0
                result = result ?: onBlock(classify())
            }
        }
        return result
    }

    fun reset() {
        filled = 0
        candidate = null
        candidateBlocks = 0
        reported = false
    }

    private fun onBlock(digit: Char?): Char? {
        if (digit == null) {
            candidate = null
            candidateBlocks = 0
            reported = false
            return null
        }
        if (digit != candidate) {
            candidate = digit
            candidateBlocks = 1
            reported = false
            return null
        }
        candidateBlocks++
        if (candidateBlocks >= CONFIRM_BLOCKS && !reported) {
            reported = true
            return digit
        }
        return null
    }

    private fun classify(): Char? {
        var total = 0.0
        for (s in block) total += s.toDouble() * s
        if (total < MIN_ENERGY * blockSize) return null
        val low = LOW.map { power(it) }
        val high = HIGH.map { power(it) }
        val r = low.indices.maxByOrNull { low[it] }!!
        val c = high.indices.maxByOrNull { high[it] }!!
        // Both tones must dominate their group and carry most of the block's energy (speech does not).
        if (low[r] < GROUP_RATIO * low.filterIndexed { i, _ -> i != r }.max()) return null
        if (high[c] < GROUP_RATIO * high.filterIndexed { i, _ -> i != c }.max()) return null
        if ((low[r] + high[c]) < ENERGY_SHARE * total * blockSize / 2.0) return null
        // Twist: the two tones must be within roughly 8 dB of each other.
        val twist = low[r] / high[c]
        if (twist > 6.5 || twist < 1.0 / 6.5) return null
        return KEYS[r][c]
    }

    private fun power(freq: Double): Double {
        val k = 2.0 * cos(2.0 * PI * freq / sampleRate)
        var s1 = 0.0
        var s2 = 0.0
        for (x in block) {
            val s0 = x + k * s1 - s2
            s2 = s1
            s1 = s0
        }
        return s1 * s1 + s2 * s2 - k * s1 * s2
    }

    private companion object {
        val LOW = doubleArrayOf(697.0, 770.0, 852.0, 941.0).toList()
        val HIGH = doubleArrayOf(1209.0, 1336.0, 1477.0, 1633.0).toList()
        val KEYS = arrayOf(
            charArrayOf('1', '2', '3', 'A'),
            charArrayOf('4', '5', '6', 'B'),
            charArrayOf('7', '8', '9', 'C'),
            charArrayOf('*', '0', '#', 'D'),
        )
        const val CONFIRM_BLOCKS = 2
        const val MIN_ENERGY = 400.0 // mean square; about -42 dBFS
        const val GROUP_RATIO = 4.0
        const val ENERGY_SHARE = 0.35
    }
}
