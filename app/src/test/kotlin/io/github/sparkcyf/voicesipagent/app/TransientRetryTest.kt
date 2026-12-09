package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class TransientRetryTest {
    @Test fun timeoutIsRetriedOnceAndThenSucceeds() {
        var calls = 0
        val waits = mutableListOf<Long>()
        val out = TransientRetry.run(sleeper = { waits += it }) { if (++calls == 1) throw SocketTimeoutException("timeout") else "ok" }
        assertEquals("ok", out)
        assertEquals(2, calls)
        assertEquals(listOf(2_500L), waits)
    }

    @Test fun http503InTheMessageCountsAsTransient() {
        assertTrue(TransientRetry.isTransient(IllegalStateException("تعذر تحليل المكالمة (Gemini HTTP 503).")))
        assertFalse(TransientRetry.isTransient(IllegalStateException("Gemini HTTP 400 bad request")))
    }

    @Test fun nonTransientErrorIsNotRetried() {
        var calls = 0
        val r = runCatching { TransientRetry.run(sleeper = {}) { calls++; error("HTTP 401") } }
        assertTrue(r.isFailure)
        assertEquals(1, calls)
    }

    @Test fun givesUpAfterTheRetryBudget() {
        var calls = 0
        val r = runCatching { TransientRetry.run(retries = 2, sleeper = {}) { calls++; throw SocketTimeoutException("t") } }
        assertTrue(r.isFailure)
        assertEquals(3, calls)
    }
}
