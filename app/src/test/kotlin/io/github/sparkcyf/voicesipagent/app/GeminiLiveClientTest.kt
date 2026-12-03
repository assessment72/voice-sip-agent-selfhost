package io.github.sparkcyf.voicesipagent.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveClientTest {
    @Test
    fun detailedPcmSendDistinguishesInvalidPcmMissingSocketAndClosedClient() {
        val client = GeminiLiveClient(
            apiKey = "test-key",
            model = "test-model",
            instructions = "test",
            onAudio24k = {},
            onInputTranscript = {},
            onOutputTranscript = {},
            onReady = {},
            onClosed = {},
        )

        assertEquals(PcmSendStatus.INVALID_PCM, client.sendPcm8LeDetailed(byteArrayOf(1)))
        assertEquals(PcmSendStatus.NO_SOCKET, client.sendPcm8LeDetailed(byteArrayOf(1, 0)))
        client.close()
        assertEquals(PcmSendStatus.CLOSED, client.sendPcm8LeDetailed(byteArrayOf(1, 0)))
        assertFalse(client.sendPcm8Le(byteArrayOf(1, 0)))
    }

    @Test
    fun finalAudioChunkIsDeliveredBeforeTurnComplete() {
        val events = mutableListOf<String>()
        val client = GeminiLiveClient(
            apiKey = "test-key",
            model = "test-model",
            instructions = "test",
            onAudio24k = { events += "audio:${it.size}" },
            onInputTranscript = {},
            onOutputTranscript = {},
            onReady = {},
            onClosed = {},
            onTurnComplete = { events += "turnComplete" },
        )
        val message = JSONObject().put("serverContent",
            JSONObject()
                .put("modelTurn", JSONObject().put("parts", JSONArray().put(
                    JSONObject().put("inlineData", JSONObject()
                        .put("mimeType", "audio/pcm;rate=24000")
                        .put("data", "AA=="))
                )))
                .put("turnComplete", true))

        client.handle(message)
        client.close()

        assertEquals(listOf("audio:1", "turnComplete"), events)
    }

    @Test
    fun modelTurnAudioInspectionCountsAudioPartsAndIgnoresNonAudioInlineData() {
        val events = mutableListOf<Pair<String, String?>>()
        val received = mutableListOf<ByteArray>()
        val client = GeminiLiveClient(
            apiKey = "test-key",
            model = "test-model",
            instructions = "test",
            onAudio24k = { received += it },
            onInputTranscript = {},
            onOutputTranscript = {},
            onReady = {},
            onClosed = {},
            onServerEvidence = { event, detail -> events += event to detail },
        )
        client.handle(JSONObject().put("serverContent", JSONObject()
            .put("modelTurn", JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", "spoken response"))
                .put(JSONObject().put("inlineData", JSONObject()
                    .put("mimeType", "image/png").put("data", "AA==")))
                .put(JSONObject().put("inlineData", JSONObject()
                    .put("mimeType", "audio/pcm;rate=24000").put("data", "AQID")))
                .put(JSONObject().put("inline_data", JSONObject()
                    .put("mime_type", "audio/pcm;rate=24000").put("data", "BAU=")))
            ))))
        client.close()

        assertEquals(2, received.size)
        assertEquals(listOf(3, 2), received.map { it.size })
        val summary = events.single { it.first == "model_turn_parts" }.second.orEmpty()
        assertTrue(summary.contains("parts=4"))
        assertTrue(summary.contains("textParts=1"))
        assertTrue(summary.contains("inlineData=3"))
        assertTrue(summary.contains("audioParts=2"))
        assertTrue(summary.contains("nonAudioInline=1"))
        assertTrue(events.count { it.first == "output_audio_chunk" } == 2)
    }

    @Test
    fun invalidAudioBase64DoesNotBlockLaterValidAudioPart() {
        val received = mutableListOf<ByteArray>()
        val client = GeminiLiveClient(
            apiKey = "test-key",
            model = "test-model",
            instructions = "test",
            onAudio24k = { received += it },
            onInputTranscript = {},
            onOutputTranscript = {},
            onReady = {},
            onClosed = {},
        )
        client.handle(JSONObject().put("serverContent", JSONObject()
            .put("modelTurn", JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("inlineData", JSONObject()
                    .put("mimeType", "audio/pcm;rate=24000").put("data", "%%%")))
                .put(JSONObject().put("inlineData", JSONObject()
                    .put("mimeType", "audio/pcm;rate=24000").put("data", "AQID")))
            ))))
        client.close()

        assertEquals(1, received.size)
        assertEquals(3, received.single().size)
    }

    @Test
    fun turnCompleteWithoutAudioStillNotifiesTheTurnListener() {
        val events = mutableListOf<String>()
        val client = GeminiLiveClient(
            apiKey = "test-key",
            model = "test-model",
            instructions = "test",
            onAudio24k = { events += "audio" },
            onInputTranscript = {},
            onOutputTranscript = {},
            onReady = {},
            onClosed = {},
            onTurnComplete = { events += "turnComplete" },
        )

        client.handle(JSONObject().put("serverContent", JSONObject().put("turnComplete", true)))
        client.close()

        assertEquals(listOf("turnComplete"), events)
    }

    @Test
    fun serverAudioEvidenceIsReportedWithoutLoggingTranscriptContents() {
        val events = mutableListOf<Pair<String, String?>>()
        val transcripts = mutableListOf<String>()
        val client = GeminiLiveClient(
            apiKey = "test-key",
            model = "test-model",
            instructions = "test",
            onAudio24k = {},
            onInputTranscript = { transcripts += it },
            onOutputTranscript = {},
            onReady = {},
            onClosed = {},
            onServerEvidence = { event, detail -> events += event to detail },
        )
        val secretTranscript = "caller said a private phrase"
        client.handle(JSONObject().put("serverContent", JSONObject()
            .put("speechState", "SPEECH_ACTIVITY")
            .put("interimInputTranscription", JSONObject().put("text", "temporary words"))
            .put("inputTranscription", JSONObject().put("text", secretTranscript))
            .put("modelTurn", JSONObject().put("parts", JSONArray()))
            .put("turnComplete", true)))
        client.close()

        assertEquals(listOf(secretTranscript), transcripts)
        assertTrue(events.any { it.first == "server_content" })
        assertTrue(events.any { it.first == "speech_state" && it.second == "SPEECH_ACTIVITY" })
        assertTrue(events.any { it.first == "interim_input_transcription" && it.second == "chars=15" })
        assertTrue(events.any { it.first == "input_transcription" && it.second == "chars=${secretTranscript.length}" })
        assertTrue(events.any { it.first == "model_turn" })
        assertTrue(events.any { it.first == "turn_complete" })
        assertFalse(events.toString().contains(secretTranscript))
    }

    @Test
    fun serverVoiceActivityAndAudioPromptTokensAreReportedAsStrongerEvidence() {
        val events = mutableListOf<Pair<String, String?>>()
        val client = GeminiLiveClient(
            apiKey = "test-key",
            model = "test-model",
            instructions = "test",
            onAudio24k = {},
            onInputTranscript = {},
            onOutputTranscript = {},
            onReady = {},
            onClosed = {},
            onServerEvidence = { event, detail -> events += event to detail },
        )

        client.handle(JSONObject()
            .put("voiceActivity", JSONObject()
                .put("type", "ACTIVITY_START")
                .put("audioOffset", "2.500s"))
            .put("usageMetadata", JSONObject()
                .put("promptTokenCount", 49)
                .put("responseTokenCount", 12)
                .put("totalTokenCount", 61)
                .put("promptTokensDetails", JSONArray()
                    .put(JSONObject().put("modality", "TEXT").put("tokenCount", 12))
                    .put(JSONObject().put("modality", "AUDIO").put("tokenCount", 37)))))
        client.close()

        assertTrue(events.contains("voice_activity" to "type=ACTIVITY_START offsetMs=2500"))
        assertTrue(events.any { it.first == "usage_metadata" && it.second?.contains("audioPromptTokens=37") == true })
        assertTrue(events.any { it.first == "usage_metadata" && it.second?.contains("totalTokens=61") == true })
    }
}
