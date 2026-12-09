package io.github.sparkcyf.voicesipagent.engine

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Energy-based speech detector for 20 ms narrowband telephony frames, with an adaptive noise
 * floor. Extracted unchanged from the original Gemini port so its behaviour is identical:
 * a frame counts as speech when its RMS exceeds max(220, 2.8 x noise floor) and its peak is
 * at least 420. Only non-speech frames update the noise floor.
 *
 * Not thread-safe: call from the single media thread that owns the port.
 */
class SpeechDetector(initialNoiseFloorRms: Double = 80.0) {
    var noiseFloorRms: Double = initialNoiseFloorRms
        private set

    /** RMS of the frame most recently passed to [isSpeech]; used by the engine's echo guard. */
    var lastRms: Double = 0.0
        private set

    fun isSpeech(frame: ShortArray): Boolean {
        if (frame.isEmpty()) return false
        var sumSquares = 0.0
        var peak = 0
        for (sample in frame) {
            val amplitude = abs(sample.toInt())
            sumSquares += amplitude.toDouble() * amplitude
            if (amplitude > peak) peak = amplitude
        }
        val rms = sqrt(sumSquares / frame.size)
        lastRms = rms
        val threshold = maxOf(MIN_RMS, noiseFloorRms * NOISE_MULTIPLIER)
        val speech = rms >= threshold && peak >= MIN_PEAK
        if (!speech) noiseFloorRms = noiseFloorRms * 0.98 + rms * 0.02
        return speech
    }

    private companion object {
        const val MIN_RMS = 220.0
        const val NOISE_MULTIPLIER = 2.8
        const val MIN_PEAK = 420
    }
}
