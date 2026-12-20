package com.scankaro.app

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Saare PDF tools */
object PdfOps {

    private data class Q(val jpeg: Float, val maxDim: Int)

    private fun quality(c: Context): Q = when (Prefs.quality(c)) {
        0 -> Q(0.85f, 2400)
        2 -> Q(0.5f, 1300)
        else -> Q(0.7f, 1800)
    }

    private fun addImagePage(doc: PDDocument, bmp: Bitmap, jpeg: Float) {
        val a4 = PDRectangle.A4
        val rect = if (bmp.width > bmp.height) PDRectangle(a4.height, a4.width)
        else PDRectangle(a4.width, a4.height)
        val page = PDPage(rect)
        doc.addPage(page)
        val img = JPEGFactory.createFromImage(doc, bmp, jpeg)
        val m = 18f
        val s = min((rect.width - 2 * m) / bmp.width, (rect.height - 2 * m) / bmp.height)
        val w = bmp.width * s
        val h = bmp.height * s
        PDPageContentStream(doc, page).use {
            it.drawImage(img, (rect.width - w) / 2, (rect.height - h) / 2, w, h)
        }
    }

    /** Keeps PDF data in a cache file instead of memory, so documents with 100+ pages can be built */
    private fun mem(c: Context): MemoryUsageSetting =
        MemoryUsageSetting.setupTempFileOnly().setTempDir(c.cacheDir)

    fun imagesToPdf(c: Context, uris: List<Uri>, out: File, progress: (String) -> Unit) {
        val q = quality(c)
        val tmp = File(out.parentFile, out.name + ".tmp")
        try {
            PDDocument(mem(c)).use { doc ->
                uris.forEachIndexed { i, u ->
                    progress("Adding page ${i + 1} of ${uris.size}…")
                    val bmp = Store.loadBitmap(c, u, q.maxDim) ?: return@forEachIndexed
                    addImagePage(doc, bmp, q.jpeg)
                    bmp.recycle()
                }
                if (doc.numberOfPages == 0) error("None of the images could be opened")
                progress("Saving ${doc.numberOfPages} page(s)…")
                doc.save(tmp)
            }
            if (!tmp.renameTo(out)) error("The document could not be saved")
        } finally {
            tmp.delete()
        }
    }

    /**
     * Appends images as new pages at the end of an existing PDF.
     * The original is replaced only after the new file is complete. Returns the new page count.
     */
    fun appendImages(c: Context, uris: List<Uri>, target: File, progress: (String) -> Unit): Int {
        val q = quality(c)
        val tmp = File(target.parentFile, target.name + ".tmp")
        try {
            val total = PDDocument.load(target, mem(c)).use { doc ->
                val before = doc.numberOfPages
                uris.forEachIndexed { i, u ->
                    progress("Adding page ${i + 1} of ${uris.size}…")
                    val bmp = Store.loadBitmap(c, u, q.maxDim) ?: return@forEachIndexed
                    addImagePage(doc, bmp, q.jpeg)
                    bmp.recycle()
                }
                if (doc.numberOfPages == before) error("None of the images could be opened")
                progress("Saving ${doc.numberOfPages} page(s)…")
                doc.save(tmp)
                doc.numberOfPages
            }
            if (!tmp.renameTo(target)) error("The document could not be saved")
            target.setLastModified(System.currentTimeMillis())
            return total
        } catch (e: InvalidPasswordException) {
            error("This PDF is password protected. Remove the password first.")
        } finally {
            tmp.delete()
        }
    }

    /** ID card: front aur back ek A4 page pe, asli card size (85.6 x 54 mm) mein */
    fun idCard(c: Context, uris: List<Uri>, out: File) {
        PDDocument().use { doc ->
            val a4 = PDRectangle.A4
            val page = PDPage(PDRectangle(a4.width, a4.height))
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                var y = a4.height - 100f
                for (u in uris.take(2)) {
                    val bmp = Store.loadBitmap(c, u, 1600) ?: continue
                    val landscape = bmp.width >= bmp.height
                    val w = if (landscape) 243f else 153f
                    val h = w * bmp.height / bmp.width
                    y -= h
                    val img = JPEGFactory.createFromImage(doc, bmp, 0.85f)
                    cs.drawImage(img, (a4.width - w) / 2, y, w, h)
                    y -= 50f
                    bmp.recycle()
                }
            }
            doc.save(out)
        }
    }

    fun merge(files: List<File>, out: File) {
        val m = PDFMergerUtility()
        files.forEach { m.addSource(it) }
        m.destinationFileName = out.absolutePath
        m.mergeDocuments(MemoryUsageSetting.setupMixed(32L * 1024 * 1024))
    }

    /** "1-3, 5" jaisa text padh kar page index (0 se) deta hai */
    fun parsePages(spec: String, total: Int): List<Int> {
        val set = LinkedHashSet<Int>()
        spec.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { part ->
            val ab = part.split('-').map { it.trim().toIntOrNull() ?: error("'$part' is not a valid page range") }
            if (ab.size > 2) error("'$part' is not a valid page range")
            val a = ab[0]
            val b = ab.last()
            if (a < 1 || b > total || a > b) error("Page '$part' is out of range. This PDF has $total pages.")
            for (p in a..b) set += p - 1
        }
        if (set.isEmpty()) error("Please enter page numbers")
        return set.toList()
    }

    fun extract(src: File, spec: String, out: File) {
        PDDocument.load(src).use { d ->
            val pages = parsePages(spec, d.numberOfPages)
            PDDocument().use { n ->
                pages.forEach { n.importPage(d.getPage(it)) }
                n.save(out)
            }
        }
    }

    fun removePages(src: File, spec: String, out: File) {
        PDDocument.load(src).use { d ->
            val pages = parsePages(spec, d.numberOfPages)
            if (pages.size >= d.numberOfPages) error("All pages cannot be deleted; at least one must remain")
            pages.sortedDescending().forEach { d.removePage(it) }
            d.save(out)
        }
    }

    fun rotate(src: File, degrees: Int, out: File) {
        PDDocument.load(src).use { d ->
            for (p in d.pages) p.rotation = (p.rotation + degrees) % 360
            d.save(out)
        }
    }

    /** Rotates only the given pages (0-based) */
    fun rotatePages(src: File, pages: List<Int>, degrees: Int, out: File) {
        PDDocument.load(src).use { d ->
            for (i in pages) if (i in 0 until d.numberOfPages) {
                val p = d.getPage(i)
                p.rotation = (p.rotation + degrees) % 360
            }
            d.save(out)
        }
    }

    fun lock(src: File, password: String, out: File) {
        PDDocument.load(src).use { d ->
            if (d.isEncrypted) error("This PDF is already password protected")
            val policy = StandardProtectionPolicy(password, password, AccessPermission())
            policy.encryptionKeyLength = 128
            d.protect(policy)
            d.save(out)
        }
    }

    fun unlock(src: File, password: String, out: File) {
        val d = try {
            PDDocument.load(src, password)
        } catch (e: InvalidPasswordException) {
            error("Incorrect password")
        }
        d.use {
            it.isAllSecurityToBeRemoved = true
            it.save(out)
        }
    }

    /** Har page ko photo bana kar kam quality pe dobara jodta hai, isse file chhoti ho jaati hai */
    fun compress(src: File, out: File, dpi: Int, jpeg: Float, progress: (String) -> Unit) {
        PDDocument().use { doc ->
            Store.open(src) { r ->
                for (i in 0 until r.pageCount) {
                    progress("Compressing page ${i + 1} of ${r.pageCount}…")
                    val p = r.openPage(i)
                    val wPt = p.width.toFloat()
                    val hPt = p.height.toFloat()
                    p.close()
                    val bmp = Store.renderPage(r, i, (wPt * dpi / 72f).toInt().coerceAtLeast(100))
                    val page = PDPage(PDRectangle(wPt, hPt))
                    doc.addPage(page)
                    val img = JPEGFactory.createFromImage(doc, bmp, jpeg)
                    PDPageContentStream(doc, page).use { it.drawImage(img, 0f, 0f, wPt, hPt) }
                    bmp.recycle()
                }
            }
            doc.save(out)
        }
    }

    fun watermark(src: File, text: String, out: File) {
        val font = PDType1Font.HELVETICA_BOLD
        val unit = try {
            font.getStringWidth(text) / 1000f
        } catch (e: Exception) {
            error("Watermark text supports English letters and numbers only")
        }
        if (unit <= 0f) error("Please enter watermark text")
        PDDocument.load(src).use { d ->
            for (page in d.pages) {
                val box = page.mediaBox
                val diag = sqrt(box.width * box.width + box.height * box.height)
                val size = min(min(box.width, box.height) / 7f, diag * 0.75f / unit)
                val tw = unit * size
                val ang = Math.toRadians(45.0)
                val x = box.width / 2 - (cos(ang) * tw / 2).toFloat()
                val y = box.height / 2 - (sin(ang) * tw / 2).toFloat()
                PDPageContentStream(d, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    val gs = PDExtendedGraphicsState()
                    gs.nonStrokingAlphaConstant = 0.22f
                    cs.setGraphicsStateParameters(gs)
                    cs.setNonStrokingColor(PDColor(floatArrayOf(0.8f, 0.1f, 0.1f), PDDeviceRGB.INSTANCE))
                    cs.beginText()
                    cs.setFont(font, size)
                    cs.setTextMatrix(Matrix.getRotateInstance(ang, x, y))
                    cs.showText(text)
                    cs.endText()
                }
            }
            d.save(out)
        }
    }

    fun toImages(src: File, outDir: File, progress: (String) -> Unit): List<File> {
        outDir.deleteRecursively()
        outDir.mkdirs()
        return Store.open(src) { r ->
            (0 until r.pageCount).map { i ->
                progress("Exporting page ${i + 1} of ${r.pageCount}…")
                val bmp = Store.renderPage(r, i, 1600)
                val f = File(outDir, "${Store.cleanName(src.nameWithoutExtension)} page ${i + 1}.jpg")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                bmp.recycle()
                f
            }
        }
    }
}
