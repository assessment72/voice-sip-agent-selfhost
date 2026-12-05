package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppRulesTest {
    @Test fun detectsWhenAPersonIsNeeded() {
        assertTrue(WhatsAppRules.needsHuman("عندي نزيف"))
        assertTrue(WhatsAppRules.needsHuman("أريد أن أشتكي"))
        assertTrue(WhatsAppRules.needsHuman("أريد التحدث مع موظف"))
        assertFalse(WhatsAppRules.needsHuman("أريد حجز موعد"))
        assertTrue(WhatsAppRules.needsHuman("تعرضت لحادث"))
        assertTrue(WhatsAppRules.needsHuman("صار حادث"))
        assertFalse(WhatsAppRules.needsHuman("بخصوص المحادثة السابقة"))
    }

    @Test fun openingHoursAndClosedDays() {
        assertTrue(WhatsAppRules.isOpen(2, 600, "09:00", "21:00", setOf(6)))
        assertFalse(WhatsAppRules.isOpen(2, 1300, "09:00", "21:00", setOf(6)))
        assertFalse(WhatsAppRules.isOpen(6, 600, "09:00", "21:00", setOf(6)))
        // Overnight shift started on Thursday continues into Friday.
        assertTrue(WhatsAppRules.isOpen(6, 60, "16:00", "02:00", setOf(6)))
        assertFalse(WhatsAppRules.isOpen(7, 60, "16:00", "02:00", setOf(6)))
    }

    @Test fun excludedContacts() {
        assertTrue(WhatsAppRules.isExcluded("+967 777 123 456", "777123456"))
        assertTrue(WhatsAppRules.isExcluded("أبو أحمد", "أبو أحمد, 733000111"))
        assertFalse(WhatsAppRules.isExcluded("+967 733 999 000", "777123456"))
        assertFalse(WhatsAppRules.isExcluded("أحمد 2", "2"))
    }
}
