package io.github.sparkcyf.voicesipagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LateAudioGateTest {
    @Test fun `passes audio when not armed`() {
        assertFalse(LateAudioGate().shouldDiscard(0))
    }

    @Test fun `discards after a local barge-in until disarmed`() {
        val g = LateAudioGate()
        g.arm(1_000)
        assertTrue(g.shouldDiscard(1_100))
        assertTrue(g.shouldDiscard(1_900))
        g.disarm()
        assertFalse(g.shouldDiscard(2_000))
        assertEquals(2L, g.discardedChunks)
    }

    @Test fun `gives up after the timeout so the AI is never muted for long`() {
        val g = LateAudioGate(timeoutMs = 3_000)
        g.arm(0)
        assertTrue(g.shouldDiscard(2_999))
        assertFalse(g.shouldDiscard(3_000))
        assertFalse(g.shouldDiscard(3_001))
    }

    @Test fun `rearming restarts the window`() {
        val g = LateAudioGate(timeoutMs = 1_000)
        g.arm(0); g.arm(900)
        assertTrue(g.shouldDiscard(1_500))
    }
}
