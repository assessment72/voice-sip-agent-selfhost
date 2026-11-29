package io.github.sparkcyf.voicesipagent.app

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream

/** Draws a [ReportTable] as an A4 landscape PDF. Android's text layout shapes Arabic and handles RTL. */
internal object ReportPdf {
    private const val W = 842
    private const val H = 595
    private const val MARGIN = 28f

    fun encode(table: ReportTable, subtitle: String): ByteArray {
        val doc = PdfDocument()
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16f; typeface = Typeface.DEFAULT_BOLD }
        val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f; typeface = Typeface.DEFAULT_BOLD }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f }
        val pages = ReportPdfLayout.pages(table)
        val colWidth = (W - 2 * MARGIN) / table.headers.size.coerceAtLeast(1)
        fun fit(text: String, paint: Paint): String {
            var t = text.replace('\n', ' ')
            while (t.length > 1 && paint.measureText(t) > colWidth - 6) t = t.dropLast(1)
            return t
        }
        pages.forEachIndexed { index, rows ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, index + 1).create())
            val canvas = page.canvas
            // Arabic is right-to-left: column 0 sits at the right edge.
            fun x(col: Int) = W - MARGIN - (col + 1) * colWidth + 3
            canvas.drawText(fit(table.title, title), MARGIN, 36f, title)
            canvas.drawText(subtitle, MARGIN, 52f, body)
            var y = 76f
            table.headers.forEachIndexed { c, h -> canvas.drawText(fit(h, head), x(c), y, head) }
            y += 6f
            canvas.drawLine(MARGIN, y, W - MARGIN, y, body)
            y += 14f
            if (rows.isEmpty()) canvas.drawText("لا توجد بيانات", W - MARGIN - 80f, y, body)
            rows.forEach { row ->
                row.forEachIndexed { c, v -> canvas.drawText(fit(v, body), x(c), y, body) }
                y += 16f
            }
            canvas.drawText("${index + 1} / ${pages.size}", W / 2f, H - 16f, body)
            doc.finishPage(page)
        }
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }
}
