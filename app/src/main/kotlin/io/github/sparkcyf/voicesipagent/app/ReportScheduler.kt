package io.github.sparkcyf.voicesipagent.app

import android.content.Context
import java.time.Instant
import java.time.ZoneId

internal enum class ReportAction { SEND, INITIALIZE }

internal data class ReportDue(val period: ReportPeriod, val range: ReportRange, val action: ReportAction)

/** Decides which automatic reports are due. Pure, so it can be unit-tested without a device. */
internal object ReportSchedulePolicy {
    const val SEND_HOUR = 8

    /**
     * [lastSentStart] holds, per period, the start of the last range already handled.
     * A period never seen before is only initialised (no retroactive report on first install).
     * Nothing is sent before [SEND_HOUR] local time, and each completed range is sent at most once.
     */
    fun due(nowMs: Long, zone: ZoneId, lastSentStart: Map<ReportPeriod, Long>): List<ReportDue> {
        val hour = Instant.ofEpochMilli(nowMs).atZone(zone).hour
        return ReportPeriod.values().mapNotNull { period ->
            val range = ReportPeriods.lastCompleted(period, nowMs, zone)
            val last = lastSentStart[period]
            when {
                last == null -> ReportDue(period, range, ReportAction.INITIALIZE)
                last >= range.startMs -> null
                hour < SEND_HOUR -> null
                else -> ReportDue(period, range, ReportAction.SEND)
            }
        }
    }
}

internal class ReportScheduleState(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("voicx_report_schedule", Context.MODE_PRIVATE)

    fun enabled(): Boolean = prefs.getBoolean("enabled", true)
    fun setEnabled(value: Boolean) = prefs.edit().putBoolean("enabled", value).apply()

    fun lastSent(): Map<ReportPeriod, Long> = ReportPeriod.values().mapNotNull { p ->
        if (prefs.contains("last_${p.name}")) p to prefs.getLong("last_${p.name}", 0L) else null
    }.toMap()

    fun mark(period: ReportPeriod, rangeStart: Long) = prefs.edit().putLong("last_${period.name}", rangeStart).apply()
}
