package io.github.sparkcyf.voicesipagent.app

/** User-adjustable voice-engine knobs; every value is clamped, so a bad stored value cannot break a call. */
internal data class VoiceTuning(val bargeInFrames: Int = DEFAULT_BARGE_IN_FRAMES, val echoGuardPercent: Int = DEFAULT_ECHO_PERCENT) {
    /** Caller speech needed to cut the reply: this many 20 ms frames. */
    val safeBargeInFrames: Int get() = bargeInFrames.coerceIn(MIN_BARGE_IN_FRAMES, MAX_BARGE_IN_FRAMES)
    /** Caller frames quieter than this share of our own playback are treated as echo. 0 turns the guard off. */
    val echoGuardRatio: Double get() = echoGuardPercent.coerceIn(0, MAX_ECHO_PERCENT) / 100.0

    companion object {
        const val DEFAULT_BARGE_IN_FRAMES = 3
        const val MIN_BARGE_IN_FRAMES = 2
        const val MAX_BARGE_IN_FRAMES = 8
        const val DEFAULT_ECHO_PERCENT = 12
        const val MAX_ECHO_PERCENT = 30
    }
}

/** Process-wide read point, so the call leg picks up new values at the start of each call. */
internal object VoiceTuningSource {
    @Volatile var provider: () -> VoiceTuning = { VoiceTuning() }
    fun current(): VoiceTuning = runCatching { provider() }.getOrDefault(VoiceTuning())
}
