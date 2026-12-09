package io.github.sparkcyf.voicesipagent.app

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Why a PCM frame was or was not accepted by the local OkHttp WebSocket queue. */
internal enum class PcmSendStatus {
    QUEUED,
    NOT_SETUP,
    CLOSED,
    NO_SOCKET,
    INVALID_PCM,
    BACKLOG_DROPPED,
    SOCKET_REJECTED,
}

/** Direct Gemini Live API transport. The API key is supplied only by the caller and never logged. */
internal class GeminiLiveClient(
    private val apiKey: String,
    private val model: String,
    private val instructions: String,
    private val onAudio24k: (ByteArray) -> Unit,
    private val onInputTranscript: (String) -> Unit,
    private val onOutputTranscript: (String) -> Unit,
    private val onReady: () -> Unit,
    private val onClosed: (String) -> Unit,
    private val onTurnComplete: () -> Unit = {},
    private val onInterrupted: () -> Unit = {},
    /** Server-origin evidence events; details must not contain transcript contents. */
    private val onServerEvidence: (String, String?) -> Unit = { _, _ -> },
    private val relayConfig: GeminiRelayConfig? = null,
) {
    private val http = OkHttpClient.Builder()
        // 20 ms audio frames are small writes: send each at once instead of letting Nagle batch them.
        .socketFactory(NoDelaySocketFactory)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        // The default 10 s write timeout turns a short cellular stall into a fatal
        // SocketTimeoutException that ends the call; tolerate longer stalls and use
        // WebSocket pings so a genuinely dead connection is still detected.
        .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .pingInterval(PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
        .build()
    private val setupTimer = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "GeminiLiveSetupTimeout").apply { isDaemon = true }
    }
    @Volatile private var socket: WebSocket? = null
    @Volatile private var closed = false
    @Volatile private var setupComplete = false
    @Volatile private var setupQueued = false
    @Volatile private var setupTimeout: ScheduledFuture<*>? = null
    @Volatile private var connectStartedAt = 0L

    /** Milliseconds from opening the socket to setupComplete, or null if setup never completed. */
    @Volatile var setupLatencyMs: Long? = null
        private set
    /** Largest number of bytes that waited in the WebSocket send queue (slow uplink indicator). */
    @Volatile var peakQueueBytes = 0L
        private set
    /** Microphone frames skipped because the uplink backlog exceeded [UplinkBacklogPolicy.MAX_QUEUE_BYTES]. */
    @Volatile var backlogDrops = 0L
        private set

    private val uplinkStall = UplinkStallDetector()
    private val opusEncoder = relayConfig?.let {
        io.github.jaredmdobson.concentus.OpusEncoder(
            OPUS_SAMPLE_RATE, 1,
            io.github.jaredmdobson.concentus.OpusApplication.OPUS_APPLICATION_VOIP,
        ).apply { setBitrate(OPUS_BITRATE) }
    }
    private val opusPcm = ShortArray(OPUS_FRAME_SAMPLES)
    private val opusPacket = ByteArray(MAX_OPUS_PACKET_BYTES)

    fun connect() {
        val request = if (relayConfig == null) {
            require(apiKey.isNotBlank()) { "Gemini API key is not configured" }
            val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
            Request.Builder().url(url).build()
        } else {
            Request.Builder().url(relayConfig.webSocketUrl())
                .header("Authorization", "Bearer ${relayConfig.deviceToken}")
                .build()
        }
        connectStartedAt = System.currentTimeMillis()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                AppLog.i("Gemini Live WebSocket opened (HTTP ${response.code}, relay=${relayConfig != null}); sending setup for $model")
                setupTimeout = setupTimer.schedule({
                    if (!setupComplete && !closed) {
                        onClosed("Gemini setup timeout: setupQueued=$setupQueued, no setupComplete received within 20 seconds")
                    }
                }, 20, TimeUnit.SECONDS)
                val setup = buildSetup(model, instructions)
                setupQueued = webSocket.send(setup.toString())
                AppLog.i("Gemini Live setup queued=$setupQueued")
                if (!setupQueued) onClosed("Gemini setup could not be queued on WebSocket")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                // A late setupComplete or audio must not act on a call that has already ended.
                if (closed) return
                runCatching {
                    val message = JSONObject(text)
                    // Audio arrives many times a second; logging those would slow the receive thread.
                    if (!message.has("serverContent")) {
                        AppLog.i("Gemini Live server message fields=${message.keys().asSequence().toList().sorted().joinToString(",")}")
                    }
                    val error = message.optJSONObject("error")
                    if (error != null) {
                        onClosed(formatServerError(error))
                    } else {
                        handle(message)
                    }
                }.onFailure {
                    AppLog.w("Gemini Live response could not be parsed (${it.javaClass.simpleName})")
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                onMessage(webSocket, bytes.utf8())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!closed) {
                    val detail = response?.let(::formatHttpFailure)
                        ?: "WebSocket transport failed (${t.javaClass.simpleName})"
                    AppLog.w("Gemini Live connection failed: $detail")
                    onClosed(detail)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!closed) onClosed("Gemini WebSocket closed (code $code)")
            }
        })
    }

    internal fun handle(message: JSONObject) {
        if (message.has("setupComplete")) {
            setupComplete = true
            setupLatencyMs = (System.currentTimeMillis() - connectStartedAt).takeIf { connectStartedAt > 0 }
            setupTimeout?.cancel(false)
            AppLog.i("Gemini Live setup completed")
            onServerEvidence("setup_complete", null)
            onReady()
            return
        }
        message.optJSONObject("inputTranscription")?.let {
            it.optString("text").takeIf(String::isNotBlank)?.let(onInputTranscript)
            reportTranscription(it, "input_transcription")
        }
        message.optJSONObject("outputTranscription")?.let {
            it.optString("text").takeIf(String::isNotBlank)?.let(onOutputTranscript)
            reportTranscription(it, "output_transcription")
        }
        message.optJSONObject("voiceActivity")?.let(::reportVoiceActivity)
        message.optJSONObject("usageMetadata")?.let(::reportUsageMetadata)
        val content = message.optJSONObject("serverContent") ?: return
        onServerEvidence("server_content", null)
        if (content.optBoolean("interrupted", false)) onInterrupted()
        content.optJSONObject("interimInputTranscription")?.let { reportTranscription(it, "interim_input_transcription") }
        content.optJSONObject("inputTranscription")?.let {
            it.optString("text").takeIf(String::isNotBlank)?.let(onInputTranscript)
            reportTranscription(it, "input_transcription")
        }
        content.optJSONObject("outputTranscription")?.let {
            it.optString("text").takeIf(String::isNotBlank)?.let(onOutputTranscript)
            reportTranscription(it, "output_transcription")
        }
        content.opt("speechState")?.takeUnless { it == JSONObject.NULL }?.let {
            onServerEvidence("speech_state", it.toString().take(48))
        }
        // Gemini may deliver the final audio parts and turnComplete in the same
        // serverContent message. Deliver audio first so latency/transcript accounting
        // can associate the first output with the still-open input turn.
        val modelTurn = content.optJSONObject("modelTurn")
        if (modelTurn != null) onServerEvidence("model_turn", null)
        val parts = modelTurn?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                val data = inline.optString("data")
                if (data.isNotBlank()) {
                    val audio = java.util.Base64.getDecoder().decode(data)
                    onServerEvidence("output_audio_chunk", "bytes=${audio.size}")
                    onAudio24k(audio)
                }
            }
        }
        if (content.optBoolean("turnComplete", false)) {
            onServerEvidence("turn_complete", null)
            onTurnComplete()
        }
    }

    private fun reportTranscription(transcription: JSONObject, event: String) {
        val text = transcription.optString("text").takeIf(String::isNotBlank) ?: return
        // Record the event and length only. The transcript itself may contain personal data.
        onServerEvidence(event, "chars=${text.length}")
    }

    private fun reportVoiceActivity(activity: JSONObject) {
        val type = activity.optString("type").takeIf(String::isNotBlank) ?: "unknown"
        val offsetMs = when (val duration = activity.opt("audioOffset")) {
            is JSONObject -> {
                val hasValue = duration.has("seconds") || duration.has("nanos")
                if (!hasValue) null else {
                    val seconds = duration.optString("seconds").toLongOrNull() ?: 0L
                    val nanos = duration.optString("nanos").toLongOrNull() ?: 0L
                    seconds * 1_000L + nanos / 1_000_000L
                }
            }
            is String -> Regex("^(-?\\d+)(?:\\.(\\d{1,9}))?s$").matchEntire(duration.trim())?.let { match ->
                val seconds = match.groupValues[1].toLongOrNull() ?: return@let null
                val fractionalMs = match.groupValues[2].orEmpty().padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                seconds * 1_000L + if (seconds < 0L) -fractionalMs else fractionalMs
            }
            else -> null
        }
        onServerEvidence("voice_activity", "type=$type offsetMs=${offsetMs ?: "na"}")
    }

    private fun reportUsageMetadata(metadata: JSONObject) {
        val promptDetails = metadata.optJSONArray("promptTokensDetails")
        val audioPromptTokens = promptDetails?.let { details ->
            var count = 0L
            for (index in 0 until details.length()) {
                val detail = details.optJSONObject(index) ?: continue
                if (detail.optString("modality").equals("AUDIO", ignoreCase = true)) {
                    count += detail.optLong("tokenCount", 0L)
                }
            }
            count
        }
        fun countOrUnknown(field: String): String = metadata.optLong(field, -1L)
            .takeIf { it >= 0L }?.toString() ?: "na"
        onServerEvidence(
            "usage_metadata",
            "promptTokens=${countOrUnknown("promptTokenCount")} " +
                "audioPromptTokens=${audioPromptTokens?.toString() ?: "na"} " +
                "responseTokens=${countOrUnknown("responseTokenCount")} " +
                "totalTokens=${countOrUnknown("totalTokenCount")}",
        )
    }

    private fun formatHttpFailure(response: Response): String {
        val error = runCatching {
            response.body.use { body -> JSONObject(body.string()).optJSONObject("error") }
        }.getOrNull()
        val status = error?.optString("status")?.takeIf { it.isNotBlank() }
        val message = error?.optString("message")?.takeIf { it.isNotBlank() }?.let(::redactSecrets)
        return buildString {
            append("HTTP ${response.code}")
            if (status != null) append(" $status")
            if (message != null) append(": ${message.take(240)}")
        }
    }

    private fun formatServerError(error: JSONObject): String {
        val code = error.optInt("code", 0)
        val status = error.optString("status").takeIf { it.isNotBlank() }
        val message = error.optString("message").takeIf { it.isNotBlank() }?.let(::redactSecrets)
        return buildString {
            append("Gemini API error")
            if (code > 0) append(" $code")
            if (status != null) append(" $status")
            if (message != null) append(": ${message.take(240)}")
        }
    }

    private fun redactSecrets(value: String): String = value
        .replace(apiKey, "[REDACTED]", ignoreCase = true)
        .replace(Regex("(?i)AQ\\.[A-Za-z0-9_-]{12,}"), "[REDACTED_API_KEY]")
        .replace(Regex("(?i)AIza[A-Za-z0-9_-]{20,}"), "[REDACTED_API_KEY]")
        .replace(Regex("https?://\\S+"), "[URL]")

    /** Starts the first spoken turn; setupComplete alone does not ask the model to respond. */
    fun sendClientText(text: String, label: String = "client turn"): Boolean {
        val message = JSONObject().put("clientContent", JSONObject()
            .put("turns", org.json.JSONArray().put(JSONObject()
                .put("role", "user")
                .put("parts", org.json.JSONArray().put(JSONObject().put("text", text)))))
            .put("turnComplete", true))
        val queued = socket?.send(message.toString()) == true
        AppLog.i("Gemini Live $label clientContent queued=$queued")
        return queued
    }

    /** Sends one 20 ms, 8 kHz PCM frame interpolated to Gemini's 16 kHz input rate. */
    fun sendPcm8(frame: ShortArray): Boolean {
        val pcm8 = ByteArray(frame.size * 2)
        frame.forEachIndexed { index, sample ->
            pcm8[index * 2] = sample.toByte()
            pcm8[index * 2 + 1] = (sample.toInt() shr 8).toByte()
        }
        return sendPcm8LeDetailed(pcm8) == PcmSendStatus.QUEUED
    }

    /** Sends PCM16LE 8 kHz supplied by the model-agnostic realtime audio engine. */
    fun sendPcm8Le(pcm8Le: ByteArray): Boolean = sendPcm8LeDetailed(pcm8Le) == PcmSendStatus.QUEUED

    /** Returns the exact local reason for a PCM send result; QUEUED is not a server acknowledgement. */
    @Synchronized internal fun sendPcm8LeDetailed(pcm8Le: ByteArray): PcmSendStatus {
        if (closed) return PcmSendStatus.CLOSED
        if (pcm8Le.size % 2 != 0) return PcmSendStatus.INVALID_PCM
        val ws = socket ?: return PcmSendStatus.NO_SOCKET
        // Realtime input before setupComplete would precede the setup message on a reconnecting socket.
        if (!setupComplete) return PcmSendStatus.NOT_SETUP
        if (relayConfig != null) return sendOpusFrame(ws, pcm8Le)
        val bytes = ByteArray(pcm8Le.size * 2)
        var p = 0
        val samples = pcm8Le.size / 2
        for (i in 0 until samples) {
            val offset = i * 2
            val current = (pcm8Le[offset + 1].toInt() shl 8) or (pcm8Le[offset].toInt() and 0xff)
            val next = if (i + 1 < samples) {
                val nextOffset = offset + 2
                (pcm8Le[nextOffset + 1].toInt() shl 8) or (pcm8Le[nextOffset].toInt() and 0xff)
            } else current
            bytes[p++] = current.toByte()
            bytes[p++] = (current shr 8).toByte()
            val interpolated = (current + next) / 2
            bytes[p++] = interpolated.toByte()
            bytes[p++] = (interpolated shr 8).toByte()
        }
        val audio = JSONObject()
            .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .put("mimeType", "audio/pcm;rate=16000")
        val backlog = ws.queueSize()
        if (backlog > peakQueueBytes) peakQueueBytes = backlog
        if (UplinkBacklogPolicy.shouldDrop(backlog)) {
            // Stale audio is worth less than a prompt answer: skip it so the queue can drain.
            if (backlogDrops++ % 50L == 0L) AppLog.w("Gemini Live uplink backlog ${backlog} bytes; dropping frames to stay near real time")
            if (uplinkStall.refused(System.nanoTime() / 1_000_000L)) {
                // Waiting for the socket timeout leaves the caller unheard; reconnect now.
                AppLog.w("Gemini Live uplink stalled; cancelling the socket to reconnect")
                ws.cancel()
            }
            return PcmSendStatus.BACKLOG_DROPPED
        }
        uplinkStall.accepted()
        val queued = ws.send(JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString())
        if (!queued) {
            AppLog.w("Gemini Live rejected an outgoing audio frame")
            return PcmSendStatus.SOCKET_REJECTED
        }
        return PcmSendStatus.QUEUED
    }

    private fun sendOpusFrame(ws: WebSocket, pcm8Le: ByteArray): PcmSendStatus {
        if (pcm8Le.size != OPUS_FRAME_SAMPLES * 2) return PcmSendStatus.INVALID_PCM
        val backlog = ws.queueSize()
        if (backlog > MAX_OPUS_BACKLOG_BYTES) {
            if (backlog > peakQueueBytes) peakQueueBytes = backlog
            if (backlogDrops++ % 50L == 0L) AppLog.w("Gemini relay Opus backlog ${backlog} bytes; dropping frame")
            if (uplinkStall.refused(System.nanoTime() / 1_000_000L)) {
                AppLog.w("Gemini relay uplink stalled; cancelling the socket to reconnect")
                ws.cancel()
            }
            return PcmSendStatus.BACKLOG_DROPPED
        }
        for (i in opusPcm.indices) {
            val offset = i * 2
            opusPcm[i] = ((pcm8Le[offset + 1].toInt() shl 8) or (pcm8Le[offset].toInt() and 0xff)).toShort()
        }
        val length = runCatching {
            opusEncoder!!.encode(opusPcm, 0, OPUS_FRAME_SAMPLES, opusPacket, 0, opusPacket.size)
        }.getOrElse {
            AppLog.w("Opus frame encoding failed (${it.javaClass.simpleName})")
            return PcmSendStatus.INVALID_PCM
        }
        if (length !in 1..opusPacket.size) return PcmSendStatus.INVALID_PCM
        val queued = ws.send(ByteString.of(*opusPacket.copyOf(length)))
        if (!queued) return PcmSendStatus.SOCKET_REJECTED
        uplinkStall.accepted()
        if (backlog > peakQueueBytes) peakQueueBytes = backlog
        return PcmSendStatus.QUEUED
    }

    /** Estimated caller audio still queued locally in OkHttp, or null without a live socket. */
    fun pendingSendMs(): Long? = socket?.queueSize()?.let {
        if (relayConfig == null) it / UplinkBacklogPolicy.BYTES_PER_MS else (it / OPUS_BYTES_PER_MS).toLong()
    }

    /** Hybrid VAD: finalize the current audio turn without disabling server-side VAD. */
    fun sendAudioStreamEnd(): Boolean {
        if (!setupComplete || closed) return false
        val message = JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true))
        val queued = socket?.send(message.toString()) == true
        AppLog.i("Gemini Live audio stream end queued=$queued")
        return queued
    }

    fun close(reason: String = "stopped") {
        closed = true
        setupTimeout?.cancel(false)
        setupTimer.shutdownNow()
        socket?.close(1000, reason.take(120))
        socket = null
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    internal companion object {
        const val WRITE_TIMEOUT_SECONDS = 30L
        const val PING_INTERVAL_SECONDS = 20L
        private const val OPUS_SAMPLE_RATE = 8_000
        private const val OPUS_FRAME_SAMPLES = 160
        private const val OPUS_BITRATE = 12_000
        private const val MAX_OPUS_PACKET_BYTES = 1_275
        private const val MAX_OPUS_BACKLOG_BYTES = 720L
        private const val OPUS_BYTES_PER_MS = 1.8

        /**
         * Telephone audio is narrowband, quiet and noisy. START_SENSITIVITY_LOW made Gemini miss the
         * start of the caller's speech, so start detection is HIGH. The app no longer sends audioStreamEnd,
         * so the server alone decides when the caller has finished: END_SENSITIVITY_LOW with 700 ms of
         * silence let line noise hold the turn open, and the model stayed silent after short answers.
         * End detection is therefore HIGH with 500 ms of silence, and 200 ms of lead-in keeps the first syllable.
         */
        const val DEFAULT_VOICE_NAME = "Charon"

        fun buildSetup(model: String, instructions: String, voiceName: String = DEFAULT_VOICE_NAME): JSONObject = JSONObject()
            .put("setup", JSONObject()
                .put("model", "models/$model")
                .put("generationConfig", JSONObject()
                    .put("responseModalities", org.json.JSONArray().put("AUDIO"))
                    .put("speechConfig", JSONObject()
                        .put("voiceConfig", JSONObject()
                            .put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))))
                    // Do not cap native-audio output tokens: the cap can make Gemini finish
                    // with turnComplete but no audio parts at all.
                    )
                .put("realtimeInputConfig", JSONObject()
                    .put("automaticActivityDetection", JSONObject()
                        .put("disabled", false)
                        .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                        .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                        .put("prefixPaddingMs", 200)
                        .put("silenceDurationMs", 500)))
                .put("systemInstruction", JSONObject().put("parts", org.json.JSONArray()
                    .put(JSONObject().put("text", instructions))))
                .put("inputAudioTranscription", JSONObject())
                .put("outputAudioTranscription", JSONObject()))
    }
}
