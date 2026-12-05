package io.github.sparkcyf.voicesipagent.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Direct Telegram Bot API long-poll transport. Call only from Dispatchers.IO.
 * The bot token is never included in logs or exception messages.
 */
internal class TelegramBotClient(
    token: String,
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 35_000,
    private val connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    private val endpoint: String
    @Volatile private var activePoll: HttpURLConnection? = null

    init {
        require(token.length >= 30 && Regex("^[0-9]+:[A-Za-z0-9_-]+$").matches(token)) {
            "Invalid Telegram bot token format"
        }
        require(connectTimeoutMs in 1..30_000 && readTimeoutMs in 1..60_000)
        endpoint = "https://api.telegram.org/bot$token"
    }

    data class Incoming(
        val updateId: Long,
        val senderId: Long,
        val chatId: Long,
        val privateChat: Boolean,
        val text: String,
        val messageId: Long? = null,
        val callbackQueryId: String? = null,
        val callbackData: String? = null,
    )

    /** Validates the token with Telegram without starting long polling or exposing the token. */
    fun testConnection(): String {
        val result = request("GET", "/getMe").optJSONObject("result")
            ?: throw IllegalStateException("Telegram returned no bot information")
        return result.optString("username").takeIf { it.isNotBlank() }?.let { "@$it" }
            ?: throw IllegalStateException("Telegram account is not a bot")
    }

    fun poll(offset: Long): List<Incoming> {
        val query = "timeout=20&offset=$offset&allowed_updates=%5B%22message%22%2C%22callback_query%22%5D"
        val json = request("GET", "/getUpdates?$query", isPoll = true)
        val updates = json.optJSONArray("result") ?: JSONArray()
        return (0 until updates.length()).mapNotNull { index ->
            val update = updates.optJSONObject(index) ?: return@mapNotNull null
            val callback = update.optJSONObject("callback_query")
            val message = (if (callback == null) update.optJSONObject("message") else callback.optJSONObject("message"))
                ?: return@mapNotNull null
            val from = (callback?.optJSONObject("from") ?: message.optJSONObject("from")) ?: return@mapNotNull null
            val chat = message.optJSONObject("chat") ?: return@mapNotNull null
            val text = if (callback == null) message.optString("text").trim() else ""
            val callbackData = callback?.optString("data")?.takeIf(String::isNotBlank)
            if (text.isBlank() && callbackData == null) return@mapNotNull null
            Incoming(
                updateId = update.optLong("update_id", -1L),
                senderId = from.optLong("id", -1L),
                chatId = chat.optLong("id", -1L),
                privateChat = chat.optString("type") == "private",
                text = text,
                messageId = message.optLong("message_id", 0L).takeIf { it > 0L },
                callbackQueryId = callback?.optString("id")?.takeIf(String::isNotBlank),
                callbackData = callbackData,
            ).takeIf { it.updateId >= 0 && it.senderId >= 0 && it.chatId >= 0 }
        }
    }

    fun sendMessage(chatId: Long, text: String, buttons: List<List<AdminButton>> = emptyList()): Long? {
        var lastMessageId: Long? = null
        val chunks = splitMessage(text)
        chunks.forEachIndexed { index, chunk ->
            val body = JSONObject().put("chat_id", chatId).put("text", chunk)
            // Attach buttons only to the final chunk so a long panel remains one action surface.
            if (index == chunks.lastIndex && buttons.isNotEmpty()) {
                val rows = JSONArray()
                buttons.forEach { row ->
                    val cells = JSONArray()
                    row.forEach { button -> cells.put(JSONObject().put("text", button.title).put("callback_data", button.callbackData)) }
                    rows.put(cells)
                }
                body.put("reply_markup", JSONObject().put("inline_keyboard", rows))
            }
            lastMessageId = request("POST", "/sendMessage", body).optJSONObject("result")
                ?.optLong("message_id")?.takeIf { it > 0L } ?: lastMessageId
        }
        return lastMessageId
    }

    private fun splitMessage(text: String): List<String> {
        if (text.length <= MAX_MESSAGE_LENGTH) return listOf(text)
        val chunks = ArrayList<String>()
        var remaining = text
        while (remaining.length > MAX_MESSAGE_LENGTH) {
            val boundary = remaining.lastIndexOf('\n', MAX_MESSAGE_LENGTH)
                .takeIf { it > 0 } ?: MAX_MESSAGE_LENGTH
            chunks += remaining.substring(0, boundary)
            remaining = remaining.substring(boundary).trimStart('\n')
        }
        if (remaining.isNotEmpty()) chunks += remaining
        return chunks
    }
        return request("POST", "/sendMessage", body).optJSONObject("result")?.optLong("message_id")?.takeIf { it > 0L }
    }

    fun editMessageText(chatId: Long, messageId: Long, text: String, buttons: List<List<AdminButton>> = emptyList()) {
        require(text.length <= 3_900)
        val body = JSONObject().put("chat_id", chatId).put("message_id", messageId).put("text", text)
        val rows = JSONArray()
        buttons.forEach { row ->
            val cells = JSONArray()
            row.forEach { button -> cells.put(JSONObject().put("text", button.title).put("callback_data", button.callbackData)) }
            rows.put(cells)
        }
        body.put("reply_markup", JSONObject().put("inline_keyboard", rows))
        request("POST", "/editMessageText", body)
    }

    fun answerCallbackQuery(callbackQueryId: String) {
        request("POST", "/answerCallbackQuery", JSONObject().put("callback_query_id", callbackQueryId))
    }

    /** Interrupts an outstanding long-poll before its owning coroutine is replaced. */
    fun cancelPoll() {
        activePoll?.disconnect()
    }

    private fun request(method: String, path: String, body: JSONObject? = null, isPoll: Boolean = false): JSONObject {
        val connection = connectionFactory(URL(endpoint + path)).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        if (isPoll) activePoll = connection
        try {
            if (body != null) connection.outputStream.use {
                it.write(body.toString().toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val response = runCatching { JSONObject(responseText) }.getOrNull()
            if (code !in 200..299) {
                val errorCode = response?.optInt("error_code", code) ?: code
                val description = response?.optString("description")?.takeIf { it.isNotBlank() }?.take(180)
                throw IllegalStateException(
                    "Telegram API HTTP $code (error $errorCode)${description?.let { ": $it" } ?: ""}",
                )
            }
            val parsed = response ?: throw IllegalStateException("Telegram API returned invalid JSON")
            if (!parsed.optBoolean("ok")) {
                val errorCode = parsed.optInt("error_code", 0)
                throw IllegalStateException("Telegram API rejected request ($errorCode)")
            }
            return parsed
        } finally {
            if (isPoll && activePoll === connection) activePoll = null
            connection.disconnect()
        }
    }

    private companion object {
        const val MAX_MESSAGE_LENGTH = 3_900
    }
}

/**
 * Single authorization gate for every Telegram update (messages and button callbacks alike).
 * An update is accepted only when the configured administrator is the sender AND the conversation
 * is that administrator's own private chat. Hiding buttons is not authorization; this is.
 */
internal object TelegramUpdateAuthorization {
    fun isAuthorized(update: TelegramBotClient.Incoming, allowedUserId: Long): Boolean =
        allowedUserId > 0L &&
            update.privateChat &&
            update.senderId == allowedUserId &&
            update.chatId == allowedUserId
}
