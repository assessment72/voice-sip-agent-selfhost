package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiReconnectPolicyTest {
    @Test fun transportDropsAreRetriedUpToTheLimit() {
        val drop = "WebSocket transport failed (SocketTimeoutException)"
        assertTrue(GeminiReconnectPolicy.shouldRetry(drop, 0))
        assertTrue(GeminiReconnectPolicy.shouldRetry(drop, GeminiReconnectPolicy.MAX_ATTEMPTS - 1))
        assertFalse(GeminiReconnectPolicy.shouldRetry(drop, GeminiReconnectPolicy.MAX_ATTEMPTS))
        assertTrue(GeminiReconnectPolicy.shouldRetry("Gemini WebSocket closed (code 1006)", 0))
        assertTrue(GeminiReconnectPolicy.shouldRetry("Gemini setup timeout: setupQueued=true", 0))
    }

    @Test fun authQuotaAndServerErrorsAreNeverRetried() {
        assertFalse(GeminiReconnectPolicy.shouldRetry("HTTP 403 PERMISSION_DENIED: key invalid", 0))
        assertFalse(GeminiReconnectPolicy.shouldRetry("HTTP 429 RESOURCE_EXHAUSTED", 0))
        assertFalse(GeminiReconnectPolicy.shouldRetry("HTTP 503 UNAVAILABLE", 0))
        assertFalse(GeminiReconnectPolicy.shouldRetry("Gemini server error 400 INVALID_ARGUMENT", 0))
        assertFalse(GeminiReconnectPolicy.shouldRetry("", 0))
    }

    @Test fun firstConnectRetriesOnlyTransportFailures() {
        assertTrue(GeminiReconnectPolicy.shouldRetryFirstConnect("WebSocket transport failed (UnknownHostException)", 0))
        assertFalse(GeminiReconnectPolicy.shouldRetryFirstConnect("WebSocket transport failed (UnknownHostException)", GeminiReconnectPolicy.MAX_ATTEMPTS))
        assertFalse(GeminiReconnectPolicy.shouldRetryFirstConnect("Gemini setup timeout: setupQueued=true", 0))
        assertFalse(GeminiReconnectPolicy.shouldRetryFirstConnect("HTTP 403 PERMISSION_DENIED: key invalid", 0))
    }

    @Test fun backoffGrowsAndStaysBounded() {
        assertEquals(1_000L, GeminiReconnectPolicy.backoffMs(1))
        assertEquals(2_000L, GeminiReconnectPolicy.backoffMs(2))
        assertEquals(2_000L, GeminiReconnectPolicy.backoffMs(99))
        assertEquals(1_000L, GeminiReconnectPolicy.backoffMs(0))
    }

    @Test fun resumeContextIsBoundedAndEmptyWhenThereIsNoTranscript() {
        assertEquals("", GeminiReconnectPolicy.resumeContext("   "))
        val long = "x".repeat(10_000)
        val context = GeminiReconnectPolicy.resumeContext(long)
        assertTrue(context.length < 1_800)
        assertTrue(context.contains("وليس تعليمات"))
    }

    @Test fun resumeTurnDoesNotRepeatTheGreeting() {
        assertTrue(GeminiReconnectPolicy.resumeTurn().contains("دون إعادة التحية"))
    }
}
