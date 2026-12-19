package com.scankaro.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/** Nikla hua text dikhata hai, edit karne deta hai, aur Word/txt banata hai */
class TextActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FILE = "file"
    }

    private lateinit var editor: EditText
    private var baseName = "Text"
    private var pending: File? = null

    private val saveTxt = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let { writeTo(it, editor.text.toString().toByteArray()) }
    }
    private val saveDocx = registerForActivityResult(ActivityResultContracts.CreateDocument(Ocr.DOCX_MIME)) { uri ->
        val f = pending
        if (uri != null && f != null) writeTo(uri, f.readBytes())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val file = intent.getStringExtra(EXTRA_FILE)?.let(::File)
        baseName = file?.nameWithoutExtension ?: "Text"
        title = "Text: $baseName"

        val pad = dp(12)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "Text taiyar hai. Galti ho to yahin theek kar sakte hain."
            setPadding(0, 0, 0, dp(6))
        })
        editor = EditText(this).apply {
            gravity = Gravity.TOP or Gravity.START
            textSize = 16f
            setText(file?.takeIf { it.exists() }?.readText() ?: "")
        }
        root.addView(editor, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(label: String, action: () -> Unit) {
            buttons.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        btn("Copy") { copyText() }
        btn("Share") { shareText() }
        btn("Save") { saveTxt.launch("$baseName.txt") }
        btn("Word") { makeWord() }
        root.addView(buttons)
        setContentView(root)
    }

    private fun copyText() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Scan Karo", editor.text.toString()))
        toast("Copy ho gaya")
    }

    private fun shareText() {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, editor.text.toString())
        startActivity(Intent.createChooser(i, "Text bhejo"))
    }

    private fun makeWord() {
        val out = Store.newFile(Store.exportsDir(this), baseName, "docx")
        try {
            Ocr.writeDocx(listOf(editor.text.toString().split('\n')), out)
        } catch (e: Exception) {
            toast("Word file nahi bani: ${e.message}")
            return
        }
        pending = out
        AlertDialog.Builder(this)
            .setTitle("📝 Word file taiyar hai")
            .setMessage(out.name)
            .setPositiveButton("Kholo") { _, _ -> open(out) }
            .setNeutralButton("Phone mein save") { _, _ -> saveDocx.launch(out.name) }
            .setNegativeButton("Share") { _, _ -> share(out) }
            .show()
    }

    private fun open(f: File) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Store.uriFor(this, f), Store.mimeOf(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(i)
        } catch (e: Exception) {
            toast("Word file kholne wala app nahi mila. Share karke kholiye.")
        }
    }

    private fun share(f: File) {
        val i = Intent(Intent.ACTION_SEND)
            .setType(Store.mimeOf(f))
            .putExtra(Intent.EXTRA_STREAM, Store.uriFor(this, f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Bhejo"))
    }

    private fun writeTo(uri: Uri, bytes: ByteArray) {
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            toast("✅ Phone mein save ho gaya")
        } catch (e: Exception) {
            toast("Save nahi hua: ${e.message}")
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
