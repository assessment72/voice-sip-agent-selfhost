package io.github.sparkcyf.voicesipagent.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportAndPolicyTest {
    @Test fun `upsampler interpolates and repeats the last sample`() {
        val out = Pcm8To16kUpsampler.toPcm16Le(shortArrayOf(100, 200, 300))
        val s = ShortArray(6) { ((out[2 * it + 1].toInt() shl 8) or (out[2 * it].toInt() and 0xff)).toShort() }
        assertArrayEquals(shortArrayOf(100, 150, 200, 250, 300, 300), s)
    }

    @Test fun `upsampler handles negative samples`() {
        val out = Pcm8To16kUpsampler.toPcm16Le(shortArrayOf(-1000, 1000))
        val s = ShortArray(4) { ((out[2 * it + 1].toInt() shl 8) or (out[2 * it].toInt() and 0xff)).toShort() }
        assertArrayEquals(shortArrayOf(-1000, 0, 1000, 1000), s)
    }

    @Test fun `upsampled frame has twice the samples`() {
        assertEquals(Sim.FRAME * 4, Pcm8To16kUpsampler.toPcm16Le(Sim.silence()).size)
    }

    @Test fun `reconnect backs off linearly then gives up`() {
        val p = ReconnectPolicy()
        assertEquals(1_000L, p.nextDelayMs(true, 0))
        assertEquals(2_000L, p.nextDelayMs(true, 1))
        assertNull(p.nextDelayMs(true, 2))
    }

    @Test fun `non retryable failures never reconnect`() {
        assertNull(ReconnectPolicy().nextDelayMs(false, 0))
    }

    @Test fun `fake transport records traffic and can refuse audio`() {
        val t = FakeModelTransport()
        assertTrue(t.sendAudio(byteArrayOf(1, 2)))
        t.accepting = false
        assertFalse(t.sendText("hi"))
        assertEquals(1, t.sentAudio.size)
        assertTrue(t.sentText.isEmpty())
    }
}
