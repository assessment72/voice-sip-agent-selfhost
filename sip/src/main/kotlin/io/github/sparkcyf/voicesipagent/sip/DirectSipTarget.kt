package io.github.sparkcyf.voicesipagent.sip

/** A validated SIP URI used as the network destination for a direct outbound trunk. */
class DirectSipTarget private constructor(
    val uri: String,
    val user: String?,
    val host: String,
    val port: Int,
) {
    companion object {
        /**
         * The built-in engine currently implements UDP + RTP only. Reject SIPS/TCP/TLS and
         * ambiguous SIP URI syntax instead of silently downgrading security or transport.
         */
        fun parse(value: String): DirectSipTarget {
            val raw = value.trim()
            require(raw.isNotEmpty() && raw == value.trim()) { "direct SIP URI is empty or malformed" }
            require(raw.startsWith("sip:", ignoreCase = true)) { "direct trunk supports sip: URIs only (UDP)" }
            require(raw.none { it.isWhitespace() } && '?' !in raw && '#' !in raw) { "direct SIP URI contains unsupported characters" }
            val authority = raw.substringAfter(':').substringBefore(';')
            val hostPort = authority.substringAfterLast('@')
            require(authority.count { it == '@' } <= 1) { "invalid direct SIP user/host" }
            if (hostPort.startsWith("[")) {
                val close = hostPort.indexOf(']')
                require(close > 1 && (close == hostPort.lastIndex ||
                    (hostPort[close + 1] == ':' && hostPort.substring(close + 2).toIntOrNull() != null))) {
                    "invalid direct SIP host or port"
                }
            } else if (hostPort.contains(':')) {
                require(hostPort.count { it == ':' } == 1 && hostPort.substringAfter(':').toIntOrNull() != null) {
                    "invalid direct SIP host or port"
                }
            }
            val parsed = SipUri.parse(raw) ?: throw IllegalArgumentException("invalid direct SIP URI")
            require(parsed.scheme == "sip") { "direct trunk supports sip: URIs only (UDP)" }
            require(parsed.host.isNotBlank() && validHost(parsed.host)) { "invalid direct SIP host" }
            require(parsed.user == null || (parsed.user.isNotBlank() && parsed.user.matches(USER))) { "invalid direct SIP user" }
            require(parsed.port == null || parsed.port in 1..65535) { "invalid direct SIP port" }
            require(parsed.params.keys.all { it == "transport" }) { "unsupported direct SIP URI parameter" }
            require(parsed.params["transport"]?.equals("udp", ignoreCase = true) != false) {
                "built-in direct trunk supports UDP only"
            }
            val userPart = parsed.user?.let { "$it@" }.orEmpty()
            val portPart = parsed.port?.let { ":$it" }.orEmpty()
            val uri = "sip:$userPart${parsed.host.lowercase()}$portPart" +
                (if (parsed.params.containsKey("transport")) ";transport=udp" else "")
            return DirectSipTarget(uri, parsed.user, parsed.host, parsed.port ?: 5060)
        }

        private val USER = Regex("^[A-Za-z0-9_.!~*'()+%+-]+$")
        private val HOST = Regex("^[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?$")
        private val IPV6 = Regex("^\\[[0-9A-Fa-f:.]+]$")

        private fun validHost(host: String): Boolean {
            if (IPV6.matches(host)) return true
            if (!HOST.matches(host) || host.length > 253) return false
            return host.split('.').all { it.isNotEmpty() && it.length <= 63 && !it.startsWith('-') && !it.endsWith('-') }
        }
    }
}
