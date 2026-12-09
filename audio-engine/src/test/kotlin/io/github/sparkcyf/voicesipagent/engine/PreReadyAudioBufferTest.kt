package io.github.sparkcyf.voicesipagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreReadyAudioBufferTest {
    private fun frame(v: Int) = ShortArray(Sim.FRAME) { v.toShort() }
    private fun drain(b: PreReadyAudioBuffer): List<Int> {
        val out = mutableListOf<Int>()
        while (true) { val f = b.peek() ?: break; out += f[0].toInt(); b.removeHead() }
        return out
    }

    @Test fun `silence before speech only keeps the pre-roll`() {
        val b = PreReadyAudioBuffer(maxFrames = 100, preRollFrames = 5)
        repeat(50) { b.offer(frame(it), speech = false) }
        assertEquals(5, b.size)
        assertEquals(0L, b.droppedFrames) // trimmed silence is not lost speech
        assertEquals(listOf(45, 46, 47, 48, 49), drain(b))
    }

    @Test fun `speech start is kept together with the pre-roll and order is preserved`() {
        val b = PreReadyAudioBuffer(maxFrames = 100, preRollFrames = 3)
        repeat(10) { b.offer(frame(it), speech = false) }       // 7,8,9 survive as lead-in
        repeat(20) { b.offer(frame(100 + it), speech = true) }
        assertEquals(listOf(7, 8, 9) + (100 until 120).toList(), drain(b))
    }

    @Test fun `memory is bounded and drops are counted once speech began`() {
        val b = PreReadyAudioBuffer(maxFrames = 10, preRollFrames = 2)
        repeat(100) { b.offer(frame(it), speech = true) }
        assertEquals(10, b.size)
        assertEquals(90L, b.droppedFrames)
        assertEquals((90 until 100).toList(), drain(b))
    }

    @Test fun `stored frames are copies and an emptied buffer starts fresh`() {
        val b = PreReadyAudioBuffer(10, 2)
        val src = frame(7)
        b.offer(src, true)
        src[0] = 99
        assertEquals(7, b.peek()!![0].toInt())
        b.removeHead()
        assertNull(b.peek())
        repeat(30) { b.offer(frame(it), false) } // speech flag was reset, so only pre-roll is kept
        assertTrue(b.size <= 2)
    }
}
