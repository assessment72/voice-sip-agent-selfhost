package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppTestPolicyTest {
    private val now = 1_000_000_000L

    @Test fun ownNumberIsAllowed() {
        val d = WhatsAppTestPolicy.decide("+967 777 123 456", listOf("+967733000111"), emptyList(), now)
        assertEquals(WhatsAppTestDecision.Allowed("967777123456"), d)
    }

    @Test fun savedCustomerNumberIsRefusedInAnyFormat() {
        val d = WhatsAppTestPolicy.decide("00967777123456".removePrefix("00"), listOf("+967777123456"), emptyList(), now)
        assertTrue(d is WhatsAppTestDecision.Blocked)
    }

    @Test fun invalidNumbersAreRefused() {
        assertTrue(WhatsAppTestPolicy.decide("abc", emptyList(), emptyList(), now) is WhatsAppTestDecision.Blocked)
        assertTrue(WhatsAppTestPolicy.decide("", emptyList(), emptyList(), now) is WhatsAppTestDecision.Blocked)
    }

    @Test fun enforcesMinimumInterval() {
        val d = WhatsAppTestPolicy.decide("+967777123456", emptyList(), listOf(now - 30_000), now)
        assertTrue(d is WhatsAppTestDecision.Blocked)
        assertTrue(WhatsAppTestPolicy.decide("+967777123456", emptyList(), listOf(now - 61_000), now) is WhatsAppTestDecision.Allowed)
    }

    @Test fun enforcesDailyLimitButOldSendsExpire() {
        val five = (1..5).map { now - it * 120_000L }
        assertTrue(WhatsAppTestPolicy.decide("+967777123456", emptyList(), five, now) is WhatsAppTestDecision.Blocked)
        val old = (1..5).map { now - 25L * 3_600_000 - it }
        assertTrue(WhatsAppTestPolicy.decide("+967777123456", emptyList(), old, now) is WhatsAppTestDecision.Allowed)
    }
}
