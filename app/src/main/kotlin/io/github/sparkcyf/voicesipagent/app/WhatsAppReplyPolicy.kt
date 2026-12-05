package io.github.sparkcyf.voicesipagent.app

/** Pure rules of the WhatsApp auto-reply, kept free of Android types so they can be unit tested. */
internal object WhatsAppReplyPolicy {
    /** Header checked by the clinic server (/api/whatsapp/whauto). */
    const val SECRET_HEADER = "x-whatsapp-webhook-secret"

    /** A server reply older than this is only shown to the owner, never sent to the customer. */
    const val MAX_REPLY_AGE_MS = 10 * 60_000L

    const val PERSONAL_PACKAGE = "com.whatsapp"
    const val BUSINESS_PACKAGE = "com.whatsapp.w4b"

    fun isAllowedApp(packageName: String, personal: Boolean, business: Boolean) =
        packageName == PERSONAL_PACKAGE && personal || packageName == BUSINESS_PACKAGE && business

    fun appName(packageName: String) = if (packageName == BUSINESS_PACKAGE) "WhatsApp Business" else "WhatsApp"

    fun isRetryableStatus(code: Int) = code == 408 || code == 429 || code >= 500

    fun isAuthStatus(code: Int) = code == 401 || code == 403

    /** The test POSTs an empty object: the server checks the key first, then rejects the body (400). */
    fun testPassed(code: Int) = code in 200..299 || code == 400

    /** True when the server owns the reply, so the local text is only a fallback. */
    fun serverReplies(bridgeEnabled: Boolean, sendServerReplies: Boolean) = bridgeEnabled && sendServerReplies

    fun isFresh(receivedAt: Long, now: Long) = now - receivedAt <= MAX_REPLY_AGE_MS
}
