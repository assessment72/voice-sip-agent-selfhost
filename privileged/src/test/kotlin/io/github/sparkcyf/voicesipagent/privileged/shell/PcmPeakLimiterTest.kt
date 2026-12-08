package io.github.sparkcyf.voicesipagent.privileged.shell

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmPeakLimiterTest {
    @Test fun leavesSamplesBelowCeilingUnchanged() {
        val input = pcm(shortArrayOf(0, 1, -1, 12_000, -20_000))
        assertArrayEquals(input, PcmPeakLimiter().process(input))
    }

    @Test fun limitsPositiveAndNegativeFullScaleWithoutClipping() {
        val output = PcmPeakLimiter().process(pcm(shortArrayOf(32_767, -32_768, 30_500, -31_000)))
        val samples = decode(output)
        assertTrue(samples.maxOf { it.toInt() } <= PcmPeakLimiter.DEFAULT_CEILING)
        assertTrue(samples.minOf { it.toInt() } >= -PcmPeakLimiter.DEFAULT_CEILING)
        assertTrue(samples.any { it < 0 })
    }

    @Test fun rejectsIncompletePcmSample() {
        try {
            PcmPeakLimiter().process(byteArrayOf(1))
            throw AssertionError("odd-sized PCM should be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    private fun pcm(samples: ShortArray): ByteArray = ByteArray(samples.size * 2).also { bytes ->
        samples.forEachIndexed { index, sample ->
            bytes[index * 2] = sample.toInt().toByte()
            bytes[index * 2 + 1] = (sample.toInt() shr 8).toByte()
        }
    }

    private fun decode(bytes: ByteArray): ShortArray = ShortArray(bytes.size / 2) { index ->
        ((bytes[index * 2 + 1].toInt() shl 8) or (bytes[index * 2].toInt() and 0xff)).toShort()
    }
}
