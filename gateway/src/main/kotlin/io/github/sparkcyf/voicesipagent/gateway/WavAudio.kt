package io.github.sparkcyf.voicesipagent.gateway

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Minimal 16-bit PCM WAV support for voicemail greetings and messages. */
object WavAudio {
    /** Reads a 16-bit PCM WAV, mixes it to mono and resamples to [targetRate]. Null if unsupported. */
    fun decode(bytes: ByteArray, targetRate: Int): ShortArray? {
        if (bytes.size < 12 || String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var channels = 0
        var rate = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val declared = buf.getInt(pos + 4)
            val body = pos + 8
            val size = if (declared < 0 || declared > bytes.size - body) bytes.size - body else declared
            if (id == "fmt " && size >= 16) {
                if (buf.getShort(body).toInt() != 1 || buf.getShort(body + 14).toInt() != 16) return null
                channels = buf.getShort(body + 2).toInt()
                rate = buf.getInt(body + 4)
            } else if (id == "data") {
                if (channels !in 1..2 || rate !in 8_000..48_000) return null
                val mono = ShortArray(size / (2 * channels)) { i ->
                    var sum = 0
                    for (c in 0 until channels) sum += buf.getShort(body + 2 * (i * channels + c))
                    (sum / channels).toShort()
                }
                return resample(mono, rate, targetRate)
            }
            pos = body + size + (size and 1)
        }
        return null
    }

    /** Box average when going down (limits aliasing), nearest sample when going up. */
    fun resample(input: ShortArray, from: Int, to: Int): ShortArray {
        if (from == to) return input
        return ShortArray((input.size.toLong() * to / from).toInt()) { i ->
            val start = (i.toLong() * from / to).toInt()
            val end = ((i + 1L) * from / to).toInt().coerceIn(start + 1, input.size)
            var sum = 0L
            for (j in start until end) sum += input[j]
            (sum / (end - start)).toShort()
        }
    }

    fun encode(pcm: ShortArray, rate: Int): ByteArray {
        val data = pcm.size * 2
        val buf = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
        buf.putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        buf.put("data".toByteArray()).putInt(data)
        pcm.forEach { buf.putShort(it) }
        return buf.array()
    }
}
