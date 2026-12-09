package io.github.sparkcyf.voicesipagent.app

import io.github.sparkcyf.voicesipagent.privileged.AudioMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoAudioMethodFallbackTest {
    @Test fun automaticStaysAutomaticUntilCaptureIsReportedDead() {
        val f = AutoAudioMethodFallback({ true })
        assertEquals(AudioMethod.AUTO, f.effective(AudioMethod.AUTO))
    }

    @Test fun deadCaptureAlternatesBackendsInAutomaticMode() {
        val f = AutoAudioMethodFallback({ true })
        f.onCaptureDead(AudioMethod.AUTO)
        assertEquals(AudioMethod.LEGACY, f.effective(AudioMethod.AUTO))
        f.onCaptureDead(AudioMethod.AUTO)
        assertEquals(AudioMethod.OFFICIAL, f.effective(AudioMethod.AUTO))
        f.onCaptureDead(AudioMethod.AUTO)
        assertEquals(AudioMethod.LEGACY, f.effective(AudioMethod.AUTO))
    }

    @Test fun explicitChoiceIsNeverOverridden() {
        val f = AutoAudioMethodFallback({ true })
        f.onCaptureDead(AudioMethod.OFFICIAL)
        assertNull(f.current)
        assertEquals(AudioMethod.OFFICIAL, f.effective(AudioMethod.OFFICIAL))
        assertEquals(AudioMethod.LEGACY, f.effective(AudioMethod.LEGACY))
    }

    @Test fun rememberedChoiceIsRestoredAndChangesArePersisted() {
        val saved = mutableListOf<Int?>()
        val f = AutoAudioMethodFallback({ true }, initial = AudioMethod.LEGACY, onChange = { saved += it })
        assertEquals(AudioMethod.LEGACY, f.effective(AudioMethod.AUTO))
        f.onCaptureDead(AudioMethod.AUTO)
        assertEquals(listOf<Int?>(AudioMethod.OFFICIAL), saved)
        f.reset()
        assertEquals(listOf<Int?>(AudioMethod.OFFICIAL, null), saved)
        assertEquals(AudioMethod.AUTO, f.effective(AudioMethod.AUTO))
    }

    @Test fun invalidStoredValueIsIgnored() {
        assertEquals(AudioMethod.AUTO, AutoAudioMethodFallback({ true }, initial = 7).effective(AudioMethod.AUTO))
    }

    @Test fun noFallbackWhenOfficialRedirectionIsUnsupported() {
        val f = AutoAudioMethodFallback({ false })
        f.onCaptureDead(AudioMethod.AUTO)
        assertEquals(AudioMethod.AUTO, f.effective(AudioMethod.AUTO))
    }
}
