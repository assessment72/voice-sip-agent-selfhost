package io.github.sparkcyf.voicesipagent.app

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

enum class ReportPeriod(val label: String) { DAY("اليوم"), WEEK("هذا الأسبوع"), MONTH("هذا الشهر") }

/** Half-open time range [startMs, endMs). */
internal data class ReportRange(val startMs: Long, val endMs: Long) {
    fun contains(at: Long) = at in startMs until endMs
}

internal object ReportPeriods {
    /** The week starts on Sunday, the first working day in Yemen. */
    private val WEEK_START = DayOfWeek.SUNDAY

    private fun startOf(period: ReportPeriod, day: LocalDate): LocalDate = when (period) {
        ReportPeriod.DAY -> day
        ReportPeriod.WEEK -> day.with(TemporalAdjusters.previousOrSame(WEEK_START))
        ReportPeriod.MONTH -> day.withDayOfMonth(1)
    }

    private fun next(period: ReportPeriod, start: LocalDate): LocalDate = when (period) {
        ReportPeriod.DAY -> start.plusDays(1)
        ReportPeriod.WEEK -> start.plusWeeks(1)
        ReportPeriod.MONTH -> start.plusMonths(1)
    }

    private fun previous(period: ReportPeriod, start: LocalDate): LocalDate = when (period) {
        ReportPeriod.DAY -> start.minusDays(1)
        ReportPeriod.WEEK -> start.minusWeeks(1)
        ReportPeriod.MONTH -> start.minusMonths(1)
    }

    private fun range(start: LocalDate, end: LocalDate, zone: ZoneId) =
        ReportRange(start.atStartOfDay(zone).toInstant().toEpochMilli(), end.atStartOfDay(zone).toInstant().toEpochMilli())

    /** The period containing [nowMs] (still in progress). */
    fun current(period: ReportPeriod, nowMs: Long, zone: ZoneId): ReportRange {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val start = startOf(period, today)
        return range(start, next(period, start), zone)
    }

    /** The last fully completed period, used by automatic reports. */
    fun lastCompleted(period: ReportPeriod, nowMs: Long, zone: ZoneId): ReportRange {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val currentStart = startOf(period, today)
        return range(previous(period, currentStart), currentStart, zone)
    }

    /** The period immediately before [range] of the same kind, for comparison. */
    fun before(period: ReportPeriod, range: ReportRange, zone: ZoneId): ReportRange {
        val start = Instant.ofEpochMilli(range.startMs).atZone(zone).toLocalDate()
        return range(previous(period, start), start, zone)
    }
}

internal data class ReportRow(
    val at: Long,
    val cells: List<String>,
    val flags: Set<String> = emptySet(),
    /** Lower-cased text searched by the customer filter (name, phone, company). */
    val searchText: String = "",
    val campaignId: String = "",
)

internal data class ReportMetricDef(val key: String, val label: String, val flag: String?)

internal data class ReportDataset(
    val id: String,
    val title: String,
    val headers: List<String>,
    val rows: List<ReportRow>,
    val metrics: List<ReportMetricDef>,
)

internal data class ReportFilter(val query: String = "", val campaignId: String = "") {
    fun matches(row: ReportRow): Boolean {
        val needle = query.trim().lowercase()
        if (needle.isNotEmpty() && !row.searchText.contains(needle)) return false
        if (campaignId.isNotBlank() && row.campaignId != campaignId) return false
        return true
    }
}

internal data class MetricResult(val def: ReportMetricDef, val current: Int, val previous: Int) {
    val delta: Int get() = current - previous

    /** Change versus the previous period; null when the previous period had nothing to compare to. */
    val percentChange: Int? get() = if (previous == 0) null else Math.round(delta * 100.0 / previous).toInt()

    fun comparisonText(): String = when {
        previous == 0 && current == 0 -> "لا تغيير"
        previous == 0 -> "جديد (لا توجد بيانات سابقة)"
        delta == 0 -> "بلا تغيير"
        else -> "${if (delta > 0) "+" else ""}$delta (${if (delta > 0) "+" else ""}$percentChange٪)"
    }
}

internal object ReportsEngine {
    fun rowsIn(dataset: ReportDataset, range: ReportRange, filter: ReportFilter, flag: String? = null): List<ReportRow> =
        dataset.rows.filter { range.contains(it.at) && filter.matches(it) && (flag == null || flag in it.flags) }
            .sortedByDescending { it.at }

    fun evaluate(dataset: ReportDataset, range: ReportRange, previous: ReportRange, filter: ReportFilter): List<MetricResult> =
        dataset.metrics.map { def ->
            MetricResult(
                def,
                rowsIn(dataset, range, filter, def.flag).size,
                rowsIn(dataset, previous, filter, def.flag).size,
            )
        }

    /** True when the dataset has no records at all, so the UI must say "no data" instead of showing zeros. */
    fun hasNoData(dataset: ReportDataset): Boolean = dataset.rows.isEmpty()

    /** Plain-text summary for Telegram; never prints figures for a dataset without records. */
    fun summaryText(title: String, datasets: List<ReportDataset>, range: ReportRange, previous: ReportRange, zone: ZoneId): String {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().format(fmt)
        return buildString {
            appendLine("📊 $title")
            appendLine("الفترة: ${day(range.startMs)} إلى ${day((range.endMs - 1).coerceAtLeast(range.startMs))}")
            datasets.forEach { dataset ->
                appendLine()
                appendLine("▪ ${dataset.title}")
                if (hasNoData(dataset)) {
                    appendLine("لا توجد بيانات")
                } else {
                    evaluate(dataset, range, previous, ReportFilter()).forEach { metric ->
                        appendLine("${metric.def.label}: ${metric.current} (${metric.comparisonText()})")
                    }
                }
            }
        }.trimEnd()
    }
}
