package io.github.sparkcyf.voicesipagent.app

import io.github.sparkcyf.voicesipagent.privileged.AudioMethod

/**
 * Learns a temporary alternative for AUTO mode after sustained digital silence is detected.
 * Explicit user-selected methods are never overridden; the learned choice applies to later calls only.
 */
internal class AutoAudioMethodFallback(
    private val enabled: () -> Boolean,
    private val officialSupported: () -> Boolean,
    private val onMethodChanged: (Int?) -> Unit = {},
) {
    @Volatile private var override: Int? = null

    /** Return the learned backend only while AUTO and the adaptive option are both enabled. */
    @Synchronized
    fun effective(selected: Int): Int =
        if (selected == AudioMethod.AUTO && enabled()) override ?: AudioMethod.AUTO else selected

    /** Called only after enough PCM frames were observed and every sample was digital zero. */
    @Synchronized
    fun onCaptureDead(selected: Int) {
        if (selected != AudioMethod.AUTO || !enabled()) return
        val next = when (override) {
            null -> if (officialSupported()) AudioMethod.LEGACY else null
            AudioMethod.LEGACY -> if (officialSupported()) AudioMethod.OFFICIAL else null
            else -> AudioMethod.LEGACY
        }
        if (override != next) {
            override = next
            onMethodChanged(next)
        }
    }

    @Synchronized
    fun reset() {
        if (override != null) {
            override = null
            onMethodChanged(null)
        }
    }

    val current: Int? get() = override
}

/** Process-wide hook so the AI endpoint can report dead capture without depending on the audio opener. */
internal object AudioCaptureHealth {
    @Volatile var listener: (() -> Unit)? = null
    fun reportDead() { listener?.invoke() }
}
