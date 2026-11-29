package io.github.sparkcyf.voicesipagent.app

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A flat table ready for export. */
internal data class ReportTable(val title: String, val headers: List<String>, val rows: List<List<String>>)

internal object ReportTables {
    fun of(dataset: ReportDataset, rows: List<ReportRow>) = ReportTable(dataset.title, dataset.headers, rows.map { it.cells })
}

internal object ReportCsv {
    /** Spreadsheet apps execute cells starting with these characters as formulas. */
    fun guard(value: String): String =
        if (value.isNotEmpty() && value[0] in "=+-@\t\r") "'$value" else value

    private fun cell(value: String): String {
        val safe = guard(value)
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    /** UTF-8 with BOM so Excel opens Arabic text correctly; CRLF line endings. */
    fun encode(table: ReportTable): ByteArray {
        val text = buildString {
            append('﻿')
            append(table.headers.joinToString(",") { cell(it) }).append("\r\n")
            table.rows.forEach { row -> append(row.joinToString(",") { cell(it) }).append("\r\n") }
        }
        return text.toByteArray(Charsets.UTF_8)
    }
}

internal object ReportXlsx {
    private fun esc(value: String): String = buildString {
        value.forEach { ch ->
            when {
                ch == '&' -> append("&amp;"); ch == '<' -> append("&lt;"); ch == '>' -> append("&gt;")
                ch == '"' -> append("&quot;")
                ch.code < 0x20 && ch != '\n' && ch != '\t' -> Unit // illegal in XML 1.0
                else -> append(ch)
            }
        }
    }

    fun columnName(index: Int): String {
        var n = index
        val sb = StringBuilder()
        do { sb.insert(0, 'A' + n % 26); n = n / 26 - 1 } while (n >= 0)
        return sb.toString()
    }

    private fun sheetName(title: String): String =
        title.filterNot { it in "[]:*?/\\" }.take(31).ifBlank { "Report" }

    fun encode(table: ReportTable): ByteArray {
        val sheet = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            append("""<sheetViews><sheetView rightToLeft="1" workbookViewId="0"/></sheetViews><sheetData>""")
            val all = listOf(table.headers) + table.rows
            all.forEachIndexed { r, row ->
                append("<row r=\"${r + 1}\">")
                row.forEachIndexed { c, value ->
                    // Inline strings keep every value as text (no formula evaluation).
                    append("<c r=\"${columnName(c)}${r + 1}\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${esc(value)}</t></is></c>")
                }
                append("</row>")
            }
            append("</sheetData></worksheet>")
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            put("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""")
            put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            put("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="${esc(sheetName(table.title))}" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            put("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
            put("xl/worksheets/sheet1.xml", sheet)
        }
        return out.toByteArray()
    }
}

/** Pure PDF page layout so pagination can be unit-tested; drawing happens in [ReportPdf]. */
internal object ReportPdfLayout {
    const val ROWS_PER_PAGE = 28

    fun pages(table: ReportTable): List<List<List<String>>> =
        if (table.rows.isEmpty()) listOf(emptyList()) else table.rows.chunked(ROWS_PER_PAGE)
}
