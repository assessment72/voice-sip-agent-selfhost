package io.github.sparkcyf.voicesipagent.app

import io.github.sparkcyf.voicesipagent.privileged.AudioMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoAudioMethodFallbackTest {
    @Test fun automaticStaysAutomaticUntilCaptureIsReportedDead() {
        val fallback = AutoAudioMethodFallback(enabled = { true }, officialSupported = { true })
        assertEquals(AudioMethod.AUTO, fallback.effective(AudioMethod.AUTO))
        fallback.onCaptureDead(AudioMethod.AUTO)
        assertEquals(AudioMethod.LEGACY, fallback.effective(AudioMethod.AUTO))
    }

    @Test fun deadCaptureAlternatesBackendsInAutomaticMode() {
        val fallback = AutoAudioMethodFallback(enabled = { true }, officialSupported = { true })
        fallback.onCaptureDead(AudioMethod.AUTO)
        assertEquals(AudioMethod.LEGACY, fallback.effective(AudioMethod.AUTO))
        fallback.onCaptureDead(AudioMethod.AUTO)
        assertEquals(AudioMethod.OFFICIAL, fallback.effective(AudioMethod.AUTO))
        fallback.onCaptureDead(AudioMethod.AUTO)
        assertEquals(AudioMethod.LEGACY, fallback.effective(AudioMethod.AUTO))
    }

    @Test fun explicitChoiceIsNeverOverridden() {
        val fallback = AutoAudioMethodFallback(enabled = { true }, officialSupported = { true })
        fallback.onCaptureDead(AudioMethod.OFFICIAL)
        assertNull(fallback.current)
        assertEquals(AudioMethod.OFFICIAL, fallback.effective(AudioMethod.OFFICIAL))
        assertEquals(AudioMethod.LEGACY, fallback.effective(AudioMethod.LEGACY))
    }

    @Test fun disabledOptionDoesNotLearnOrOverride() {
        var enabled = false
        val fallback = AutoAudioMethodFallback(enabled = { enabled }, officialSupported = { true })
        fallback.onCaptureDead(AudioMethod.AUTO)
        assertNull(fallback.current)
        enabled = true
        assertEquals(AudioMethod.AUTO, fallback.effective(AudioMethod.AUTO))
    }

    @Test fun resetReturnsAutomaticModeToDefault() {
        val fallback = AutoAudioMethodFallback(enabled = { true }, officialSupported = { true })
        fallback.onCaptureDead(AudioMethod.AUTO)
        fallback.reset()
        assertNull(fallback.current)
        assertEquals(AudioMethod.AUTO, fallback.effective(AudioMethod.AUTO))
    }

    @Test fun unsupportedOfficialBackendDoesNotInventAnAlternative() {
        val fallback = AutoAudioMethodFallback(enabled = { true }, officialSupported = { false })
        fallback.onCaptureDead(AudioMethod.AUTO)
        assertNull(fallback.current)
        assertEquals(AudioMethod.AUTO, fallback.effective(AudioMethod.AUTO))
    }
}
