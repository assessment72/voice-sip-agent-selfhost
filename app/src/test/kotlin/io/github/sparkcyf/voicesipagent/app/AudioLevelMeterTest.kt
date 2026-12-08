package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioLevelMeterTest {
    @Test fun emptyMeterReportsNoLevels() {
        val meter = AudioLevelMeter()
        assertNull(meter.peakDbfs())
        assertNull(meter.rmsDbfs())
    }

    @Test fun fullScaleSquareWaveIsNearZeroDbfs() {
        val meter = AudioLevelMeter()
        meter.add(ShortArray(160) { if (it % 2 == 0) 32767 else -32767 })
        assertEquals(0.0, meter.peakDbfs()!!, 0.01)
        assertEquals(0.0, meter.rmsDbfs()!!, 0.01)
        assertEquals(0L, meter.nearSilentFrames)
    }

    @Test fun digitalSilenceFloorsAtMinusNinetySixAndCountsAsSilent() {
        val meter = AudioLevelMeter()
        meter.add(ShortArray(160))
        assertEquals(-96.0, meter.peakDbfs()!!, 0.0)
        assertEquals(1L, meter.nearSilentFrames)
    }

    @Test fun captureIsDeadOnlyAfterThreeSecondsOfExactDigitalZero() {
        val meter = AudioLevelMeter()
        repeat(AudioLevelMeter.DEAD_CAPTURE_FRAMES.toInt() - 1) { meter.add(ShortArray(160)) }
        assertFalse(meter.isCaptureDead())
        meter.add(ShortArray(160))
        assertTrue(meter.isCaptureDead())

        val withNoise = AudioLevelMeter()
        repeat(AudioLevelMeter.DEAD_CAPTURE_FRAMES.toInt()) { withNoise.add(ShortArray(160) { if (it == 0) 1 else 0 }) }
        assertFalse(withNoise.isCaptureDead())
    }

    @Test fun quietLineNoiseIsNearSilentButLoudSpeechIsNot() {
        val meter = AudioLevelMeter()
        meter.add(ShortArray(160) { 50 })
        meter.add(ShortArray(160) { 4000 })
        assertEquals(2L, meter.frames)
        assertEquals(1L, meter.nearSilentFrames)
        assertTrue(meter.peakDbfs()!! > -20.0)
        assertTrue(meter.rmsDbfs()!! < meter.peakDbfs()!!)
    }

    @Test fun backlogOnlyDropsAboveTheLimit() {
        assertFalse(UplinkBacklogPolicy.shouldDrop(0))
        assertFalse(UplinkBacklogPolicy.shouldDrop(UplinkBacklogPolicy.MAX_QUEUE_BYTES))
        assertTrue(UplinkBacklogPolicy.shouldDrop(UplinkBacklogPolicy.MAX_QUEUE_BYTES + 1))
    }
}
