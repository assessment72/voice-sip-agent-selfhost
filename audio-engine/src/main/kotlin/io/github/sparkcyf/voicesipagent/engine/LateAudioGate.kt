package io.github.sparkcyf.voicesipagent.engine

/**
 * Drops model audio that arrives after the caller barged in locally and before the model has
 * acknowledged it. Without this, chunks of the interrupted response that are still in flight from
 * the network are queued again right after the playout buffer was flushed.
 *
 * Arm it on a local barge-in. Disarm it when the server confirms the interruption, when the
 * caller's own turn ends (any audio after that answers the new turn), when a turn completes, or
 * automatically after [timeoutMs] so a missing acknowledgement can never mute the AI for long.
 */
class LateAudioGate(private val timeoutMs: Long = 3_000L) {
    private var armedAt: Long? = null

    @Volatile var discardedChunks = 0L
        private set

    @Synchronized fun arm(nowMs: Long) { armedAt = nowMs }

    @Synchronized fun disarm() { armedAt = null }

    /** True if the chunk arriving at [nowMs] must be discarded (and counts it). */
    @Synchronized fun shouldDiscard(nowMs: Long): Boolean {
        val at = armedAt ?: return false
        if (nowMs - at >= timeoutMs) { armedAt = null; return false }
        discardedChunks++
        return true
    }
}
