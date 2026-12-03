package io.github.sparkcyf.voicesipagent.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeAudioEngineTest {
    private class Sink : AudioFrameSink {
        val frames = mutableListOf<ShortArray>()
        override fun writeFrame(frame: ShortArray) { frames += frame.copyOf() }
    }

    @Test
    fun `engine sends caller frames and paces model output`() {
        val transport = FakeModelTransport()
        val engine = RealtimeAudioEngine(transport, ManualClock())
        val sink = Sink()
        engine.start()
        transport.events!!.onAudio(Sim.pcm24k(40, amplitude = 2_000))
        val input = Sim.tone(1_000)
        engine.processFrame(input, sink)
        engine.processFrame(input, sink)
        assertEquals(2, transport.sentAudio.size)
        assertEquals(2, sink.frames.size)
        assertTrue(engine.stats().outputFramesPlayed > 0)
        assertEquals(2L, engine.stats().inputFrames)
    }

    @Test
    fun `playout stays within the configured short buffer during a model burst`() {
        val transport = FakeModelTransport()
        val engine = RealtimeAudioEngine(
            transport,
            ManualClock(),
            RealtimeAudioConfig(maxPlayoutFrames = 5),
        )
        engine.start()

        // A 400 ms model burst must not create more than five 20 ms frames of local backlog.
        transport.events!!.onAudio(Sim.pcm24k(400, amplitude = 2_000))

        assertEquals(5, engine.pendingPlayoutFrames())
        assertTrue(engine.stats().playoutPeak <= 5)
        assertTrue(engine.stats().droppedFrames > 0)
    }

    @Test
    fun `adaptive playback rate is normal for small queues and bounded when backlog grows`() {
        assertEquals(1.0, AdaptivePlaybackRatePolicy.next(1.0, 24), 0.000_001)
        assertEquals(1.05, AdaptivePlaybackRatePolicy.targetRate(25), 0.000_001)
        assertEquals(1.10, AdaptivePlaybackRatePolicy.targetRate(50), 0.000_001)
        assertEquals(1.15, AdaptivePlaybackRatePolicy.targetRate(100), 0.000_001)

        var rate = AdaptivePlaybackRatePolicy.NORMAL_RATE
        repeat(30) { rate = AdaptivePlaybackRatePolicy.next(rate, 100) }
        assertEquals(AdaptivePlaybackRatePolicy.MAX_RATE, rate, 0.000_001)
        assertEquals(1.145, AdaptivePlaybackRatePolicy.next(rate, 0), 0.000_001)
    }

    @Test
    fun `manual playback mode keeps its configured rate`() {
        val engine = RealtimeAudioEngine(
            FakeModelTransport(),
            ManualClock(),
            RealtimeAudioConfig(playbackRate = 1.20),
        )
        engine.start()
        engine.processFrame(Sim.silence(), AudioFrameSink { })
        assertEquals(1.20, engine.currentPlaybackRate(), 0.000_001)
    }

    @Test
    fun `local caller speech interrupts playout and rejects late model audio`() {
        val clock = ManualClock()
        val transport = FakeModelTransport()
        val engine = RealtimeAudioEngine(
            transport,
            clock,
            RealtimeAudioConfig(speechFramesToInterrupt = 2),
        )
        val sink = Sink()
        engine.start()
        transport.events!!.onAudio(Sim.pcm24k(200, amplitude = 4_000))
        engine.processFrame(Sim.silence(), sink)
        val speech = Sim.tone(5_000)
        val first = engine.processFrame(speech, sink)
        val second = engine.processFrame(speech, sink)
        assertTrue(!first.interrupted)
        assertTrue(second.interrupted)
        transport.events!!.onAudio(Sim.pcm24k(40, amplitude = 4_000))
        assertTrue(engine.stats().staleChunks > 0)
        assertTrue(engine.stats().localInterruptions == 1L)
    }

    @Test
    fun `server interruption clears gate and permits the next response`() {
        val transport = FakeModelTransport()
        val engine = RealtimeAudioEngine(transport, ManualClock())
        val sink = Sink()
        engine.start()
        transport.events!!.onAudio(Sim.pcm24k(100))
        engine.processFrame(Sim.tone(5_000), sink)
        engine.processFrame(Sim.tone(5_000), sink)
        transport.events!!.onInterrupted()
        transport.events!!.onAudio(Sim.pcm24k(40, amplitude = 1_000))
        engine.processFrame(Sim.silence(), sink)
        assertTrue(engine.stats().outputFramesPlayed > 0)
    }

    @Test
    fun `input format can be 8 kHz without model-specific code`() {
        val transport = FakeModelTransport(TransportCapabilities(8_000, 8_000, false, false, false))
        val engine = RealtimeAudioEngine(transport, ManualClock())
        engine.start()
        engine.processFrame(ShortArray(Sim.FRAME) { it.toShort() }, AudioFrameSink { })
        assertEquals(Sim.FRAME * 2, transport.sentAudio.single().size)
        assertArrayEquals(byteArrayOf(0, 0, 1, 0), transport.sentAudio.single().copyOfRange(0, 4))
    }
}
