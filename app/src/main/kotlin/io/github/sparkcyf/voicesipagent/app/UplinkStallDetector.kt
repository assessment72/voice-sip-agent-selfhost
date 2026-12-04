package io.github.sparkcyf.voicesipagent.app

/**
 * Detects a send path that has stopped draining: every caller frame has been refused for backlog
 * for [stallMs]. A link that is merely slow accepts a frame now and then, which restarts the timer.
 */
internal class UplinkStallDetector(private val stallMs: Long = 5_000L) {
    private var refusedSince: Long? = null

    fun accepted() { refusedSince = null }

    /** Records a frame refused at [nowMs]; true once, when the stall limit is reached. */
    fun refused(nowMs: Long): Boolean {
        val since = refusedSince ?: nowMs.also { refusedSince = it }
        if (nowMs - since < stallMs) return false
        refusedSince = Long.MAX_VALUE
        return true
    }
}
