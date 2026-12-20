package com.scankaro.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** App ki settings */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("scankaro", Context.MODE_PRIVATE)

    /** 0 = High, 1 = Medium, 2 = Low */
    fun quality(c: Context): Int = sp(c).getInt("quality", 1)
    fun setQuality(c: Context, q: Int) = sp(c).edit().putInt("quality", q).apply()
}

/** Files, naam, thumbnail aur PDF pages render karne ke helpers */
object Store {
    fun docsDir(c: Context) = File(c.filesDir, "scans").apply { mkdirs() }
    fun exportsDir(c: Context) = File(c.cacheDir, "shared").apply { mkdirs() }

    val DOC_TYPES = setOf("pdf", "docx", "xlsx")

    /** All documents: PDFs, Word and Excel files */
    fun listDocs(c: Context): List<File> =
        docsDir(c).listFiles { f -> f.isFile && f.extension.lowercase() in DOC_TYPES }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

    /** PDF documents only */
    fun listPdfs(c: Context): List<File> = listDocs(c).filter { it.extension.equals("pdf", true) }

    fun stamp(): String = SimpleDateFormat("dd-MM-yyyy HH.mm", Locale.US).format(Date())
    fun dateText(f: File): String =
        SimpleDateFormat("dd/MM/yy HH:mm", Locale.US).format(Date(f.lastModified()))

    fun cleanName(s: String) = s.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(80)

    fun newFile(dir: File, base: String, ext: String): File {
        val clean = cleanName(base).ifEmpty { "Scan" }
        var f = File(dir, "$clean.$ext")
        var i = 2
        while (f.exists()) {
            f = File(dir, "$clean $i.$ext"); i++
        }
        return f
    }

    fun newDoc(c: Context, base: String) = newFile(docsDir(c), base, "pdf")

    fun uriFor(c: Context, f: File): Uri =
        FileProvider.getUriForFile(c, "${c.packageName}.fileprovider", f)

    fun sizeText(bytes: Long): String {
        val kb = bytes / 1024.0
        return if (kb >= 1024) String.format(Locale.US, "%.1f MB", kb / 1024)
        else String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
    }

    fun copyUriTo(c: Context, uri: Uri, out: File): Boolean = try {
        c.contentResolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { input.copyTo(it) }
        } != null
    } catch (e: Exception) {
        out.delete(); false
    }

    fun <T> open(f: File, block: (PdfRenderer) -> T): T {
        val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        val r = PdfRenderer(pfd)
        try {
            return block(r)
        } finally {
            r.close()
            try { pfd.close() } catch (_: Exception) {}
        }
    }

    fun renderPage(r: PdfRenderer, index: Int, width: Int): Bitmap {
        val p = r.openPage(index)
        try {
            val h = (width.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        } finally {
            p.close()
        }
    }

    /** -1 matlab PDF locked hai ya khul nahi rahi */
    fun pageCount(f: File): Int = try { open(f) { it.pageCount } } catch (e: Exception) { -1 }

    private val thumbs = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun thumbnail(f: File, width: Int): Bitmap? {
        val key = f.absolutePath + f.lastModified()
        thumbs.get(key)?.let { return it }
        return try {
            open(f) { renderPage(it, 0, width) }.also { thumbs.put(key, it) }
        } catch (e: Exception) {
            null
        }
    }

    /** Photo ko chhota karke kholta hai aur EXIF ke hisaab se seedha karta hai */
    fun loadBitmap(c: Context, uri: Uri, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) sample *= 2
        val decoded = c.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null

        val scale = minOf(1f, maxDim.toFloat() / maxOf(decoded.width, decoded.height))
        val deg = try {
            c.contentResolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0
        } catch (e: Exception) { 0 }
        if (scale >= 1f && deg == 0) return decoded

        val m = android.graphics.Matrix().apply {
            postScale(scale, scale)
            postRotate(deg.toFloat())
        }
        val out = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
        if (out !== decoded) decoded.recycle()
        return out
    }

    fun mimeOf(f: File): String = when (f.extension.lowercase()) {
        "pdf" -> "application/pdf"
        "docx" -> Ocr.DOCX_MIME
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "jpg", "jpeg" -> "image/jpeg"
        "json" -> "application/json"
        else -> "text/plain"
    }
}
