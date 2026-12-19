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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Scan kiye pages se text nikalta hai (Hindi + English) aur edit karne deta hai. */
class TextActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PAGES = "pages"
    }

    private lateinit var status: TextView
    private lateinit var editor: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = dp(12)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        status = TextView(this).apply { text = "Text padh raha hoon…" }
        editor = EditText(this).apply {
            gravity = Gravity.TOP or Gravity.START
            textSize = 16f
            isEnabled = false
        }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
            buttons.addView(this, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        btn("Copy") { copyText() }
        btn("Share") { shareText() }
        btn("Save .txt") { saveTxt() }

        root.addView(status)
        root.addView(editor, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(buttons)
        setContentView(root)

        val pages = intent.getStringArrayListExtra(EXTRA_PAGES) ?: arrayListOf()
        recognize(pages.map(Uri::parse))
    }

    private fun recognize(pages: List<Uri>) {
        val recognizer = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        val results = arrayOfNulls<String>(pages.size)
        var done = 0
        if (pages.isEmpty()) {
            status.text = "Koi page nahi mila"
            return
        }
        pages.forEachIndexed { i, uri ->
            val image = try {
                InputImage.fromFilePath(this, uri)
            } catch (e: Exception) {
                results[i] = ""
                done++
                null
            }
            image?.let {
                recognizer.process(it)
                    .addOnSuccessListener { t -> results[i] = t.text }
                    .addOnFailureListener { results[i] = "" }
                    .addOnCompleteListener {
                        done++
                        status.text = "Page $done / ${pages.size} padh liya…"
                        if (done == pages.size) finish(results, pages.size)
                    }
            }
        }
        if (done == pages.size) finish(results, pages.size)
    }

    private fun finish(results: Array<String?>, count: Int) {
        val text = results.mapIndexed { i, t ->
            if (count > 1) "----- Page ${i + 1} -----\n${t.orEmpty()}" else t.orEmpty()
        }.joinToString("\n\n")
        editor.setText(text)
        editor.isEnabled = true
        status.text = if (text.isBlank()) "Koi text nahi mila. Saaf roshni mein dobara scan kijiye."
        else "Text taiyar hai. Ab edit kar sakte hain."
    }

    private fun copyText() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Scan Karo", editor.text.toString()))
        toast("Copy ho gaya")
    }

    private fun shareText() {
        val intent = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, editor.text.toString())
        startActivity(Intent.createChooser(intent, "Text bhejo"))
    }

    private fun saveTxt() {
        val dir = File(cacheDir, "shared").apply { mkdirs() }
        val stamp = SimpleDateFormat("dd-MM-yyyy_HH-mm-ss", Locale.US).format(Date())
        val f = File(dir, "Text_$stamp.txt")
        f.writeText(editor.text.toString())
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        val intent = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(intent, "Text file save/bhejo"))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
