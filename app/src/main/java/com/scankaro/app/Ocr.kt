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
    fun rows(t: Text): List<String> {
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

        val out = mutableListOf<String>()
        var prevBottom = -1
        for (g in groups) {
            val sorted = g.sortedBy { it.left }
            val height = sorted[0].bottom - sorted[0].top
            if (prevBottom >= 0 && sorted[0].top - prevBottom > height * 1.2f) out += ""
            val sb = StringBuilder(sorted[0].text)
            for (i in 1 until sorted.size) {
                val gap = sorted[i].left - sorted[i - 1].right
                sb.append(if (gap > sorted[i].charW * 2.5f) "\t" else " ").append(sorted[i].text)
            }
            out += sb.toString()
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

    fun writeDocx(pages: List<List<String>>, out: File) {
        val body = StringBuilder()
        pages.forEachIndexed { i, rows ->
            if (i > 0) body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
            for (row in rows) {
                body.append("<w:p><w:pPr><w:spacing w:after=\"60\"/></w:pPr>")
                row.split('\t').forEachIndexed { j, part ->
                    if (j > 0) body.append("<w:r><w:tab/></w:r>")
                    if (part.isNotEmpty()) {
                        body.append("<w:r>").append(RPR).append("<w:t xml:space=\"preserve\">")
                            .append(esc(part)).append("</w:t></w:r>")
                    }
                }
                body.append("</w:p>")
            }
        }
        val document = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>" +
            body +
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
            "<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>" +
            "</w:sectPr></w:body></w:document>"
        val types = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
            "</Types>"
        val rels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
            "</Relationships>"
        ZipOutputStream(out.outputStream()).use { z ->
            fun put(name: String, data: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(data.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            put("[Content_Types].xml", types)
            put("_rels/.rels", rels)
            put("word/document.xml", document)
        }
    }
}
