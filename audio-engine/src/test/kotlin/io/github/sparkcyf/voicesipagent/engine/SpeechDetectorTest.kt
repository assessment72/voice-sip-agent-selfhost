package io.github.sparkcyf.voicesipagent.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechDetectorTest {
    @Test fun `silence and empty frames are not speech`() {
        val d = SpeechDetector()
        assertFalse(d.isSpeech(ShortArray(0)))
        assertFalse(d.isSpeech(Sim.silence()))
    }

    @Test fun `a clear tone is speech`() {
        assertTrue(SpeechDetector().isSpeech(Sim.tone(4000)))
    }

    @Test fun `quiet line noise below the floor is not speech`() {
        val d = SpeechDetector()
        repeat(20) { assertFalse(d.isSpeech(Sim.tone(120))) }
    }

    @Test fun `speech frames do not raise the noise floor`() {
        val d = SpeechDetector()
        val before = d.noiseFloorRms
        repeat(30) { d.isSpeech(Sim.tone(6000)) }
        assertTrue(d.noiseFloorRms == before)
    }

    @Test fun `noise floor adapts upward on sustained non-speech noise`() {
        val d = SpeechDetector()
        val before = d.noiseFloorRms
        repeat(100) { d.isSpeech(Sim.tone(200)) }
        assertTrue(d.noiseFloorRms > before)
    }
}
