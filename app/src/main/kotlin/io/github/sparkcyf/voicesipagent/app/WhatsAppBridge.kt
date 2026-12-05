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

const val DEFAULT_WHAUTO_ENDPOINT = "https://orthopedic-clinic-dr-anwar-r3bijdsly-assessment72s-projects.vercel.app/api/whatsapp/whauto"
private const val PREFS = "whatsapp_bridge"
private const val QUEUE_KEY = "queue"
private const val SEEN_KEY = "seen"
private const val LOCAL_REPLIES_KEY = "local_replies"
private const val PAUSED_KEY = "paused_chats"
private const val LAST_SUCCESS_KEY = "last_success_at"
private const val LAST_ERROR_KEY = "last_error"
private const val CONNECTED_KEY = "connected"
private const val MAX_QUEUE = 100
private const val MAX_SEEN = 300
private const val RETRY_DELAY_MS = 30_000L
private const val LOCAL_REPLY_COOLDOWN_MS = 5 * 60_000L
private const val LOCAL_REPLY_MAX_ATTEMPTS = 3
private const val LOCAL_REPLY_RETRY_DELAY_MS = 1_000L

private class PendingReply(
    val action: Notification.Action,
    val conversation: String,
    val receivedAt: Long,
    val handoff: Boolean,
)

private class ServerReply(val text: String, val handoff: Boolean)

private fun isOutsideHours(settings: GatewaySettings, at: Long): Boolean {
    if (!settings.whatsappHoursEnabled) return false
    val time = java.util.Calendar.getInstance().apply { timeInMillis = at }
    return !WhatsAppRules.isOpen(
        time.get(java.util.Calendar.DAY_OF_WEEK),
        time.get(java.util.Calendar.HOUR_OF_DAY) * 60 + time.get(java.util.Calendar.MINUTE),
        settings.whatsappOpenTime, settings.whatsappCloseTime, settings.whatsappClosedDays,
    )
}

private class WhatsAppDeliveryException(
    val retryable: Boolean,
    val category: String,
    detail: String,
    val status: Int = 0,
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
    // An HTTP answer decides by itself: WhatsAppDeliveryException is an IOException, so it must
    // be checked first or a rejected key (401) would be retried forever.
    (error as? WhatsAppDeliveryException)?.retryable ?: errorChain(error).any { it is IOException }

private fun isAuthError(error: Throwable) =
    error is WhatsAppDeliveryException && WhatsAppReplyPolicy.isAuthStatus(error.status)

private fun Request.Builder.whatsAppAuth(token: String) = apply {
    if (token.isNotBlank()) {
        header(WhatsAppReplyPolicy.SECRET_HEADER, token.trim())
        header("X-Voicx-WhatsApp-Token", token.trim())
    }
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

    /** Chats handed to staff: no automatic reply until the pause expires or is lifted. */
    fun pause(conversation: String, name: String) = synchronized(lock) {
        val next = pausedWithout(conversation)
        next.put(JSONObject().put("key", conversation).put("name", name)
            .put("until", System.currentTimeMillis() + WhatsAppRules.HANDOFF_PAUSE_MS))
        while (next.length() > MAX_QUEUE) next.remove(0)
        write(PAUSED_KEY, next)
    }

    fun resume(conversation: String) = synchronized(lock) { write(PAUSED_KEY, pausedWithout(conversation)) }

    fun resumeAll() = synchronized(lock) { write(PAUSED_KEY, JSONArray()) }

    fun isPaused(conversation: String) = pausedChats().any { it.first == conversation }

    /** Pairs of conversation key and contact name. */
    fun pausedChats(): List<Pair<String, String>> = synchronized(lock) {
        val all = readArray(PAUSED_KEY)
        (0 until all.length()).mapNotNull { all.optJSONObject(it) }
            .filter { it.optLong("until") > System.currentTimeMillis() }
            .map { it.optString("key") to it.optString("name") }
    }

    private fun pausedWithout(conversation: String): JSONArray {
        val old = readArray(PAUSED_KEY)
        val next = JSONArray()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (item.optString("key") != conversation && item.optLong("until") > System.currentTimeMillis()) next.put(item)
        }
        return next
    }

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

    /** Set while the listener is alive, so saved settings flush the pending queue at once. */
    @Volatile internal var drainHook: (() -> Unit)? = null

    fun retryPending() { drainHook?.invoke() }

    /** Verifies URL and key with an empty POST, which never creates a clinic message. */
    fun testConnection(context: Context, endpoint: String, token: String): String {
        val url = endpoint.trim()
        require(url.startsWith("https://", ignoreCase = true)) { "HTTPS required" }
        val request = Request.Builder().url(url)
            .post("{}".toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Accept", "application/json").whatsAppAuth(token).build()
        try {
            diagnosticHttp.newCall(request).execute().use { response ->
                if (!WhatsAppReplyPolicy.testPassed(response.code)) {
                    val hint = if (WhatsAppReplyPolicy.isAuthStatus(response.code)) " (المفتاح مرفوض)" else ""
                    throw WhatsAppDeliveryException(
                        WhatsAppReplyPolicy.isRetryableStatus(response.code), "HTTP", "HTTP ${response.code}$hint", response.code,
                    )
                }
                WhatsAppBridgeStore(context).saveSuccess()
                retryPending()
                return "HTTP ${response.code}"
            }
        } catch (e: Exception) {
            val detail = describeWhatsAppError(e)
            WhatsAppBridgeStore(context).saveFailure(detail)
            throw IOException(detail, e)
        }
    }
}

class WhatsAppNotificationListenerService : NotificationListenerService() {
    private val serviceJob = SupervisorJob()
    private val networkScope = CoroutineScope(serviceJob + Dispatchers.IO)
    private val localReplyScope = CoroutineScope(serviceJob + Dispatchers.IO.limitedParallelism(2))
    private val pendingActions = java.util.concurrent.ConcurrentHashMap<String, PendingReply>()
    private val sentTexts = java.util.concurrent.ConcurrentHashMap<String, Long>()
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
        WhatsAppBridge.drainHook = ::drainQueue
        drainQueue()
    }

    override fun onListenerConnected() {
        AppLog.i("WhatsApp notification listener connected")
        drainQueue()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!WhatsAppReplyPolicy.isAllowedApp(sbn.packageName, personal = true, business = true)) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val settings = SettingsStore(this).load()
        if (!settings.whatsappEnabled && !settings.whatsappLocalRepliesEnabled) return
        if (!WhatsAppReplyPolicy.isAllowedApp(sbn.packageName, settings.whatsappAllowPersonal, settings.whatsappAllowBusiness)) return
        val data = extract(sbn) ?: return
        // WhatsApp re-posts the notification with our own reply in it; answering that would loop.
        if (isOwnReply(data.optString("messageText"))) return
        val id = data.optString("id")
        if (store.hasSeen(id)) return
        store.markSeen(id)
        val sender = data.optString("senderName")
        val group = if (data.isNull("groupName")) "" else data.optString("groupName")
        if (WhatsAppRules.isExcluded(sender, settings.whatsappExcluded) ||
            group.isNotBlank() && WhatsAppRules.isExcluded(group, settings.whatsappExcluded)
        ) {
            AppLog.i("WhatsApp message ignored: excluded contact")
            return
        }
        val serverReplies = WhatsAppReplyPolicy.serverReplies(settings.whatsappEnabled, settings.whatsappRepliesEnabled)
        val autoReply = serverReplies || settings.whatsappLocalRepliesEnabled
        val conversation = sha256(sbn.key)
        val muted = group.isNotBlank() && !settings.whatsappReplyInGroups || store.isPaused(conversation)
        val handoff = !muted && autoReply && settings.whatsappHandoffEnabled &&
            WhatsAppRules.needsHuman(data.optString("messageText"))
        if (handoff) handToStaff(conversation, sender)
        if (muted) {
            AppLog.i("WhatsApp message received (no auto reply: group or chat waiting for staff)")
        } else {
            val action = findReplyAction(sbn.notification)
            if (action == null) {
                AppLog.w("WhatsApp auto reply unavailable: notification has no Reply action")
            } else {
                pendingActions.values.removeAll { !WhatsAppReplyPolicy.isFresh(it.receivedAt, System.currentTimeMillis()) }
                pendingActions[id] = PendingReply(action, conversation, System.currentTimeMillis(), handoff)
            }
            AppLog.i("WhatsApp message received (reply by ${if (serverReplies) "server" else "local settings"})")
            if (!serverReplies && autoReply) replyLocally(settings, id)
        }
        if (settings.whatsappEnabled) {
            data.put("conversation", conversation).put("noReply", muted)
            store.enqueue(data)
            drainQueue()
        }
    }

    private fun handToStaff(conversation: String, sender: String) {
        store.pause(conversation, sender)
        AppLog.i("WhatsApp chat handed to staff")
        showReply(sender, "هذه المحادثة تحتاج موظفاً. توقف الرد الآلي لها 12 ساعة.")
        GatewayRuntime.get(this).onAdminAlert?.invoke("🙋 محادثة WhatsApp تحتاج موظفاً: $sender. توقف الرد الآلي لها 12 ساعة (/whatsapp_resume للاستئناف).")
    }

    /** Sends a fixed text (handoff, outside hours or local), limited per conversation by a cooldown. */
    private fun replyLocally(settings: GatewaySettings, id: String) {
        val pending = pendingActions[id] ?: return
        if (!WhatsAppReplyPolicy.isFresh(pending.receivedAt, System.currentTimeMillis())) return
        if (!pending.handoff && store.isPaused(pending.conversation)) return
        val reply = when {
            pending.handoff -> WhatsAppRules.HANDOFF_TEXT
            isOutsideHours(settings, pending.receivedAt) -> settings.whatsappOutsideHoursText
            settings.whatsappLocalRepliesEnabled -> settings.whatsappLocalReplyText
            else -> return
        }.trim()
        if (reply.isBlank()) {
            AppLog.w("WhatsApp local reply skipped: reply text is empty")
            return
        }
        // The handoff notice is always sent: it is the last automatic message of the chat.
        if (!store.claimLocalReply(pending.conversation) && !pending.handoff) {
            AppLog.i("WhatsApp local reply skipped: this chat was answered recently")
            return
        }
        pendingActions.remove(id)
        localReplyScope.launch {
            var sent = false
            try {
                sent = sendReplyWithRetry(pending.action, reply, "local")
            } finally {
                // A failed/cancelled attempt must not suppress a later notification.
                if (!sent) store.clearLocalReplyClaim(pending.conversation)
            }
        }
    }

    private fun handleServerReply(settings: GatewaySettings, message: JSONObject, reply: ServerReply) {
        if (message.optBoolean("noReply")) return
        val id = message.optString("id")
        val pending = pendingActions[id]
        val conversation = message.optString("conversation")
        val alreadyHanded = pending?.handoff == true
        if (!alreadyHanded && store.isPaused(conversation)) {
            pendingActions.remove(id)
            return
        }
        when {
            settings.whatsappHandoffEnabled && reply.handoff -> {
                if (!alreadyHanded) handToStaff(conversation, message.optString("senderName"))
                deliverServerReply(message, reply.text.ifBlank { WhatsAppRules.HANDOFF_TEXT })
            }
            // Detected on the phone only (older server): send the safe handoff text instead.
            alreadyHanded -> replyLocally(settings, id)
            pending != null && isOutsideHours(settings, pending.receivedAt) -> replyLocally(settings, id)
            reply.text.isNotBlank() -> deliverServerReply(message, reply.text)
            else -> replyLocally(settings, id)
        }
    }

    /** Sends the server's answer to the customer; falls back to an owner notification. */
    private fun deliverServerReply(message: JSONObject, reply: String) {
        val pending = pendingActions.remove(message.optString("id"))
        val sender = message.optString("senderName")
        if (pending == null || !WhatsAppReplyPolicy.isFresh(pending.receivedAt, System.currentTimeMillis())) {
            AppLog.w("WhatsApp server reply not sent: reply action expired; shown as notification")
            showReply(sender, reply)
            return
        }
        localReplyScope.launch {
            if (!sendReplyWithRetry(pending.action, reply, "server")) showReply(sender, reply)
        }
    }

    private fun isOwnReply(text: String): Boolean {
        val now = System.currentTimeMillis()
        sentTexts.values.removeAll { now - it > LOCAL_REPLY_COOLDOWN_MS }
        return sentTexts.containsKey(text.trim())
    }

    private fun findReplyAction(notification: Notification): Notification.Action? {
        fun Array<Notification.Action>.replyable() =
            firstOrNull { action -> action.remoteInputs?.any { it.allowFreeFormInput } == true }
        return notification.actions?.replyable()
            ?: Notification.WearableExtender(notification).actions.toTypedArray().replyable()
    }

    private fun sendReply(action: Notification.Action, reply: String, source: String): Boolean {
        val inputs = action.remoteInputs ?: return false
        val intent = Intent()
        val results = Bundle().apply {
            inputs.filterNot { it.isDataOnly }.forEach { putCharSequence(it.resultKey, reply) }
        }
        if (results.isEmpty()) return false
        RemoteInput.addResultsToIntent(inputs, intent, results)
        try {
            sentTexts[reply.trim()] = System.currentTimeMillis()
            action.actionIntent.send(this, 0, intent)
            AppLog.i("WhatsApp $source reply sent")
            return true
        } catch (_: PendingIntent.CanceledException) {
            AppLog.w("WhatsApp $source reply deferred: reply action canceled")
            return false
        } catch (error: Exception) {
            AppLog.w("WhatsApp $source reply failed: ${error.javaClass.simpleName}")
            return false
        }
    }

    private suspend fun sendReplyWithRetry(action: Notification.Action, reply: String, source: String): Boolean {
        repeat(LOCAL_REPLY_MAX_ATTEMPTS) { attempt ->
            if (!currentCoroutineContext().isActive) return false
            if (sendReply(action, reply, source)) return true
            if (attempt < LOCAL_REPLY_MAX_ATTEMPTS - 1) delay(LOCAL_REPLY_RETRY_DELAY_MS)
        }
        AppLog.w("WhatsApp $source reply failed after $LOCAL_REPLY_MAX_ATTEMPTS attempts")
        return false
    }

    private fun extract(sbn: StatusBarNotification): JSONObject? {
        val notification = sbn.notification
        val extras = notification.extras ?: Bundle()
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        val last = style?.messages?.lastOrNull()
        // In MessagingStyle a message without a person was written by the phone owner.
        if (last != null && last.person == null) return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val sender = last?.person?.name?.toString()?.trim().orEmpty().ifBlank { title }
        val text = (last?.text ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (sender.isBlank() || text.isBlank()) return null
        val group = if (style?.isGroupConversation == true) style.conversationTitle?.toString()?.trim().orEmpty() else ""
        // The message time keeps a repeated text ("ok") distinct from a re-posted notification.
        val time = last?.timestamp ?: notification.`when`
        val stable = sha256(listOf(sbn.key, sender, text, group, time.toString()).joinToString("\u0000"))
        return JSONObject().apply {
            put("id", stable)
            put("senderName", sender)
            put("messageText", text)
            put("groupName", group.ifBlank { null } ?: JSONObject.NULL)
            put("receivedAt", sbn.postTime)
            put("source", "voicx-android")
            put("app", WhatsAppReplyPolicy.appName(sbn.packageName))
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
                            if (settings.whatsappRepliesEnabled) {
                                handleServerReply(settings, message, reply)
                            }
                        } catch (e: Exception) {
                            val detail = describeWhatsAppError(e)
                            store.saveFailure(detail)
                            AppLog.w("WhatsApp bridge delivery deferred: $detail")
                            notifyAdminError(detail)
                            if (settings.whatsappRepliesEnabled) replyLocally(settings, id)
                            // A wrong key fails every message: keep the queue and wait for new settings.
                            if (isAuthError(e)) return@launch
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
                "إن كان الخطأ 401 فصحّح مفتاح الاتصال في الإعدادات."
        )
    }

    private fun send(settings: GatewaySettings, message: JSONObject): ServerReply {
        val payload = JSONObject(message.toString()).apply {
            remove("conversation")
            remove("noReply")
            put("sender", optString("senderName"))
            put("message", optString("messageText"))
            if (!has("app")) put("app", "WhatsApp")
            if (!isNull("groupName")) {
                put("group", optString("groupName"))
                put("group_name", optString("groupName"))
            } else {
                remove("groupName")
            }
        }
        val requestBuilder = Request.Builder().url(settings.whatsappEndpoint)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Accept", "application/json").whatsAppAuth(settings.whatsappToken)
        http.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw WhatsAppDeliveryException(
                    WhatsAppReplyPolicy.isRetryableStatus(response.code), "HTTP", "HTTP ${response.code}", response.code,
                )
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return ServerReply("", false)
            return try {
                JSONObject(body).let { ServerReply(it.optString("reply").trim(), it.optBoolean("handoff")) }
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
        getSystemService(NotificationManager::class.java).notify((sender + reply).hashCode(), notification)
    }

    private fun createReplyChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(REPLY_CHANNEL, "WhatsApp clinic replies", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    override fun onDestroy() {
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        WhatsAppBridge.drainHook = null
        serviceJob.cancel(); pendingActions.clear()
        http.dispatcher.cancelAll(); http.connectionPool.evictAll(); super.onDestroy()
    }

    companion object {
        private const val REPLY_CHANNEL = "whatsapp_replies"
        private const val ERROR_ALERT_COOLDOWN_MS = 5 * 60_000L
        private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
