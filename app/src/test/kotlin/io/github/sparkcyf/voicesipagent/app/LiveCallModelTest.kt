package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCallModelTest {
    @Test fun elapsedLabelFormatsMinutesAndSecondsAndNeverGoesNegative() {
        assertEquals("00:00", LiveCallModel.elapsedLabel(10_000L, 10_000L))
        assertEquals("01:05", LiveCallModel.elapsedLabel(0L, 65_000L))
        assertEquals("00:00", LiveCallModel.elapsedLabel(20_000L, 10_000L))
    }

    @Test fun transcriptTailKeepsShortTextAndTrimsLongTextFromTheStart() {
        assertEquals("abc", LiveCallModel.transcriptTail("abc", 10))
        val tail = LiveCallModel.transcriptTail("0123456789", 4)
        assertTrue(tail.startsWith("…"))
        assertTrue(tail.endsWith("6789"))
        assertEquals(5, tail.length)
    }

    @Test fun labelsFallBackToRawValueForUnknownStates() {
        assertEquals("صادرة", LiveCallModel.directionLabel("OUTGOING"))
        assertEquals("متصلة", LiveCallModel.stateLabel("CONNECTED"))
        assertEquals("WEIRD", LiveCallModel.stateLabel("WEIRD"))
    }
}
