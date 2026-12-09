package io.github.sparkcyf.voicesipagent.engine

/** What a model backend can do; the engine adapts its policies to these, never to a model name. */
data class TransportCapabilities(
    /** Sample rate of PCM16LE mono the transport expects in [ModelTransport.sendAudio]. */
    val inputRate: Int,
    /** Sample rate of PCM16LE mono the transport delivers in [TransportEvents.onAudio]. */
    val outputRate: Int,
    /** The backend detects end of caller speech itself. */
    val serverVad: Boolean,
    /** The backend tells us when the caller interrupted it ([TransportEvents.onInterrupted]). */
    val reportsInterruption: Boolean,
    /** The backend accepts an explicit end-of-audio-turn signal ([ModelTransport.endAudioStream]). */
    val explicitTurnEnd: Boolean,
)

/** Callbacks from a transport. May arrive on any thread. */
interface TransportEvents {
    fun onReady()

    /** The session dropped and is being re-established; caller audio must wait until [onReady] again. */
    fun onReconnecting() {}

    /** PCM16LE at [TransportCapabilities.outputRate]. Chunks are not frame aligned and may arrive late. */
    fun onAudio(pcm: ByteArray)
    fun onInterrupted()
    fun onTurnComplete()
    fun onTranscript(fromCaller: Boolean, text: String)

    /** [retryable]: a transport-level drop worth reconnecting; false for auth, quota or server errors. */
    fun onClosed(reason: String, retryable: Boolean)
}

/** The only place that knows which AI model sits at the far end. */
interface ModelTransport {
    val capabilities: TransportCapabilities

    /** Opens the session; [events] receives everything until [close]. */
    fun connect(events: TransportEvents)

    /** Sends PCM16LE at [TransportCapabilities.inputRate]. Returns false if it was not accepted. */
    fun sendAudio(pcm: ByteArray): Boolean
    fun sendText(text: String): Boolean

    /** Estimated milliseconds of caller audio not yet written to the network, or null if unknown. */
    fun pendingSendMs(): Long? = null
    fun endAudioStream(): Boolean
    fun close(reason: String = "stopped")
}
