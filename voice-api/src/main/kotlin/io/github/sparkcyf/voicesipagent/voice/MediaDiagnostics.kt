package io.github.sparkcyf.voicesipagent.voice

/** Runtime counters proving which PCM frames crossed a media port boundary. */
data class MediaDiagnostics(
    val framesIn: Long = 0,
    val framesOut: Long = 0,
    val framesDropped: Long = 0,
    val queuePeak: Int = 0,
    val peak: Int = 0,
    val rms: Double? = null,
)

/** Optional diagnostics exposed by ports that can observe their real transport boundary. */
interface DiagnosticsMediaPort {
    fun diagnostics(): MediaDiagnostics
}
