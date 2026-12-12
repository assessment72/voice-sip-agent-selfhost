package io.github.sparkcyf.voicesipagent.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconciliationUiPolicyTest {
    @Test fun evidenceMustBeTrimmedAndWithinBounds() {
        assertFalse(ReconciliationEvidencePolicy.isValid(""))
        assertFalse(ReconciliationEvidencePolicy.isValid("   short   "))
        assertTrue(ReconciliationEvidencePolicy.isValid("  verified in call log  "))
        assertFalse(ReconciliationEvidencePolicy.isValid("x".repeat(ReconciliationEvidencePolicy.MAX_LENGTH + 1)))
        assertTrue(ReconciliationEvidencePolicy.isValid("x".repeat(ReconciliationEvidencePolicy.MAX_LENGTH)))
    }

    @Test fun auditTimelineMergesNewestFirstAndRespectsLimit() {
        val recon = AuditTimeline.fromReconciliation(listOf(
            LocalDocument("a", JSONObject().put("createdAt", 100L).put("actor", "app:local-operator").put("scheduleType", "call")
                .put("scheduleId", "abcdefghijkl").put("previousStatus", "needs_reconciliation").put("newStatus", "completed").put("evidence", "seen in call log")),
        ))
        val consent = AuditTimeline.fromConsent(listOf(
            ConsentEventRow("+967••••035", "sms", true, "admin", "form", 300L),
            ConsentEventRow("+967••••035", "sms", false, "customer", "STOP", 200L),
        ))
        val merged = AuditTimeline.merge(recon, consent, limit = 10)
        assertEquals(listOf(300L, 200L, 100L), merged.map { it.at })
        assertEquals(2, AuditTimeline.merge(recon, consent, limit = 2).size)
        assertTrue(merged.last().summary.contains("abcdefgh"))
        assertFalse(merged.last().summary.contains("abcdefghijkl"))
    }
}
