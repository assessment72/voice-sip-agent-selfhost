package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvancedDiagnosticsTest {
    private val log = listOf(
        "SIP registered",
        "AI_CALL_FINAL callId=a1 cause=NORMAL",
        "call audio tap opened: ok",
        "AI_CALL_LEVELS callId=a2 peak=-96",
        "AI_CALL_TIMELINE callId=a2 x=1",
        "Gemini Live dropped (net); reconnect attempt 1",
    )

    @Test fun allKeepsEverything() = assertEquals(log, AdvancedDiagnostics.filter(log, LogFilter.ALL))

    @Test fun audioKeepsCallAndTapLines() {
        val out = AdvancedDiagnostics.filter(log, LogFilter.AUDIO)
        assertTrue("SIP registered" !in out)
        assertEquals(5, out.size)
    }

    @Test fun problemsKeepsDropsAndFailures() {
        assertEquals(listOf("Gemini Live dropped (net); reconnect attempt 1"), AdvancedDiagnostics.filter(log, LogFilter.PROBLEMS))
    }

    @Test fun lastCallReportKeepsOnlyTheNewestCall() {
        val out = AdvancedDiagnostics.lastCallReport(log)
        assertEquals(2, out.size)
        assertTrue(out.all { it.contains("callId=a2") })
    }

    @Test fun lastCallReportIsEmptyWithoutCalls() = assertEquals(emptyList<String>(), AdvancedDiagnostics.lastCallReport(listOf("SIP registered")))
}
