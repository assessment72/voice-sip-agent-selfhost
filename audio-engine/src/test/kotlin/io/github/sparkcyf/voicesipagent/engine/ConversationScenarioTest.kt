package io.github.sparkcyf.voicesipagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The eight call scenarios from the acceptance list, driven on the simulated 20 ms clock against a
 * scripted model. They prove the engine's own behaviour (ordering, buffering, flushing, bounds);
 * they do not prove what a real Gemini session or a real phone does with the audio.
 */
class ConversationScenarioTest {
    private val clock = ManualClock()
    private val transport = FakeModelTransport()
    private val events get() = transport.events!!

    private fun engine(cfg: RealtimeAudioConfig = RealtimeAudioConfig(holdUplinkUntilReady = true, speechFramesToInterrupt = 3)) =
        RealtimeAudioEngine(transport, clock, cfg).also { it.start() }

    /** Amplitude encodes the tick so the order of frames at the transport can be checked. */
    private fun coded(tick: Int) = Sim.tone(1000 + tick * 10, tick * Sim.FRAME)

    private fun peak16(bytes: ByteArray): Int {
        var p = 0
        var i = 0
        while (i + 1 < bytes.size) {
            p = maxOf(p, Math.abs(((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 0xff)).toShort().toInt()))
            i += 2
        }
        return p
    }

    private fun tick(e: RealtimeAudioEngine, caller: ShortArray): ShortArray? {
        val r = e.processInput(caller)
        val out = e.pullOutput()
        clock.advance(Sim.FRAME_MS)
        return out.also { lastResult = r }
    }
    private var lastResult: AudioFrameResult? = null

    // 1. Silent caller: the greeting starts by itself.
    @Test fun `silent caller still gets the greeting automatically`() {
        val e = engine()
        events.onReady()
        events.onAudio(Sim.pcm24k(1000))        // the model greets on its own
        events.onTurnComplete()                 // flushes the converter's tail like a real turn end
        var played = 0
        repeat(80) { if (tick(e, Sim.silence()) != null) played++ }
        assertEquals(50, played)
        assertNotNull(e.timeline().firstFramePlayedAtMs)
        assertEquals(0L, e.stats().localInterruptions)
    }

    // 2. "Hello" before the greeting: the first words are kept and sent in order, exactly once.
    @Test fun `words said before the model is ready are delivered in order without duplicates`() {
        val e = engine()
        repeat(15) { tick(e, Sim.silence()) }
        for (t in 15 until 35) tick(e, coded(t))     // 20 speech frames before setupComplete
        assertEquals(0, transport.sentAudio.size)    // nothing leaked to a transport that cannot take it
        events.onReady()
        for (t in 35 until 80) tick(e, Sim.silence())
        val peaks = transport.sentAudio.map(::peak16)
        val speechPeaks = peaks.filter { it > 900 }
        assertEquals(20, speechPeaks.size)
        assertEquals(speechPeaks.sorted(), speechPeaks)      // in order
        assertEquals(speechPeaks.toSet().size, speechPeaks.size) // never sent twice
        assertEquals(10 + 20 + 45, transport.sentAudio.size) // pre-roll + speech + live
        assertEquals(0L, e.timeline().preReadyDroppedFrames)
        // Frames that arrive while the backlog is still draining queue behind it, so more than the 30 held ones pass through.
        assertTrue(e.timeline().preReadyFlushedFrames >= 30)
        // The only frames that entered the buffer but were not sent are the 5 oldest silent lead-in frames that the pre-roll trimmed.
        assertEquals(e.timeline().preReadyBufferedFrames, e.timeline().preReadyFlushedFrames + 5)
    }

    // 3. Caller talks while the assistant greets: audio keeps flowing to the model the whole time.
    @Test fun `caller audio keeps flowing to the model while the assistant is speaking`() {
        val e = engine(RealtimeAudioConfig(holdUplinkUntilReady = true, speechFramesToInterrupt = 3, echoGuardRatio = 0.0))
        events.onReady()
        events.onAudio(Sim.pcm24k(2000, amplitude = 8000))
        for (t in 0 until 40) tick(e, coded(t))
        assertEquals(40, transport.sentAudio.size)   // the microphone was never muted
        assertEquals(0L, e.stats().inputSendFailures)
    }

    // 4. Barge-in: playback stops at once and the old response never plays again.
    @Test fun `barge-in stops audio immediately and late chunks of the old reply stay dead`() {
        val e = engine()
        events.onReady()
        events.onAudio(Sim.pcm24k(2000))
        for (t in 0 until 10) tick(e, Sim.silence())
        var stoppedAtTick = -1
        for (t in 10 until 20) {
            val out = tick(e, Sim.tone(3000, t * Sim.FRAME))
            if (lastResult!!.interrupted && stoppedAtTick < 0) { stoppedAtTick = t; assertNull(out) }
        }
        assertEquals(12, stoppedAtTick)                         // 3 speech frames = 60 ms after it began at tick 10
        assertTrue(e.latency().bargeInStopMs.last <= 60)
        events.onAudio(Sim.pcm24k(200))                         // in-flight chunk of the interrupted reply
        assertNull(e.pullOutput())
        assertTrue(e.stats().staleChunks >= 1)
        assertEquals(0, e.pendingPlayoutFrames())
    }

    // 5. After the interruption the conversation continues normally and the session is not rebuilt.
    @Test fun `conversation continues after a barge-in without reconnecting`() {
        val e = engine()
        events.onReady()
        events.onAudio(Sim.pcm24k(2000))
        for (t in 0 until 5) tick(e, Sim.silence())
        for (t in 5 until 12) tick(e, Sim.tone(3000, t * Sim.FRAME))
        for (t in 12 until 20) tick(e, Sim.silence())
        val sentBefore = transport.sentAudio.size
        events.onInterrupted()                                  // server acknowledges
        events.onAudio(Sim.pcm24k(400))                         // the new answer
        events.onTurnComplete()
        var played = 0
        for (t in 20 until 50) if (tick(e, Sim.silence()) != null) played++
        assertEquals(20, played)
        assertEquals(sentBefore + 30, transport.sentAudio.size) // uplink never stopped
        assertEquals(0, e.stats().reconnectAttempts)
        assertFalse(transport.closed)
    }

    // 6. Caller stops talking: the engine adds no delay of its own to the reply.
    @Test fun `reply plays in the same tick it arrives when no prebuffer is configured`() {
        val e = engine()
        events.onReady()
        for (t in 0 until 10) tick(e, coded(t))
        events.onAudio(Sim.pcm24k(300))
        assertNotNull(e.pullOutput())
    }

    // 7. WSS drop and reconnect: audio during the gap is kept, nothing repeats, order holds.
    @Test fun `reconnect buffers the gap and replays it once in order`() {
        val e = engine()
        events.onReady()
        for (t in 0 until 10) tick(e, coded(t))
        assertEquals(10, transport.sentAudio.size)
        events.onReconnecting()
        for (t in 10 until 60) tick(e, coded(t))
        assertEquals(10, transport.sentAudio.size)               // nothing sent into a dead socket
        events.onReady()
        for (t in 60 until 160) tick(e, coded(t))
        assertEquals(160, transport.sentAudio.size)
        val peaks = transport.sentAudio.map(::peak16)
        assertEquals(peaks.sorted(), peaks)                      // strictly ordered
        assertEquals(peaks.toSet().size, peaks.size)             // no duplicates
        assertEquals(0L, e.stats().inputSendFailures)
        assertEquals(0L, e.timeline().preReadyDroppedFrames)
    }

    // 8. A 30 minute call: queues stay bounded and nothing accumulates.
    @Test fun `thirty minute call keeps every queue bounded`() {
        val cfg = RealtimeAudioConfig(maxPlayoutFrames = 100, holdUplinkUntilReady = true, prebufferFrames = 10, speechFramesToInterrupt = 3)
        val e = engine(cfg)
        events.onReady()
        val ticks = 30 * 60 * 50
        var peakPending = 0
        for (t in 0 until ticks) {
            if (t % 100 == 0) events.onAudio(Sim.pcm24k(1000))   // a 1 s burst every 2 s
            if (t % 100 == 99) events.onTurnComplete()
            tick(e, if (t % 300 < 40) coded(t % 200) else Sim.silence())
            peakPending = maxOf(peakPending, e.pendingPlayoutFrames())
        }
        assertTrue("playout grew to $peakPending", peakPending <= 100)
        assertTrue(e.stats().playoutPeak <= 100)
        assertEquals(ticks.toLong(), e.stats().inputFrames)      // every caller frame reached the model
        assertEquals(0L, e.timeline().preReadyDroppedFrames)
        assertEquals(0L, e.stats().inputSendFailures)
    }

    // Echo guard: the assistant's own voice coming back is not mistaken for the caller.
    @Test fun `quiet echo of the assistant does not interrupt it but a real interruption does`() {
        val e = engine(RealtimeAudioConfig(holdUplinkUntilReady = true, speechFramesToInterrupt = 3, echoGuardRatio = 0.12))
        events.onReady()
        events.onAudio(Sim.pcm24k(3000, amplitude = 8000))
        for (t in 0 until 10) tick(e, Sim.silence())
        for (t in 10 until 40) tick(e, Sim.tone(600, t * Sim.FRAME))   // ~ -21 dB echo
        assertEquals(0L, e.stats().localInterruptions)
        assertTrue(e.pendingPlayoutFrames() > 0)
        for (t in 40 until 46) tick(e, Sim.tone(3000, t * Sim.FRAME))  // a person talking over it
        assertEquals(1L, e.stats().localInterruptions)
    }

    @Test fun `timeline milestones are recorded in call order`() {
        val e = engine()
        for (t in 0 until 5) tick(e, Sim.silence())
        events.onReady()
        for (t in 5 until 10) tick(e, Sim.silence())
        events.onAudio(Sim.pcm24k(200))
        for (t in 10 until 20) tick(e, Sim.silence())
        val tl = e.timeline()
        assertEquals(0L, tl.firstCallerFrameAtMs)
        assertEquals(100L, tl.uplinkReadyAtMs)
        assertTrue(tl.firstFrameSentAtMs!! >= tl.uplinkReadyAtMs!!)
        assertEquals(200L, tl.firstModelAudioAtMs)
        assertTrue(tl.firstFramePlayedAtMs!! >= tl.firstModelAudioAtMs!!)
    }

    private val protectedCfg = RealtimeAudioConfig(
        holdUplinkUntilReady = true, speechFramesToInterrupt = 3, openingProtectMs = 3000, openingProtectExtraFrames = 22,
    )

    @Test fun `a quick hello while the greeting starts does not cut the introduction`() {
        val e = engine(protectedCfg)
        events.onReady()
        events.onAudio(Sim.pcm24k(5000))
        for (t in 0 until 5) tick(e, Sim.silence())
        var interrupted = false
        for (t in 5 until 17) { tick(e, Sim.tone(3000, t * Sim.FRAME)); interrupted = interrupted || lastResult!!.interrupted } // 240 ms "hello"
        for (t in 17 until 30) { tick(e, Sim.silence()); interrupted = interrupted || lastResult!!.interrupted }
        assertFalse(interrupted)
        assertTrue(e.pendingPlayoutFrames() > 0)
        assertEquals(0L, e.stats().localInterruptions)
    }

    @Test fun `sustained speech during the greeting still interrupts it`() {
        val e = engine(protectedCfg)
        events.onReady()
        events.onAudio(Sim.pcm24k(5000))
        for (t in 0 until 5) tick(e, Sim.silence())
        var stoppedAt = -1
        for (t in 5 until 60) {
            tick(e, Sim.tone(3000, t * Sim.FRAME))
            if (lastResult!!.interrupted && stoppedAt < 0) stoppedAt = t
        }
        assertEquals(5 + 25 - 1, stoppedAt) // 25 speech frames = 500 ms
    }

    @Test fun `protection ends after the opening window`() {
        val e = engine(protectedCfg)
        events.onReady()
        events.onAudio(Sim.pcm24k(9000))
        for (t in 0 until 200) tick(e, Sim.silence()) // 4 s later, still playing
        var stoppedAt = -1
        for (t in 200 until 215) {
            tick(e, Sim.tone(3000, t * Sim.FRAME))
            if (lastResult!!.interrupted && stoppedAt < 0) stoppedAt = t
        }
        assertEquals(202, stoppedAt) // back to the normal 3 frames
    }

    @Test fun `timeline milestones are relative to the start of the call`() {
        clock.advance(5_000_000L) // the engine clock is already far from zero when the call starts
        val e = engine()
        events.onReady()
        for (t in 0 until 10) tick(e, Sim.silence())
        val tl = e.timeline()
        assertTrue(tl.firstCallerFrameAtMs!! in 0..100)
        assertTrue(tl.firstFrameSentAtMs!! in 0..100)
    }
}
