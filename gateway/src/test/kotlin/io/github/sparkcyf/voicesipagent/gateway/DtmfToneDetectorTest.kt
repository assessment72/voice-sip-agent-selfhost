package io.github.sparkcyf.voicesipagent.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class DtmfToneDetectorTest {
    @Test fun emitsSustainedDigitOnceAndResetsAfterToneEnds() {
        val detector = DtmfToneDetector(sampleRate = 8_000)
        val five = toneFrame(770.0, 1_336.0)
        assertNull(detector.accept(five))
        assertEquals('5', detector.accept(five))
        assertNull(detector.accept(five))
        val silence = ShortArray(160)
        assertNull(detector.accept(silence))
        assertNull(detector.accept(silence))
        assertNull(detector.accept(five))
        assertEquals('5', detector.accept(five))
    }

    @Test fun rejectsUnrelatedToneAndLowLevelNoise() {
        val detector = DtmfToneDetector(sampleRate = 8_000)
        val singleTone = toneFrame(770.0, null)
        repeat(5) { assertNull(detector.accept(singleTone)) }
        repeat(5) { assertNull(detector.accept(ShortArray(160) { 10 })) }
    }

    private fun toneFrame(low: Double, high: Double?): ShortArray = ShortArray(160) { index ->
        val a = sin(2.0 * PI * low * index / 8_000.0) * 2_500.0
        val b = high?.let { sin(2.0 * PI * it * index / 8_000.0) * 2_500.0 } ?: 0.0
        (a + b).toInt().toShort()
    }
}
