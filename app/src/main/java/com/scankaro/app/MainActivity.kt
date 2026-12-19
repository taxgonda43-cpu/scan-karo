package com.scankaro.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var listView: ListView
    private lateinit var emptyText: TextView
    private var files: List<File> = emptyList()

    /** true = scan ke baad text nikalna hai, false = sirf PDF banana hai */
    private var wantText = false

    private val scanLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val scan = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
                ?: return@registerForActivityResult

            scan.pdf?.let { pdf ->
                val saved = savePdf(pdf.uri)
                if (saved != null) {
                    toast("PDF save ho gayi: ${saved.name} (${pdf.pageCount} page)")
                    refreshList()
                }
            }

            if (wantText) {
                val pages = scan.pages?.map { it.imageUri.toString() } ?: emptyList()
                if (pages.isNotEmpty()) {
                    startActivity(
                        Intent(this, TextActivity::class.java)
                            .putStringArrayListExtra(TextActivity.EXTRA_PAGES, ArrayList(pages))
                    )
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val scanBtn = Button(this).apply {
            text = "📷  Scan karke PDF banao"
            textSize = 18f
            setOnClickListener { startScan(false) }
        }
        val textBtn = Button(this).apply {
            text = "🔤  Scan karke text nikalo"
            textSize = 18f
            setOnClickListener { startScan(true) }
        }
        val heading = TextView(this).apply {
            text = "Meri PDFs  (dabao = kholo, der tak dabao = share/delete)"
            textSize = 14f
            setPadding(0, dp(20), 0, dp(8))
        }
        emptyText = TextView(this).apply {
            text = "Abhi koi PDF nahi hai. Upar button dabakar scan kijiye."
            gravity = Gravity.CENTER
            setPadding(0, dp(32), 0, 0)
        }
        listView = ListView(this)

        root.addView(scanBtn, matchWrap())
        root.addView(textBtn, matchWrap())
        root.addView(heading, matchWrap())
        root.addView(emptyText, matchWrap())
        root.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        listView.setOnItemClickListener { _, _, pos, _ -> openPdf(files[pos]) }
        listView.setOnItemLongClickListener { _, _, pos, _ ->
            val f = files[pos]
            AlertDialog.Builder(this)
                .setTitle(f.name)
                .setItems(arrayOf("Share karo (WhatsApp etc.)", "Naam badlo", "Delete karo")) { _, which ->
                    when (which) {
                        0 -> sharePdf(f)
                        1 -> renamePdf(f)
                        2 -> confirmDelete(f)
                    }
                }
                .show()
            true
        }
        refreshList()
    }

    private fun startScan(text: Boolean) {
        wantText = text
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(50)
            .setResultFormats(
                GmsDocumentScannerOptions.RESULT_FORMAT_JPEG,
                GmsDocumentScannerOptions.RESULT_FORMAT_PDF
            )
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()

        GmsDocumentScanning.getClient(options)
            .getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                scanLauncher.launch(IntentSenderRequest.Builder(sender).build())
            }
            .addOnFailureListener { e ->
                toast("Scanner shuru nahi hua: ${e.message}. Google Play Services update karke dekhiye.")
            }
    }

    private fun scansDir(): File = File(filesDir, "scans").apply { mkdirs() }

    private fun savePdf(uri: Uri): File? {
        val stamp = SimpleDateFormat("dd-MM-yyyy_HH-mm-ss", Locale.US).format(Date())
        val out = File(scansDir(), "Scan_$stamp.pdf")
        return try {
            contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { input.copyTo(it) }
            }
            out
        } catch (e: Exception) {
            toast("PDF save nahi hui: ${e.message}")
            null
        }
    }

    private fun refreshList() {
        files = scansDir().listFiles { f -> f.extension.equals("pdf", true) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
        val labels = files.map { f ->
            val kb = (f.length() / 1024).coerceAtLeast(1)
            val size = if (kb > 1024) String.format(Locale.US, "%.1f MB", kb / 1024.0) else "$kb KB"
            "📄  ${f.nameWithoutExtension}\n      $size"
        }
        listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        emptyText.visibility = if (files.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun uriFor(f: File): Uri =
        FileProvider.getUriForFile(this, "$packageName.fileprovider", f)

    private fun openPdf(f: File) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uriFor(f), "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            toast("PDF kholne wala koi app nahi mila")
        }
    }

    private fun sharePdf(f: File) {
        val intent = Intent(Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uriFor(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(intent, "PDF bhejo"))
    }

    private fun renamePdf(f: File) {
        val input = android.widget.EditText(this).apply { setText(f.nameWithoutExtension) }
        AlertDialog.Builder(this)
            .setTitle("Naya naam")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                    .replace(Regex("[^\\p{L}\\p{N} ._-]"), "")
                if (name.isNotEmpty()) {
                    val target = File(scansDir(), "$name.pdf")
                    if (target.exists()) toast("Is naam ki PDF pehle se hai")
                    else if (f.renameTo(target)) refreshList()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDelete(f: File) {
        AlertDialog.Builder(this)
            .setTitle("Delete karein?")
            .setMessage("${f.name} hamesha ke liye hat jayegi.")
            .setPositiveButton("Delete") { _, _ -> f.delete(); refreshList() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )
}
