package io.github.sparkcyf.voicesipagent.gateway

import io.github.sparkcyf.voicesipagent.voice.AbstractCallLeg
import io.github.sparkcyf.voicesipagent.voice.CallEndpoint
import io.github.sparkcyf.voicesipagent.voice.CallLeg
import io.github.sparkcyf.voicesipagent.voice.EndpointStatus
import io.github.sparkcyf.voicesipagent.voice.EndpointStatusListener
import io.github.sparkcyf.voicesipagent.voice.FrameClockListener
import io.github.sparkcyf.voicesipagent.voice.HangupCause
import io.github.sparkcyf.voicesipagent.voice.IncomingCallHandler
import io.github.sparkcyf.voicesipagent.voice.LegDirection
import io.github.sparkcyf.voicesipagent.voice.LegState
import io.github.sparkcyf.voicesipagent.voice.MediaPort
import io.github.sparkcyf.voicesipagent.voice.Party
import io.github.sparkcyf.voicesipagent.voice.PcmFormat
import io.github.sparkcyf.voicesipagent.voice.VoiceFormat
import java.util.Timer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.schedule
import kotlin.math.PI
import kotlin.math.sin

/** What one answered voicemail call left behind. [message] is empty if the caller hung up early. */
class VoicemailMessage(val number: String?, val startedAtMs: Long, val message: ShortArray, val sampleRate: Int)

/**
 * Answers a call after [answerDelayMs], plays [greeting] and a beep, then records the caller for at
 * most [maxRecordMs] and hangs up. An optional menu digit can request a handoff while the call is
 * bridged; non-matching digits leave the call in the normal voicemail flow.
 */
class VoicemailEndpoint(
    private val greeting: () -> ShortArray,
    private val onMessage: (VoicemailMessage) -> Unit,
    private val answerDelayMs: Long = 1_000,
    private val maxRecordMs: Int = 120_000,
    private val format: PcmFormat = PcmFormat.NARROWBAND,
    /** Null disables the IVR menu for this call. */
    private val menuDigit: () -> Char? = { null },
    /** Returns true when the gateway accepted the SIP handoff request. */
    private val onMenuSelection: (Char) -> Boolean = { false },
) : CallEndpoint, AutoCloseable {
    override val name = "voicemail"
    @Volatile private var closed = false
    override val status get() = EndpointStatus(!closed, if (closed) "stopped" else "voicemail")
    private val timer = Timer("voicemail-endpoint", true)
    private val ids = AtomicInteger(1)

    override fun setIncomingCallHandler(handler: IncomingCallHandler?) {}
    override fun addStatusListener(listener: EndpointStatusListener) {}
    override fun removeStatusListener(listener: EndpointStatusListener) {}

    @Synchronized
    override fun dial(target: String, caller: Party): CallLeg {
        val leg = Leg("vm${ids.getAndIncrement()}", target, caller)
        if (closed) {
            leg.hangup(HangupCause.UNAVAILABLE)
            return leg
        }
        leg.proceed()
        timer.schedule(answerDelayMs) {
            synchronized(this@VoicemailEndpoint) { if (!closed) leg.connect() }
        }
        return leg
    }

    @Synchronized
    override fun close() {
        closed = true
        timer.cancel()
    }

    private fun prompt(): ShortArray {
        val rate = format.sampleRate
        val lead = ShortArray(rate / 2)
        val spoken = runCatching { greeting() }.getOrDefault(ShortArray(0))
        val gap = ShortArray(rate / 4)
        val beep = ShortArray(rate * 2 / 5) { (sin(2 * PI * 1000 * it / rate) * 8000).toInt().toShort() }
        return lead + spoken + gap + beep
    }

    private inner class Leg(id: String, target: String, private val caller: Party) :
        AbstractCallLeg(id, "voicemail", LegDirection.OUTBOUND, Party(target), target) {
        private var port: Port? = null
        private var connectedAt = 0L

        fun proceed() = transition(LegState.RINGING)

        fun connect() {
            if (state != LegState.RINGING) return
            val p = Port(prompt(), menuDigit(), onMenuSelection) { hangup(HangupCause.NORMAL) }
            synchronized(this) {
                port = p
                connectedAt = System.currentTimeMillis()
            }
            if (transition(LegState.CONNECTED)) publishMedia(p)
        }

        override fun ring() {}
        override fun answer() {}
        override fun sendDtmf(digit: Char, durationMs: Int) {
            synchronized(this) { port }?.select(digit)
        }

        override fun hangup(cause: HangupCause) {
            if (!transition(LegState.ENDED, cause)) return
            val (p, at) = synchronized(this) { port to connectedAt }
            // CallBridge cancels the old voicemail leg only after the SIP employee answers. Do not
            // save any audio captured during that successful handoff; failed attempts keep recording.
            if (p != null && p.started && !(cause == HangupCause.CANCELLED && p.handoffRequested)) {
                onMessage(VoicemailMessage(caller.number, at, p.recording(), format.sampleRate))
            }
        }

        private inner class Port(
            private val prompt: ShortArray,
            private val selectedDigit: Char?,
            private val onMenuSelection: (Char) -> Boolean,
            private val onFull: () -> Unit,
        ) : MediaPort {
            override val format: PcmFormat get() = this@VoicemailEndpoint.format
            override val isClockSource = false
            private val frames = ArrayList<ShortArray>()
            private var played = 0
            private var full = false
            private val maxFrames = maxRecordMs / VoiceFormat.FRAME_MS
            private val toneDetector = selectedDigit?.let { DtmfToneDetector(format.sampleRate) }

            /** True once audio actually flowed, i.e. the caller could hear the greeting. */
            @Volatile var started = false
                private set
            @Volatile var handoffRequested = false
                private set

            @Synchronized fun select(digit: Char) {
                if (selectedDigit != digit || handoffRequested) return
                handoffRequested = runCatching { onMenuSelection(digit) }.getOrDefault(false)
            }

            override fun setClockListener(listener: FrameClockListener?) {}

            @Synchronized override fun readFrame(): ShortArray {
                started = true
                val out = format.silence()
                val n = minOf(out.size, prompt.size - played)
                if (n > 0) {
                    prompt.copyInto(out, 0, played, played + n)
                    played += n
                }
                return out
            }

            override fun writeFrame(frame: ShortArray) {
                toneDetector?.accept(frame)?.let(::select)
                val reachedLimit = synchronized(this) {
                    // Nothing is recorded until the beep has finished.
                    if (played < prompt.size || full) return
                    frames.add(frame.copyOf())
                    full = frames.size >= maxFrames
                    full
                }
                if (reachedLimit) onFull()
            }

            @Synchronized fun recording(): ShortArray {
                val out = ShortArray(frames.sumOf { it.size })
                var at = 0
                frames.forEach { it.copyInto(out, at); at += it.size }
                return out
            }
        }
    }
}
