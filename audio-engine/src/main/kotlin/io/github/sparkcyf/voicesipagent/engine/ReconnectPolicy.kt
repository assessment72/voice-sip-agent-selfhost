package io.github.sparkcyf.voicesipagent.engine

/**
 * Model-agnostic reconnect decision: retry only transport-level drops, a bounded number of times,
 * with a linear backoff (1 s, then 2 s by default).
 */
class ReconnectPolicy(private val maxAttempts: Int = 2, private val baseBackoffMs: Long = 1_000L) {
    init { require(maxAttempts >= 0 && baseBackoffMs >= 0) }

    /** Delay before the next attempt, or null when the call should give up. */
    fun nextDelayMs(retryable: Boolean, attemptsSoFar: Int): Long? {
        if (!retryable || attemptsSoFar >= maxAttempts) return null
        return baseBackoffMs * (attemptsSoFar + 1)
    }
}
