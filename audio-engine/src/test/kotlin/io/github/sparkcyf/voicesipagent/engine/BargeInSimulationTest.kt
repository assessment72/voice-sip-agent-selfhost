package io.github.sparkcyf.voicesipagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 0 scenario tests: converter + playout buffer + detector driven by the simulated 20 ms
 * clock, with no phone, SIM or network. They document the target behaviour that the engine's
 * turn manager will own.
 */
class BargeInSimulationTest {
    private val converter = Pcm24kTo8kConverter(Sim.FRAME)
    private val playout = PlayoutBuffer(Sim.FRAME, maxFrames = 1_000)

    private fun deliverModelAudio(bytes: ByteArray, generation: Int) {
        for (f in converter.append(bytes)) playout.offer(f, generation)
    }

    @Test fun `one second burst is paced out at 20 ms per frame`() {
        deliverModelAudio(Sim.pcm24k(1000), playout.generation)
        playout.finish()
        assertEquals(50, playout.pendingFrames())
        val clock = ManualClock()
        var played = 0
        Sim.run(clock, 60) { if (playout.read(1.0) != null) played++ }
        assertEquals(50, played)
        assertEquals(1200L, clock.now) // 60 ticks of 20 ms
    }

    @Test fun `caller barge-in silences the AI within one frame and late chunks stay dead`() {
        val detector = SpeechDetector()
        val clock = ManualClock()
        val oldGeneration = playout.generation
        deliverModelAudio(Sim.pcm24k(2000), oldGeneration)

        var speechRun = 0
        var interruptedAtMs: Long? = null
        var audibleAfterInterrupt = 0
        Sim.run(clock, 30) { tick ->
            val out = playout.read(1.0)
            if (interruptedAtMs != null && out != null && Sim.rms(out) > 1.0) audibleAfterInterrupt++
            // Caller starts talking at tick 5 (100 ms in).
            val caller = if (tick >= 5) Sim.tone(5000, tick * Sim.FRAME) else Sim.silence()
            speechRun = if (detector.isSpeech(caller)) speechRun + 1 else 0
            if (speechRun >= 8 && interruptedAtMs == null) {
                playout.interrupt()
                interruptedAtMs = clock.now
            }
            // A chunk of the old response is still in flight and lands after the barge-in.
            if (tick == 20) deliverModelAudio(Sim.pcm24k(200), oldGeneration)
        }

        assertEquals(240L, interruptedAtMs) // tick 12 -> 160 ms of speech after the 100 ms start
        assertEquals(0, audibleAfterInterrupt)
        assertTrue(playout.staleFrames > 0)
        assertNull(playout.read(1.0))
    }

    @Test fun `new response after a barge-in plays normally`() {
        val old = playout.generation
        deliverModelAudio(Sim.pcm24k(500), old)
        playout.interrupt()
        converter.reset()
        deliverModelAudio(Sim.pcm24k(100), playout.generation)
        assertEquals(5, playout.pendingFrames())
    }
}
