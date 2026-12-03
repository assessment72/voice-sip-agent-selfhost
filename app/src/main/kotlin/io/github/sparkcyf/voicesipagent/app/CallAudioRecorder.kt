package io.github.sparkcyf.voicesipagent.app

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal data class CallAudioFiles(
    val customer: String,
    val gemini: String,
    val syncStartElapsedNanos: Long,
    val sampleRate: Int,
    val customerSamples: Long,
    val geminiSamples: Long,
    val droppedFrames: Long,
)

/** Bounded, asynchronous dual-track PCM recorder. Both WAVs share one monotonic timeline and start. */
internal class CallAudioRecorder(
    directory: File,
    callId: String,
    private val sampleRate: Int = 8_000,
    private val startElapsedNanos: Long = System.nanoTime(),
) {
    private sealed interface Item {
        data class Frame(val customer: Boolean, val atNanos: Long, val pcm: ShortArray) : Item
        data object End : Item
    }

    private val id = callId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80).ifBlank { "call" }
    private val folder = File(directory, id).apply { mkdirs() }
    private val customerFile = File(folder, "customer.wav")
    private val geminiFile = File(folder, "gemini.wav")
    private val queue = ArrayBlockingQueue<Item>(2_500)
    private val enqueueLock = Any()
    private val finished = AtomicBoolean(false)
    private val dropped = AtomicLong(0)
    private val customerSamples = AtomicLong(0)
    private val geminiSamples = AtomicLong(0)
    private val writer = Thread(::writeLoop, "CallAudioRecorder-$id").apply { isDaemon = true; start() }

    init { require(sampleRate in 8_000..48_000) }

    fun customerFrame(pcm: ShortArray, atNanos: Long = System.nanoTime()) = enqueue(true, pcm, atNanos)
    fun geminiFrame(pcm: ShortArray, atNanos: Long = System.nanoTime()) = enqueue(false, pcm, atNanos)

    private fun enqueue(customer: Boolean, pcm: ShortArray, atNanos: Long) = synchronized(enqueueLock) {
        if (finished.get() || pcm.isEmpty()) return@synchronized
        if (!queue.offer(Item.Frame(customer, atNanos, pcm.copyOf()))) dropped.incrementAndGet()
    }

    fun finish(): CallAudioFiles {
        val shouldStop = synchronized(enqueueLock) { finished.compareAndSet(false, true) }
        if (shouldStop) while (!queue.offer(Item.End)) Thread.yield()
        writer.join()
        return CallAudioFiles(customerFile.absolutePath, geminiFile.absolutePath, startElapsedNanos, sampleRate,
            customerSamples.get(), geminiSamples.get(), dropped.get())
    }

    private fun writeLoop() {
        val customer = runCatching { WavTrack(customerFile, sampleRate) }.getOrNull()
        val gemini = runCatching { WavTrack(geminiFile, sampleRate) }.getOrNull()
        if (customer == null || gemini == null) {
            runCatching { customer?.close() }
            runCatching { gemini?.close() }
            return
        }
        try {
            while (true) {
                when (val item = queue.take()) {
                    is Item.Frame -> runCatching {
                        val track = if (item.customer) customer else gemini
                        val n = track.writeAt(item.atNanos, startElapsedNanos, item.pcm)
                        if (item.customer) customerSamples.addAndGet(n.toLong()) else geminiSamples.addAndGet(n.toLong())
                    }.onFailure { dropped.incrementAndGet() }
                    Item.End -> break
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            runCatching { customer.close() }
            runCatching { gemini.close() }
        }
    }

    private class WavTrack(file: File, private val rate: Int) {
        private val out = RandomAccessFile(file, "rw")
        private var written = 0L
        init { out.setLength(0); out.write(ByteArray(44)) }

        fun writeAt(atNanos: Long, startNanos: Long, pcm: ShortArray): Int {
            val target = (((atNanos - startNanos).coerceAtLeast(0L) * rate) / 1_000_000_000L)
                .coerceAtMost(rate.toLong() * MAX_DURATION_SECONDS)
            if (target > written) writeSilence(target - written)
            val skip = (written - target).coerceAtLeast(0).coerceAtMost(pcm.size.toLong()).toInt()
            val count = pcm.size - skip
            if (count > 0 && written < rate.toLong() * MAX_DURATION_SECONDS) {
                val allowed = minOf(count.toLong(), rate.toLong() * MAX_DURATION_SECONDS - written).toInt()
                out.seek(44 + written * 2)
                val bytes = ByteArray(allowed * 2)
                for (i in 0 until allowed) {
                    val sample = pcm[skip + i].toInt()
                    bytes[i * 2] = sample.toByte()
                    bytes[i * 2 + 1] = (sample shr 8).toByte()
                }
                out.write(bytes)
                written += allowed
                return allowed
            }
            return 0
        }

        private fun writeSilence(samples: Long) {
            val count = minOf(samples, rate.toLong() * MAX_DURATION_SECONDS - written).coerceAtLeast(0)
            if (count == 0L) return
            out.seek(44 + written * 2)
            val zeroes = ByteArray(16_000)
            var remaining = count * 2
            while (remaining > 0) {
                val chunk = minOf(remaining, zeroes.size.toLong()).toInt()
                out.write(zeroes, 0, chunk)
                remaining -= chunk
            }
            written += count
        }

        fun close() {
            val dataSize = (written * 2).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            out.seek(0)
            out.writeBytes("RIFF"); le32(out, 36 + dataSize)
            out.writeBytes("WAVEfmt "); le32(out, 16); le16(out, 1); le16(out, 1)
            le32(out, rate); le32(out, rate * 2); le16(out, 2); le16(out, 16)
            out.writeBytes("data"); le32(out, dataSize)
            out.setLength(44L + dataSize)
            out.fd.sync(); out.close()
        }

        private fun le16(out: RandomAccessFile, v: Int) { out.write(v and 0xff); out.write((v ushr 8) and 0xff) }
        private fun le32(out: RandomAccessFile, v: Int) { repeat(4) { out.write((v ushr (8 * it)) and 0xff) } }
    }

    private companion object { const val MAX_DURATION_SECONDS = 2 * 60 * 60L }
}
