package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CallAudioRecorderTest {
    @Test fun `writes independent wav tracks with samples placed on a shared timeline`() {
        val dir = Files.createTempDirectory("call-audio-test").toFile()
        try {
            val start = 1_000_000_000L
            val recorder = CallAudioRecorder(dir, "call-test", 8_000, start)
            val frame = ShortArray(160) { 700 }
            recorder.customerFrame(frame, start + 20_000_000L)
            recorder.customerFrame(frame, start + 40_000_000L)
            recorder.geminiFrame(frame, start + 40_000_000L)
            val files = recorder.finish()

            val customer = File(files.customer).readBytes()
            val gemini = File(files.gemini).readBytes()
            assertEquals("RIFF", String(customer, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(gemini, 8, 4, Charsets.US_ASCII))
            assertEquals(44 + 480 * 2, customer.size)
            assertEquals(44 + 480 * 2, gemini.size)
            fun sample(bytes: ByteArray, index: Int): Short {
                val offset = 44 + index * 2
                return ((bytes[offset].toInt() and 0xff) or (bytes[offset + 1].toInt() shl 8)).toShort()
            }
            assertEquals(0, sample(customer, 0).toInt())
            assertEquals(700, sample(customer, 160).toInt())
            assertEquals(700, sample(customer, 320).toInt())
            assertEquals(0, sample(gemini, 160).toInt())
            assertEquals(700, sample(gemini, 320).toInt())
            assertEquals(320L, files.customerSamples)
            assertEquals(160L, files.geminiSamples)
            assertEquals(start, files.syncStartElapsedNanos)
            assertTrue(files.droppedFrames == 0L)
        } finally {
            dir.deleteRecursively()
        }
    }
}
