package com.scankaro.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipFile

/**
 * "Open with Scan Karo" from WhatsApp, file managers or e-mail.
 * Detects the real file type from its contents (apps often send Word/Excel files as a generic type),
 * saves it to Scan Karo and opens it in the right screen.
 */
class OpenActivity : AppCompatActivity() {

    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(FrameLayout(this).apply {
            addView(ProgressBar(this@OpenActivity), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            ))
        })
        if (savedInstanceState != null) return
        @Suppress("DEPRECATION")
        val uri: Uri? = intent.data ?: intent.getParcelableExtra(Intent.EXTRA_STREAM)
        if (uri == null) { finish(); return }

        io.execute {
            val result = runCatching {
                val name = displayName(uri) ?: "Document ${Store.stamp()}"
                val tmp = File(cacheDir, "open_${System.nanoTime()}")
                if (!Store.copyUriTo(this, uri, tmp)) error("The file could not be opened")
                val base = name.substringBeforeLast('.')
                val mime = contentResolver.getType(uri) ?: ""
                val ext = sniff(tmp) ?: if (name.endsWith(".pdf", true) || mime.contains("pdf")) "pdf" else null
                if (ext == null) {
                    // Excel/Word 97-2003, or HTML/XML "spreadsheets" saved as .xls by banks and portals
                    val converted = try { LegacyOffice.convert(this, tmp, base) } finally { tmp.delete() }
                    converted ?: error("This file type is not supported")
                } else {
                    val out = Store.newFile(Store.docsDir(this), base, ext)
                    if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
                    out
                }
            }
            runOnUiThread {
                result.onSuccess { f ->
                    val target = when (f.extension) {
                        "docx" -> Intent(this, WordActivity::class.java).putExtra(WordActivity.EXTRA_PATH, f.absolutePath)
                        "xlsx" -> Intent(this, ExcelActivity::class.java).putExtra(ExcelActivity.EXTRA_PATH, f.absolutePath)
                        else -> Intent(this, DocumentActivity::class.java).putExtra(DocumentActivity.EXTRA_PATH, f.absolutePath)
                    }
                    startActivity(target)
                }.onFailure { Toast.makeText(this, it.message ?: "Unable to open the file", Toast.LENGTH_LONG).show() }
                finish()
            }
        }
    }

    /** Returns pdf, docx or xlsx by looking inside the file */
    private fun sniff(f: File): String? {
        val head = ByteArray(1024)
        val n = f.inputStream().use { it.read(head) }.coerceAtLeast(0)
        // the PDF header may appear anywhere in the first 1 KB (some portals add bytes before it)
        if (String(head, 0, n, Charsets.ISO_8859_1).contains("%PDF")) return "pdf"
        if (n >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
            return try {
                ZipFile(f).use { z ->
                    when {
                        z.getEntry("word/document.xml") != null -> "docx"
                        z.getEntry("xl/workbook.xml") != null -> "xlsx"
                        else -> null
                    }
                }
            } catch (e: Exception) { null }
        }
        return null
    }

    private fun isOldOffice(f: File): Boolean = try {
        val h = ByteArray(4)
        f.inputStream().use { it.read(h) }
        h[0] == 0xD0.toByte() && h[1] == 0xCF.toByte() && h[2] == 0x11.toByte() && h[3] == 0xE0.toByte()
    } catch (e: Exception) { false }

    private fun displayName(u: Uri): String? = try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (e: Exception) {
        u.lastPathSegment
    }
}
