package com.scankaro.app

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.File
import java.util.concurrent.Executors

/** Shared scanning, conversion and PDF actions used by the home screen and the document screen. */
abstract class BaseActivity : AppCompatActivity() {

    companion object {
        val BG = Color.parseColor("#17181B")
        val SURFACE = Color.parseColor("#232428")
        val CARD = Color.parseColor("#2C2D31")
        val NAV = Color.parseColor("#1E1F22")
        val ACCENT = Color.parseColor("#19BC9C")
        val TEXT = Color.WHITE
        val SUB = Color.parseColor("#9A9CA3")
        val DANGER = Color.parseColor("#F0563E")
        const val MATCH = -1
        const val WRAP = -2
    }

    protected enum class ScanMode { DOC, ID, TEXT, WORD, EXCEL, ADD }
    protected enum class Out { TEXT, WORD, EXCEL }
    protected enum class ImgMode { PDF, TEXT, WORD, EXCEL, ADD }

    protected sealed class OcrSource {
        class Images(val uris: List<Uri>) : OcrSource()
        class Pdf(val file: File) : OcrSource()
    }

    private var scanMode = ScanMode.DOC
    private var imgMode = ImgMode.PDF
    private var afterImport: ((List<File>) -> Unit)? = null
    private var saveSource: File? = null
    /** Document that new pages are appended to (document screen "+" button) */
    protected var addTarget: File? = null
    protected val io = Executors.newSingleThreadExecutor()

    /** Called whenever documents are created, changed or deleted */
    open fun onDocsChanged() {}

    // ---------------- Launchers ----------------

    private val scanLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
            if (res.resultCode == Activity.RESULT_OK) onScan(res.data)
        }
    private val imageLauncher =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
            if (uris.isNotEmpty()) onImages(uris)
        }
    private val reviewLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == Activity.RESULT_OK) onReviewed(res.data)
        }
    private val pdfLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> onPdfsPicked(uris) }
    private val savePdfLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { it?.let(::writeSaved) }
    private val saveDocxLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument(Ocr.DOCX_MIME)) { it?.let(::writeSaved) }
    private val saveXlsxLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) { it?.let(::writeSaved) }
    private val saveTxtLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { it?.let(::writeSaved) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = NAV
        savedInstanceState?.getString("addTarget")?.let { addTarget = File(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        addTarget?.let { outState.putString("addTarget", it.absolutePath) }
    }

    // ---------------- Scan / import ----------------

    protected fun startScan(mode: ScanMode) {
        scanMode = mode
        val b = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
        when (mode) {
            // Pages are reviewed (filters, rotation) in the app and the PDF is built by the app
            ScanMode.DOC, ScanMode.ADD -> b.setPageLimit(100).setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            ScanMode.ID -> {
                b.setPageLimit(2).setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                toast("Scan the front side first, then the back side")
            }
            else -> b.setPageLimit(30).setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
        }
        GmsDocumentScanning.getClient(b.build())
            .getStartScanIntent(this)
            .addOnSuccessListener { sender -> scanLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener { e ->
                toast("Unable to start the scanner: ${e.message}. Please update Google Play services.")
            }
    }

    private fun onScan(data: Intent?) {
        val r = GmsDocumentScanningResult.fromActivityResultIntent(data) ?: return
        val pages = r.pages?.map { it.imageUri } ?: emptyList()
        when (scanMode) {
            ScanMode.DOC -> review(pages, null)
            ScanMode.ADD -> review(pages, addTarget)
            ScanMode.ID -> if (pages.isNotEmpty()) {
                work("Creating ID card…", {
                    val out = Store.newDoc(this, "ID Card ${Store.stamp()}")
                    PdfOps.idCard(this, pages, out)
                    out
                }) { created(it) }
            }
            ScanMode.TEXT -> runOcr(OcrSource.Images(pages), false)
            ScanMode.WORD -> runOcr(OcrSource.Images(pages), true)
            ScanMode.EXCEL -> runOcr(OcrSource.Images(pages), Out.EXCEL)
        }
    }

    protected fun pickImages(mode: ImgMode) {
        imgMode = mode
        imageLauncher.launch(
            PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()
        )
    }

    private fun onImages(uris: List<Uri>) {
        when (imgMode) {
            ImgMode.PDF -> review(uris, null)
            ImgMode.ADD -> review(uris, addTarget)
            ImgMode.TEXT -> runOcr(OcrSource.Images(uris), false)
            ImgMode.WORD -> runOcr(OcrSource.Images(uris), true)
            ImgMode.EXCEL -> runOcr(OcrSource.Images(uris), Out.EXCEL)
        }
    }

    /** Copies the captured images and opens the review screen (filters, rotate, delete) */
    private fun review(uris: List<Uri>, target: File?) {
        if (uris.isEmpty()) return
        val dir = File(cacheDir, "review_in_${System.currentTimeMillis()}").apply { mkdirs() }
        work("Preparing pages…", {
            uris.mapIndexedNotNull { i, u ->
                val f = File(dir, "src_%03d.jpg".format(i + 1))
                if (Store.copyUriTo(this, u, f)) f.absolutePath else null
            }
        }) { paths ->
            if (paths.isEmpty()) { toast("The images could not be opened"); return@work }
            reviewLauncher.launch(
                android.content.Intent(this, ReviewActivity::class.java)
                    .putStringArrayListExtra(ReviewActivity.EXTRA_IMAGES, ArrayList(paths))
                    .putExtra(ReviewActivity.EXTRA_TITLE, target?.nameWithoutExtension ?: "Scan Karo ${Store.stamp()}")
                    .putExtra(ReviewActivity.EXTRA_TARGET, target?.absolutePath)
            )
        }
    }

    private fun onReviewed(data: Intent?) {
        val paths = data?.getStringArrayListExtra(ReviewActivity.RESULT_IMAGES) ?: return
        val title = data.getStringExtra(ReviewActivity.RESULT_TITLE) ?: "Scan Karo ${Store.stamp()}"
        val target = data.getStringExtra(ReviewActivity.EXTRA_TARGET)?.let(::File)?.takeIf { it.exists() }
        val uris = paths.map { Uri.fromFile(File(it)) }
        val cleanup = {
            paths.firstOrNull()?.let { File(it).parentFile?.deleteRecursively() }
            cacheDir.listFiles { f -> f.name.startsWith("review_in_") }?.forEach { it.deleteRecursively() }
        }
        if (target != null) {
            work("Adding pages…", { p -> PdfOps.appendImages(this, uris, target, p) }) { total ->
                cleanup()
                onDocsChanged()
                toast("${uris.size} page(s) added · $total pages in total")
            }
        } else {
            work("Creating PDF…", { p ->
                val out = Store.newDoc(this, title)
                PdfOps.imagesToPdf(this, uris, out, p)
                out
            }) { out ->
                cleanup()
                created(out, "Saved: ${out.nameWithoutExtension}")
            }
        }
    }

    /** Runs [op] into a temporary file, then replaces [f] with the result */
    protected fun replaceInPlace(f: File, op: (File) -> Unit) {
        val tmp = File(cacheDir, "edit_${System.nanoTime()}.pdf")
        try {
            op(tmp)
            tmp.copyTo(f, overwrite = true)
            f.setLastModified(System.currentTimeMillis())
        } finally {
            tmp.delete()
        }
    }

    protected fun importPdfs(then: ((List<File>) -> Unit)?) {
        afterImport = then
        pdfLauncher.launch(arrayOf("application/pdf"))
    }

    /** Import PDFs, Word (.docx) and Excel (.xlsx) files */
    protected fun importAny() {
        afterImport = null
        pdfLauncher.launch(arrayOf(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/msword", "application/vnd.ms-excel"
        ))
    }

    private fun extOf(u: Uri, name: String?): String? {
        name?.substringAfterLast('.', "")?.lowercase()?.let { if (it in Store.DOC_TYPES) return it }
        return when (contentResolver.getType(u)) {
            "application/pdf" -> "pdf"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            else -> null
        }
    }

    private fun onPdfsPicked(uris: List<Uri>) {
        val then = afterImport
        afterImport = null
        if (uris.isEmpty()) return
        var skipped = 0
        work("Importing…", {
            uris.mapNotNull { u ->
                val dn = displayName(u)
                val name = dn?.substringBeforeLast('.') ?: "Imported ${Store.stamp()}"
                val ext = extOf(u, dn)
                if (ext == null) {
                    // older .xls/.doc, or HTML/XML spreadsheets saved as .xls
                    val tmp = File(cacheDir, "import_${System.nanoTime()}")
                    val conv = if (Store.copyUriTo(this, u, tmp)) try { LegacyOffice.convert(this, tmp, name) } finally { tmp.delete() } else null
                    if (conv == null) skipped++
                    return@mapNotNull conv
                }
                val out = Store.newFile(Store.docsDir(this), name, ext)
                if (Store.copyUriTo(this, u, out)) out else null
            }
        }) { files ->
            onDocsChanged()
            if (skipped > 0) toast("$skipped file(s) skipped — this file type is not supported")
            when {
                then != null -> then(files.filter { it.extension == "pdf" })
                files.size == 1 -> openAny(files[0])
                files.isNotEmpty() -> toast("${files.size} file(s) imported")
            }
        }
    }

    /** Copies a file opened from another app into Scan Karo's documents */
    protected fun importIncoming(u: Uri, ext: String): File? {
        val name = displayName(u)?.substringBeforeLast('.') ?: "Opened ${Store.stamp()}"
        val out = Store.newFile(Store.docsDir(this), name, ext)
        return if (Store.copyUriTo(this, u, out)) out else null
    }

    protected fun displayName(u: Uri): String? = try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

    // ---------------- Text / Word ----------------

    protected fun chooseOcrSource(word: Boolean) = chooseOcrSource(if (word) Out.WORD else Out.TEXT)

    protected fun chooseOcrSource(out: Out) {
        val opts = arrayOf("Scan a document", "Choose from gallery", "Choose a saved PDF")
        AlertDialog.Builder(this)
            .setTitle(when (out) { Out.WORD -> "Convert to Word"; Out.EXCEL -> "Convert to Excel"; else -> "Extract text" })
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> startScan(when (out) { Out.WORD -> ScanMode.WORD; Out.EXCEL -> ScanMode.EXCEL; else -> ScanMode.TEXT })
                    1 -> pickImages(when (out) { Out.WORD -> ImgMode.WORD; Out.EXCEL -> ImgMode.EXCEL; else -> ImgMode.TEXT })
                    else -> chooseDoc("Select a PDF") { runOcr(OcrSource.Pdf(it), out) }
                }
            }.show()
    }

    protected fun runOcr(source: OcrSource, word: Boolean) = runOcr(source, if (word) Out.WORD else Out.TEXT)

    /** Recognises text (Hindi + English) page by page and produces text, a Word document or a workbook */
    protected fun runOcr(source: OcrSource, out: Out) {
        if (source is OcrSource.Images && source.uris.isEmpty()) return
        work("Recognising text…", { p ->
            val pages = mutableListOf<List<String>>()
            val scales = mutableListOf<List<Float>>()
            fun add(bmp: android.graphics.Bitmap) {
                val l = Ocr.layout(Ocr.recognize(bmp))
                pages += l.map { it.first }
                scales += l.map { it.second }
            }
            val base: String
            when (source) {
                is OcrSource.Images -> {
                    base = (if (out == Out.EXCEL) "Sheet " else if (out == Out.WORD) "Document " else "Text ") + Store.stamp()
                    source.uris.forEachIndexed { i, u ->
                        p("Reading page ${i + 1} of ${source.uris.size}…")
                        val bmp = Store.loadBitmap(this, u, 2600) ?: return@forEachIndexed
                        add(bmp)
                        bmp.recycle()
                    }
                }
                is OcrSource.Pdf -> {
                    base = source.file.nameWithoutExtension
                    Store.open(source.file) { r ->
                        val n = minOf(r.pageCount, 60)
                        for (i in 0 until n) {
                            p("Reading page ${i + 1} of $n…")
                            val bmp = Store.renderPage(r, i, 2200)
                            add(bmp)
                            bmp.recycle()
                        }
                    }
                }
            }
            if (pages.all { rows -> rows.all { it.isBlank() } }) error("No text was found. Please rescan in good light.")
            p("Creating file…")
            when (out) {
                Out.WORD -> Store.newFile(Store.docsDir(this), base, "docx").also { Ocr.writeDocx(pages, it, scales) }
                Out.EXCEL -> Store.newFile(Store.docsDir(this), base, "xlsx").also { Ocr.writeXlsx(pages, it) }
                Out.TEXT -> Store.newFile(Store.exportsDir(this), base, "txt").also { it.writeText(Ocr.plain(pages)) }
            }
        }) { file ->
            when (out) {
                Out.TEXT -> startActivity(Intent(this, TextActivity::class.java).putExtra(TextActivity.EXTRA_FILE, file.absolutePath))
                else -> { onDocsChanged(); toast("Saved: ${file.name} — review and edit it now"); openAny(file) }
            }
        }
    }

    /** Opens any supported file in the right screen */
    protected fun openAny(f: File) {
        when (f.extension.lowercase()) {
            "pdf" -> openDocument(f)
            "docx" -> startActivity(Intent(this, WordActivity::class.java).putExtra(WordActivity.EXTRA_PATH, f.absolutePath))
            "xlsx" -> startActivity(Intent(this, ExcelActivity::class.java).putExtra(ExcelActivity.EXTRA_PATH, f.absolutePath))
            else -> openExternal(f)
        }
    }

    /** Creates a blank Word document or workbook and opens it */
    protected fun newOffice(word: Boolean) {
        askText(if (word) "New Word document" else "New Excel workbook", "Name", initial = (if (word) "Document " else "Sheet ") + Store.stamp()) { name ->
            work("Creating…", {
                if (word) Store.newFile(Store.docsDir(this), name, "docx").also { DocxDoc.create(it, "") }
                else Store.newFile(Store.docsDir(this), name, "xlsx").also { XlsxBook.create(it, emptyList()) }
            }) { f -> onDocsChanged(); openAny(f) }
        }
    }

    private fun wordReady(f: File) {
        AlertDialog.Builder(this)
            .setTitle("Word document ready")
            .setMessage("${f.name}\n\nThe layout has been kept as close to the original as possible. Please review before use.")
            .setPositiveButton("Open") { _, _ -> openExternal(f) }
            .setNeutralButton("Save to device") { _, _ -> saveToDevice(f) }
            .setNegativeButton("Share") { _, _ -> share(f) }
            .show()
    }

    // ---------------- Document actions ----------------

    protected fun docActions(f: File, onRenamed: (File) -> Unit = {}, onDeleted: () -> Unit = {}) {
        if (f.extension.lowercase() != "pdf") {
            val office = listOf<Pair<String, () -> Unit>>(
                "Open" to { openAny(f) },
                "Share" to { share(f) },
                "Save to device" to { saveToDevice(f) },
                "Rename" to { rename(f, onRenamed) },
                "Open with…" to { openExternal(f) },
                "Delete" to { confirmDelete(f, onDeleted) },
            )
            AlertDialog.Builder(this).setTitle(f.nameWithoutExtension)
                .setItems(office.map { it.first }.toTypedArray()) { _, w -> office[w].second() }.show()
            return
        }
        val acts = listOf<Pair<String, () -> Unit>>(
            "Open" to { openDocument(f) },
            "Share" to { share(f) },
            "Save to device" to { saveToDevice(f) },
            "Rename" to { rename(f, onRenamed) },
            "Extract text" to { runOcr(OcrSource.Pdf(f), false) },
            "Convert to Word" to { runOcr(OcrSource.Pdf(f), true) },
            "Export as images" to { toImages(f) },
            "Add to GST R1" to { openGst(f) },
            "Compress" to { compress(f) },
            "Rotate" to { rotate(f) },
            "Extract pages" to { extract(f) },
            "Delete pages" to { removePages(f) },
            "Add watermark" to { watermark(f) },
            "Set password" to { lock(f) },
            "Remove password" to { unlock(f) },
            "Open with…" to { openExternal(f) },
            "Delete" to { confirmDelete(f, onDeleted) },
        )
        AlertDialog.Builder(this)
            .setTitle(f.nameWithoutExtension)
            .setItems(acts.map { it.first }.toTypedArray()) { _, w -> acts[w].second() }
            .show()
    }

    protected fun chooseDoc(title: String, cb: (File) -> Unit) {
        val docs = Store.listPdfs(this)
        val names = arrayOf("Browse device…") + docs.map { it.nameWithoutExtension }
        AlertDialog.Builder(this).setTitle(title)
            .setItems(names) { _, w ->
                if (w == 0) importPdfs { it.firstOrNull()?.let(cb) } else cb(docs[w - 1])
            }.show()
    }

    protected fun mergeTool() {
        val docs = Store.listPdfs(this)
        if (docs.size < 2) {
            AlertDialog.Builder(this).setTitle("Merge PDFs")
                .setMessage("At least two documents are required. Import PDFs from your device?")
                .setPositiveButton("Import") { _, _ -> importPdfs { mergeTool() } }
                .setNegativeButton("Cancel", null).show()
            return
        }
        val order = mutableListOf<File>()
        AlertDialog.Builder(this)
            .setTitle("Select documents in the order to merge")
            .setMultiChoiceItems(docs.map { it.nameWithoutExtension }.toTypedArray(), null) { _, w, checked ->
                if (checked) order += docs[w] else order -= docs[w]
            }
            .setPositiveButton("Merge") { _, _ ->
                if (order.size < 2) toast("Please select at least two documents") else mergeFiles(order.toList())
            }
            .setNeutralButton("Import") { _, _ -> importPdfs { mergeTool() } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    protected fun mergeFiles(files: List<File>) {
        work("Merging…", {
            val out = Store.newDoc(this, "Merged ${Store.stamp()}")
            PdfOps.merge(files, out)
            out
        }) { created(it) }
    }

    protected fun toImages(f: File) {
        work("Exporting images…", { p ->
            PdfOps.toImages(f, File(Store.exportsDir(this), "images"), p)
        }) { files ->
            val b = AlertDialog.Builder(this)
                .setTitle("${files.size} image(s) ready")
                .setNegativeButton("Share") { _, _ -> shareMany(files) }
            if (Build.VERSION.SDK_INT >= 29) {
                b.setPositiveButton("Save to gallery") { _, _ ->
                    work("Saving to gallery…", { saveToGallery(files) }) {
                        toast("$it image(s) saved to Pictures/ScanKaro")
                    }
                }
            }
            b.show()
        }
    }

    private fun saveToGallery(files: List<File>): Int {
        if (Build.VERSION.SDK_INT < 29) return 0
        var n = 0
        for (f in files) {
            val cv = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, f.name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ScanKaro")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: continue
            contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }
            n++
        }
        return n
    }

    protected fun compress(f: File) {
        val levels = arrayOf("Low compression (best quality)", "Medium (recommended)", "High compression (smallest file)")
        AlertDialog.Builder(this).setTitle("Compress PDF")
            .setItems(levels) { _, w ->
                val (dpi, q) = when (w) { 0 -> 130 to 0.75f; 1 -> 100 to 0.6f; else -> 72 to 0.45f }
                work("Compressing…", { p ->
                    val out = Store.newDoc(this, "${f.nameWithoutExtension} (Compressed)")
                    PdfOps.compress(f, out, dpi, q, p)
                    out
                }) { out ->
                    created(out, "Reduced from ${Store.sizeText(f.length())} to ${Store.sizeText(out.length())}")
                }
            }.show()
    }

    protected fun rotate(f: File) {
        val opts = arrayOf("Rotate right 90°", "Rotate left 90°", "Rotate 180°")
        AlertDialog.Builder(this).setTitle("Rotate all pages")
            .setItems(opts) { _, w ->
                val deg = when (w) { 0 -> 90; 1 -> 270; else -> 180 }
                work("Rotating…", { replaceInPlace(f) { out -> PdfOps.rotate(f, deg, out) } }) {
                    onDocsChanged(); toast("Pages rotated")
                }
            }.show()
    }

    private fun pagesTitle(f: File, action: String): String? {
        val n = Store.pageCount(f)
        if (n < 0) {
            toast("This PDF is password protected. Remove the password first.")
            return null
        }
        return "$action ($n pages)"
    }

    protected fun extract(f: File) {
        val t = pagesTitle(f, "Extract pages") ?: return
        askText(t, "e.g. 1-3, 5") { spec ->
            work("Extracting pages…", {
                val out = Store.newDoc(this, "${f.nameWithoutExtension} (Pages)")
                try { PdfOps.extract(f, spec, out) } catch (e: Throwable) { out.delete(); throw e }
                out
            }) { created(it) }
        }
    }

    protected fun removePages(f: File) {
        val t = pagesTitle(f, "Delete pages") ?: return
        askText(t, "e.g. 2, 4-5") { spec ->
            work("Deleting pages…", { replaceInPlace(f) { out -> PdfOps.removePages(f, spec, out) } }) {
                onDocsChanged(); toast("Pages deleted")
            }
        }
    }

    protected fun lock(f: File) {
        askText("Set password", "Password", password = true) { pw ->
            work("Applying password…", {
                val out = Store.newDoc(this, "${f.nameWithoutExtension} (Protected)")
                try { PdfOps.lock(f, pw, out) } catch (e: Throwable) { out.delete(); throw e }
                out
            }) { created(it, "Password applied. Keep it safe — the file cannot be opened without it.") }
        }
    }

    protected fun unlock(f: File) {
        askText("Enter PDF password", "Password", password = true) { pw ->
            work("Removing password…", {
                val out = Store.newDoc(this, "${f.nameWithoutExtension} (Unlocked)")
                try { PdfOps.unlock(f, pw, out) } catch (e: Throwable) { out.delete(); throw e }
                out
            }) { created(it, "Password removed") }
        }
    }

    protected fun watermark(f: File) {
        askText("Watermark text", "e.g. COPY or CONFIDENTIAL") { text ->
            work("Adding watermark…", {
                val out = Store.newDoc(this, "${f.nameWithoutExtension} (Watermark)")
                try { PdfOps.watermark(f, text, out) } catch (e: Throwable) { out.delete(); throw e }
                out
            }) { created(it) }
        }
    }

    protected fun rename(f: File, onRenamed: (File) -> Unit = {}) {
        askText("Rename", "Document name", initial = f.nameWithoutExtension) { name ->
            val clean = Store.cleanName(name)
            val target = File(f.parentFile, "$clean.${f.extension}")
            when {
                clean.isEmpty() -> toast("Please enter a name")
                target.exists() -> toast("A document with this name already exists")
                f.renameTo(target) -> { onDocsChanged(); onRenamed(target) }
                else -> toast("Unable to rename")
            }
        }
    }

    protected fun confirmDelete(f: File, onDeleted: () -> Unit = {}) {
        AlertDialog.Builder(this)
            .setTitle("Delete document?")
            .setMessage("\"${f.nameWithoutExtension}\" will be permanently deleted.")
            .setPositiveButton("Delete") { _, _ ->
                f.delete()
                onDocsChanged()
                onDeleted()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    protected fun confirmDeleteMany(files: List<File>, onDeleted: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Delete ${files.size} document(s)?")
            .setMessage("The selected documents will be permanently deleted.")
            .setPositiveButton("Delete") { _, _ ->
                files.forEach { it.delete() }
                onDocsChanged()
                onDeleted()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------- Open / share / save ----------------

    protected open fun created(f: File, msg: String? = null) {
        onDocsChanged()
        toast(msg ?: "Saved: ${f.nameWithoutExtension}")
        openDocument(f)
    }

    protected fun openGst(f: File?) {
        val i = Intent(this, GstActivity::class.java)
        if (f != null) i.putExtra(GstActivity.EXTRA_PDF, f.absolutePath)
        startActivity(i)
    }

    protected fun openDocument(f: File) {
        startActivity(Intent(this, DocumentActivity::class.java).putExtra(DocumentActivity.EXTRA_PATH, f.absolutePath))
    }

    protected fun openExternal(f: File) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Store.uriFor(this, f), Store.mimeOf(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(i, "Open with"))
        } catch (e: Exception) {
            toast("No app found to open this file")
        }
    }

    protected fun share(f: File) {
        val i = Intent(Intent.ACTION_SEND)
            .setType(Store.mimeOf(f))
            .putExtra(Intent.EXTRA_STREAM, Store.uriFor(this, f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Share"))
    }

    protected fun shareFiles(files: List<File>) {
        if (files.size == 1) { share(files[0]); return }
        val uris = ArrayList(files.map { Store.uriFor(this, it) })
        val i = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setType(Store.mimeOf(files[0]))
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Share"))
    }

    protected fun shareMany(files: List<File>) = shareFiles(files)

    protected fun saveToDevice(f: File) {
        saveSource = f
        when (f.extension.lowercase()) {
            "pdf" -> savePdfLauncher.launch(f.name)
            "docx" -> saveDocxLauncher.launch(f.name)
            "xlsx" -> saveXlsxLauncher.launch(f.name)
            else -> saveTxtLauncher.launch(f.name)
        }
    }

    private fun writeSaved(uri: Uri) {
        val src = saveSource ?: return
        work("Saving…", {
            contentResolver.openOutputStream(uri)?.use { o -> src.inputStream().use { it.copyTo(o) } }
                ?: error("Unable to write the file")
        }) { toast("Saved to device") }
    }

    // ---------------- UI helpers ----------------

    protected fun askText(
        title: String, hint: String, password: Boolean = false, initial: String = "", ok: (String) -> Unit
    ) {
        val input = EditText(this).apply {
            this.hint = hint
            setText(initial)
            isSingleLine = true
            if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSelection(text.length)
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) ok(t)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    protected fun info(title: String, msg: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()
    }

    /** Runs a long task in the background with a progress dialog */
    protected fun <T> work(msg: String, task: ((String) -> Unit) -> T, done: (T) -> Unit) {
        val label = TextView(this).apply {
            text = msg
            textSize = 16f
            setPadding(dp(16), 0, 0, 0)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(ProgressBar(this@BaseActivity))
            addView(label)
        }
        val dlg = AlertDialog.Builder(this).setView(row).setCancelable(false).show()
        io.execute {
            val result = runCatching { task { m -> runOnUiThread { label.text = m } } }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                dlg.dismiss()
                result.onSuccess(done).onFailure { e -> toast(friendly(e)) }
            }
        }
    }

    private fun friendly(e: Throwable): String = when (e) {
        is SecurityException, is InvalidPasswordException -> "This PDF is password protected. Remove the password first."
        is OutOfMemoryError -> "The file is too large. Please try with fewer pages."
        else -> e.message ?: "Something went wrong. Please try again."
    }

    protected fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    protected fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    protected fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    protected fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    protected fun icon(res: Int, color: Int = TEXT, sizeDp: Int = 24): ImageView = ImageView(this).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(color)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }
}
