package io.github.sparkcyf.voicesipagent.engine

/**
 * Monotonic millisecond clock injected into the engine so it never touches android.os.SystemClock
 * and tests can drive time by hand.
 */
fun interface EngineClock {
    fun nowMs(): Long

    companion object {
        val SYSTEM = EngineClock { System.nanoTime() / 1_000_000L }
    }
}
