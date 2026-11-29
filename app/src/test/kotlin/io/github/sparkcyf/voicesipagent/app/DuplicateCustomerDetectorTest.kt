package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateCustomerDetectorTest {
    private fun c(id: String, phone: String, name: String = "", company: String = "", email: String = "") =
        VoicxCustomer(id = id, phone = phone, name = name, company = company, personalEmail = email)

    @Test fun differentPhoneFormatsOfSameNumberAreDuplicates() {
        val groups = DuplicateCustomerDetector.find(listOf(c("1", "777123456"), c("2", "+967777123456"), c("3", "733111222")))
        assertEquals(1, groups.size)
        assertEquals(DuplicateReason.PHONE, groups.single().reason)
        assertEquals(setOf("1", "2"), groups.single().members.map { it.id }.toSet())
    }

    @Test fun emailMatchIsCaseInsensitive() {
        val groups = DuplicateCustomerDetector.find(listOf(c("1", "777000001", email = "A@x.com"), c("2", "777000002", email = "a@X.com")))
        assertEquals(DuplicateReason.EMAIL, groups.single().reason)
    }

    @Test fun nameAndCompanyNeedBothFields() {
        assertTrue(DuplicateCustomerDetector.find(listOf(c("1", "777000001", name = "علي"), c("2", "777000002", name = "علي"))).isEmpty())
        val groups = DuplicateCustomerDetector.find(listOf(
            c("1", "777000001", "علي  أحمد", "شركة س"), c("2", "777000002", "علي أحمد", "شركة س")))
        assertEquals(DuplicateReason.NAME_COMPANY, groups.single().reason)
    }

    @Test fun sameSetIsReportedOnce() {
        val groups = DuplicateCustomerDetector.find(listOf(
            c("1", "777000001", "علي", "س", "a@x.com"), c("2", "0777000001", "علي", "س", "a@x.com")))
        assertEquals(1, groups.size)
    }

    @Test fun phonesAreMasked() {
        val m = DuplicateCustomerDetector.find(listOf(c("1", "777123456"), c("2", "777123456"))).single().members.first()
        assertTrue(m.maskedPhone.contains("•"))
    }

    @Test fun noDuplicatesYieldsEmpty() {
        assertTrue(DuplicateCustomerDetector.find(listOf(c("1", "777000001"), c("2", "777000002"))).isEmpty())
    }
}
