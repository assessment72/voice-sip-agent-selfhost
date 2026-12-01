package io.github.sparkcyf.voicesipagent.engine

/** Stateful PCM16LE 16 kHz -> 8 kHz decimator for arbitrary network chunk boundaries. */
class Pcm16kTo8kConverter(private val frameSamples: Int) {
    init { require(frameSamples > 0) }
    private var oddByte: Int? = null
    private var previous: Short? = null
    private var remainder = ShortArray(0)

    @Synchronized
    fun append(bytes: ByteArray): List<ShortArray> {
        if (bytes.isEmpty()) return emptyList()
        val samples = ShortArray((bytes.size + if (oddByte == null) 0 else 1) / 2)
        var count = 0
        var index = 0
        oddByte?.let { lo ->
            samples[count++] = ((bytes[0].toInt() shl 8) or lo).toShort()
            oddByte = null
            index = 1
        }
        while (index + 1 < bytes.size) {
            samples[count++] = ((bytes[index + 1].toInt() shl 8) or (bytes[index].toInt() and 0xff)).toShort()
            index += 2
        }
        if (index < bytes.size) oddByte = bytes[index].toInt() and 0xff
        if (count == 0) return emptyList()
        val downsampled = ArrayList<Short>((count + 1) / 2)
        for (i in 0 until count) {
            val sample = samples[i]
            if (previous == null) previous = sample
            if (i % 2 == 1) {
                downsampled += ((previous!!.toInt() + sample.toInt()) / 2).toShort()
                previous = null
            } else {
                previous = sample
            }
        }
        if (downsampled.isEmpty()) return emptyList()
        val all = if (remainder.isEmpty()) downsampled.toShortArray() else remainder + downsampled.toShortArray()
        val countFrames = all.size / frameSamples
        val frames = List(countFrames) { frame -> all.copyOfRange(frame * frameSamples, (frame + 1) * frameSamples) }
        remainder = all.copyOfRange(countFrames * frameSamples, all.size)
        return frames
    }

    @Synchronized
    fun flushPadded(): List<ShortArray> {
        if (remainder.isEmpty()) return emptyList()
        val frame = ShortArray(frameSamples)
        remainder.copyInto(frame)
        reset()
        return listOf(frame)
    }

    @Synchronized
    fun reset() {
        oddByte = null
        previous = null
        remainder = ShortArray(0)
    }
}
