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
