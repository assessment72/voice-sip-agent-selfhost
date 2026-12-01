package io.github.sparkcyf.voicesipagent.engine

/** Scriptable stand-in for a model: records what the engine sends and lets tests push events. */
class FakeModelTransport(
    override val capabilities: TransportCapabilities = TransportCapabilities(
        inputRate = 16_000, outputRate = 24_000, serverVad = true,
        reportsInterruption = true, explicitTurnEnd = true,
    ),
) : ModelTransport {
    var events: TransportEvents? = null
        private set
    val sentAudio = mutableListOf<ByteArray>()
    val sentText = mutableListOf<String>()
    var audioStreamEnds = 0
    var closed = false
    var accepting = true

    override fun connect(events: TransportEvents) { this.events = events }
    override fun sendAudio(pcm: ByteArray): Boolean { if (accepting) sentAudio += pcm; return accepting }
    override fun sendText(text: String): Boolean { if (accepting) sentText += text; return accepting }
    override fun endAudioStream(): Boolean { audioStreamEnds++; return true }
    override fun close(reason: String) { closed = true }
}
