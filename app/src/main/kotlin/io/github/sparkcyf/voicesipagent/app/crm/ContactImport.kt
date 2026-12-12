package io.github.sparkcyf.voicesipagent.app.crm

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Parsed rows are previewable before saving; invalid-email rows are returned with their source row. */
data class ImportedContact(val name: String, val email: String, val jobTitle: String, val company: String)
data class ImportReport(val contacts: List<ImportedContact>, val skippedRows: List<Int>, val errors: List<String>)

object ContactImport {
    fun parse(input: InputStream, filename: String): ImportReport {
        val rows = if (filename.lowercase().endsWith(".xlsx")) parseXlsx(input) else parseCsv(input)
        return mapRows(rows)
    }

    private fun mapRows(rows: List<List<String>>): ImportReport {
        if (rows.isEmpty()) return ImportReport(emptyList(), emptyList(), listOf("The file is empty"))
        val headers = rows.first().map(::headerKey)
        val emailIndex = headers.indexOfFirst { it in setOf("email", "emailaddress", "mail", "البريد", "البريدالالكتروني", "البريدالإلكتروني") }
        if (emailIndex < 0) return ImportReport(emptyList(), emptyList(), listOf("Required column not found: email / البريد الإلكتروني"))
        val nameIndex = headers.indexOfFirst { it in setOf("name", "fullname", "contact", "الاسم", "الاسمكاملا") }
        val jobIndex = headers.indexOfFirst { it in setOf("job", "jobtitle", "title", "position", "الوظيفة", "المسمىالوظيفي") }
        val companyIndex = headers.indexOfFirst { it in setOf("company", "organization", "employer", "الشركة", "المؤسسة") }
        val valid = mutableListOf<ImportedContact>()
        val skipped = mutableListOf<Int>()
        rows.drop(1).forEachIndexed { offset, row ->
            val email = row.getOrNull(emailIndex).orEmpty().trim()
            if (email.isBlank() && row.all { it.isBlank() }) return@forEachIndexed
            if (!isValidEmail(email)) {
                skipped += offset + 2
            } else {
                val fallbackName = email.substringBefore('@')
                valid += ImportedContact(
                    name = row.getOrNull(nameIndex).orEmpty().trim().ifBlank { fallbackName },
                    email = email,
                    jobTitle = row.getOrNull(jobIndex).orEmpty().trim(),
                    company = row.getOrNull(companyIndex).orEmpty().trim(),
                )
            }
        }
        return ImportReport(valid.distinctBy { normalizeEmail(it.email) }, skipped, emptyList())
    }

    private fun headerKey(value: String): String = value.trim().lowercase()
        .replace(Regex("[\\s_\\-]+"), "")
        .replace(Regex("[()（）]"), "")

    private fun parseCsv(input: InputStream): List<List<String>> {
        val text = input.bufferedReader(Charsets.UTF_8).use { it.readText().removePrefix("\uFEFF") }
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == '"' && quoted && i + 1 < text.length && text[i + 1] == '"' -> { cell.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                (ch == ',' || ch == ';' || ch == '\t') && !quoted -> { row += cell.toString(); cell.setLength(0) }
                (ch == '\n' || ch == '\r') && !quoted -> {
                    row += cell.toString(); cell.setLength(0)
                    if (row.any { it.isNotBlank() }) rows += row
                    row = mutableListOf()
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                }
                else -> cell.append(ch)
            }
            i++
        }
        row += cell.toString()
        if (row.any { it.isNotBlank() }) rows += row
        return rows
    }

    /** Minimal XLSX reader for the first worksheet, using Android's built-in ZIP/XML support. */
    private fun parseXlsx(input: InputStream): List<List<String>> {
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && (entry.name == "xl/sharedStrings.xml" || entry.name.matches(Regex("xl/worksheets/sheet[0-9]+\\.xml")))) {
                    entries[entry.name] = zip.readBytes()
                }
                entry = zip.nextEntry
            }
        }
        val shared = entries["xl/sharedStrings.xml"]?.let(::readSharedStrings).orEmpty()
        val sheet = entries["xl/worksheets/sheet1.xml"] ?: return emptyList()
        return readWorksheet(sheet, shared)
    }

    private fun parser(bytes: ByteArray): XmlPullParser = XmlPullParserFactory.newInstance().newPullParser().also {
        it.setInput(bytes.inputStream(), "UTF-8")
    }

    private fun readSharedStrings(bytes: ByteArray): List<String> {
        val out = mutableListOf<String>()
        val p = parser(bytes)
        var inItem = false
        var current = StringBuilder()
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && p.name == "si") { inItem = true; current = StringBuilder() }
            else if (event == XmlPullParser.START_TAG && inItem && p.name == "t") current.append(p.nextText())
            else if (event == XmlPullParser.END_TAG && p.name == "si") { out += current.toString(); inItem = false }
            event = p.next()
        }
        return out
    }

    private fun readWorksheet(bytes: ByteArray, shared: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val p = parser(bytes)
        var row = mutableListOf<String>()
        var cellRef = ""
        var cellType = ""
        var value = ""
        var inCell = false
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) when (p.name) {
                "row" -> row = mutableListOf()
                "c" -> { inCell = true; cellRef = p.getAttributeValue(null, "r") ?: "A1"; cellType = p.getAttributeValue(null, "t") ?: ""; value = "" }
                "v", "t" -> if (inCell) value = p.nextText()
            } else if (event == XmlPullParser.END_TAG) when (p.name) {
                "c" -> {
                    val col = cellRef.takeWhile { it.isLetter() }.uppercase().fold(0) { acc, char -> acc * 26 + (char - 'A' + 1) } - 1
                    while (row.size <= col) row += ""
                    row[col] = if (cellType == "s") shared.getOrNull(value.toIntOrNull() ?: -1).orEmpty() else value
                    inCell = false
                }
                "row" -> if (row.isNotEmpty()) rows += row
            }
            event = p.next()
        }
        return rows
    }
}
