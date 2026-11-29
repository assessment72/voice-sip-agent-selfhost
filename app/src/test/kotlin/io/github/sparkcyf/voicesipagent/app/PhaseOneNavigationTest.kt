package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PhaseOneNavigationTest {
    @Test
    fun everyTopLevelDestinationAppearsExactlyOnceInNavigationGroups() {
        val destinations = PHASE_ONE_NAVIGATION_GROUPS.flatten()
        assertEquals(18, destinations.size)
        assertEquals(destinations.size, destinations.toSet().size)
        assertFalse(PhaseOnePage.DETAIL in destinations)
        assertEquals(
            setOf(
                PhaseOnePage.HOME,
                PhaseOnePage.CUSTOMERS,
                PhaseOnePage.DUPLICATES,
                PhaseOnePage.CALLS,
                PhaseOnePage.SETTINGS,
                PhaseOnePage.GEMINI,
                PhaseOnePage.SCHEDULES,
                PhaseOnePage.FOLLOWUPS,
                PhaseOnePage.MESSAGES,
                PhaseOnePage.CAMPAIGNS,
                PhaseOnePage.SALES,
                PhaseOnePage.QUOTES,
                PhaseOnePage.TELEGRAM,
                PhaseOnePage.REPORTS,
                PhaseOnePage.BACKUP,
                PhaseOnePage.DIAGNOSTICS,
                PhaseOnePage.CONSENT,
                PhaseOnePage.OUTREACH,
            ),
            destinations.toSet(),
        )
    }

    @Test
    fun customerDetailRemainsContextualRatherThanASeparateNavigationChip() {
        assertFalse(PHASE_ONE_NAVIGATION_GROUPS.flatten().contains(PhaseOnePage.DETAIL))
    }
}
