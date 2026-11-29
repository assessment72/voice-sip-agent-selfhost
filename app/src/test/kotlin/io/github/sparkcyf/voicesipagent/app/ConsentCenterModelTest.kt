package io.github.sparkcyf.voicesipagent.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsentCenterModelTest {
    private fun doc(id: String, vararg pairs: Pair<String, Any>) =
        LocalDocument(id, JSONObject().also { o -> pairs.forEach { (k, v) -> o.put(k, v) } })

    @Test fun phonesAreMaskedAndNeverShownInFull() {
        val masked = ConsentCenterModel.maskPhone("+967730501035")
        assertEquals("+967", masked.take(4))
        assertEquals("035", masked.takeLast(3))
        assertFalse(masked.contains("730501"))
        assertEquals("—", ConsentCenterModel.maskPhone(""))
        assertEquals("•••", ConsentCenterModel.maskPhone("123"))
    }

    @Test fun onlyActiveOptOutsAppearAsBlocks() {
        val snapshot = ConsentCenterModel.build(
            globalSuppressions = listOf(
                doc("+967730501035", "phone" to "+967730501035", "reason" to "opted_out", "updatedAt" to 10L),
                doc("+967711111111", "phone" to "+967711111111", "reason" to "other", "updatedAt" to 20L),
            ),
            channelSuppressions = listOf(
                doc("a:sms", "phone" to "+967722222222", "channel" to "sms", "reason" to "opted_out", "updatedAt" to 5L),
                doc("b:sms", "phone" to "+967733333333", "channel" to "sms", "reason" to "consent_restored", "updatedAt" to 6L),
            ),
            auditEvents = emptyList(),
        )
        assertEquals(1, snapshot.globalBlocks.size)
        assertEquals(1, snapshot.channelBlocks.size)
        assertEquals("sms", snapshot.channelBlocks.single().channel)
        assertFalse(snapshot.isEmpty)
    }

    @Test fun eventsAreNewestFirstWithStableTieBreakAndBounded() {
        val events = listOf(
            doc("e1", "phone" to "+967730501035", "channel" to "sms", "granted" to true, "createdAt" to 100L, "actor" to "a", "source" to "form"),
            doc("e2", "phone" to "+967730501035", "channel" to "sms", "granted" to false, "createdAt" to 100L, "actor" to "a", "source" to "stop"),
            doc("e3", "phone" to "+967730501035", "channel" to "sms", "granted" to true, "createdAt" to 50L, "actor" to "a", "source" to "form"),
        )
        val all = ConsentCenterModel.build(emptyList(), emptyList(), events).events
        assertEquals(listOf(false, true, true), all.map { it.granted })
        assertEquals(100L, all.first().createdAt)
        assertEquals(2, ConsentCenterModel.build(emptyList(), emptyList(), events, eventLimit = 2).events.size)
    }

    @Test fun evidenceTextIsNeverCarriedIntoTheViewModel() {
        val event = doc("e1", "phone" to "+967730501035", "channel" to "sms", "granted" to true,
            "createdAt" to 1L, "actor" to "a", "source" to "form", "evidence" to "SECRET-EVIDENCE")
        val row = ConsentCenterModel.build(emptyList(), emptyList(), listOf(event)).events.single()
        assertFalse(row.toString().contains("SECRET-EVIDENCE"))
    }

    @Test fun emptyInputsProduceEmptySnapshot() {
        assertTrue(ConsentCenterModel.build(emptyList(), emptyList(), emptyList()).isEmpty)
    }

    @Test fun consentPageIsPartOfNavigation() {
        assertTrue(PhaseOnePage.values().contains(PhaseOnePage.CONSENT))
        assertEquals("SMS", ConsentCenterModel.channelLabel("sms"))
    }
}

class LegacyConsentTest {
    private fun audit(phone: String, channel: String, granted: Boolean, at: Long) = LocalDocument(
        "e$at$channel", JSONObject().put("phone", phone).put("channel", channel).put("granted", granted).put("createdAt", at),
    )

    private fun customer(id: String, phone: String, sms: Boolean = false, email: Boolean = false, whatsapp: Boolean = false) =
        VoicxCustomer(id = id, phone = phone, name = "n$id", smsContactConsent = sms, emailContactConsent = email, whatsappContactConsent = whatsapp)

    @Test fun flagWithoutAuditGrantIsListedAsUndocumented() {
        val rows = ConsentCenterModel.legacyUndocumented(listOf(customer("1", "+967730501035", sms = true)), emptyList())
        assertEquals(listOf("sms"), rows.single().channels)
        assertFalse(rows.single().maskedPhone.contains("730501"))
    }

    @Test fun documentedGrantRemovesTheCustomerFromTheList() {
        val rows = ConsentCenterModel.legacyUndocumented(
            listOf(customer("1", "+967730501035", sms = true)),
            listOf(audit("+967730501035", "sms", true, 10)),
        )
        assertTrue(rows.isEmpty())
    }

    @Test fun newestRevocationLeavesTheFlagUndocumented() {
        val rows = ConsentCenterModel.legacyUndocumented(
            listOf(customer("1", "+967730501035", sms = true)),
            listOf(audit("+967730501035", "sms", true, 10), audit("+967730501035", "sms", false, 20)),
        )
        assertEquals(1, rows.size)
    }

    @Test fun onlyChannelsWithFlagsAndNoGrantAreReportedAndCustomersWithoutIdAreSkipped() {
        val rows = ConsentCenterModel.legacyUndocumented(
            listOf(
                customer("1", "+967730501035", sms = true, email = true, whatsapp = true),
                customer("2", "+967711111111"),
                VoicxCustomer(id = null, phone = "+967722222222", name = "x", smsContactConsent = true),
            ),
            listOf(audit("+967730501035", "email", true, 5)),
        )
        assertEquals(1, rows.size)
        assertEquals(listOf("sms", "whatsapp"), rows.single().channels)
    }
}
