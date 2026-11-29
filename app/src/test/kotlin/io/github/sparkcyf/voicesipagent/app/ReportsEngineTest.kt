package io.github.sparkcyf.voicesipagent.app

import java.io.ByteArrayInputStream
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.zip.ZipInputStream
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class ReportsEngineTest {
    private val zone = ZoneId.of("Asia/Aden")
    private fun ms(y: Int, m: Int, d: Int, h: Int = 12) = ZonedDateTime.of(y, m, d, h, 0, 0, 0, zone).toInstant().toEpochMilli()

    private val metrics = listOf(ReportMetricDef("total", "الكل", null), ReportMetricDef("ok", "ناجحة", "ok"))
    private fun row(at: Long, name: String, flags: Set<String> = emptySet(), campaign: String = "") =
        ReportRow(at, listOf(name), flags, name.lowercase(), campaign)
    private fun dataset(vararg rows: ReportRow) = ReportDataset("calls", "المكالمات", listOf("الاسم"), rows.toList(), metrics)

    @Test fun weekStartsOnSundayAndPreviousIsAdjacent() {
        val wednesday = ms(2026, 11, 25)
        val week = ReportPeriods.current(ReportPeriod.WEEK, wednesday, zone)
        assertEquals(ms(2026, 11, 22, 0), week.startMs)
        assertEquals(ms(2026, 11, 29, 0), week.endMs)
        val prev = ReportPeriods.before(ReportPeriod.WEEK, week, zone)
        assertEquals(week.startMs, prev.endMs)
        assertEquals(ms(2026, 11, 15, 0), prev.startMs)
    }

    @Test fun lastCompletedPeriods() {
        val now = ms(2026, 11, 29, 9) // Sunday
        assertEquals(ms(2026, 11, 28, 0), ReportPeriods.lastCompleted(ReportPeriod.DAY, now, zone).startMs)
        assertEquals(ms(2026, 11, 22, 0), ReportPeriods.lastCompleted(ReportPeriod.WEEK, now, zone).startMs)
        assertEquals(ms(2026, 10, 1, 0), ReportPeriods.lastCompleted(ReportPeriod.MONTH, now, zone).startMs)
    }

    @Test fun rangeIsHalfOpen() {
        val r = ReportRange(100, 200)
        assertTrue(r.contains(100)); assertTrue(!r.contains(200))
    }

    @Test fun metricsCompareWithPreviousPeriod() {
        val now = ms(2026, 11, 25)
        val range = ReportPeriods.current(ReportPeriod.WEEK, now, zone)
        val prev = ReportPeriods.before(ReportPeriod.WEEK, range, zone)
        val ds = dataset(
            row(ms(2026, 11, 23), "a", setOf("ok")), row(ms(2026, 11, 24), "b"),
            row(ms(2026, 11, 16), "c", setOf("ok")),
        )
        val result = ReportsEngine.evaluate(ds, range, prev, ReportFilter())
        assertEquals(2, result[0].current); assertEquals(1, result[0].previous)
        assertEquals(1, result[1].current); assertEquals(1, result[1].previous)
        assertEquals(100, result[0].percentChange)
        assertEquals("بلا تغيير", result[1].comparisonText())
    }

    @Test fun noPreviousDataIsNotAPercentage() {
        val m = MetricResult(ReportMetricDef("x", "x", null), 3, 0)
        assertNull(m.percentChange)
        assertTrue(m.comparisonText().contains("لا توجد بيانات"))
    }

    @Test fun filtersByCustomerAndCampaign() {
        val range = ReportRange(0, Long.MAX_VALUE)
        val ds = dataset(row(10, "Ali", campaign = "c1"), row(20, "Omar", campaign = "c2"))
        assertEquals(1, ReportsEngine.rowsIn(ds, range, ReportFilter(query = "ali")).size)
        assertEquals(1, ReportsEngine.rowsIn(ds, range, ReportFilter(campaignId = "c2")).size)
        assertEquals(0, ReportsEngine.rowsIn(ds, range, ReportFilter(query = "ali", campaignId = "c2")).size)
    }

    @Test fun emptyDatasetSaysNoDataInsteadOfZeros() {
        val range = ReportRange(0, 1000)
        val text = ReportsEngine.summaryText("تقرير", listOf(dataset()), range, ReportRange(-1000, 0), zone)
        assertTrue(text.contains("لا توجد بيانات"))
        assertTrue(!text.contains("الكل:"))
    }

    @Test fun summaryShowsFiguresWhenDataExists() {
        val range = ReportRange(0, 1000)
        val text = ReportsEngine.summaryText("تقرير", listOf(dataset(row(5, "a", setOf("ok")))), range, ReportRange(-1000, 0), zone)
        assertTrue(text.contains("الكل: 1"))
    }

    @Test fun csvEscapesAndGuardsFormulas() {
        val bytes = ReportCsv.encode(ReportTable("t", listOf("a", "b"), listOf(listOf("=SUM(A1)", "x,\"y\""))))
        val text = String(bytes, Charsets.UTF_8)
        assertTrue(text.startsWith("﻿"))
        assertTrue(text.contains("'=SUM(A1)"))
        assertTrue(text.contains("\"x,\"\"y\"\"\""))
        assertTrue(text.contains("\r\n"))
    }

    @Test fun xlsxIsAValidZipWithEscapedCells() {
        val bytes = ReportXlsx.encode(ReportTable("المكالمات", listOf("h"), listOf(listOf("<a&b>"), listOf("x\u0001y"))))
        val entries = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entries[it.name] = String(zip.readBytes(), Charsets.UTF_8) }
        }
        assertNotNull(entries["xl/workbook.xml"])
        val sheet = entries.getValue("xl/worksheets/sheet1.xml")
        assertTrue(sheet.contains("&lt;a&amp;b&gt;"))
        assertTrue(sheet.contains("rightToLeft=\"1\""))
        assertTrue(!sheet.contains("\u0001"))
        assertEquals("A", ReportXlsx.columnName(0)); assertEquals("AA", ReportXlsx.columnName(26))
    }

    @Test fun pdfLayoutPaginates() {
        val rows = (1..(ReportPdfLayout.ROWS_PER_PAGE * 2 + 1)).map { listOf("$it") }
        assertEquals(3, ReportPdfLayout.pages(ReportTable("t", listOf("h"), rows)).size)
        assertEquals(1, ReportPdfLayout.pages(ReportTable("t", listOf("h"), emptyList())).size)
    }

    @Test fun schedulePolicyInitializesThenSendsOncePerCompletedPeriod() {
        val now = ms(2026, 11, 29, 9)
        val first = ReportSchedulePolicy.due(now, zone, emptyMap())
        assertTrue(first.all { it.action == ReportAction.INITIALIZE })
        val last = first.associate { it.period to it.range.startMs }
        assertTrue(ReportSchedulePolicy.due(now, zone, last).isEmpty())
        val tomorrow = ms(2026, 11, 30, 9)
        val due = ReportSchedulePolicy.due(tomorrow, zone, last)
        assertEquals(listOf(ReportPeriod.DAY), due.map { it.period })
        assertEquals(ReportAction.SEND, due.single().action)
    }

    @Test fun schedulePolicyWaitsUntilSendHour() {
        val last = ReportPeriod.values().associateWith { ReportPeriods.lastCompleted(it, ms(2026, 11, 29, 9), zone).startMs }
        assertTrue(ReportSchedulePolicy.due(ms(2026, 11, 30, 6), zone, last).isEmpty())
    }
}
