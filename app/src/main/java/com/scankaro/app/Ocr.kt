package com.scankaro.app

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Photo se text (Hindi + English) aur Word (.docx) file */
object Ocr {
    const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    private val recognizer by lazy {
        TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    }

    /** Background thread pe hi chalayein */
    fun recognize(bmp: Bitmap): Text = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)))

    private class Ln(val text: String, val left: Int, val right: Int, val top: Int, val bottom: Int) {
        val charW = (right - left).toFloat() / text.length.coerceAtLeast(1)
    }

    /**
     * Page ki lines ko upar se neeche, aur ek line mein left se right jodta hai.
     * Door-door likhe hisson (jaise table ke columns) ke beech Tab rakhta hai.
     */
    fun rows(t: Text): List<String> = layout(t).map { it.first }

    /**
     * Lines of a page, top to bottom, with widely spaced parts (table columns) separated by tabs.
     * The second value is the line's height relative to normal text (used to detect headings).
     */
    fun layout(t: Text): List<Pair<String, Float>> {
        val lines = t.textBlocks.flatMap { it.lines }.mapNotNull { l ->
            val b = l.boundingBox ?: return@mapNotNull null
            Ln(l.text, b.left, b.right, b.top, b.bottom)
        }.sortedBy { it.top }

        val groups = mutableListOf<MutableList<Ln>>()
        for (ln in lines) {
            val mid = (ln.top + ln.bottom) / 2
            val g = groups.lastOrNull()
            if (g != null && mid >= g[0].top && mid <= g[0].bottom) g += ln else groups += mutableListOf(ln)
        }
        val heights = groups.map { g -> g.maxOf { it.bottom - it.top }.toFloat() }.sorted()
        val median = heights.getOrNull(heights.size / 2)?.coerceAtLeast(1f) ?: 1f

        val out = mutableListOf<Pair<String, Float>>()
        var prevBottom = -1
        for (g in groups) {
            val sorted = g.sortedBy { it.left }
            val height = sorted[0].bottom - sorted[0].top
            if (prevBottom >= 0 && sorted[0].top - prevBottom > height * 1.2f) out += "" to 1f
            val sb = StringBuilder(sorted[0].text)
            for (i in 1 until sorted.size) {
                val gap = sorted[i].left - sorted[i - 1].right
                sb.append(if (gap > sorted[i].charW * 2.5f) "\t" else " ").append(sorted[i].text)
            }
            out += sb.toString() to g.maxOf { it.bottom - it.top } / median
            prevBottom = sorted.maxOf { it.bottom }
        }
        return out
    }

    fun plain(pages: List<List<String>>): String =
        pages.mapIndexed { i, rows ->
            (if (pages.size > 1) "----- Page ${i + 1} -----\n" else "") + rows.joinToString("\n")
        }.joinToString("\n\n")

    private const val RPR =
        "<w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Nirmala UI\"/>" +
            "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/></w:rPr>"

    private fun esc(s: String) = s
        .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /**
     * Writes a Word document. Runs of two or more lines that have columns become real tables,
     * and large lines become bold headings.
     */
    fun writeDocx(pages: List<List<String>>, out: File, scales: List<List<Float>>? = null) {
        val body = StringBuilder()
        pages.forEachIndexed { pi, rows ->
            if (pi > 0) body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
            val sc = scales?.getOrNull(pi)
            var i = 0
            while (i < rows.size) {
                val cols = rows[i].count { it == '\t' }
                if (cols >= 1) {
                    var j = i
                    while (j < rows.size && rows[j].count { it == '\t' } >= 1) j++
                    if (j - i >= 2) {
                        body.append(table(rows.subList(i, j)))
                        i = j
                        continue
                    }
                }
                val scale = sc?.getOrNull(i) ?: 1f
                body.append(paragraph(rows[i], scale))
                i++
            }
        }
        DocxDoc.create(out, body.toString())
    }

    private fun run(text: String, bold: Boolean = false, halfPt: Int = 22): String {
        val sb = StringBuilder("<w:r><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Nirmala UI\"/>")
        if (bold) sb.append("<w:b/><w:bCs/>")
        sb.append("<w:sz w:val=\"$halfPt\"/><w:szCs w:val=\"$halfPt\"/></w:rPr>")
        text.split('\t').forEachIndexed { k, part ->
            if (k > 0) sb.append("<w:tab/>")
            if (part.isNotEmpty()) sb.append("<w:t xml:space=\"preserve\">").append(esc(part)).append("</w:t>")
        }
        return sb.append("</w:r>").toString()
    }

    private fun paragraph(text: String, scale: Float): String {
        val heading = scale >= 1.4f && text.isNotBlank()
        val hp = if (heading) (22 * minOf(scale, 2.2f)).toInt().coerceAtLeast(26) else 22
        return "<w:p><w:pPr><w:spacing w:after=\"60\"/></w:pPr>" + (if (text.isEmpty()) "" else run(text, heading, hp)) + "</w:p>"
    }

    private fun table(rows: List<String>): String {
        val cells = rows.map { it.split('\t').map { c -> c.trim() } }
        val n = cells.maxOf { it.size }
        val border = listOf("top", "left", "bottom", "right", "insideH", "insideV")
            .joinToString("") { "<w:$it w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"808080\"/>" }
        val sb = StringBuilder("<w:tbl><w:tblPr><w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblBorders>$border</w:tblBorders></w:tblPr><w:tblGrid>")
        repeat(n) { sb.append("<w:gridCol w:w=\"${9638 / n}\"/>") }
        sb.append("</w:tblGrid>")
        for (r in cells) {
            sb.append("<w:tr>")
            for (k in 0 until n) {
                val v = r.getOrElse(k) { "" }
                sb.append("<w:tc><w:tcPr><w:tcW w:w=\"${9638 / n}\" w:type=\"dxa\"/></w:tcPr><w:p>")
                if (v.isNotEmpty()) sb.append(run(v))
                sb.append("</w:p></w:tc>")
            }
            sb.append("</w:tr>")
        }
        sb.append("</w:tbl><w:p/>")
        return sb.toString()
    }

    /** Writes the recognised lines into a workbook: one row per line, columns split at wide gaps */
    fun writeXlsx(pages: List<List<String>>, out: File) {
        val rows = ArrayList<List<String>>()
        pages.forEachIndexed { i, p ->
            if (i > 0) rows += listOf("")
            p.forEach { rows += it.split('\t') }
        }
        XlsxBook.create(out, listOf("Sheet1" to rows))
    }

}
