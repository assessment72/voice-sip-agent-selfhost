package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Test

class PhaseFourNavigationTest {
    @Test fun phaseFourExposesAllDedicatedManagementDestinations() {
        assertEquals(
            setOf(
                PhaseOnePage.TELEGRAM,
                PhaseOnePage.REPORTS,
                PhaseOnePage.BACKUP,
                PhaseOnePage.DIAGNOSTICS,
            ),
            PHASE_FOUR_PAGES,
        )
    }
}
