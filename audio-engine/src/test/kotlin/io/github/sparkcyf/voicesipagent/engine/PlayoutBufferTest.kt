package io.github.sparkcyf.voicesipagent.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayoutBufferTest {
    private fun frame(v: Int) = ShortArray(Sim.FRAME) { v.toShort() }

    @Test fun `plays queued frames in order at natural rate`() {
        val b = PlayoutBuffer(Sim.FRAME, maxFrames = 10)
        b.offer(frame(100)); b.offer(frame(200)); b.offer(frame(300))
        assertArrayEquals(frame(100), b.read(1.0))
        assertArrayEquals(frame(200), b.read(1.0))
        assertArrayEquals(frame(300), b.read(1.0))
        assertNull(b.read(1.0))
        assertTrue(b.isEmpty())
    }

    @Test fun `starved reader gets null not stale audio`() {
        val b = PlayoutBuffer(Sim.FRAME, 10)
        assertNull(b.read(1.0))
        b.offer(frame(5)); b.read(1.0)
        assertNull(b.read(1.0))
    }

    @Test fun `overflow drops the whole stale backlog and keeps the newest frame`() {
        val b = PlayoutBuffer(Sim.FRAME, maxFrames = 3)
        repeat(3) { b.offer(frame(it + 1)) }
        val removed = b.offer(frame(99))
        assertEquals(3, removed)
        assertEquals(3L, b.droppedFrames)
        assertArrayEquals(frame(99), b.read(1.0))
        assertNull(b.read(1.0))
    }

    @Test fun `offerDropOldest sheds one frame at a time`() {
        val b = PlayoutBuffer(Sim.FRAME, maxFrames = 2)
        b.offerDropOldest(frame(1)); b.offerDropOldest(frame(2)); b.offerDropOldest(frame(3))
        assertEquals(1L, b.droppedFrames)
        assertArrayEquals(frame(2), b.read(1.0))
        assertArrayEquals(frame(3), b.read(1.0))
    }

    @Test fun `interrupt discards pending audio and reports how much`() {
        val b = PlayoutBuffer(Sim.FRAME, 50)
        repeat(10) { b.offer(frame(7)) }
        b.read(1.0)
        assertEquals(10, b.interrupt())
        assertNull(b.read(1.0))
        assertTrue(b.isEmpty())
    }

    @Test fun `late audio from an interrupted response is rejected`() {
        val b = PlayoutBuffer(Sim.FRAME, 50)
        val old = b.generation
        b.offer(frame(1), old)
        b.interrupt()
        b.offer(frame(2), old) // in-flight chunk of the old response arrives after the barge-in
        assertEquals(1L, b.staleFrames)
        assertNull(b.read(1.0))
        b.offer(frame(3), b.generation)
        assertArrayEquals(frame(3), b.read(1.0))
    }

    @Test fun `faster rate consumes the queue faster`() {
        val natural = PlayoutBuffer(Sim.FRAME, 100)
        val fast = PlayoutBuffer(Sim.FRAME, 100)
        repeat(20) { natural.offer(Sim.tone(6000, it * Sim.FRAME)); fast.offer(Sim.tone(6000, it * Sim.FRAME)) }
        repeat(10) { natural.read(1.0); fast.read(1.25) }
        assertTrue(fast.pendingFrames() < natural.pendingFrames())
    }
}
