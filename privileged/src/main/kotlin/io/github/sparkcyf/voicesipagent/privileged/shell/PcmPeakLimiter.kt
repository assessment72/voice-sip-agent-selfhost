package io.github.sparkcyf.voicesipagent.privileged.shell

import kotlin.math.abs
import kotlin.math.roundToInt

/** Frame peak limiter for AI audio before it is injected into the cellular call. */
internal class PcmPeakLimiter(
    private val ceiling: Int = DEFAULT_CEILING,
    private val releasePerFrame: Double = DEFAULT_RELEASE_PER_FRAME,
) {
    private var gain = 1.0

    init {
        require(ceiling in 1..Short.MAX_VALUE.toInt())
        require(releasePerFrame in 0.0..1.0)
    }

    fun process(input: ByteArray): ByteArray {
        require(input.size % 2 == 0) { "PCM16 input must contain complete samples" }
        var peak = 0
        var i = 0
        while (i < input.size) {
            val sample = ((input[i + 1].toInt() shl 8) or (input[i].toInt() and 0xff)).toShort().toInt()
            peak = maxOf(peak, abs(sample))
            i += 2
        }
        val targetGain = if (peak > ceiling) ceiling.toDouble() / peak else 1.0
        // Fast attack prevents clipping in the current frame; slow release avoids frame-to-frame pumping.
        gain = if (targetGain < gain) targetGain else minOf(targetGain, gain + (1.0 - gain) * releasePerFrame)
        val out = ByteArray(input.size)
        i = 0
        while (i < input.size) {
            val sample = ((input[i + 1].toInt() shl 8) or (input[i].toInt() and 0xff)).toShort().toInt()
            val limited = (sample * gain).roundToInt().coerceIn(-ceiling, ceiling)
            out[i] = limited.toByte()
            out[i + 1] = (limited shr 8).toByte()
            i += 2
        }
        return out
    }

    companion object {
        const val DEFAULT_CEILING = 30_000
        const val DEFAULT_RELEASE_PER_FRAME = 0.08
    }
}
