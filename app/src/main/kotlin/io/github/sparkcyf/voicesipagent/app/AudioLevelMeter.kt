package io.github.sparkcyf.voicesipagent.app

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** Running peak / RMS statistics for 16-bit PCM frames, used to tell silence or clipping from a network problem. */
internal class AudioLevelMeter {
    private var peak = 0
    private var sumSquares = 0.0
    private var samples = 0L
    var frames = 0L
        private set
    var nearSilentFrames = 0L
        private set

    fun add(frame: ShortArray) {
        var framePeak = 0
        for (sample in frame) {
            val value = sample.toInt()
            framePeak = max(framePeak, abs(value))
            sumSquares += value.toDouble() * value
        }
        peak = max(peak, framePeak)
        samples += frame.size
        frames++
        if (framePeak < SILENT_PEAK) nearSilentFrames++
    }

    /**
     * True when at least [minFrames] frames arrived and every sample was exactly zero: the capture path is dead
     * (e.g. a blocked VOICE_DOWNLINK source), which is not the same as a customer who stays quiet.
     */
    fun isCaptureDead(minFrames: Long = DEAD_CAPTURE_FRAMES): Boolean = frames >= minFrames && peak == 0

    fun peakDbfs(): Double? = if (samples == 0L) null else dbfs(peak.toDouble())
    fun rmsDbfs(): Double? = if (samples == 0L) null else dbfs(sqrt(sumSquares / samples))

    companion object {
        /** 150 frames of 20 ms = 3 s of pure digital zero. */
        const val DEAD_CAPTURE_FRAMES = 150L
        /** A frame whose largest sample stays below this (about -44 dBFS) is treated as near-silent. */
        const val SILENT_PEAK = 200
        private const val FLOOR_DBFS = -96.0

        fun dbfs(amplitude: Double): Double =
            if (amplitude <= 0.0) FLOOR_DBFS else (20.0 * log10(amplitude / 32768.0)).coerceAtLeast(FLOOR_DBFS)
    }
}

/**
 * Bounds how much microphone audio may wait in the WebSocket send queue. Without a bound, a slow
 * cellular uplink delays everything that follows it, so Gemini answers many seconds after the caller spoke.
 */
internal object UplinkBacklogPolicy {
    /** One 20 ms frame of 16 kHz audio is about 930 bytes with base64 and JSON framing. */
    const val BYTES_PER_MS = 46L

    /** About 350 ms of caller audio; beyond that, new frames are skipped instead of queued. */
    const val MAX_QUEUE_BYTES = 16_000L

    fun shouldDrop(queuedBytes: Long): Boolean = queuedBytes > MAX_QUEUE_BYTES
}
