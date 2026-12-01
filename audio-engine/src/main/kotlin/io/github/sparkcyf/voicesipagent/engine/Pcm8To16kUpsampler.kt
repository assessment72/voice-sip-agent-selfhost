package io.github.sparkcyf.voicesipagent.engine

/**
 * Doubles an 8 kHz telephony frame to 16 kHz PCM16LE by linear interpolation. Identical to the
 * conversion previously inlined in the Gemini client: each frame is converted on its own and the
 * last sample is repeated at the frame edge.
 */
object Pcm8To16kUpsampler {
    fun toPcm16Le(frame: ShortArray): ByteArray {
        val bytes = ByteArray(frame.size * 4)
        var p = 0
        for (i in frame.indices) {
            val current = frame[i].toInt()
            val next = if (i + 1 < frame.size) frame[i + 1].toInt() else current
            bytes[p++] = current.toByte()
            bytes[p++] = (current shr 8).toByte()
            val interpolated = (current + next) / 2
            bytes[p++] = interpolated.toByte()
            bytes[p++] = (interpolated shr 8).toByte()
        }
        return bytes
    }
}
