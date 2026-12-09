package io.github.sparkcyf.voicesipagent.app

import io.github.sparkcyf.voicesipagent.privileged.AudioMethod

/** Log views offered in Advanced settings. */
internal enum class LogFilter { ALL, AUDIO, PROBLEMS }

internal object AdvancedDiagnostics {
    private val audioMarkers = listOf("AI_CALL_", "call audio tap", "earpiece mute", "capture dead", "Gemini Live")
    private val problemMarkers = listOf("fail", "error", "dropped", "CAPTURE_DEAD", "capture dead", "timeout", "rejected")

    fun filter(lines: List<String>, filter: LogFilter): List<String> = when (filter) {
        LogFilter.ALL -> lines
        LogFilter.AUDIO -> lines.filter { line -> audioMarkers.any { line.contains(it, ignoreCase = true) } }
        LogFilter.PROBLEMS -> lines.filter { line -> problemMarkers.any { line.contains(it, ignoreCase = true) } }
    }

    /** Keeps only the per-call report lines, ready to paste into a bug report. */
    fun lastCallReport(lines: List<String>): List<String> {
        val reportLines = lines.filter { it.contains("AI_CALL_") }
        val lastId = Regex("callId=(\\S+)").findAll(reportLines.joinToString("\n")).lastOrNull()?.groupValues?.get(1)
            ?: return emptyList()
        return reportLines.filter { it.contains("callId=$lastId") }
    }

    fun methodName(method: Int): String = when (method) {
        AudioMethod.OFFICIAL -> "Call redirection"
        AudioMethod.LEGACY -> "Direct telephony"
        else -> "Automatic"
    }

    /** One line per audio capability, in the order a user would check them. */
    fun capabilityLines(direct: Boolean?, redirect: Boolean?, suppression: Boolean?): List<String> = listOf(
        "Direct telephony: ${mark(direct)}",
        "Call redirection: ${mark(redirect)}",
        "Handset mute: ${mark(suppression)}",
    )

    private fun mark(value: Boolean?) = when (value) { true -> "available"; false -> "unavailable"; null -> "unknown" }
}
