package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UplinkStallDetectorTest {
    @Test fun firesOnceAfterAContinuousStall() {
        val detector = UplinkStallDetector(5_000)
        assertFalse(detector.refused(1_000))
        assertFalse(detector.refused(5_999))
        assertTrue(detector.refused(6_000))
        assertFalse(detector.refused(20_000))
    }

    @Test fun anAcceptedFrameRestartsTheTimer() {
        val detector = UplinkStallDetector(5_000)
        detector.refused(0)
        detector.accepted()
        assertFalse(detector.refused(6_000))
        assertTrue(detector.refused(11_000))
    }
}
