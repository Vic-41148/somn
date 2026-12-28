package dev.vic41148.somn.feature.analytics.ui

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import dev.vic41148.somn.core.domain.usecase.ReportPdfModel
import java.io.File
import java.io.OutputStream

/**
 * R3 Reports: on-device PDF export, the Tier-2 doctor-ready report, no cloud.
 * Draws [ReportPdfModel] (unit-tested words) with framework PdfDocument primitives
 * plus a simple score-trend bar strip. Callers share the file via FileProvider.
 */
object ReportPdfRenderer {

    private const val PAGE_W = 595
    private const val PAGE_H = 842
    private const val MARGIN = 48f
    private const val CONTENT_W = PAGE_W - 2 * MARGIN

    fun scoreTrendForExport(showScores: Boolean, scoreTrend: List<Int>): List<Int> =
        if (showScores) scoreTrend else emptyList()

    fun render(
        context: Context,
        model: ReportPdfModel,
        scoreTrend: List<Int>,
        fileName: String
    ): File {
        val dir = File(context.cacheDir, "reports").apply { mkdirs() }
        val out = File(dir, fileName)
        out.outputStream().use { renderToStream(model, scoreTrend, it) }
        return out
    }

    fun renderToStream(
        model: ReportPdfModel,
        scoreTrend: List<Int>,
        output: OutputStream
    ) {
        val doc = PdfDocument()
        try {
            val titlePaint = Paint().apply {
                color = 0xFF111111.toInt()
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val subPaint = Paint().apply {
                color = 0xFF555555.toInt()
                textSize = 11f
            }
            val headPaint = Paint().apply {
                color = 0xFF111111.toInt()
                textSize = 14f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val rowPaint = Paint().apply {
                color = 0xFF222222.toInt()
                textSize = 11f
            }
            val barPaint = Paint().apply { color = 0xFF4CAF50.toInt() }
            val barTrackPaint = Paint().apply { color = 0xFFE0E0E0.toInt() }
            val linePaint = Paint().apply {
                color = 0xFFCCCCCC.toInt()
                strokeWidth = 1f
            }

            var pageNumber = 1
            var page = startPage(doc, pageNumber)
            var y = 64f

            y = drawWrapped(page, model.title, MARGIN, y, CONTENT_W, titlePaint, 26f)
            y = drawWrapped(page, model.subtitle, MARGIN, y + 4f, CONTENT_W, subPaint, 16f)
            if (model.stageEstimateCaption.isNotBlank()) {
                y = drawWrapped(page, model.stageEstimateCaption, MARGIN, y, CONTENT_W, subPaint, 16f)
            }
            y += 12f

            if (scoreTrend.isNotEmpty()) {
                val (np, ny, nn) = ensureSpace(doc, page, y, 96f, headPaint, subPaint, model.footer, pageNumber)
                page = np
                y = ny
                pageNumber = nn
                y = drawWrapped(page, model.chartHeading, MARGIN, y, CONTENT_W, headPaint, 20f)
                y += 8f
                val bars = scoreTrend.takeLast(30)
                // Scale to the bars actually drawn (floor of 7 keeps a short week readable
                // instead of squeezing it into the left edge of a 30-slot strip).
                val barW = CONTENT_W / bars.size.coerceAtLeast(7).toFloat()
                bars.forEachIndexed { i, score ->
                    val clamped = score.coerceIn(0, 100) / 100f
                    val x = MARGIN + i * barW + 1f
                    page.canvas.drawRect(x, y, x + barW - 2f, y + 44f, barTrackPaint)
                    page.canvas.drawRect(x, y + 44f * (1f - clamped), x + barW - 2f, y + 44f, barPaint)
                }
                y += 60f
            }

            model.sections.forEach { section ->
                val (np, ny, nn) = ensureSpace(doc, page, y, 64f, headPaint, subPaint, model.footer, pageNumber)
                page = np
                y = ny
                pageNumber = nn
                y = drawWrapped(page, section.heading, MARGIN, y, CONTENT_W, headPaint, 20f)
                y += 4f
                section.rows.forEach { (label, value) ->
                    // Reserve the row's actual wrapped height, not a fixed 40pt: a 3+ line row
                    // near a page break previously drew into the bottom margin/footer.
                    val text = "$label: $value"
                    val lineCount = wrappedLines(text, CONTENT_W, rowPaint).size.coerceAtLeast(1)
                    val (np2, ny2, nn2) = ensureSpace(doc, page, y, lineCount * 15f, headPaint, subPaint, model.footer, pageNumber)
                    page = np2
                    y = ny2
                    pageNumber = nn2
                    y = drawWrapped(page, text, MARGIN, y, CONTENT_W, rowPaint, 15f)
                }
                page.canvas.drawLine(MARGIN, y + 4f, MARGIN + CONTENT_W, y + 4f, linePaint)
                y += 16f
            }

            drawFooter(page, subPaint, model.footer, pageNumber)
            doc.finishPage(page)
            doc.writeTo(output)
        } finally {
            doc.close()
        }
    }

    private fun startPage(doc: PdfDocument, pageNumber: Int): PdfDocument.Page =
        doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNumber).create())

    /** Finishes the page and opens a fresh one when fewer than [need] points remain. */
    private fun ensureSpace(
        doc: PdfDocument,
        page: PdfDocument.Page,
        y: Float,
        need: Float,
        headPaint: Paint,
        subPaint: Paint,
        footerText: String,
        pageNumber: Int
    ): Triple<PdfDocument.Page, Float, Int> {
        if (y + need > PAGE_H - MARGIN) {
            drawFooter(page, subPaint, footerText, pageNumber)
            doc.finishPage(page)
            return Triple(startPage(doc, pageNumber + 1), 64f, pageNumber + 1)
        }
        return Triple(page, y, pageNumber)
    }

    private fun drawFooter(page: PdfDocument.Page, paint: Paint, footerText: String, pageNumber: Int) {
        page.canvas.drawText(footerText, MARGIN, PAGE_H - 32f, paint)
        val number = pageNumber.toString()
        page.canvas.drawText(
            number,
            PAGE_W - MARGIN - paint.measureText(number),
            PAGE_H - 32f,
            paint
        )
    }

    /** Splits [text] into lines that fit [maxWidth] under [paint]'s metrics. */
    private fun wrappedLines(text: String, maxWidth: Float, paint: Paint): List<String> {
        val lines = mutableListOf<String>()
        var line = StringBuilder()
        text.split(" ").forEach { word ->
            val trial = if (line.isEmpty()) word else "$line $word"
            if (paint.measureText(trial) > maxWidth && line.isNotEmpty()) {
                lines += line.toString()
                line = StringBuilder(word)
            } else {
                line = StringBuilder(trial)
            }
        }
        if (line.isNotEmpty()) {
            lines += line.toString()
        }
        return lines
    }

    /** Draws [text] wrapped to [maxWidth]. It returns the y for the next element. */
    private fun drawWrapped(
        page: PdfDocument.Page,
        text: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        paint: Paint,
        lineHeight: Float
    ): Float {
        var cy = y
        wrappedLines(text, maxWidth, paint).forEach { line ->
            page.canvas.drawText(line, x, cy, paint)
            cy += lineHeight
        }
        return cy
    }
}
