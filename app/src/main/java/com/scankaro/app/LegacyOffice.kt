package com.scankaro.app

import android.content.Context
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.hwpf.extractor.WordExtractor
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.DateUtil
import java.io.File
import java.math.BigDecimal

/**
 * Converts older and "fake" Office files to .docx / .xlsx so they open in the editors:
 * Excel 97-2003 (.xls), Word 97-2003 (.doc), and the HTML or XML "spreadsheets"
 * that many banks and portals save with an .xls name.
 */
object LegacyOffice {

    /** Returns the converted file in Scan Karo's documents, or null if [src] is none of these formats */
    fun convert(c: Context, src: File, baseName: String): File? {
        val head = ByteArray(512)
        val n = src.inputStream().use { it.read(head) }.coerceAtLeast(0)
        val isOle = n >= 4 && head[0] == 0xD0.toByte() && head[1] == 0xCF.toByte() && head[2] == 0x11.toByte() && head[3] == 0xE0.toByte()
        if (isOle) {
            excel97(src)?.let { sheets -> return write(c, baseName, sheets) }
            word97(src)?.let { lines ->
                val out = Store.newFile(Store.docsDir(c), baseName, "docx")
                Ocr.writeDocx(listOf(lines), out)
                return out
            }
            return null
        }
        val text = String(head, 0, n, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n', '\t').lowercase()
        if (text.startsWith("<")) {
            val all = src.readText(guessCharset(src))
            val lower = all.lowercase()
            return when {
                lower.contains("urn:schemas-microsoft-com:office:spreadsheet") && lower.contains("<worksheet") -> write(c, baseName, xml2003(all))
                lower.contains("<table") -> write(c, baseName, html(all))
                else -> null
            }
        }
        return null
    }

    private fun write(c: Context, base: String, sheets: List<Pair<String, List<List<String>>>>): File? {
        if (sheets.isEmpty()) return null
        val out = Store.newFile(Store.docsDir(c), base, "xlsx")
        XlsxBook.create(out, sheets)
        return out
    }

    private fun guessCharset(f: File) = try {
        val b = f.inputStream().use { s -> ByteArray(2).also { s.read(it) } }
        if (b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) Charsets.UTF_16LE
        else if (b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) Charsets.UTF_16BE else Charsets.UTF_8
    } catch (e: Exception) { Charsets.UTF_8 }

    // ---------------- Excel 97-2003 ----------------

    private fun excel97(f: File): List<Pair<String, List<List<String>>>>? = try {
        f.inputStream().use { input ->
            val wb = HSSFWorkbook(input)
            val fmt = DataFormatter()
            (0 until wb.numberOfSheets).map { i ->
                val sh = wb.getSheetAt(i)
                val rows = (0..sh.lastRowNum).map { r ->
                    val row = sh.getRow(r) ?: return@map emptyList<String>()
                    (0 until maxOf(0, row.lastCellNum.toInt())).map { col -> row.getCell(col)?.let { value(it, fmt) } ?: "" }
                }
                wb.getSheetName(i) to rows
            }.also { wb.close() }
        }
    } catch (e: Exception) {
        null
    }

    private fun value(cell: Cell, fmt: DataFormatter): String {
        val type = if (cell.cellTypeEnum == CellType.FORMULA) cell.cachedFormulaResultTypeEnum else cell.cellTypeEnum
        return when (type) {
            CellType.NUMERIC ->
                if (DateUtil.isCellDateFormatted(cell)) fmt.formatCellValue(cell)
                else BigDecimal(cell.numericCellValue).round(java.math.MathContext(15)).stripTrailingZeros().toPlainString()
            CellType.STRING -> cell.richStringCellValue.string
            CellType.BOOLEAN -> if (cell.booleanCellValue) "TRUE" else "FALSE"
            else -> ""
        }
    }

    // ---------------- Word 97-2003 ----------------

    private fun word97(f: File): List<String>? = try {
        f.inputStream().use { input ->
            val ex = WordExtractor(input)
            ex.paragraphText.map { it.trimEnd('\r', '\n').replace('\u0007', '\t').replace(Regex("\t+$"), "") }
                .also { ex.close() }
        }
    } catch (e: Exception) {
        null
    }

    // ---------------- HTML tables saved as .xls ----------------

    private fun html(s: String): List<Pair<String, List<List<String>>>> {
        val tables = Regex("<table\\b.*?</table>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(s).toList()
        val rows = ArrayList<List<String>>()
        tables.forEachIndexed { k, t ->
            if (k > 0) rows += listOf("")
            Regex("<tr\\b.*?</tr>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(t.value).forEach { tr ->
                val cells = ArrayList<String>()
                Regex("<t([dh])\\b([^>]*)>(.*?)</t\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(tr.value).forEach { td ->
                    cells += clean(td.groupValues[3])
                    val span = Regex("colspan\\s*=\\s*[\"']?(\\d+)", RegexOption.IGNORE_CASE).find(td.groupValues[2])?.groupValues?.get(1)?.toIntOrNull() ?: 1
                    repeat((span - 1).coerceIn(0, 50)) { cells += "" }
                }
                rows += cells
            }
        }
        return listOf("Sheet1" to rows)
    }

    // ---------------- XML Spreadsheet 2003 ----------------

    private fun xml2003(s: String): List<Pair<String, List<List<String>>>> {
        val ws = Regex("<(?:ss:)?Worksheet\\b([^>]*)>(.*?)</(?:ss:)?Worksheet>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(s)
        return ws.mapIndexed { i, w ->
            val name = Regex("Name\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(w.groupValues[1])?.groupValues?.get(1) ?: "Sheet${i + 1}"
            val rows = ArrayList<List<String>>()
            Regex("<(?:ss:)?Row\\b([^>]*?)(/>|>(.*?)</(?:ss:)?Row>)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(w.groupValues[2]).forEach { r ->
                Regex("Index\\s*=\\s*\"(\\d+)\"", RegexOption.IGNORE_CASE).find(r.groupValues[1])?.groupValues?.get(1)?.toIntOrNull()?.let { idx ->
                    while (rows.size < idx - 1) rows += emptyList<String>()
                }
                val cells = ArrayList<String>()
                Regex("<(?:ss:)?Cell\\b([^>]*?)(/>|>(.*?)</(?:ss:)?Cell>)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(r.groupValues[3]).forEach { c ->
                    Regex("Index\\s*=\\s*\"(\\d+)\"", RegexOption.IGNORE_CASE).find(c.groupValues[1])?.groupValues?.get(1)?.toIntOrNull()?.let { idx ->
                        while (cells.size < idx - 1) cells += ""
                    }
                    val data = Regex("<(?:ss:)?Data\\b[^>]*>(.*?)</(?:ss:)?Data>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(c.groupValues[3])
                    cells += data?.let { clean(it.groupValues[1]) } ?: ""
                }
                rows += cells
            }
            name to rows
        }.toList()
    }

    private fun clean(s: String): String = s
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: "" }
        .replace(Regex("\\s+"), " ")
        .trim()
}
