package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PhaseOneNavigationTest {
    @Test
    fun everyTopLevelDestinationAppearsExactlyOnceInNavigationGroups() {
        val destinations = PHASE_ONE_NAVIGATION_GROUPS.flatten()
        assertEquals(21, destinations.size)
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
                PhaseOnePage.RECONCILIATION,
                PhaseOnePage.AUDIT,
                PhaseOnePage.LIVE,
            ),
            destinations.toSet(),
        )
    }

    @Test
    fun customerDetailRemainsContextualRatherThanASeparateNavigationChip() {
        assertFalse(PHASE_ONE_NAVIGATION_GROUPS.flatten().contains(PhaseOnePage.DETAIL))
    }

    @Test
    fun telegramStyleDrawerKeepsEveryDestinationOnceAndSettingsLast() {
        val groups = phaseOneDrawerGroups()
        val flat = groups.flatten()
        assertEquals(PHASE_ONE_NAVIGATION_GROUPS.flatten().toSet(), flat.toSet())
        assertEquals(flat.size, flat.toSet().size)
        assertEquals(listOf(PhaseOnePage.SETTINGS), groups.last())
        assertFalse(flat.contains(PhaseOnePage.DETAIL))
        assertEquals(PhaseOnePage.HOME, flat.first())
    }

    @Test
    fun bottomTabsAreDistinctTopLevelDestinations() {
        assertEquals(PHASE_ONE_BOTTOM_TABS.size, PHASE_ONE_BOTTOM_TABS.toSet().size)
        assertEquals(true, PHASE_ONE_NAVIGATION_GROUPS.flatten().containsAll(PHASE_ONE_BOTTOM_TABS))
        assertFalse(PHASE_ONE_BOTTOM_TABS.contains(PhaseOnePage.DETAIL))
    }

    @Test
    fun settingsHomeListsEverySubPageOnceAndNotHome() {
        assertEquals(SETTINGS_GROUPS_IN_ORDER.size, SETTINGS_GROUPS_IN_ORDER.toSet().size)
        assertFalse(SETTINGS_GROUPS_IN_ORDER.contains(SettingsGroup.HOME))
        assertEquals(SettingsGroup.values().toSet() - SettingsGroup.HOME, SETTINGS_GROUPS_IN_ORDER.toSet())
    }
}
