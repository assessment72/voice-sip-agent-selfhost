package io.github.sparkcyf.voicesipagent.gateway

import io.github.sparkcyf.voicesipagent.voice.MediaPort

/**
 * A local two-party audio room. The caller and Gemini remain separate PCM participants;
 * [MediaBridge] supplies the real-time clock and cross-connects both directions.
 *
 * This is intentionally local and frame-based: it avoids introducing a media server or WebRTC
 * dependency while giving the call layer an explicit room lifecycle for future policies such as
 * barge-in, echo protection, and participant diagnostics.
 */
class AudioRoom(
    private val caller: MediaPort,
    private val gemini: MediaPort,
) {
    private val bridge = MediaBridge(caller, gemini)

    val frames: Long get() = bridge.frames
    val pumpFailures: Long get() = bridge.pumpFailures
    val lastPumpFailure: String get() = bridge.lastPumpFailure

    fun diagnostics(): String = "caller<->gemini ${bridge.diagnostics()}"

    fun start() = bridge.start()

    fun stop() = bridge.stop()
}
