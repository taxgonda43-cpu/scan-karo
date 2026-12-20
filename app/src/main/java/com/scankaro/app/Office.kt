package com.scankaro.app

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigDecimal
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** Zip and XML helpers shared by the Word and Excel editors. */
object Ooxml {
    const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    const val S = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    const val XML_NS = "http://www.w3.org/XML/1998/namespace"

    fun readZip(f: File): LinkedHashMap<String, ByteArray> {
        val m = LinkedHashMap<String, ByteArray>()
        ZipInputStream(f.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory) m[e.name] = z.readBytes()
            }
        }
        if (m.isEmpty()) error("This file is not a valid Office document")
        return m
    }

    fun writeZip(f: File, entries: Map<String, ByteArray>) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        try {
            ZipOutputStream(tmp.outputStream().buffered()).use { z ->
                // [Content_Types].xml first, as Office expects
                val keys = entries.keys.sortedBy { if (it == "[Content_Types].xml") 0 else 1 }
                for (k in keys) {
                    z.putNextEntry(ZipEntry(k))
                    z.write(entries[k]!!)
                    z.closeEntry()
                }
            }
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true) }
        } finally {
            tmp.delete()
        }
    }

    fun parse(b: ByteArray): Document =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(ByteArrayInputStream(b))

    fun bytes(d: Document): ByteArray {
        val t = TransformerFactory.newInstance().newTransformer()
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        t.setOutputProperty(OutputKeys.STANDALONE, "yes")
        val out = ByteArrayOutputStream()
        t.transform(DOMSource(d), StreamResult(out))
        return out.toByteArray()
    }

    fun kids(e: Node?, local: String? = null): List<Element> {
        if (e == null) return emptyList()
        val out = ArrayList<Element>()
        var n = e.firstChild
        while (n != null) {
            if (n is Element && (local == null || n.localName == local)) out += n
            n = n.nextSibling
        }
        return out
    }

    fun kid(e: Node?, local: String): Element? = kids(e, local).firstOrNull()

    fun descendants(e: Element, local: String): List<Element> {
        val nl = e.getElementsByTagNameNS("*", local)
        return (0 until nl.length).map { nl.item(it) as Element }
    }

    /** Creates an element in the same namespace and prefix as [like] */
    fun el(doc: Document, like: Element, local: String): Element {
        val p = like.prefix
        return doc.createElementNS(like.namespaceURI, if (p.isNullOrEmpty()) local else "$p:$local")
    }

    /** Inserts [child] into [parent] respecting the schema [order] of element names */
    fun insertOrdered(parent: Element, child: Element, order: List<String>) {
        val idx = order.indexOf(child.localName)
        val before = kids(parent).firstOrNull { order.indexOf(it.localName) > idx }
        if (before != null) parent.insertBefore(child, before) else parent.appendChild(child)
    }

    fun attr(e: Element?, local: String, ns: String? = null): String? {
        if (e == null) return null
        val v = if (ns != null) e.getAttributeNS(ns, local) else e.getAttribute(local)
        return v.ifEmpty { null }
    }
}

// =====================================================================================
// Word (.docx)
// =====================================================================================

/** One run of formatted text */
data class Seg(val text: String, val b: Boolean = false, val i: Boolean = false, val u: Boolean = false, val sz: Float? = null)

class DocxDoc(private val file: File) {

    sealed class Block {
        class Para(val p: Element) : Block()
        class Table(val tbl: Element) : Block()
        class Other(val text: String) : Block()
    }

    private val entries = Ooxml.readZip(file)
    private val doc: Document = Ooxml.parse(entries["word/document.xml"] ?: error("This Word file has no document content"))
    private val body: Element = Ooxml.kid(doc.documentElement, "body") ?: error("This Word file has no body")

    fun blocks(): List<Block> = Ooxml.kids(body).mapNotNull { e ->
        when (e.localName) {
            "p" -> Block.Para(e)
            "tbl" -> if (Ooxml.descendants(e, "tbl").isEmpty()) Block.Table(e) else Block.Other(plain(e))
            "sectPr", "bookmarkStart", "bookmarkEnd" -> null
            else -> plain(e).takeIf { it.isNotBlank() }?.let { Block.Other(it) }
        }
    }

    /** Table cells as rows → cells → paragraphs */
    fun cells(tbl: Element): List<List<List<Element>>> =
        Ooxml.kids(tbl, "tr").map { tr -> Ooxml.kids(tr, "tc").map { tc -> Ooxml.kids(tc, "p") } }

    private fun plain(e: Element): String =
        Ooxml.descendants(e, "p").joinToString("\n") { p -> Ooxml.descendants(p, "t").joinToString("") { it.textContent } }

    /** Paragraphs with images, fields, links or equations are shown read-only so nothing is lost */
    fun editable(p: Element): Boolean {
        val bad = listOf("drawing", "pict", "object", "fldChar", "instrText", "fldSimple", "hyperlink", "oMath", "oMathPara", "sdt", "ruby", "smartTag", "customXml", "ins", "del", "moveFrom", "moveTo")
        return bad.none { Ooxml.descendants(p, it).isNotEmpty() }
    }

    fun readOnlyText(p: Element): String = Ooxml.descendants(p, "t").joinToString("") { it.textContent }

    fun segments(p: Element): List<Seg> {
        val out = ArrayList<Seg>()
        for (r in Ooxml.kids(p, "r")) {
            val rPr = Ooxml.kid(r, "rPr")
            val sb = StringBuilder()
            for (c in Ooxml.kids(r)) when (c.localName) {
                "t" -> sb.append(c.textContent)
                "tab" -> sb.append('\t')
                "br", "cr" -> sb.append('\n')
                "noBreakHyphen" -> sb.append('-')
            }
            if (sb.isEmpty()) continue
            out += Seg(
                sb.toString(), flag(rPr, "b"), flag(rPr, "i"),
                Ooxml.kid(rPr, "u")?.let { (Ooxml.attr(it, "val", Ooxml.W) ?: "single") != "none" } ?: false,
                Ooxml.attr(Ooxml.kid(rPr, "sz"), "val", Ooxml.W)?.toFloatOrNull()?.div(2f)
            )
        }
        return out
    }

    private fun flag(rPr: Element?, name: String): Boolean {
        val e = Ooxml.kid(rPr, name) ?: return false
        val v = Ooxml.attr(e, "val", Ooxml.W) ?: return true
        return v != "0" && v != "false" && v != "off"
    }

    fun align(p: Element): String = Ooxml.attr(Ooxml.kid(Ooxml.kid(p, "pPr"), "jc"), "val", Ooxml.W) ?: "left"

    private val pPrOrder = listOf(
        "pStyle", "keepNext", "keepLines", "pageBreakBefore", "framePr", "widowControl", "numPr", "suppressLineNumbers",
        "pBdr", "shd", "tabs", "suppressAutoHyphens", "kinsoku", "wordWrap", "overflowPunct", "topLinePunct", "autoSpaceDE",
        "autoSpaceDN", "bidi", "adjustRightInd", "snapToGrid", "spacing", "ind", "contextualSpacing", "mirrorIndents",
        "suppressOverlap", "jc", "textDirection", "textAlignment", "textboxTightWrap", "outlineLvl", "divId", "cnfStyle",
        "rPr", "sectPr", "pPrChange"
    )
    private val rPrOrder = listOf(
        "rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow", "emboss",
        "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern", "position", "sz", "szCs",
        "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs", "em", "lang", "eastAsianLayout",
        "specVanish", "oMath"
    )

    private fun wEl(local: String): Element = doc.createElementNS(Ooxml.W, "w:$local")

    private fun wVal(local: String, v: String): Element = wEl(local).apply { setAttributeNS(Ooxml.W, "w:val", v) }

    /**
     * Rewrites a paragraph from edited text. Text containing line breaks becomes several paragraphs
     * that share the original paragraph formatting.
     */
    fun write(p: Element, segs: List<Seg>, alignment: String?) {
        val paras = ArrayList<MutableList<Seg>>().apply { add(ArrayList()) }
        for (s in segs) {
            val parts = s.text.split('\n')
            parts.forEachIndexed { k, part ->
                if (k > 0) paras.add(ArrayList())
                if (part.isNotEmpty()) paras.last().add(s.copy(text = part))
            }
        }
        val baseRPr = Ooxml.kid(Ooxml.kid(p, "r"), "rPr")?.cloneNode(true) as Element?
        var pPr = Ooxml.kid(p, "pPr")
        if (alignment != null) {
            if (pPr == null) { pPr = wEl("pPr"); p.insertBefore(pPr, p.firstChild) }
            Ooxml.kid(pPr, "jc")?.let { pPr.removeChild(it) }
            if (alignment != "left") Ooxml.insertOrdered(pPr, wVal("jc", alignment), pPrOrder)
        }
        fill(p, paras[0], baseRPr)
        var after: Node = p
        for (k in 1 until paras.size) {
            val np = wEl("p")
            pPr?.let { np.appendChild(it.cloneNode(true)) }
            fill(np, paras[k], baseRPr)
            p.parentNode.insertBefore(np, after.nextSibling)
            after = np
        }
    }

    private fun fill(p: Element, segs: List<Seg>, baseRPr: Element?) {
        Ooxml.kids(p).filter { it.localName != "pPr" }.forEach { p.removeChild(it) }
        for (s in segs) {
            val r = wEl("r")
            val rPr = (baseRPr?.cloneNode(true) as Element?) ?: wEl("rPr")
            Ooxml.kids(rPr).filter { it.localName in setOf("b", "bCs", "i", "iCs", "u", "sz", "szCs") }.forEach { rPr.removeChild(it) }
            if (s.b) { Ooxml.insertOrdered(rPr, wEl("b"), rPrOrder); Ooxml.insertOrdered(rPr, wEl("bCs"), rPrOrder) }
            if (s.i) { Ooxml.insertOrdered(rPr, wEl("i"), rPrOrder); Ooxml.insertOrdered(rPr, wEl("iCs"), rPrOrder) }
            s.sz?.let {
                val hp = Math.round(it * 2).toString()
                Ooxml.insertOrdered(rPr, wVal("sz", hp), rPrOrder); Ooxml.insertOrdered(rPr, wVal("szCs", hp), rPrOrder)
            }
            if (s.u) Ooxml.insertOrdered(rPr, wVal("u", "single"), rPrOrder)
            if (Ooxml.kids(rPr).isNotEmpty()) r.appendChild(rPr)
            s.text.split('\t').forEachIndexed { k, part ->
                if (k > 0) r.appendChild(wEl("tab"))
                if (part.isNotEmpty()) r.appendChild(wEl("t").apply {
                    setAttributeNS(Ooxml.XML_NS, "xml:space", "preserve")
                    textContent = part
                })
            }
            p.appendChild(r)
        }
    }

    fun save(out: File = file) {
        entries["word/document.xml"] = Ooxml.bytes(doc)
        Ooxml.writeZip(out, entries)
    }

    companion object {
        private const val CT = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
            "</Types>"
        private const val RELS = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
            "</Relationships>"

        /** Writes a .docx whose body is the given XML (paragraphs and tables) */
        fun create(out: File, bodyXml: String) {
            val document = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
                "<w:document xmlns:w=\"${Ooxml.W}\"><w:body>" + bodyXml.ifEmpty { "<w:p/>" } +
                "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
                "<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>" +
                "</w:sectPr></w:body></w:document>"
            Ooxml.writeZip(out, linkedMapOf(
                "[Content_Types].xml" to CT.toByteArray(), "_rels/.rels" to RELS.toByteArray(),
                "word/document.xml" to document.toByteArray()
            ))
        }
    }
}

// =====================================================================================
// Excel (.xlsx)
// =====================================================================================

class XlsxBook(private val file: File) {

    class Sheet(val name: String, val path: String, val doc: Document, val data: Element) {
        val cells = HashMap<Long, Element>()
        var maxRow = 0
        var maxCol = 0
    }

    private val entries = Ooxml.readZip(file)
    private val shared = ArrayList<String>()
    val sheets = ArrayList<Sheet>()
    private val workbook: Document
    var dirty = false

    init {
        entries["xl/sharedStrings.xml"]?.let { b ->
            val d = Ooxml.parse(b)
            Ooxml.kids(d.documentElement, "si").forEach { si -> shared += Ooxml.descendants(si, "t").joinToString("") { it.textContent } }
        }
        workbook = Ooxml.parse(entries["xl/workbook.xml"] ?: error("This Excel file has no workbook"))
        val rels = entries["xl/_rels/workbook.xml.rels"]?.let { Ooxml.parse(it) }
        val targets = HashMap<String, String>()
        rels?.let { Ooxml.kids(it.documentElement, "Relationship").forEach { r -> targets[r.getAttribute("Id")] = r.getAttribute("Target") } }
        val rNs = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        for (s in Ooxml.kids(Ooxml.kid(workbook.documentElement, "sheets"), "sheet")) {
            val t = targets[s.getAttributeNS(rNs, "id")] ?: continue
            val path = if (t.startsWith("/")) t.removePrefix("/") else "xl/" + t.removePrefix("./")
            val b = entries[path] ?: continue
            val d = Ooxml.parse(b)
            val data = Ooxml.kid(d.documentElement, "sheetData") ?: continue
            val sh = Sheet(s.getAttribute("name"), path, d, data)
            for (row in Ooxml.kids(data, "row")) for (c in Ooxml.kids(row, "c")) {
                val ref = parseRef(c.getAttribute("r")) ?: continue
                sh.cells[key(ref.first, ref.second)] = c
                sh.maxRow = maxOf(sh.maxRow, ref.first)
                sh.maxCol = maxOf(sh.maxCol, ref.second)
            }
            sheets += sh
        }
        if (sheets.isEmpty()) error("No worksheets were found in this file")
    }

    fun display(sh: Sheet, row: Int, col: Int): String {
        val c = sh.cells[key(row, col)] ?: return ""
        val t = c.getAttribute("t")
        val v = Ooxml.kid(c, "v")?.textContent
        return when (t) {
            "s" -> v?.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
            "inlineStr" -> Ooxml.descendants(c, "t").joinToString("") { it.textContent }
            "b" -> if (v == "1") "TRUE" else "FALSE"
            "str", "e" -> v ?: ""
            else -> v?.let { fmtNum(it) } ?: ""
        }
    }

    fun raw(sh: Sheet, row: Int, col: Int): String {
        val c = sh.cells[key(row, col)] ?: return ""
        Ooxml.kid(c, "f")?.let { return "=" + it.textContent }
        return display(sh, row, col)
    }

    fun isNumber(sh: Sheet, row: Int, col: Int): Boolean {
        val c = sh.cells[key(row, col)] ?: return false
        val t = c.getAttribute("t")
        return (t.isEmpty() || t == "n") && Ooxml.kid(c, "v") != null
    }

    fun number(sh: Sheet, row: Int, col: Int): Double? {
        val c = sh.cells[key(row, col)] ?: return null
        val t = c.getAttribute("t")
        if (t.isNotEmpty() && t != "n") return display(sh, row, col).replace(",", "").toDoubleOrNull()
        return Ooxml.kid(c, "v")?.textContent?.toDoubleOrNull()
    }

    fun set(sh: Sheet, row: Int, col: Int, input: String) {
        dirty = true
        val text = input.trim()
        val existing = sh.cells[key(row, col)]
        if (text.isEmpty()) {
            existing?.let { it.parentNode.removeChild(it); sh.cells.remove(key(row, col)) }
            recalc(sh)
            return
        }
        val c = existing ?: createCell(sh, row, col)
        Ooxml.kids(c).forEach { c.removeChild(it) }
        c.removeAttribute("t")
        val num = text.replace(",", "").toDoubleOrNull()
        when {
            text.startsWith("=") && text.length > 1 -> c.appendChild(Ooxml.el(sh.doc, c, "f").apply { textContent = text.substring(1) })
            num != null && !text.startsWith("0") || num != null && (text == "0" || text.startsWith("0.")) ->
                c.appendChild(Ooxml.el(sh.doc, c, "v").apply { textContent = fmtNum(num.toString()) })
            else -> {
                c.setAttribute("t", "inlineStr")
                val isEl = Ooxml.el(sh.doc, c, "is")
                isEl.appendChild(Ooxml.el(sh.doc, c, "t").apply {
                    setAttributeNS(Ooxml.XML_NS, "xml:space", "preserve")
                    textContent = text
                })
                c.appendChild(isEl)
            }
        }
        sh.maxRow = maxOf(sh.maxRow, row)
        sh.maxCol = maxOf(sh.maxCol, col)
        recalc(sh)
    }

    private fun createCell(sh: Sheet, row: Int, col: Int): Element {
        val rowEl = Ooxml.kids(sh.data, "row").firstOrNull { it.getAttribute("r").toIntOrNull() == row } ?: run {
            val r = Ooxml.el(sh.doc, sh.data, "row").apply { setAttribute("r", row.toString()) }
            val before = Ooxml.kids(sh.data, "row").firstOrNull { (it.getAttribute("r").toIntOrNull() ?: 0) > row }
            if (before != null) sh.data.insertBefore(r, before) else sh.data.appendChild(r)
            r
        }
        rowEl.removeAttribute("spans")
        val c = Ooxml.el(sh.doc, sh.data, "c").apply { setAttribute("r", ref(row, col)) }
        val before = Ooxml.kids(rowEl, "c").firstOrNull { (parseRef(it.getAttribute("r"))?.second ?: 0) > col }
        if (before != null) rowEl.insertBefore(c, before) else rowEl.appendChild(c)
        sh.cells[key(row, col)] = c
        return c
    }

    /** Recalculates formulas the app understands and stores the results, so they show here and in Excel */
    fun recalc(sh: Sheet) {
        val formulas = sh.cells.values.filter { Ooxml.kid(it, "f") != null }
        repeat(3) {
            for (c in formulas) {
                val f = Ooxml.kid(c, "f")?.textContent ?: continue
                val v = try {
                    Formula(f) { r, col -> number(sh, r, col) }.eval()
                } catch (e: Exception) { null } ?: continue
                Ooxml.kid(c, "v")?.let { c.removeChild(it) }
                c.removeAttribute("t")
                c.appendChild(Ooxml.el(sh.doc, c, "v").apply { textContent = fmtNum(v.toString()) })
            }
        }
    }

    fun save(out: File = file) {
        for (sh in sheets) {
            // drop the cached sheet dimension, Excel recomputes it
            Ooxml.kid(sh.doc.documentElement, "dimension")?.let { it.parentNode.removeChild(it) }
            entries[sh.path] = Ooxml.bytes(sh.doc)
        }
        // ask Excel to recalculate everything when the file is opened
        val wb = workbook.documentElement
        val calc = Ooxml.kid(wb, "calcPr") ?: Ooxml.el(workbook, wb, "calcPr").also {
            val after = listOf("oleSize", "customWorkbookViews", "pivotCaches", "smartTagPr", "smartTagTypes", "webPublishing", "fileRecoveryPr", "webPublishObjects", "extLst")
            val before = Ooxml.kids(wb).firstOrNull { e -> e.localName in after }
            if (before != null) wb.insertBefore(it, before) else wb.appendChild(it)
        }
        calc.setAttribute("fullCalcOnLoad", "1")
        entries["xl/workbook.xml"] = Ooxml.bytes(workbook)
        // a stale calculation chain makes Excel offer to "repair" the file
        if (entries.remove("xl/calcChain.xml") != null) {
            entries["[Content_Types].xml"]?.let { b ->
                entries["[Content_Types].xml"] = String(b).replace(Regex("<Override[^>]*calcChain[^>]*/>"), "").toByteArray()
            }
            entries["xl/_rels/workbook.xml.rels"]?.let { b ->
                entries["xl/_rels/workbook.xml.rels"] = String(b).replace(Regex("<Relationship[^>]*calcChain[^>]*/>"), "").toByteArray()
            }
        }
        Ooxml.writeZip(out, entries)
        dirty = false
    }

    companion object {
        fun key(row: Int, col: Int) = row.toLong() * 100000L + col

        fun colName(col: Int): String {
            var n = col
            val sb = StringBuilder()
            while (n > 0) { val m = (n - 1) % 26; sb.insert(0, ('A' + m)); n = (n - 1) / 26 }
            return sb.toString()
        }

        fun ref(row: Int, col: Int) = colName(col) + row

        /** "B12" → (12, 2) */
        fun parseRef(r: String): Pair<Int, Int>? {
            val m = Regex("^\\$?([A-Za-z]{1,3})\\$?(\\d+)$").find(r.trim()) ?: return null
            var col = 0
            for (ch in m.groupValues[1].uppercase()) col = col * 26 + (ch - 'A' + 1)
            return m.groupValues[2].toInt() to col
        }

        fun fmtNum(s: String): String {
            val d = s.toDoubleOrNull() ?: return s
            if (d.isNaN() || d.isInfinite()) return s
            val b = BigDecimal(d).round(java.math.MathContext(15)).stripTrailingZeros()
            return if (b.signum() == 0) "0" else b.toPlainString()
        }

        private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

        /** Creates a workbook with one or more sheets of values (numbers stay numbers) */
        fun create(out: File, sheets: List<Pair<String, List<List<String>>>>) {
            val list = sheets.ifEmpty { listOf("Sheet1" to emptyList()) }
            val m = LinkedHashMap<String, ByteArray>()
            m["[Content_Types].xml"] = ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
                "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
                "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>" +
                list.indices.joinToString("") { "<Override PartName=\"/xl/worksheets/sheet${it + 1}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" } +
                "</Types>").toByteArray()
            m["_rels/.rels"] = ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
                "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>" +
                "</Relationships>").toByteArray()
            m["xl/workbook.xml"] = ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
                "<workbook xmlns=\"${Ooxml.S}\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets>" +
                list.mapIndexed { i, (name, _) -> "<sheet name=\"${esc(name.take(31))}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>" }.joinToString("") +
                "</sheets><calcPr fullCalcOnLoad=\"1\"/></workbook>").toByteArray()
            m["xl/_rels/workbook.xml.rels"] = ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
                "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                list.indices.joinToString("") { "<Relationship Id=\"rId${it + 1}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet${it + 1}.xml\"/>" } +
                "<Relationship Id=\"rId${list.size + 1}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
                "</Relationships>").toByteArray()
            m["xl/styles.xml"] = ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
                "<styleSheet xmlns=\"${Ooxml.S}\"><fonts count=\"1\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>" +
                "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>" +
                "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>" +
                "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
                "<cellXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/></cellXfs>" +
                "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>").toByteArray()
            list.forEachIndexed { i, (_, rows) ->
                val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><worksheet xmlns=\"${Ooxml.S}\"><sheetData>")
                rows.forEachIndexed { r, cells ->
                    if (cells.all { it.isBlank() }) return@forEachIndexed
                    sb.append("<row r=\"${r + 1}\">")
                    cells.forEachIndexed { c, v0 ->
                        val v = v0.trim()
                        if (v.isEmpty()) return@forEachIndexed
                        val ref = ref(r + 1, c + 1)
                        val n = v.replace(",", "").removePrefix("₹").toDoubleOrNull()
                        if (n != null && Regex("^-?[₹]?[\\d,]*\\.?\\d+$").matches(v) && !(v.length > 1 && v.startsWith("0") && !v.startsWith("0.")))
                            sb.append("<c r=\"$ref\"><v>${fmtNum(n.toString())}</v></c>")
                        else sb.append("<c r=\"$ref\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${esc(v)}</t></is></c>")
                    }
                    sb.append("</row>")
                }
                sb.append("</sheetData></worksheet>")
                m["xl/worksheets/sheet${i + 1}.xml"] = sb.toString().toByteArray()
            }
            Ooxml.writeZip(out, m)
        }
    }
}

/**
 * Small spreadsheet formula evaluator: numbers, cell references, + - * / ^, brackets,
 * and SUM, AVERAGE, MIN, MAX, COUNT, ROUND, ABS over cells and ranges.
 */
class Formula(src: String, private val cell: (Int, Int) -> Double?) {
    private val s = src.replace(" ", "").uppercase()
    private var p = 0

    fun eval(): Double {
        val v = expr()
        if (p != s.length) error("Unsupported formula")
        return v
    }

    private fun expr(): Double {
        var v = term()
        while (p < s.length && (s[p] == '+' || s[p] == '-')) {
            val op = s[p++]
            val r = term()
            v = if (op == '+') v + r else v - r
        }
        return v
    }

    private fun term(): Double {
        var v = power()
        while (p < s.length && (s[p] == '*' || s[p] == '/')) {
            val op = s[p++]
            val r = power()
            v = if (op == '*') v * r else { if (r == 0.0) error("#DIV/0!"); v / r }
        }
        return v
    }

    private fun power(): Double {
        var v = unary()
        while (p < s.length && s[p] == '^') { p++; v = Math.pow(v, unary()) }
        return v
    }

    private fun unary(): Double = when {
        p < s.length && s[p] == '-' -> { p++; -unary() }
        p < s.length && s[p] == '+' -> { p++; unary() }
        else -> primary()
    }

    private fun primary(): Double {
        if (p >= s.length) error("Unexpected end")
        if (s[p] == '(') { p++; val v = expr(); expect(')'); return v }
        if (s[p].isDigit() || s[p] == '.') {
            val st = p
            while (p < s.length && (s[p].isDigit() || s[p] == '.')) p++
            if (p < s.length && s[p] == '%') { p++; return s.substring(st, p - 1).toDouble() / 100 }
            return s.substring(st, p).toDouble()
        }
        val st = p
        while (p < s.length && (s[p].isLetterOrDigit() || s[p] == '$')) p++
        val word = s.substring(st, p)
        if (p < s.length && s[p] == '(') {
            p++
            val args = ArrayList<Double>()
            if (p < s.length && s[p] != ')') {
                do { args.addAll(arg()) } while (p < s.length && s[p] == ',' && p++ >= 0)
            }
            expect(')')
            return when (word) {
                "SUM" -> args.sum()
                "AVERAGE" -> if (args.isEmpty()) 0.0 else args.average()
                "MIN" -> args.minOrNull() ?: 0.0
                "MAX" -> args.maxOrNull() ?: 0.0
                "COUNT" -> args.size.toDouble()
                "ABS" -> Math.abs(args.firstOrNull() ?: 0.0)
                "ROUND" -> {
                    val d = args.getOrElse(1) { 0.0 }.toInt()
                    BigDecimal(args.firstOrNull() ?: 0.0).setScale(d, java.math.RoundingMode.HALF_UP).toDouble()
                }
                else -> error("Unsupported function $word")
            }
        }
        val r = XlsxBook.parseRef(word) ?: error("Unsupported reference $word")
        return cell(r.first, r.second) ?: 0.0
    }

    /** A function argument: an expression or a range like A1:B5 */
    private fun arg(): List<Double> {
        val m = Regex("^\\$?[A-Z]{1,3}\\$?\\d+:\\$?[A-Z]{1,3}\\$?\\d+").find(s.substring(p))
        if (m != null) {
            p += m.value.length
            val (a, b) = m.value.split(':').map { XlsxBook.parseRef(it)!! }
            val out = ArrayList<Double>()
            for (r in minOf(a.first, b.first)..maxOf(a.first, b.first))
                for (c in minOf(a.second, b.second)..maxOf(a.second, b.second)) cell(r, c)?.let { out += it }
            return out
        }
        return listOf(expr())
    }

    private fun expect(c: Char) {
        if (p >= s.length || s[p] != c) error("Expected $c")
        p++
    }
}
