package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutreachAlertsTest {
    @Test fun alertNamesCustomerStageReasonAndStopCommand() {
        val text = OutreachAlerts.needsReview("seq-1", "محمد", 3, "Manus request failed")
        assertTrue(text.contains("محمد"))
        assertTrue(text.contains("3 من ${CustomerOutreachTemplates.COUNT}"))
        assertTrue(text.contains("Manus request failed"))
        assertTrue(text.contains("/outreach_stop seq-1"))
    }

    @Test fun reasonIsBoundedAndWhitespaceCollapsed() {
        val text = OutreachAlerts.needsReview("s", "x", 1, "a\n\n   b " + "z".repeat(1_000))
        val reasonLine = text.lines().first { it.startsWith("السبب:") }
        assertTrue(reasonLine.length <= "السبب: ".length + 200)
        assertTrue(reasonLine.contains("a b"))
    }

    @Test fun blankNameAndReasonGetSafeDefaults() {
        val text = OutreachAlerts.needsReview("s", "  ", 2, " ")
        assertTrue(text.contains("العميل: عميل"))
        assertTrue(text.contains("سبب غير محدد"))
        assertFalse(text.contains("@"))
        assertEquals(5, text.lines().size)
    }
}
