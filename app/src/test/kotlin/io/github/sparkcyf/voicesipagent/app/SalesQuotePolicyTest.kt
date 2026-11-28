package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SalesQuotePolicyTest {
    @Test fun calculatesDecimalTotalsWithoutFloatingPointRounding() {
        val amounts = SalesQuotePolicy.calculateAmounts("2.5", "60.3")
        assertEquals("2.5", amounts.quantity)
        assertEquals("60.3", amounts.unitPrice)
        assertEquals("150.75", amounts.total)
    }

    @Test fun rejectsZeroOrNegativeQuantity() {
        assertTrue(runCatching { SalesQuotePolicy.calculateAmounts("0", "100") }.isFailure)
        assertTrue(runCatching { SalesQuotePolicy.calculateAmounts("-2", "100") }.isFailure)
    }

    @Test fun rejectsNegativeOrNonNumericUnitPrice() {
        assertTrue(runCatching { SalesQuotePolicy.calculateAmounts("2", "-1") }.isFailure)
        assertTrue(runCatching { SalesQuotePolicy.calculateAmounts("2", "unknown") }.isFailure)
    }

    @Test fun acceptsOnlySupportedQuoteCurrencies() {
        assertTrue(SalesQuotePolicy.isSupportedCurrency("SAR"))
        assertTrue(SalesQuotePolicy.isSupportedCurrency("yer"))
        assertTrue(SalesQuotePolicy.isSupportedCurrency("USD"))
        assertFalse(SalesQuotePolicy.isSupportedCurrency("EUR"))
    }

    @Test fun cancelledCampaignCannotScheduleAnotherStage() {
        assertFalse(SalesQuotePolicy.mayAdvanceCampaign("cancelled"))
        assertFalse(SalesQuotePolicy.mayAdvanceCampaign("completed"))
        assertTrue(SalesQuotePolicy.mayAdvanceCampaign("queued"))
        assertTrue(SalesQuotePolicy.mayAdvanceCampaign("running"))
        assertTrue(CampaignPolicy.isCancellable("running"))
        assertFalse(CampaignPolicy.isCancellable("completed"))
        assertFalse(CampaignPolicy.isCancellable("cancelled"))
    }
}
