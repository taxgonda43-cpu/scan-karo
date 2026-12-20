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

/**
 * WhatsApp ya kisi bhi app se "Share" karke aayi PDF/photo.
 * "GST R1 (Scan Karo)" se aaye to seedha GST R1 me, warna Scan Karo me PDF save.
 */
class ShareActivity : AppCompatActivity() {

    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(FrameLayout(this).apply {
            addView(ProgressBar(this@ShareActivity), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            ))
        })
        if (savedInstanceState != null) return

        val uris = incomingUris()
        if (uris.isEmpty()) {
            toast("No file received")
            finish()
            return
        }
        val toGst = intent.component?.className?.endsWith("ShareToGst") == true
        io.execute {
            val result = runCatching {
                val dir = File(cacheDir, "incoming").apply { mkdirs() }
                val files = uris.mapIndexedNotNull { i, u ->
                    val name = displayName(u) ?: "bill_$i"
                    val mime = contentResolver.getType(u) ?: ""
                    val ext = name.substringAfterLast('.', "").lowercase().ifEmpty {
                        when {
                            mime.contains("pdf") -> "pdf"
                            mime.contains("wordprocessingml") -> "docx"
                            mime.contains("spreadsheetml") -> "xlsx"
                            mime.contains("ms-excel") -> "xls"
                            mime.contains("msword") -> "doc"
                            else -> "jpg"
                        }
                    }
                    val out = Store.newFile(dir, name.substringBeforeLast('.'), ext)
                    if (Store.copyUriTo(this, u, out)) out else null
                }
                if (files.isEmpty()) error("The file could not be opened")
                if (toGst) files else saveDocs(files)
            }
            runOnUiThread {
                result.onSuccess { files ->
                    if (toGst) {
                        startActivity(
                            Intent(this, GstActivity::class.java)
                                .putStringArrayListExtra(GstActivity.EXTRA_FILES, ArrayList(files.map { it.absolutePath }))
                        )
                    } else {
                        toast("${files.size} document(s) saved to Scan Karo")
                        val one = files.singleOrNull()
                        when (one?.extension?.lowercase()) {
                            "docx" -> startActivity(Intent(this, WordActivity::class.java).putExtra(WordActivity.EXTRA_PATH, one.absolutePath))
                            "xlsx" -> startActivity(Intent(this, ExcelActivity::class.java).putExtra(ExcelActivity.EXTRA_PATH, one.absolutePath))
                            "pdf" -> startActivity(Intent(this, DocumentActivity::class.java).putExtra(DocumentActivity.EXTRA_PATH, one.absolutePath))
                            else -> startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                }.onFailure { toast(it.message ?: "Something went wrong") }
                finish()
            }
        }
    }

    /** PDF waisi hi, photos ki ek PDF */
    private fun saveDocs(files: List<File>): List<File> {
        val out = mutableListOf<File>()
        files.filter { it.extension.lowercase() in Store.DOC_TYPES }.forEach { f ->
            val d = Store.newFile(Store.docsDir(this), f.nameWithoutExtension, f.extension.lowercase())
            f.copyTo(d, overwrite = true)
            out += d
        }
        files.filter { it.extension.lowercase() in setOf("xls", "doc", "xml", "htm", "html") }.forEach { f ->
            LegacyOffice.convert(this, f, f.nameWithoutExtension)?.let { out += it }
        }
        val imgs = files.filter { it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic") }
        if (imgs.isNotEmpty()) {
            val d = Store.newDoc(this, "Shared ${Store.stamp()}")
            PdfOps.imagesToPdf(this, imgs.map { Uri.fromFile(it) }, d) {}
            out += d
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun incomingUris(): List<Uri> = when (intent?.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: intent.data)
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
        Intent.ACTION_VIEW -> listOfNotNull(intent.data)
        else -> emptyList()
    }

    private fun displayName(u: Uri): String? = try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
