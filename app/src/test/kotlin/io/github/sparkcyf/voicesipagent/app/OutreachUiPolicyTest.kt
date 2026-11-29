package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutreachUiPolicyTest {
    @Test fun statusLabelsAreArabicAndUnknownStatusIsKept() {
        assertEquals("مجدول", OutreachUiPolicy.statusLabel("scheduled"))
        assertEquals("يحتاج مراجعة", OutreachUiPolicy.statusLabel("needs_review"))
        assertEquals("custom", OutreachUiPolicy.statusLabel("custom"))
    }

    @Test fun onlyUnfinishedSequencesCanBeStopped() {
        assertTrue(OutreachUiPolicy.canStop("scheduled"))
        assertTrue(OutreachUiPolicy.canStop("waiting_email"))
        assertFalse(OutreachUiPolicy.canStop("completed"))
        assertFalse(OutreachUiPolicy.canStop("cancelled"))
        assertFalse(OutreachUiPolicy.canStop("needs_review"))
    }

    @Test fun dayIntervalsOutsideThreeToSevenAreRejected() {
        val range = CustomerOutreachSequencePolicy.MIN_INTERVAL_DAYS..CustomerOutreachSequencePolicy.MAX_INTERVAL_DAYS
        assertEquals(3, OutreachUiPolicy.parseInRange("3", range))
        assertEquals(7, OutreachUiPolicy.parseInRange(" 7 ", range))
        assertNull(OutreachUiPolicy.parseInRange("2", range))
        assertNull(OutreachUiPolicy.parseInRange("8", range))
        assertNull(OutreachUiPolicy.parseInRange("", range))
        assertNull(OutreachUiPolicy.parseInRange("x", range))
    }

    @Test fun firstSendIsAlwaysInTheFuture() {
        val now = 1_000_000L
        assertTrue(OutreachUiPolicy.firstSendAt(now, OutreachUiPolicy.FIRST_SEND_DELAY_MINUTES_MIN) > now)
    }
}
