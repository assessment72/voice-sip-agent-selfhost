package io.github.sparkcyf.voicesipagent.app.crm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.TimeoutCancellationException

/** SMTP implementation using platform sockets/TLS; credentials never appear in protocol errors. */
class SmtpEmailDeliveryProvider(private val settings: EmailProviderSettings) : EmailDeliveryProvider {
    override val kind: EmailProviderKind = EmailProviderKind.SMTP

    override suspend fun send(message: OutgoingEmail): DeliveryReceipt = withContext(Dispatchers.IO) {
        validateMessage(message)
        val host = settings.smtpHost.trim()
        require(host.isNotEmpty()) { "SMTP host is not configured." }
        val port = settings.smtpPort.toIntOrNull()?.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("SMTP port must be between 1 and 65535.")
        try {
            SmtpSession(host, port, settings.smtpSecurity).use { smtp ->
                smtp.connect()
                smtp.ehlo()
                if (settings.smtpSecurity == SmtpSecurity.STARTTLS) {
                    smtp.startTls()
                    smtp.ehlo()
                }
                if (settings.smtpUsername.isNotEmpty() || settings.smtpPassword.isNotEmpty()) {
                    smtp.authenticate(settings.smtpUsername, settings.smtpPassword)
                }
                smtp.sendMail(settings.senderEmail, message, settings.senderName)
                DeliveryReceipt(smtp.quit())
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("SMTP delivery failed. Check the server, port, TLS mode, and authentication settings.", e.safeCause())
        }
    }

    /** Opens TLS, negotiates SMTP and authenticates, but deliberately sends no message. */
    suspend fun testConnection() = withContext(Dispatchers.IO) {
        val host = settings.smtpHost.trim()
        require(host.isNotEmpty()) { "SMTP host is not configured." }
        val port = settings.smtpPort.toIntOrNull()?.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("SMTP port must be between 1 and 65535.")
        try {
            SmtpSession(host, port, settings.smtpSecurity).use { smtp ->
                smtp.connect()
                smtp.ehlo()
                if (settings.smtpSecurity == SmtpSecurity.STARTTLS) {
                    smtp.startTls()
                    smtp.ehlo()
                }
                if (settings.smtpUsername.isNotEmpty() || settings.smtpPassword.isNotEmpty()) {
                    smtp.authenticate(settings.smtpUsername, settings.smtpPassword)
                }
                smtp.quit()
                Unit
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("SMTP connection test failed. Check the server, port, TLS mode, and authentication settings.", e.safeCause())
        }
    }

    private class SmtpSession(private val host: String, private val port: Int, private val security: SmtpSecurity) : AutoCloseable {
        private var socket: Socket? = null
        private var input: BufferedInputStream? = null
        private var output: BufferedOutputStream? = null

        fun connect() {
            val raw = Socket()
            raw.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            raw.soTimeout = READ_TIMEOUT_MS
            socket = if (security == SmtpSecurity.TLS) wrapTls(raw) else raw
            streams()
            expect(readResponse(), setOf(220), "SMTP server greeting")
        }

        fun ehlo() {
            command("EHLO ${sanitizeEhlo()}", setOf(250), "SMTP greeting")
        }

        fun startTls() {
            command("STARTTLS", setOf(220), "STARTTLS")
            val old = socket ?: error("SMTP socket is unavailable")
            socket = wrapTls(old)
            streams()
        }

        fun authenticate(username: String, password: String) {
            val authPlain = Base64.getEncoder().encodeToString(("\u0000$username\u0000$password").toByteArray(StandardCharsets.UTF_8))
            writeRaw("AUTH PLAIN $authPlain\r\n")
            val result = readResponse()
            if (result.code == 235 || result.code == 503) return
            if (result.code == 334) {
                writeRaw("$authPlain\r\n")
                expect(readResponse(), setOf(235), "SMTP authentication", includeReply = false)
                return
            }
            if (result.code !in setOf(500, 501, 502, 504)) {
                throw IllegalStateException("SMTP authentication failed (SMTP ${result.code}).")
            }
            // LOGIN fallback for servers not accepting PLAIN (or requiring challenge-response).
            command("AUTH LOGIN", setOf(334), "SMTP LOGIN authentication", includeReply = false)
            command(Base64.getEncoder().encodeToString(username.toByteArray(StandardCharsets.UTF_8)), setOf(334), "SMTP LOGIN authentication", includeReply = false)
            command(Base64.getEncoder().encodeToString(password.toByteArray(StandardCharsets.UTF_8)), setOf(235), "SMTP LOGIN authentication", includeReply = false)
        }

        fun sendMail(sender: String, message: OutgoingEmail, senderName: String) {
            val cleanSender = mailbox(sender, "sender address")
            val cleanRecipient = mailbox(message.recipient, "recipient address")
            command("MAIL FROM:<$cleanSender>", setOf(250), "SMTP sender")
            command("RCPT TO:<$cleanRecipient>", setOf(250, 251), "SMTP recipient")
            command("DATA", setOf(354), "SMTP message data")
            val mime = buildMime(senderName, sender, message)
            writeRaw(dotStuff(mime) + "\r\n.\r\n")
            expect(readResponse(), setOf(250), "SMTP message delivery")
        }

        fun quit(): String? = try {
            command("QUIT", setOf(221), "SMTP session close")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }

        private fun wrapTls(base: Socket): SSLSocket {
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(base, host, port, true) as SSLSocket
            tls.soTimeout = READ_TIMEOUT_MS
            tls.startHandshake()
            return tls
        }

        private fun streams() {
            val current = socket ?: error("SMTP socket is unavailable")
            current.soTimeout = READ_TIMEOUT_MS
            input = BufferedInputStream(current.getInputStream())
            output = BufferedOutputStream(current.getOutputStream())
        }

        private data class Reply(val code: Int, val text: String)

        private fun command(line: String, accepted: Set<Int>, operation: String, includeReply: Boolean = true): Reply {
            writeRaw(line + "\r\n")
            val reply = readResponse()
            expect(reply, accepted, operation, includeReply)
            return reply
        }

        private fun writeRaw(value: String) {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            output?.write(bytes) ?: error("SMTP output is unavailable")
            output?.flush()
        }

        private fun readResponse(): Reply {
            val stream = input ?: error("SMTP input is unavailable")
            val lines = mutableListOf<String>()
            var code = -1
            repeat(MAX_REPLY_LINES) {
                val line = readAsciiLine(stream) ?: throw IllegalStateException("SMTP server closed the connection unexpectedly.")
                if (line.length < 3 || !line.take(3).all(Char::isDigit)) throw IllegalStateException("SMTP server returned an invalid response.")
                val currentCode = line.take(3).toInt()
                if (code == -1) code = currentCode
                if (currentCode != code) throw IllegalStateException("SMTP server returned an inconsistent response.")
                lines += line.take(4) // Do not retain or surface arbitrary server response text.
                if (line.length == 3 || line[3] != '-') return Reply(code, lines.joinToString(" "))
            }
            throw IllegalStateException("SMTP server response exceeded the allowed size.")
        }

        private fun expect(reply: Reply, accepted: Set<Int>, operation: String, includeReply: Boolean = true) {
            if (reply.code !in accepted) throw IllegalStateException("$operation failed (SMTP ${reply.code}).")
        }

        private fun sanitizeEhlo() = "localhost"
        override fun close() { runCatching { socket?.close() }; socket = null }

        companion object {
            private const val CONNECT_TIMEOUT_MS = 15_000
            private const val READ_TIMEOUT_MS = 20_000
            private const val MAX_REPLY_LINES = 100
        }
    }
}

/** Gmail API sender; OAuth token acquisition is injected and token values are never included in errors. */
class GmailApiEmailDeliveryProvider(
    private val settings: EmailProviderSettings,
    private val accessTokenProvider: suspend () -> String,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .build(),
) : EmailDeliveryProvider {
    override val kind: EmailProviderKind = EmailProviderKind.GMAIL_API

    override suspend fun send(message: OutgoingEmail): DeliveryReceipt {
        validateMessage(message)
        val token = try { accessTokenProvider() } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("Could not obtain a Gmail access token. Reconnect the Google account and try again.", e.safeCause())
        }
        if (token.isBlank() || token.any { it.isWhitespace() }) throw IllegalStateException("Gmail did not provide a valid access token.")
        val mime = buildMime(settings.senderName, settings.senderEmail.ifBlank { settings.gmailAccountEmail }, message)
        val rfc822 = Base64.getUrlEncoder().withoutPadding().encodeToString(mime.toByteArray(StandardCharsets.UTF_8))
        val payload = JSONObject().put("raw", rfc822).toString()
        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url("https://gmail.googleapis.com/gmail/v1/users/me/messages/send")
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val reason = safeGoogleError(body)
                        throw IllegalStateException("Gmail API delivery failed (HTTP ${response.code}${reason?.let { ": $it" }.orEmpty()}). Check account authorization and Gmail send access.")
                    }
                    val id = runCatching { JSONObject(body).optString("id").takeIf(String::isNotBlank) }.getOrNull()
                    DeliveryReceipt(id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is IllegalStateException && e.message.orEmpty().startsWith("Gmail API delivery failed")) throw e
                throw IllegalStateException("Gmail API delivery failed. Check network connectivity and account authorization.", e.safeCause())
            }
        }
    }

    private fun safeGoogleError(body: String): String? = runCatching {
        JSONObject(body).optJSONObject("error")?.optString("status")?.takeIf { it.matches(Regex("[A-Z_]{1,50}")) }
    }.getOrNull()
}

/** Convenience factory for configured SMTP or Gmail API delivery. */
class ConfiguredEmailProviderFactory(
    private val settings: EmailProviderSettings,
    private val gmailAccessTokenProvider: (suspend () -> String)? = null,
    private val httpClient: OkHttpClient? = null,
) : EmailProviderFactory {
    override fun create(kind: EmailProviderKind): EmailDeliveryProvider = when (kind) {
        EmailProviderKind.SMTP -> SmtpEmailDeliveryProvider(settings)
        EmailProviderKind.GMAIL_API -> {
            val tokenProvider = gmailAccessTokenProvider
                ?: throw IllegalStateException("A Gmail access-token provider must be configured before using Gmail API delivery.")
            if (httpClient == null) GmailApiEmailDeliveryProvider(settings, tokenProvider)
            else GmailApiEmailDeliveryProvider(settings, tokenProvider, httpClient)
        }
    }
}

private fun validateMessage(message: OutgoingEmail) {
    mailbox(message.recipient, "recipient address")
    require(message.subject.none { it == '\r' || it == '\n' }) { "Email subject must not contain line breaks." }
    require(message.recipientName.none { it == '\r' || it == '\n' }) { "Recipient name must not contain line breaks." }
}

private fun mailbox(value: String, label: String): String {
    val cleaned = value.trim()
    require(cleaned.isNotEmpty() && cleaned.none { it <= ' ' || it == '<' || it == '>' || it == '\r' || it == '\n' }) { "A valid $label is required." }
    require(cleaned.count { it == '@' } == 1 && cleaned.substringAfter('@').contains('.')) { "A valid $label is required." }
    return cleaned
}

private fun buildMime(senderName: String, senderAddress: String, message: OutgoingEmail): String {
    val from = mailbox(senderAddress, "sender address")
    val to = mailbox(message.recipient, "recipient address")
    val fromHeader = formatMailbox(senderName, from)
    val toHeader = formatMailbox(message.recipientName, to)
    val subject = encodeHeader(message.subject)
    val headers = "From: $fromHeader\r\nTo: $toHeader\r\nSubject: $subject\r\nMIME-Version: 1.0\r\n"
    return if (message.plainTextBody != null) {
        val boundary = "=_VoiceSip_${java.util.UUID.randomUUID().toString().replace("-", "") }"
        headers + "Content-Type: multipart/alternative; boundary=\"$boundary\"\r\n\r\n" +
            "--$boundary\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" +
            mimeBase64(message.plainTextBody) + "\r\n--$boundary\r\nContent-Type: text/html; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" +
            mimeBase64(message.htmlBody) + "\r\n--$boundary--\r\n"
    } else {
        headers + "Content-Type: text/html; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" + mimeBase64(message.htmlBody) + "\r\n"
    }
}

private fun formatMailbox(displayName: String, address: String): String = if (displayName.isBlank()) address else "${encodeHeader(displayName)} <$address>"

private fun encodeHeader(value: String): String {
    require(value.none { it == '\r' || it == '\n' }) { "Email headers must not contain line breaks." }
    val ascii = value.all { it.code in 32..126 }
    return if (ascii && !value.contains('"') && !value.contains('\\')) value
    else "=?UTF-8?B?${Base64.getEncoder().encodeToString(value.toByteArray(StandardCharsets.UTF_8))}?="
}

private fun mimeBase64(value: String): String = Base64.getMimeEncoder(76, "\r\n".toByteArray(StandardCharsets.US_ASCII))
    .encodeToString(value.toByteArray(StandardCharsets.UTF_8))

private fun dotStuff(value: String): String = value.replace("\r\n.", "\r\n..").let { if (it.startsWith('.')) ".$it" else it }

private fun readAsciiLine(input: InputStream): String? {
    val out = ByteArrayOutputStream()
    var previous = -1
    while (out.size() <= 4096) {
        val b = input.read()
        if (b < 0) return if (out.size() == 0) null else String(out.toByteArray(), StandardCharsets.US_ASCII)
        if (previous == '\r'.code && b == '\n'.code) {
            val bytes = out.toByteArray()
            return String(if (bytes.isNotEmpty() && bytes.last() == '\r'.toByte()) bytes.copyOf(bytes.size - 1) else bytes, StandardCharsets.US_ASCII)
        }
        out.write(b)
        previous = b
    }
    throw IllegalStateException("SMTP response line exceeded the allowed size.")
}

private fun Throwable.safeCause(): Throwable = when (this) {
    is java.net.SocketTimeoutException -> IllegalStateException("The connection timed out.")
    is java.net.UnknownHostException -> IllegalStateException("The configured server could not be reached.")
    else -> IllegalStateException("The underlying operation failed.")
}

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
