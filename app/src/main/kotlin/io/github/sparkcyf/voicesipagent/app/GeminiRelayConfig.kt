package io.github.sparkcyf.voicesipagent.app

import java.net.URI

/** Optional authenticated WebSocket relay; the Gemini API key remains on the relay host. */
internal data class GeminiRelayConfig(
    val httpsBaseUrl: String,
    val deviceId: String,
    val deviceToken: String,
) {
    override fun toString(): String = "GeminiRelayConfig(httpsBaseUrl=$httpsBaseUrl, deviceId=$deviceId, deviceToken=[redacted])"

    fun webSocketUrl(): String {
        val uri = URI(httpsBaseUrl.trim().trimEnd('/'))
        require(uri.scheme.equals("https", ignoreCase = true)) { "Gemini relay requires HTTPS/WSS" }
        require(!uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null) {
            "Invalid Gemini relay base URL"
        }
        require(deviceId.matches(Regex("[A-Za-z0-9_-]{1,64}")) && deviceToken.length >= 32) {
            "Invalid Gemini relay device credentials"
        }
        val path = uri.rawPath.orEmpty().trimEnd('/')
        return "wss://${uri.rawAuthority}$path/api/v1/devices/$deviceId/gemini/live"
    }
}
