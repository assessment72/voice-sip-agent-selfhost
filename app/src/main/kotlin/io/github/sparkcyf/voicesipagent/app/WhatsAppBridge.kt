package io.github.sparkcyf.voicesipagent.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.provider.Settings
import android.app.RemoteInput
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val WHATSAPP_PACKAGE = "com.whatsapp"
const val DEFAULT_WHAUTO_ENDPOINT = "https://orthopedic-clinic-dr-anwar-r3bijdsly-assessment72s-projects.vercel.app/api/whatsapp/whauto"
private const val PREFS = "whatsapp_bridge"
private const val QUEUE_KEY = "queue"
private const val SEEN_KEY = "seen"
private const val LOCAL_REPLIES_KEY = "local_replies"
private const val LAST_SUCCESS_KEY = "last_success_at"
private const val LAST_ERROR_KEY = "last_error"
private const val CONNECTED_KEY = "connected"
private const val MAX_QUEUE = 100
private const val MAX_SEEN = 300
private const val RETRY_DELAY_MS = 30_000L
private const val LOCAL_REPLY_COOLDOWN_MS = 5 * 60_000L
private const val LOCAL_REPLY_MAX_ATTEMPTS = 3
private const val LOCAL_REPLY_RETRY_DELAY_MS = 1_000L

private class WhatsAppDeliveryException(
    val retryable: Boolean,
    val category: String,
    detail: String,
) : IOException(detail)

private fun errorChain(error: Throwable): List<Throwable> = buildList {
    val seen = HashSet<Throwable>()
    var current: Throwable? = error
    while (current != null && seen.add(current)) {
        add(current)
        current = current.cause
    }
}

/** Safe diagnostic text: types and HTTP status only; never endpoint, token or message data. */
private fun describeWhatsAppError(error: Throwable): String {
    val chain = errorChain(error)
    val primary = chain.first()
    val cause = chain.drop(1).firstOrNull()
    val base = when (primary) {
        is WhatsAppDeliveryException -> "${primary.category}: ${primary.message ?: "request failed"}"
        is UnknownHostException -> "DNS lookup failed"
        is SocketTimeoutException -> "network timeout"
        is ConnectException -> "connection failed"
        is IOException -> "network I/O failure"
        is IllegalArgumentException -> "invalid endpoint configuration"
        else -> "unexpected ${primary.javaClass.simpleName}"
    }
    return if (cause == null) base else "$base (cause=${cause.javaClass.simpleName})"
}

private fun isRetryableWhatsAppError(error: Throwable): Boolean =
    errorChain(error).any {
        it is WhatsAppDeliveryException && it.retryable ||
            it is UnknownHostException || it is SocketTimeoutException ||
            it is ConnectException || it is IOException
    }

class WhatsAppBridgeStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Any()

    fun enqueue(message: JSONObject) = synchronized(lock) {
        val queue = readArray(QUEUE_KEY)
        if ((0 until queue.length()).any { queue.optJSONObject(it)?.optString("id") == message.optString("id") }) return
        queue.put(message)
        while (queue.length() > MAX_QUEUE) queue.remove(0)
        write(QUEUE_KEY, queue)
    }

    fun snapshot(): List<JSONObject> = synchronized(lock) {
        val queue = readArray(QUEUE_KEY)
        (0 until queue.length()).mapNotNull { queue.optJSONObject(it) }
    }

    fun remove(id: String) = synchronized(lock) {
        val old = readArray(QUEUE_KEY)
        val next = JSONArray()
        for (i in 0 until old.length()) if (old.optJSONObject(i)?.optString("id") != id) next.put(old.get(i))
        write(QUEUE_KEY, next)
    }

    fun hasSeen(id: String) = synchronized(lock) {
        val seen = readArray(SEEN_KEY)
        (0 until seen.length()).any { seen.optString(it) == id }
    }

    fun markSeen(id: String) = synchronized(lock) {
        val seen = readArray(SEEN_KEY)
        if ((0 until seen.length()).any { seen.optString(it) == id }) return
        seen.put(id)
        while (seen.length() > MAX_SEEN) seen.remove(0)
        write(SEEN_KEY, seen)
    }

    /** Claims a notification for local reply, preventing WhatsApp updates from causing loops. */
    fun claimLocalReply(id: String, now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val replies = readArray(LOCAL_REPLIES_KEY)
        val recent = (0 until replies.length()).any {
            val item = replies.optJSONObject(it)
            item?.optString("id") == id && now - item.optLong("at") < LOCAL_REPLY_COOLDOWN_MS
        }
        if (recent) return false
        replies.put(JSONObject().put("id", id).put("at", now))
        while (replies.length() > MAX_SEEN) replies.remove(0)
        write(LOCAL_REPLIES_KEY, replies)
        true
    }

    fun clearLocalReplyClaim(id: String) = synchronized(lock) {
        val old = readArray(LOCAL_REPLIES_KEY)
        val next = JSONArray()
        for (i in 0 until old.length()) if (old.optJSONObject(i)?.optString("id") != id) next.put(old.get(i))
        write(LOCAL_REPLIES_KEY, next)
    }

    fun pendingCount() = snapshot().size

    fun saveSuccess(at: Long = System.currentTimeMillis()) = synchronized(lock) {
        prefs.edit().putBoolean(CONNECTED_KEY, true).putLong(LAST_SUCCESS_KEY, at)
            .putString(LAST_ERROR_KEY, "").apply()
    }

    fun saveFailure(error: String) = synchronized(lock) {
        prefs.edit().putBoolean(CONNECTED_KEY, false)
            .putString(LAST_ERROR_KEY, error.take(160)).apply()
    }

    fun status(): WhatsAppBridgeStatus = synchronized(lock) {
        WhatsAppBridgeStatus(
            connected = prefs.getBoolean(CONNECTED_KEY, false),
            lastSuccessAt = prefs.getLong(LAST_SUCCESS_KEY, 0L),
            lastError = prefs.getString(LAST_ERROR_KEY, "").orEmpty(),
        )
    }

    private fun readArray(key: String) = runCatching { JSONArray(prefs.getString(key, "[]")) }.getOrDefault(JSONArray())
    private fun write(key: String, value: JSONArray) { prefs.edit().putString(key, value.toString()).apply() }
}

data class WhatsAppBridgeStatus(
    val connected: Boolean,
    val lastSuccessAt: Long,
    val lastError: String,
)

object WhatsAppBridge {
    private val diagnosticHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()

    fun notificationAccessEnabled(context: Context): Boolean = runCatching {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        enabled.split(':').mapNotNull { ComponentName.unflattenFromString(it) }.any { it.packageName == context.packageName }
    }.getOrDefault(false)

    fun openNotificationAccessSettings(context: Context) = runCatching {
        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun pendingCount(context: Context) = WhatsAppBridgeStore(context).pendingCount()

    fun readStatus(context: Context) = WhatsAppBridgeStore(context).status()

    fun requestRebind(context: Context) {
        NotificationListenerService.requestRebind(
            ComponentName(context, WhatsAppNotificationListenerService::class.java),
        )
    }

    /** GET is used for diagnostics so the test never creates a clinic message. */
    fun testConnection(context: Context, endpoint: String, token: String): String {
        val url = endpoint.trim()
        require(url.startsWith("https://", ignoreCase = true)) { "HTTPS required" }
        val request = Request.Builder().url(url).get().header("Accept", "application/json").apply {
            if (token.isNotBlank()) header("X-Voicx-WhatsApp-Token", token)
        }.build()
        try {
            diagnosticHttp.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val retryable = response.code == 408 || response.code == 429 || response.code >= 500
                    throw WhatsAppDeliveryException(retryable, "HTTP", "HTTP ${response.code}")
                }
                WhatsAppBridgeStore(context).saveSuccess()
                return "HTTP ${response.code}"
            }
        } catch (e: Exception) {
            WhatsAppBridgeStore(context).saveFailure(describeWhatsAppError(e))
            throw e
        }
    }
}

class WhatsAppNotificationListenerService : NotificationListenerService() {
    private val serviceJob = SupervisorJob()
    private val networkScope = CoroutineScope(serviceJob + Dispatchers.IO)
    private val localReplyScope = CoroutineScope(serviceJob + Dispatchers.IO.limitedParallelism(2))
    private val inFlightReplies = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private lateinit var store: WhatsAppBridgeStore
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private lateinit var connectivity: ConnectivityManager
    private val draining = AtomicBoolean(false)
    private val retryScheduled = AtomicBoolean(false)
    private var lastErrorAlertAt = 0L
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { drainQueue() }
    }

    override fun onCreate() {
        super.onCreate()
        store = WhatsAppBridgeStore(this)
        connectivity = getSystemService(ConnectivityManager::class.java)
        runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }
        createReplyChannel()
        drainQueue()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != WHATSAPP_PACKAGE) return
        val settings = SettingsStore(this).load()
        if (!settings.whatsappEnabled && !settings.whatsappLocalRepliesEnabled) return
        val data = extract(sbn) ?: return
        val id = data.optString("id")
        if (settings.whatsappLocalRepliesEnabled) {
            val action = findReplyAction(sbn.notification)
            val reply = settings.whatsappLocalReplyText.trim()
            when {
                reply.isBlank() -> AppLog.w("WhatsApp local reply skipped: reply text is empty")
                action == null -> AppLog.w(
                    "WhatsApp local reply skipped: no text Reply action (actions=${sbn.notification.actions?.size ?: 0})",
                )
                inFlightReplies.add(id) && store.claimLocalReply(id) -> {
                    localReplyScope.launch {
                        var sent = false
                        try {
                            sent = sendLocalReplyWithRetry(action, reply)
                        } finally {
                            // A failed/cancelled attempt must not suppress a later notification.
                            if (!sent) store.clearLocalReplyClaim(id)
                            inFlightReplies.remove(id)
                        }
                    }
                }
                else -> inFlightReplies.remove(id)
            }
        }
        if (settings.whatsappEnabled) {
            if (store.hasSeen(id)) return
            store.markSeen(id)
            store.enqueue(data)
            drainQueue()
        }
    }

    private fun findReplyAction(notification: Notification): Notification.Action? =
        notification.actions?.firstOrNull { action ->
            action.remoteInputs?.any { !it.isDataOnly } == true
        }

    private fun sendLocalReply(action: Notification.Action, reply: String): Boolean {
        val inputs = action.remoteInputs ?: return false
        val intent = Intent()
        val results = Bundle().apply {
            inputs.filterNot { it.isDataOnly }.forEach { putCharSequence(it.resultKey, reply) }
        }
        if (results.isEmpty()) return false
        RemoteInput.addResultsToIntent(inputs, intent, results)
        try {
            action.actionIntent.send(this, 0, intent)
            AppLog.i("WhatsApp local reply sent")
            return true
        } catch (_: PendingIntent.CanceledException) {
            AppLog.w("WhatsApp local reply deferred: reply action canceled")
            return false
        } catch (error: Exception) {
            AppLog.w("WhatsApp local reply failed: ${error.javaClass.simpleName}")
            return false
        }
    }

    private suspend fun sendLocalReplyWithRetry(action: Notification.Action, reply: String): Boolean {
        repeat(LOCAL_REPLY_MAX_ATTEMPTS) { attempt ->
            if (!currentCoroutineContext().isActive) return false
            if (sendLocalReply(action, reply)) return true
            if (attempt < LOCAL_REPLY_MAX_ATTEMPTS - 1) delay(LOCAL_REPLY_RETRY_DELAY_MS)
        }
        AppLog.w("WhatsApp local reply failed after $LOCAL_REPLY_MAX_ATTEMPTS attempts")
        return false
    }

    private fun extract(sbn: StatusBarNotification): JSONObject? {
        val extras = sbn.notification.extras ?: Bundle()
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (title.isBlank() || text.isBlank()) return null
        val group = extras.getCharSequence("android.subText")?.toString()?.trim().orEmpty()
            .takeIf { it.isNotBlank() && it != title }
        val stable = sha256(listOf(sbn.key, title, text, group.orEmpty()).joinToString("\u0000"))
        return JSONObject().apply {
            put("id", stable)
            put("senderName", title)
            put("messageText", text)
            put("groupName", group ?: JSONObject.NULL)
            put("receivedAt", sbn.postTime)
            put("source", "voicx-android")
        }
    }

    private fun drainQueue() {
        if (!draining.compareAndSet(false, true)) return
        networkScope.launch {
            try {
                val settings = SettingsStore(this@WhatsAppNotificationListenerService).load()
                if (!settings.whatsappEnabled) return@launch
                // Re-read after each successful batch so messages arriving during a drain are not
                // left behind, while a network failure still stops retries until the next signal.
                while (true) {
                    val messages = store.snapshot()
                    if (messages.isEmpty()) break
                    var retryableFailure = false
                    var delivered = false
                    for (message in messages) {
                        val id = message.optString("id")
                        try {
                            val reply = send(settings, message)
                            store.remove(id)
                            store.saveSuccess()
                            delivered = true
                            if (reply.isNotBlank() && settings.whatsappRepliesEnabled) {
                                showReply(message.optString("senderName"), reply)
                            }
                        } catch (e: Exception) {
                            val detail = describeWhatsAppError(e)
                            store.saveFailure(detail)
                            AppLog.w("WhatsApp bridge delivery deferred: $detail")
                            notifyAdminError(detail)
                            if (isRetryableWhatsAppError(e)) {
                                retryableFailure = true
                                break
                            }
                            // Keep the failed item for inspection/retry, but do not let one
                            // malformed or rejected item block the rest of the queue.
                        }
                    }
                    if (retryableFailure) {
                        scheduleRetry()
                        break
                    }
                    // Every remaining item failed permanently; avoid a tight loop. A later
                    // network callback, settings change or explicit retry can try them again.
                    if (!delivered) break
                }
            } finally {
                draining.set(false)
            }
        }
    }

    private fun scheduleRetry() {
        if (!retryScheduled.compareAndSet(false, true)) return
        networkScope.launch {
            delay(RETRY_DELAY_MS)
            retryScheduled.set(false)
            drainQueue()
        }
    }

    private fun notifyAdminError(detail: String) {
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (now - lastErrorAlertAt < ERROR_ALERT_COOLDOWN_MS) return
            lastErrorAlertAt = now
        }
        val pending = runCatching { store.pendingCount() }.getOrDefault(-1)
        GatewayRuntime.get(this).onAdminAlert?.invoke(
            "⚠️ خطأ جسر WhatsApp\n" +
                "السبب: $detail\n" +
                "الرسائل المعلقة: $pending\n" +
                "سيُعاد الإرسال عند عودة الاتصال."
        )
    }

    private fun send(settings: GatewaySettings, message: JSONObject): String {
        val payload = JSONObject(message.toString()).apply {
            put("sender", optString("senderName"))
            put("message", optString("messageText"))
            put("group", opt("groupName"))
        }
        val requestBuilder = Request.Builder().url(settings.whatsappEndpoint)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Accept", "application/json")
        if (settings.whatsappToken.isNotBlank()) requestBuilder.header("X-Voicx-WhatsApp-Token", settings.whatsappToken)
        http.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                val retryable = response.code == 408 || response.code == 429 || response.code >= 500
                throw WhatsAppDeliveryException(retryable, "HTTP", "HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return ""
            return try {
                JSONObject(body).optString("reply").trim()
            } catch (e: Exception) {
                throw WhatsAppDeliveryException(false, "invalid server response", "invalid JSON")
            }
        }
    }

    private fun showReply(sender: String, reply: String) {
        val notification = NotificationCompat.Builder(this, REPLY_CHANNEL)
            .setSmallIcon(R.drawable.ic_gateway)
            .setContentTitle("رد العيادة${if (sender.isBlank()) "" else " — $sender"}")
            .setContentText(reply)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reply))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        getSystemService(NotificationManager::class.java).notify(reply.hashCode(), notification)
    }

    private fun createReplyChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(REPLY_CHANNEL, "WhatsApp clinic replies", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    override fun onDestroy() {
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        serviceJob.cancel(); inFlightReplies.clear()
        http.dispatcher.cancelAll(); http.connectionPool.evictAll(); super.onDestroy()
    }

    companion object {
        private const val REPLY_CHANNEL = "whatsapp_replies"
        private const val ERROR_ALERT_COOLDOWN_MS = 5 * 60_000L
        private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
