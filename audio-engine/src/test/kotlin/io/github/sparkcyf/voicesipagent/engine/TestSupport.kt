package io.github.sparkcyf.voicesipagent.engine

import kotlin.math.PI
import kotlin.math.sin

/** Hand-driven clock for deterministic tests. */
class ManualClock(var now: Long = 0L) : EngineClock {
    override fun nowMs(): Long = now
    fun advance(ms: Long) { now += ms }
}

/** Phase 0 harness: synthetic audio and a 20 ms tick loop that stands in for the modem clock. */
object Sim {
    const val FRAME = 160 // 20 ms at 8 kHz
    const val FRAME_MS = 20L

    fun silence(): ShortArray = ShortArray(FRAME)

    /** A 20 ms sine frame at [amplitude]; 400 Hz sits comfortably inside the telephony band. */
    fun tone(amplitude: Int, phaseSamples: Int = 0): ShortArray =
        ShortArray(FRAME) { (amplitude * sin(2 * PI * 400.0 * (phaseSamples + it) / 8000.0)).toInt().toShort() }

    /** [ms] of 24 kHz PCM16LE tone, like one Gemini audio chunk. */
    fun pcm24k(ms: Int, amplitude: Int = 8000): ByteArray {
        val samples = 24 * ms
        val out = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val v = (amplitude * sin(2 * PI * 400.0 * i / 24000.0)).toInt()
            out[2 * i] = v.toByte()
            out[2 * i + 1] = (v shr 8).toByte()
        }
        return out
    }

    /** Runs [frames] ticks, advancing [clock] 20 ms each; [onTick] gets the tick index. */
    fun run(clock: ManualClock, frames: Int, onTick: (Int) -> Unit) {
        for (i in 0 until frames) {
            onTick(i)
            clock.advance(FRAME_MS)
        }
    }

    fun rms(frame: ShortArray): Double =
        Math.sqrt(frame.sumOf { it.toDouble() * it } / frame.size)
}
