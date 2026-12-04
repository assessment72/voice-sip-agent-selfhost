package io.github.sparkcyf.voicesipagent.engine

/** Constant-memory running statistic: no sample history is retained. */
data class LatencyStat(val count: Long = 0, val last: Long = 0, val max: Long = 0, val total: Long = 0) {
    val average: Long get() = if (count == 0L) 0 else total / count
    fun add(value: Long): LatencyStat {
        val v = value.coerceAtLeast(0)
        return LatencyStat(count + 1, v, maxOf(max, v), total + v)
    }
    fun format(): String = if (count == 0L) "na" else "$last/$average/$max(n=$count)"
}

/**
 * Locally observable audio timings. The model gives no per-frame acknowledgement, so none of these
 * is a one-way network latency.
 */
data class AudioLatencySnapshot(
    /** Time spent handing one caller frame to the transport, in microseconds. */
    val uplinkSendUs: LatencyStat = LatencyStat(),
    /** Interval between consecutive caller frames; nominally 20 ms. */
    val uplinkGapMs: LatencyStat = LatencyStat(),
    /** Estimated caller audio still waiting in the transport's send buffer. */
    val uplinkBacklogMs: LatencyStat = LatencyStat(),
    /** Last locally detected caller speech frame to the first audio of the next model turn. */
    val responseMs: LatencyStat = LatencyStat(),
    /** First model chunk of a turn to its first frame handed to the telephone. */
    val firstPlayMs: LatencyStat = LatencyStat(),
    /** Interval between model audio chunks inside one turn. */
    val downlinkGapMs: LatencyStat = LatencyStat(),
    /** Model audio waiting in the playout buffer when a frame is played. */
    val bufferedMs: LatencyStat = LatencyStat(),
    /** First speech frame of a barge-in to the local flush. */
    val bargeInStopMs: LatencyStat = LatencyStat(),
    /** Local flush to the model confirming the interruption. */
    val bargeInConfirmMs: LatencyStat = LatencyStat(),
    /** 20 ms ticks with nothing to play in the middle of a model turn. */
    val underrunTicks: Long = 0,
) {
    /** Each timing is last/average/max. */
    fun summary(): String =
        "uplinkSendUs=${uplinkSendUs.format()} uplinkGapMs=${uplinkGapMs.format()} " +
            "uplinkBacklogMs=${uplinkBacklogMs.format()} responseMs=${responseMs.format()} " +
            "firstPlayMs=${firstPlayMs.format()} downlinkGapMs=${downlinkGapMs.format()} " +
            "bufferedMs=${bufferedMs.format()} bargeInStopMs=${bargeInStopMs.format()} " +
            "bargeInConfirmMs=${bargeInConfirmMs.format()} underrunTicks=$underrunTicks"
}
