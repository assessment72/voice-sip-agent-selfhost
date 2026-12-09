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

/**
 * Milestones of one call in ms since the engine started (call start), on the engine clock, plus loss counters. A null milestone means
 * it has not happened (yet). All values are locally observed; none is a one-way network latency.
 */
data class AudioTimeline(
    /** First caller frame handed to the engine. */
    val firstCallerFrameAtMs: Long? = null,
    /** Model transport reported ready (session set up). */
    val uplinkReadyAtMs: Long? = null,
    /** First caller frame the transport accepted. */
    val firstFrameSentAtMs: Long? = null,
    /** First model audio chunk that was kept (not discarded as stale). */
    val firstModelAudioAtMs: Long? = null,
    /** First model frame actually handed to the telephone. */
    val firstFramePlayedAtMs: Long? = null,
    val preReadyBufferedFrames: Long = 0,
    val preReadyFlushedFrames: Long = 0,
    val preReadyDroppedFrames: Long = 0,
    /** Caller frames refused by the transport plus frames dropped from the pre-ready buffer. */
    val uplinkLostFrames: Long = 0,
    /** Model frames dropped by the bounded playout buffer (too late to play). */
    val downlinkDroppedFrames: Long = 0,
    /** Model chunks discarded as belonging to an interrupted response. */
    val lateChunks: Long = 0,
) {
    fun summary(): String =
        "firstCallerFrame=${firstCallerFrameAtMs ?: "na"} uplinkReady=${uplinkReadyAtMs ?: "na"} " +
            "firstSent=${firstFrameSentAtMs ?: "na"} firstModelAudio=${firstModelAudioAtMs ?: "na"} " +
            "firstPlayed=${firstFramePlayedAtMs ?: "na"} preReadyBuffered=$preReadyBufferedFrames " +
            "preReadyFlushed=$preReadyFlushedFrames preReadyDropped=$preReadyDroppedFrames " +
            "uplinkLost=$uplinkLostFrames downlinkDropped=$downlinkDroppedFrames lateChunks=$lateChunks"
}
