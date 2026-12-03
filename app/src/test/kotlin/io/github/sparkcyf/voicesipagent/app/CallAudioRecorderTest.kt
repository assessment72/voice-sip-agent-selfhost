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
            assertEquals(480L, files.customerSamples)
            assertEquals(480L, files.geminiSamples)
            assertEquals(start, files.syncStartElapsedNanos)
            assertTrue(files.droppedFrames == 0L)
        } finally {
            dir.deleteRecursively()
        }
    }
}
