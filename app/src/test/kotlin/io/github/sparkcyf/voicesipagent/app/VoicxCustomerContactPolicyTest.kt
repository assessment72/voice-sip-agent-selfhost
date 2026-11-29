package io.github.sparkcyf.voicesipagent.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class VoicxCustomerContactPolicyTest {
    @Test fun emailValuesAreTrimmedAndInvalidValuesDoNotRejectTheCustomerRecord() {
        assertEquals("person@example.com", CustomerContactPolicy.emailOrEmpty("  person@example.com  "))
        assertEquals("", CustomerContactPolicy.emailOrEmpty(""))
        assertEquals("", CustomerContactPolicy.emailOrEmpty("not-an-email"))
        assertEquals("", CustomerContactPolicy.emailOrEmpty("person @example.com"))
    }

    @Test fun contactFieldsDefaultToNoContactConsent() {
        val customer = VoicxCustomer(phone = "+967730501035", name = "Example")

        assertEquals("", customer.personalEmail)
        assertEquals("", customer.workEmail)
        assertFalse(customer.phoneHasWhatsApp)
        assertFalse(customer.emailContactConsent)
        assertFalse(customer.whatsappContactConsent)
        assertFalse(customer.smsContactConsent)
    }

    @Test fun smsMarketingRequiresExplicitConsentAndNoSuppression() {
        val customer = VoicxCustomer(phone = "+967730501035", name = "Example")
        assertFalse(CustomerSmsConsentPolicy.canSend(customer, hasRecordedConsent = false, optedOut = false, campaignBlocked = false))
        assertFalse(CustomerSmsConsentPolicy.canSend(null, hasRecordedConsent = true, optedOut = false, campaignBlocked = false))
        assertFalse(CustomerSmsConsentPolicy.canSend(customer.copy(smsContactConsent = true), hasRecordedConsent = false, optedOut = false, campaignBlocked = false))
        assertFalse(CustomerSmsConsentPolicy.canSend(customer.copy(smsContactConsent = true), hasRecordedConsent = true, optedOut = true, campaignBlocked = false))
        assertFalse(CustomerSmsConsentPolicy.canSend(customer.copy(smsContactConsent = true), hasRecordedConsent = true, optedOut = false, campaignBlocked = true))
        assertEquals(true, CustomerSmsConsentPolicy.canSend(customer.copy(smsContactConsent = true), hasRecordedConsent = true, optedOut = false, campaignBlocked = false))
    }

    @Test fun consentAuditRequiresSourceAndEvidenceForNewGrants() {
        assertFalse(ConsentAuditPolicy.validChange(granting = true, source = "", evidence = "form"))
        assertFalse(ConsentAuditPolicy.validChange(granting = true, source = "paper form", evidence = ""))
        assertEquals(true, ConsentAuditPolicy.validChange(granting = true, source = "paper form", evidence = "signed form #17"))
        assertEquals(true, ConsentAuditPolicy.validChange(granting = false, source = "customer STOP request", evidence = "STOP"))
    }

    @Test fun consentAuditTimestampsAlwaysAdvanceWhenEventsShareAMillisecond() {
        assertEquals(100L, ConsentAuditPolicy.nextTimestamp(100L, null))
        assertEquals(101L, ConsentAuditPolicy.nextTimestamp(100L, 100L))
        assertEquals(108L, ConsentAuditPolicy.nextTimestamp(105L, 107L))
        assertEquals(1L, ConsentAuditPolicy.nextTimestamp(0L, null))
    }

    @Test fun channelOptOutDoesNotBecomeGlobalAndGlobalOptOutBlocksEveryChannel() {
        assertEquals("730501035:sms", ContactChannelSuppressionPolicy.key("730501035", "sms"))
        assertEquals(true, ContactChannelSuppressionPolicy.isBlocked(globalOptOut = false, channelOptOut = true))
        assertEquals(false, ContactChannelSuppressionPolicy.isBlocked(globalOptOut = false, channelOptOut = false))
        assertEquals(true, ContactChannelSuppressionPolicy.isBlocked(globalOptOut = true, channelOptOut = false))
        assertEquals(true, ContactChannelSuppressionPolicy.isSuppressed("opted_out"))
        assertEquals(false, ContactChannelSuppressionPolicy.isSuppressed("consent_restored"))
    }

    @Test fun legacyCustomerDocumentsDecodeMissingConsentAsFalse() {
        val legacyDocument = LocalDocument("legacy-id", JSONObject().put("phone", "+967730501035").put("name", "Legacy"))

        assertFalse(legacyDocument.boolean("phoneHasWhatsApp"))
        assertFalse(legacyDocument.boolean("emailContactConsent"))
        assertFalse(legacyDocument.boolean("whatsappContactConsent"))
        assertFalse(legacyDocument.boolean("smsContactConsent"))
    }

    @Test fun legacyReAddPreservesContactValuesWhileExplicitInputCanRevokeConsent() {
        val existing = VoicxCustomer(
            phone = "+967730501035", name = "Existing", personalEmail = "personal@example.com",
            workEmail = "work@example.com", phoneHasWhatsApp = true, emailContactConsent = true,
            whatsappContactConsent = true, smsContactConsent = true,
        )
        val legacyInput = VoicxCustomer(phone = "+967730501035", name = "Updated")

        assertEquals(
            CustomerContactPolicy.Values("personal@example.com", "work@example.com", true, true, true, true),
            CustomerContactPolicy.valuesFor(legacyInput, existing),
        )
        assertEquals(
            CustomerContactPolicy.Values("", "", false, false, false, false),
            CustomerContactPolicy.valuesFor(legacyInput.copy(contactFieldsProvided = true), existing),
        )
    }
}
