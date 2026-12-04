package io.github.sparkcyf.voicesipagent.app

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusEncoder
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiOpusEncoderTest {
    @Test
    fun encodesOneTwentyMillisecondNarrowbandFrame() {
        val encoder = OpusEncoder(8_000, 1, OpusApplication.OPUS_APPLICATION_VOIP)
        encoder.setBitrate(12_000)
        val input = ShortArray(160) { index -> (2_000.0 * kotlin.math.sin(index / 7.0)).toInt().toShort() }
        val packet = ByteArray(1_275)

        val encodedBytes = encoder.encode(input, 0, input.size, packet, 0, packet.size)

        assertTrue("a valid 20 ms Opus packet should be produced", encodedBytes in 1..packet.size)
    }
}
