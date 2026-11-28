package io.github.sparkcyf.voicesipagent.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Writes small, append-only command events to the user's Google Sheet. */
internal class GoogleSheetsEventLogger {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun appendCommandEvent(
        settings: GatewaySettings,
        command: String,
        arguments: String,
        userId: Long,
        status: String,
        result: String = "",
        error: String = "",
    ) {
        val spreadsheetId = settings.googleSheetsSpreadsheetId.trim()
        val accessToken = settings.googleSheetsAccessToken.trim()
        if (spreadsheetId.isBlank() || accessToken.isBlank()) return

        val row = JSONArray().apply {
            put(UUID.randomUUID().toString())
            put(Instant.now().toString())
            put(command.take(200))
            put(arguments.take(1000))
            put(userId)
            put(status.take(40))
            put(result.take(4000))
            put(error.take(1000))
        }
        val body = JSONObject().put("majorDimension", "ROWS").put("values", JSONArray().put(row))
            .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val encodedRange = URLEncoder.encode("CommandEvents!A:H", Charsets.UTF_8.name())
        val url = "https://sheets.googleapis.com/v4/spreadsheets/$spreadsheetId/values/$encodedRange:append" +
            "?valueInputOption=RAW&insertDataOption=INSERT_ROWS"
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $accessToken")
            .post(body)
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Google Sheets returned HTTP ${response.code}")
            }
        }
    }

    companion object {
        const val SHEETS_SCOPE = "https://www.googleapis.com/auth/spreadsheets"
    }
}
