package io.github.sparkcyf.voicesipagent.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.roundToInt

class PlayoutBufferTest {
    private fun frame(v: Int) = ShortArray(Sim.FRAME) { v.toShort() }

    @Test fun `plays queued frames in order at natural rate`() {
        val b = PlayoutBuffer(Sim.FRAME, maxFrames = 10)
        b.offer(frame(100)); b.offer(frame(200)); b.offer(frame(300))
        b.finish()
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
        b.finish()
        assertArrayEquals(frame(99), b.read(1.0))
        assertNull(b.read(1.0))
    }

    @Test fun `offerDropOldest sheds one frame at a time`() {
        val b = PlayoutBuffer(Sim.FRAME, maxFrames = 2)
        b.offerDropOldest(frame(1)); b.offerDropOldest(frame(2)); b.offerDropOldest(frame(3))
        b.finish()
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
        b.finish()
        assertArrayEquals(frame(3), b.read(1.0))
    }

    @Test fun `faster rate consumes the queue faster`() {
        val natural = PlayoutBuffer(Sim.FRAME, 100)
        val fast = PlayoutBuffer(Sim.FRAME, 100)
        repeat(20) { natural.offer(Sim.tone(6000, it * Sim.FRAME)); fast.offer(Sim.tone(6000, it * Sim.FRAME)) }
        repeat(10) { natural.read(1.0); fast.read(1.25) }
        assertTrue(fast.pendingFrames() < natural.pendingFrames())
    }

    @Test fun `wsola preserves a sustained reference tone pitch`() {
        val frameSamples = Sim.FRAME
        val natural = PlayoutBuffer(frameSamples, maxFrames = 100)
        val fast = PlayoutBuffer(frameSamples, maxFrames = 100)
        val frameCount = 50
        repeat(frameCount) { frameIndex ->
            val tone = ShortArray(frameSamples) { sampleIndex ->
                val absoluteSample = frameIndex * frameSamples + sampleIndex
                (12_000.0 * sin(2.0 * PI * 440.0 * absoluteSample / 8_000.0)).roundToInt().toShort()
            }
            natural.offer(tone)
            fast.offer(tone)
        }
        natural.finish()
        fast.finish()

        val naturalOutput = drain(natural, 1.0)
        val fastOutput = drain(fast, 1.15)
        assertTrue("test tone should produce substantial audio", naturalOutput.isNotEmpty())
        assertTrue("WSOLA should not expand the source duration", fastOutput.size <= naturalOutput.size)
        val measuredHz = estimatePositiveCrossingFrequency(fastOutput, 8_000)
        assertTrue("expected pitch near 440 Hz, got $measuredHz Hz", abs(measuredHz - 440.0) < 12.0)
    }

    @Test fun `wsola shortens aperiodic output while draining the source faster`() {
        val natural = PlayoutBuffer(Sim.FRAME, maxFrames = 100)
        val fast = PlayoutBuffer(Sim.FRAME, maxFrames = 100)
        val random = java.util.Random(913L)
        repeat(60) {
            val sourceFrame = ShortArray(Sim.FRAME) { (random.nextInt(24_001) - 12_000).toShort() }
            natural.offer(sourceFrame)
            fast.offer(sourceFrame)
        }
        natural.finish()
        fast.finish()

        val naturalOutput = drain(natural, 1.0)
        val fastOutput = drain(fast, 1.15)
        assertTrue("WSOLA output frames fast=${fastOutput.size / Sim.FRAME}, natural=${naturalOutput.size / Sim.FRAME}", fastOutput.size < naturalOutput.size * 0.95)
    }

    private fun drain(buffer: PlayoutBuffer, rate: Double): ShortArray {
        val output = mutableListOf<ShortArray>()
        while (true) {
            val frame = buffer.read(rate) ?: break
            output += frame
            check(output.size <= 100) { "unexpected unbounded WSOLA output" }
        }
        return ShortArray(output.size * Sim.FRAME).also { result ->
            output.forEachIndexed { index, frame -> frame.copyInto(result, index * Sim.FRAME) }
        }
    }

    private fun estimatePositiveCrossingFrequency(samples: ShortArray, sampleRate: Int): Double {
        val start = Sim.FRAME
        val end = samples.size - Sim.FRAME
        if (end <= start) return 0.0
        var crossings = 0
        for (index in start + 1 until end) {
            if (samples[index - 1] <= 0 && samples[index] > 0) crossings++
        }
        return crossings * sampleRate.toDouble() / (end - start)
    }
}
