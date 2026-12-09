package io.github.sparkcyf.voicesipagent.engine

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Destination for one fixed-size 20 ms telephony frame. */
fun interface AudioFrameSink {
    fun writeFrame(frame: ShortArray)
}

data class RealtimeAudioConfig(
    val frameSamples: Int = 160,
    val maxPlayoutFrames: Int = 100,
    val speechFramesToInterrupt: Int = 2,
    val playbackRate: Double = 1.0,
    val adaptivePlaybackRate: Boolean = false,
    val lateAudioTimeoutMs: Long = 3_000L,
    /** Caller silence after a local barge-in that releases the late-audio gate if the model never confirmed it. */
    val bargeInReleaseSilenceFrames: Int = 50,
    /** How long after the last chunk an unfinished model turn still counts as speaking. */
    val modelActiveWindowMs: Long = 400L,
    /** Frames collected before a turn starts, or restarts after running dry; 0 plays at once. */
    val prebufferFrames: Int = 0,
    /** Longest a waiting frame is held back while the prebuffer fills. */
    val maxPrebufferWaitMs: Long = 400L,
    /**
     * Keep caller audio in a bounded buffer until [TransportEvents.onReady] (and again after
     * [TransportEvents.onReconnecting]) instead of sending it to a transport that cannot take it.
     */
    val holdUplinkUntilReady: Boolean = false,
    /** Largest number of caller frames held while the transport is not ready (250 = 5 s). */
    val preReadyMaxFrames: Int = 250,
    /** Frames of lead-in kept before the first speech frame so the first syllable is not clipped. */
    val preRollFrames: Int = 10,
    /** Buffered frames sent per live frame while catching up after the transport became ready. */
    val catchUpFramesPerTick: Int = 4,
    /** Catch-up pauses while the transport already holds more than this much unsent audio. */
    val catchUpBacklogLimitMs: Long = 120L,
    /**
     * Ignore caller "speech" quieter than this fraction of what we are currently playing: it is
     * the assistant's own voice coming back on the line. 0 disables the guard.
     */
    val echoGuardRatio: Double = 0.0,
    /**
     * For this long after the first audio the caller hears, an interruption needs [openingProtectExtraFrames]
     * more speech frames. A quick "hello?" while the greeting starts must not cut the introduction. 0 = off.
     */
    val openingProtectMs: Long = 0,
    val openingProtectExtraFrames: Int = 0,
) {
    init {
        require(frameSamples > 0)
        require(maxPlayoutFrames > 0)
        require(speechFramesToInterrupt > 0)
        require(playbackRate > 0.0)
        require(lateAudioTimeoutMs >= 0)
        require(bargeInReleaseSilenceFrames > 0)
        require(modelActiveWindowMs >= 0)
        require(prebufferFrames in 0..maxPlayoutFrames)
        require(maxPrebufferWaitMs >= 0)
        require(preReadyMaxFrames > 0)
        require(preRollFrames in 0..preReadyMaxFrames)
        require(catchUpFramesPerTick > 0)
        require(catchUpBacklogLimitMs >= 0)
        require(echoGuardRatio >= 0.0)
        require(openingProtectMs >= 0 && openingProtectExtraFrames >= 0)
    }
}

data class RealtimeAudioStats(
    val inputFrames: Long,
    val inputSendFailures: Long,
    val outputChunks: Long,
    val outputBytes: Long,
    val outputFramesQueued: Long,
    val outputFramesPlayed: Long,
    val droppedFrames: Long,
    val staleChunks: Long,
    val localInterruptions: Long,
    val reconnectAttempts: Int,
    val playoutPeak: Int,
)

data class AudioFrameResult(
    val callerSpeech: Boolean,
    val interrupted: Boolean,
    val outputWasSilence: Boolean,
)

/**
 * Model-agnostic real-time audio coordinator.
 *
 * The engine owns the only real-time frame loop: caller PCM is sent to [ModelTransport], model
 * PCM is converted into narrowband frames, and one bounded frame is returned to the telephone on
 * every [processFrame] call. No Android, SIP, Telegram, database, or model SDK types are used.
 *
 * A host adapter only needs to call [processFrame] from its 20 ms media clock and implement
 * [ModelTransport] for the selected AI backend. This keeps transport policy and audio policy
 * stable when Gemini is replaced by another model.
 */
class RealtimeAudioEngine(
    private val transport: ModelTransport,
    private val clock: EngineClock = EngineClock.SYSTEM,
    private val config: RealtimeAudioConfig = RealtimeAudioConfig(),
    private val reconnectPolicy: ReconnectPolicy = ReconnectPolicy(),
) : TransportEvents {
    private val detector = SpeechDetector()
    private val playout = PlayoutBuffer(config.frameSamples, config.maxPlayoutFrames)
    private val lateAudio = LateAudioGate(config.lateAudioTimeoutMs)
    private val output24k = Pcm24kTo8kConverter(config.frameSamples)
    private val output16k = Pcm16kTo8kConverter(config.frameSamples)
    private val output8k = PcmFrameAssembler(config.frameSamples)
    private val uplinkLock = Any()
    private val preReady = PreReadyAudioBuffer(config.preReadyMaxFrames, config.preRollFrames)
    private var uplinkReady = !config.holdUplinkUntilReady
    private var preReadyBuffered = 0L
    private var preReadyFlushed = 0L
    private var firstCallerFrameAt: Long? = null
    private var uplinkReadyAt: Long? = null
    private var firstSentAt: Long? = null
    private var firstModelAudioAt: Long? = null
    private var firstPlayedAt: Long? = null
    private val createdAt = clock.nowMs()
    private var openingProtectUntil = 0L
    private var recentOutputRms = 0.0
    private var speechRun = 0
    private var started = false
    private var reconnectAttempts = 0
    private var inputFrames = 0L
    private var inputSendFailures = 0L
    private var outputChunks = 0L
    private var outputBytes = 0L
    private var outputFramesQueued = 0L
    private var outputFramesPlayed = 0L
    @Volatile private var effectivePlaybackRate = config.playbackRate
    private var localInterruptions = 0L
    private var flushedFramesTotal = 0L
    private var latency = AudioLatencySnapshot()
    private var turnOpen = false
    private var playedInTurn = false
    private var gateArmed = false
    private var quietRun = 0
    private var lastInputAt: Long? = null
    private var lastSpeechAt: Long? = null
    private var speechRunStartedAt = 0L
    private var lastChunkAt = 0L
    private var turnFirstAudioAt: Long? = null
    private var localFlushAt: Long? = null
    private var buffering = false
    private var bufferingSince: Long? = null
    private val reconnectExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor {
        Thread(it, "voicx-audio-reconnect").apply { isDaemon = true }
    }

    @Synchronized
    fun start() {
        if (started) return
        started = true
        transport.connect(this)
    }

    @Synchronized
    fun sendText(text: String): Boolean = transport.sendText(text)

    /**
     * One lock-step tick: [processInput] followed by [pullOutput]. Hosts with independent capture
     * and playback paths call those two directly.
     */
    fun processFrame(input: ShortArray, sink: AudioFrameSink): AudioFrameResult {
        val result = processInput(input)
        val output = pullOutput()
        sink.writeFrame(output ?: ShortArray(config.frameSamples))
        return result.copy(outputWasSilence = output == null)
    }

    /**
     * Uplink half: detects barge-in, then hands the frame to the transport without queueing it here.
     * The transport call runs outside the engine lock so it never stalls model audio or playback.
     */
    fun processInput(input: ShortArray): AudioFrameResult {
        require(input.size == config.frameSamples) {
            "Expected ${config.frameSamples} samples, got ${input.size}"
        }
        var callerSpeech = false
        var interrupted = false
        synchronized(this) {
            val now = clock.nowMs()
            lastInputAt?.let { latency = latency.copy(uplinkGapMs = latency.uplinkGapMs.add(now - it)) }
            lastInputAt = now
            if (firstCallerFrameAt == null) firstCallerFrameAt = now
            callerSpeech = detector.isSpeech(input)
            // Far-end echo of our own playback is much quieter than a person who really interrupts.
            if (callerSpeech && config.echoGuardRatio > 0.0 &&
                detector.lastRms < config.echoGuardRatio * recentOutputRms
            ) callerSpeech = false
            if (callerSpeech) {
                if (speechRun == 0) speechRunStartedAt = now
                speechRun++
                quietRun = 0
                lastSpeechAt = now
            } else {
                speechRun = 0
                // A cough or line noise the model never treated as speech must not mute its reply.
                if (gateArmed && ++quietRun >= config.bargeInReleaseSilenceFrames) releaseGate()
            }
            // The model may still be speaking while the buffer is momentarily empty between chunks.
            val modelStreaming = turnOpen && now - lastChunkAt <= config.modelActiveWindowMs
            val needed = config.speechFramesToInterrupt +
                if (now < openingProtectUntil) config.openingProtectExtraFrames else 0
            interrupted = callerSpeech && speechRun >= needed && !gateArmed &&
                (!playout.isEmpty() || modelStreaming)
            if (interrupted) {
                // Only an unfinished turn can still have audio in flight.
                if (turnOpen) {
                    lateAudio.arm(now)
                    gateArmed = true
                    quietRun = 0
                    localFlushAt = now
                }
                flushOutput()
                localInterruptions++
                latency = latency.copy(bargeInStopMs = latency.bargeInStopMs.add(now - speechRunStartedAt))
            }
        }

        sendUplink(input, callerSpeech)
        return AudioFrameResult(callerSpeech, interrupted, true)
    }

    /**
     * Sends [input] now, or keeps it in order behind older frames while the transport is not ready or
     * still catching up. Runs outside the engine lock; [uplinkLock] only serialises uplink order.
     */
    private fun sendUplink(input: ShortArray, speech: Boolean) {
        synchronized(uplinkLock) {
            if (uplinkReady && preReady.isEmpty()) {
                transmit(input)
                return
            }
            preReady.offer(input, speech)
            synchronized(this) { preReadyBuffered++ }
            if (uplinkReady) drainCatchUp()
        }
    }

    /** One transport call plus its bookkeeping. Caller holds [uplinkLock]. */
    private fun transmit(frame: ShortArray): Boolean {
        val sendStarted = System.nanoTime()
        val accepted = transport.sendAudio(encodeInput(frame))
        val sendUs = (System.nanoTime() - sendStarted) / 1_000L
        val backlogMs = transport.pendingSendMs()
        synchronized(this) {
            if (accepted) {
                inputFrames++
                if (firstSentAt == null) firstSentAt = clock.nowMs()
            } else inputSendFailures++
            latency = latency.copy(
                uplinkSendUs = latency.uplinkSendUs.add(sendUs),
                uplinkBacklogMs = backlogMs?.let { latency.uplinkBacklogMs.add(it) } ?: latency.uplinkBacklogMs,
            )
        }
        return accepted
    }

    /** Sends a few buffered frames, oldest first, without flooding the transport. Caller holds [uplinkLock]. */
    private fun drainCatchUp() {
        var sent = 0
        while (sent < config.catchUpFramesPerTick) {
            val backlog = transport.pendingSendMs()
            if (backlog != null && backlog > config.catchUpBacklogLimitMs) break
            val head = preReady.peek() ?: break
            if (!transmit(head)) break
            preReady.removeHead()
            synchronized(this) { preReadyFlushed++ }
            sent++
        }
    }

    /** Downlink half: the next 20 ms of model audio, or null when there is nothing to play. */
    @Synchronized
    fun pullOutput(): ShortArray? {
        effectivePlaybackRate = if (config.adaptivePlaybackRate) {
            AdaptivePlaybackRatePolicy.next(effectivePlaybackRate, playout.pendingFrames())
        } else config.playbackRate
        val pending = playout.pendingFrames()
        val output = if (holdForPrebuffer(pending)) null else playout.read(effectivePlaybackRate)
        recentOutputRms = if (output == null) recentOutputRms * ECHO_REF_DECAY else maxOf(frameRms(output), recentOutputRms * ECHO_REF_DECAY)
        if (output == null) {
            if (turnOpen && playedInTurn) buffering = config.prebufferFrames > 0
            if (turnOpen && playedInTurn && !gateArmed) {
                latency = latency.copy(underrunTicks = latency.underrunTicks + 1)
            }
            return null
        }
        outputFramesPlayed++
        playedInTurn = true
        if (firstPlayedAt == null) {
            firstPlayedAt = clock.nowMs()
            openingProtectUntil = firstPlayedAt!! + config.openingProtectMs
        }
        latency = latency.copy(bufferedMs = latency.bufferedMs.add(pending * FRAME_MS))
        turnFirstAudioAt?.let {
            latency = latency.copy(firstPlayMs = latency.firstPlayMs.add(clock.nowMs() - it))
            turnFirstAudioAt = null
        }
        return output
    }

    /** On a slow network a few longer pauses are far easier to follow than constant stutter. */
    private fun holdForPrebuffer(pending: Int): Boolean {
        if (!buffering) return false
        val since = bufferingSince
        val waitedOut = since != null && clock.nowMs() - since >= config.maxPrebufferWaitMs
        if (!turnOpen || pending >= config.prebufferFrames || waitedOut) {
            buffering = false
            bufferingSince = null
            return false
        }
        if (since == null && pending > 0) bufferingSince = clock.nowMs()
        return true
    }

    @Synchronized
    fun latency(): AudioLatencySnapshot = latency

    @Synchronized
    fun resetOutput() {
        flushOutput()
        releaseGate()
        turnOpen = false
        localFlushAt = null
        speechRun = 0
    }

    /** Silences the model now: queued frames and partial converter state are all discarded. */
    private fun flushOutput() {
        flushedFramesTotal += playout.interrupt()
        output24k.reset()
        output16k.reset()
        output8k.reset()
        playedInTurn = false
        turnFirstAudioAt = null
        buffering = false
        bufferingSince = null
    }

    private fun releaseGate() {
        lateAudio.disarm()
        gateArmed = false
        quietRun = 0
    }

    @Synchronized
    fun stats(): RealtimeAudioStats = RealtimeAudioStats(
        inputFrames = inputFrames,
        inputSendFailures = inputSendFailures,
        outputChunks = outputChunks,
        outputBytes = outputBytes,
        outputFramesQueued = outputFramesQueued,
        outputFramesPlayed = outputFramesPlayed,
        droppedFrames = playout.droppedFrames,
        staleChunks = playout.staleFrames + lateAudio.discardedChunks,
        localInterruptions = localInterruptions,
        reconnectAttempts = reconnectAttempts,
        playoutPeak = playout.queuePeak,
    )

    /** Current model-audio playback rate, shared with host adapters using the fallback output path. */
    fun currentPlaybackRate(): Double = effectivePlaybackRate

    /** Number of source frames still held by the bounded local playout buffer. */
    @Synchronized
    fun pendingPlayoutFrames(): Int = playout.pendingFrames()

    /** Frames discarded by barge-in or model interruption so far (the pending count is 0 after a local flush). */
    @Synchronized
    fun flushedPlayoutFrames(): Long = flushedFramesTotal

    /** Call milestones (ms since the engine was created, i.e. call start) and loss counters; see [AudioTimeline]. */
    @Synchronized
    fun timeline(): AudioTimeline = AudioTimeline(
        firstCallerFrameAtMs = firstCallerFrameAt?.minus(createdAt),
        uplinkReadyAtMs = uplinkReadyAt?.minus(createdAt),
        firstFrameSentAtMs = firstSentAt?.minus(createdAt),
        firstModelAudioAtMs = firstModelAudioAt?.minus(createdAt),
        firstFramePlayedAtMs = firstPlayedAt?.minus(createdAt),
        preReadyBufferedFrames = preReadyBuffered,
        preReadyFlushedFrames = preReadyFlushed,
        preReadyDroppedFrames = preReady.droppedFrames,
        uplinkLostFrames = inputSendFailures + preReady.droppedFrames,
        downlinkDroppedFrames = playout.droppedFrames,
        lateChunks = playout.staleFrames + lateAudio.discardedChunks,
    )

    fun stop(reason: String = "stopped") {
        // Lock order is always uplinkLock before the engine lock (see sendUplink), never the reverse.
        synchronized(uplinkLock) { preReady.clear() }
        stopLocked(reason)
    }

    @Synchronized
    private fun stopLocked(reason: String) {
        if (!started) return
        started = false
        resetOutput()
        transport.close(reason)
        reconnectExecutor.shutdownNow()
    }

    override fun onReady() {
        synchronized(this) {
            reconnectAttempts = 0
            if (uplinkReadyAt == null) uplinkReadyAt = clock.nowMs()
        }
        synchronized(uplinkLock) {
            uplinkReady = true
            drainCatchUp()
        }
    }

    override fun onReconnecting() {
        synchronized(uplinkLock) { if (config.holdUplinkUntilReady) uplinkReady = false }
    }

    override fun onAudio(pcm: ByteArray) {
        synchronized(this) {
            outputChunks++
            outputBytes += pcm.size
            val now = clock.nowMs()
            if (lateAudio.shouldDiscard(now)) return
            gateArmed = false
            if (firstModelAudioAt == null) firstModelAudioAt = now
            if (!turnOpen) {
                turnOpen = true
                playedInTurn = false
                turnFirstAudioAt = now
                buffering = config.prebufferFrames > 0
                bufferingSince = null
                lastSpeechAt?.let { latency = latency.copy(responseMs = latency.responseMs.add(now - it)) }
                lastSpeechAt = null
            } else {
                latency = latency.copy(downlinkGapMs = latency.downlinkGapMs.add(now - lastChunkAt))
            }
            lastChunkAt = now
            val frames = when (transport.capabilities.outputRate) {
                8_000 -> output8k.append(pcm)
                16_000 -> output16k.append(pcm)
                24_000 -> output24k.append(pcm)
                else -> error("Unsupported model output rate: ${transport.capabilities.outputRate}")
            }
            frames.forEach { frame ->
                outputFramesQueued++
                playout.offerDropOldest(frame)
            }
        }
    }

    override fun onInterrupted() {
        synchronized(this) {
            localFlushAt?.let { latency = latency.copy(bargeInConfirmMs = latency.bargeInConfirmMs.add(clock.nowMs() - it)) }
            resetOutput()
        }
    }

    override fun onTurnComplete() {
        synchronized(this) {
            val tail = when (transport.capabilities.outputRate) {
                8_000 -> output8k.flushPadded()
                16_000 -> output16k.flushPadded()
                24_000 -> output24k.flushPadded()
                else -> emptyList()
            }
            tail.forEach { playout.offerDropOldest(it) }
            playout.finish()
            output24k.reset()
            output16k.reset()
            output8k.reset()
            releaseGate()
            turnOpen = false
            localFlushAt = null
            speechRun = 0
        }
    }

    override fun onTranscript(fromCaller: Boolean, text: String) = Unit

    override fun onClosed(reason: String, retryable: Boolean) {
        synchronized(this) {
            if (!started || !retryable) return
            val delay = reconnectPolicy.nextDelayMs(true, reconnectAttempts) ?: return
            reconnectAttempts++
            reconnectExecutor.schedule({
                synchronized(this) {
                    if (started) transport.connect(this@RealtimeAudioEngine)
                }
            }, delay, TimeUnit.MILLISECONDS)
        }
    }

    private companion object {
        const val FRAME_MS = 20L
        /** Per-tick decay of the "recently played" level: about half after 25 ticks (0.5 s). */
        const val ECHO_REF_DECAY = 0.97
    }

    private fun frameRms(frame: ShortArray): Double {
        var sum = 0.0
        for (v in frame) sum += v.toDouble() * v
        return Math.sqrt(sum / frame.size)
    }

    private fun encodeInput(frame: ShortArray): ByteArray = when (transport.capabilities.inputRate) {
        8_000 -> encodePcm16Le(frame)
        16_000 -> Pcm8To16kUpsampler.toPcm16Le(frame)
        else -> error("Unsupported model input rate: ${transport.capabilities.inputRate}")
    }

    private fun encodePcm16Le(frame: ShortArray): ByteArray {
        val out = ByteArray(frame.size * 2)
        frame.forEachIndexed { index, sample ->
            out[index * 2] = sample.toByte()
            out[index * 2 + 1] = (sample.toInt() shr 8).toByte()
        }
        return out
    }
}

/** Collects arbitrary PCM16LE chunks into fixed-size telephony frames. */
private class PcmFrameAssembler(private val frameSamples: Int) {
    private var oddByte: Int? = null
    private var remainder = ShortArray(0)

    @Synchronized
    fun append(bytes: ByteArray): List<ShortArray> {
        if (bytes.isEmpty()) return emptyList()
        val samples = ShortArray((bytes.size + if (oddByte == null) 0 else 1) / 2)
        var out = 0
        var index = 0
        oddByte?.let { lo ->
            samples[out++] = ((bytes[0].toInt() shl 8) or lo).toShort()
            oddByte = null
            index = 1
        }
        while (index + 1 < bytes.size) {
            samples[out++] = ((bytes[index + 1].toInt() shl 8) or (bytes[index].toInt() and 0xff)).toShort()
            index += 2
        }
        if (index < bytes.size) oddByte = bytes[index].toInt() and 0xff
        if (out == 0) return emptyList()
        val all = if (remainder.isEmpty()) samples.copyOf(out) else remainder + samples.copyOf(out)
        val count = all.size / frameSamples
        val frames = List(count) { frame -> all.copyOfRange(frame * frameSamples, (frame + 1) * frameSamples) }
        remainder = all.copyOfRange(count * frameSamples, all.size)
        return frames
    }

    @Synchronized
    fun flushPadded(): List<ShortArray> {
        if (remainder.isEmpty()) return emptyList()
        val frame = ShortArray(frameSamples)
        remainder.copyInto(frame)
        remainder = ShortArray(0)
        oddByte = null
        return listOf(frame)
    }

    @Synchronized
    fun reset() {
        oddByte = null
        remainder = ShortArray(0)
    }
}
