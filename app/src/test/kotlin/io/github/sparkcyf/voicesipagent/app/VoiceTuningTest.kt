package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTuningTest {
    @Test fun defaultsMatchTheShippedEngineSettings() {
        val t = VoiceTuning()
        assertEquals(3, t.safeBargeInFrames)
        assertEquals(0.12, t.echoGuardRatio, 1e-9)
    }

    @Test fun outOfRangeValuesAreClamped() {
        assertEquals(2, VoiceTuning(bargeInFrames = -5).safeBargeInFrames)
        assertEquals(8, VoiceTuning(bargeInFrames = 99).safeBargeInFrames)
        assertEquals(0.0, VoiceTuning(echoGuardPercent = -1).echoGuardRatio, 1e-9)
        assertEquals(0.30, VoiceTuning(echoGuardPercent = 500).echoGuardRatio, 1e-9)
    }
}
