package io.github.sparkcyf.voicesipagent.engine

/**
 * Bounded, smoothed playback-rate policy for draining stale model-audio backlog.
 * The normal rate is retained for small queues; only sustained queue growth speeds audio up.
 */
object AdaptivePlaybackRatePolicy {
    const val NORMAL_RATE = 1.0
    const val MAX_RATE = 1.15
    private const val RATE_STEP_PER_FRAME = 0.005

    /** One frame represents 20 ms of narrowband telephony audio. */
    fun targetRate(pendingFrames: Int): Double = when {
        pendingFrames >= 75 -> MAX_RATE
        pendingFrames >= 50 -> 1.10
        pendingFrames >= 25 -> 1.05
        else -> NORMAL_RATE
    }

    /** Move toward the backlog-based target gradually to avoid abrupt audible changes. */
    fun next(currentRate: Double, pendingFrames: Int): Double {
        val current = currentRate.coerceIn(NORMAL_RATE, MAX_RATE)
        val target = targetRate(pendingFrames)
        return when {
            current < target -> minOf(current + RATE_STEP_PER_FRAME, target)
            current > target -> maxOf(current - RATE_STEP_PER_FRAME, target)
            else -> current
        }
    }
}
