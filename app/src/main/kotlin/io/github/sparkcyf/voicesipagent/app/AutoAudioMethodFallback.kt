package io.github.sparkcyf.voicesipagent.app

import io.github.sparkcyf.voicesipagent.privileged.AudioMethod

/**
 * Self-healing choice for the "Automatic" cellular-audio mode.
 *
 * Automatic normally lets the privileged tap pick a backend. If a call proves the capture was digitally dead
 * (see [AudioLevelMeter.isCaptureDead]), the next automatic call tries the other explicit backend instead of
 * repeating the same failure. An explicit user choice is never overridden, and the earpiece/mic mute switches
 * are separate settings that this class never reads.
 */
internal class AutoAudioMethodFallback(
    private val officialSupported: () -> Boolean,
    initial: Int? = null,
    /** Called whenever the remembered choice changes, so it survives an app restart. */
    private val onChange: (Int?) -> Unit = {},
) {
    @Volatile private var override: Int? = initial?.takeIf { it == AudioMethod.OFFICIAL || it == AudioMethod.LEGACY }

    /** The method to open for [selected]; only [AudioMethod.AUTO] can be redirected. */
    fun effective(selected: Int): Int = if (selected == AudioMethod.AUTO) override ?: AudioMethod.AUTO else selected

    /** Called when a call ended with a dead capture while automatic mode was in charge. */
    fun onCaptureDead(selected: Int) {
        if (selected != AudioMethod.AUTO) return
        override = when (override) {
            null -> if (officialSupported()) AudioMethod.LEGACY else null
            AudioMethod.LEGACY -> if (officialSupported()) AudioMethod.OFFICIAL else null
            else -> AudioMethod.LEGACY
        }
        onChange(override)
    }

    fun reset() { override = null; onChange(null) }
    val current: Int? get() = override
}

/** Process-wide hook so the AI leg can report a dead capture without knowing about the audio opener. */
internal object AudioCaptureHealth {
    @Volatile var listener: (() -> Unit)? = null
    fun reportDead() { listener?.invoke() }
}
