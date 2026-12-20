package com.scankaro.app

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    companion object {
        val BG = Color.parseColor("#17181B")
        val CARD = Color.parseColor("#27282C")
        val NAV = Color.parseColor("#1F2023")
        val ACCENT = Color.parseColor("#19BC9C")
        val TEXT = Color.WHITE
        val SUB = Color.parseColor("#9A9CA3")
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private enum class ScanMode { DOC, ID, TEXT, WORD }
    private enum class ImgMode { PDF, APPEND, TEXT, WORD }

    private sealed class OcrSource {
        class Images(val uris: List<Uri>) : OcrSource()
        class Pdf(val file: File) : OcrSource()
    }

    private class Tool(val icon: String, val label: String, val run: () -> Unit)

    private var scanMode = ScanMode.DOC
    private var imgMode = ImgMode.PDF
    private var afterImport: ((List<File>) -> Unit)? = null
    private var saveSource: File? = null

    /** Jis PDF mein naye scan/photo jodne hain (CamScanner jaisa "aur page jodo") */
    private var appendTarget: File? = null

    private val io = Executors.newSingleThreadExecutor()
    private val thumbIo = Executors.newFixedThreadPool(2)
    private val pageCounts = ConcurrentHashMap<String, Int>()

    private lateinit var content: FrameLayout
    private lateinit var fab: TextView
    private val navViews = mutableListOf<TextView>()
    private var tab = 0
    private var query = ""
    private var docAdapter: DocAdapter? = null

    // ---------------- Launchers ----------------

    private val scanLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
            if (res.resultCode != Activity.RESULT_OK) {
                appendTarget = null
                return@registerForActivityResult
            }
            onScan(res.data)
        }
    private val imageLauncher =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
            if (uris.isEmpty()) {
                appendTarget = null
                return@registerForActivityResult
            }
            onImages(uris)
        }
    private val pdfLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> onPdfsPicked(uris) }
    private val savePdfLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { it?.let(::writeSaved) }
    private val saveDocxLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument(Ocr.DOCX_MIME)) { it?.let(::writeSaved) }
    private val saveTxtLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { it?.let(::writeSaved) }

    // ---------------- Layout ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = NAV

        val root = FrameLayout(this).apply { setBackgroundColor(BG) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content = FrameLayout(this)
        column.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        column.addView(buildNav(), LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(column, FrameLayout.LayoutParams(MATCH, MATCH))

        fab = TextView(this).apply {
            text = "📷"
            textSize = 26f
            gravity = Gravity.CENTER
            background = circle(ACCENT)
            elevation = dp(6).toFloat()
            setOnClickListener { newScan() }
        }
        root.addView(fab, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(20), dp(86))
        })
        setContentView(root)
        savedInstanceState?.let { st ->
            // Camera khulne par phone app band kar de, tab bhi yaad rahe ki kis PDF mein jodna tha
            st.getString("scanMode")?.let { m -> runCatching { scanMode = ScanMode.valueOf(m) } }
            st.getString("imgMode")?.let { m -> runCatching { imgMode = ImgMode.valueOf(m) } }
            st.getString("appendTarget")?.let { path -> File(path).takeIf { it.exists() }?.let { appendTarget = it } }
        }
        showTab(savedInstanceState?.getInt("tab") ?: 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
        outState.putString("scanMode", scanMode.name)
        outState.putString("imgMode", imgMode.name)
        appendTarget?.let { outState.putString("appendTarget", it.absolutePath) }
    }

    override fun onResume() {
        super.onResume()
        docAdapter?.refresh()
    }

    private fun buildNav(): View {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(NAV)
            setPadding(0, dp(8), 0, dp(8))
        }
        listOf("🏠" to "Home", "📁" to "Files", "🧰" to "Tools", "👤" to "Me").forEachIndexed { i, (ic, lb) ->
            val tv = TextView(this).apply {
                text = "$ic\n$lb"
                gravity = Gravity.CENTER
                textSize = 12f
                setOnClickListener { showTab(i) }
            }
            navViews += tv
            nav.addView(tv, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        return nav
    }

    private fun showTab(i: Int) {
        tab = i
        query = ""
        navViews.forEachIndexed { j, v ->
            v.setTextColor(if (j == i) ACCENT else SUB)
            v.setTypeface(null, if (j == i) Typeface.BOLD else Typeface.NORMAL)
        }
        content.removeAllViews()
        docAdapter = null
        content.addView(
            when (i) {
                0 -> homePage()
                1 -> filesPage()
                2 -> toolsPage()
                else -> mePage()
            }, FrameLayout.LayoutParams(MATCH, MATCH)
        )
        fab.visibility = if (i <= 1) View.VISIBLE else View.GONE
    }

    private fun searchBox(): EditText = EditText(this).apply {
        hint = "🔍  Search"
        setHintTextColor(SUB)
        setTextColor(TEXT)
        textSize = 16f
        isSingleLine = true
        background = rounded(CARD, 12)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        doAfterTextChanged { s ->
            query = s?.toString() ?: ""
            docAdapter?.refresh()
        }
    }

    private fun title(t: String, size: Float = 22f) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(TEXT)
        setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(14), 0, dp(8))
    }

    private fun docList(header: View, limit: Int, emptyHint: TextView, count: TextView?): ListView {
        val list = ListView(this).apply {
            divider = null
            dividerHeight = 0
            setSelector(android.R.color.transparent)
            clipToPadding = false
            setPadding(0, 0, 0, dp(90))
        }
        list.addHeaderView(header, null, false)
        val adapter = DocAdapter(limit, emptyHint, count)
        docAdapter = adapter
        list.adapter = adapter
        list.setOnItemClickListener { parent, _, pos, _ ->
            (parent.getItemAtPosition(pos) as? File)?.let(::openViewer)
        }
        list.setOnItemLongClickListener { parent, _, pos, _ ->
            (parent.getItemAtPosition(pos) as? File)?.let(::docActions)
            true
        }
        adapter.refresh()
        return list
    }

    private fun emptyHint() = TextView(this).apply {
        setTextColor(SUB)
        gravity = Gravity.CENTER
        setPadding(0, dp(30), 0, dp(30))
    }

    private fun homePage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), 0)
        }
        page.addView(searchBox(), LinearLayout.LayoutParams(MATCH, WRAP))
        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        header.addView(grid(homeTools(), 4))
        header.addView(title("Recents"))
        val hint = emptyHint()
        header.addView(hint)
        page.addView(docList(header, 30, hint, null), LinearLayout.LayoutParams(MATCH, 0, 1f))
        return page
    }

    private fun filesPage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), 0)
        }
        page.addView(title("Files", 24f))
        page.addView(searchBox(), LinearLayout.LayoutParams(MATCH, WRAP))
        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val count = TextView(this).apply {
            setTextColor(SUB)
            setPadding(0, dp(10), 0, dp(4))
        }
        header.addView(count)
        val hint = emptyHint()
        header.addView(hint)
        page.addView(docList(header, Int.MAX_VALUE, hint, count), LinearLayout.LayoutParams(MATCH, 0, 1f))
        return page
    }

    private fun toolsPage(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }
        col.addView(title("Tools", 24f))
        col.addView(title("Scan", 16f))
        col.addView(grid(scanTools(), 4))
        col.addView(title("Convert", 16f))
        col.addView(grid(convertTools(), 4))
        col.addView(title("GST", 16f))
        col.addView(grid(listOf(Tool("🧾", "GST R1 JSON") { openGst(null) }), 4))
        col.addView(title("PDF Tools", 16f))
        col.addView(grid(pdfTools(), 4))
        return ScrollView(this).apply { addView(col) }
    }

    private fun mePage(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }
        col.addView(title("Me", 24f))
        val docs = Store.listDocs(this)
        val total = docs.sumOf { it.length() }
        col.addView(card("📊  ${docs.size} documents", "Kul size: ${Store.sizeText(total)}"))
        val qNames = arrayOf("High (saaf, badi file)", "Medium (recommended)", "Low (chhoti file)")
        col.addView(card("⚙️  Photo se PDF ki quality", qNames[Prefs.quality(this)]) {
            AlertDialog.Builder(this).setTitle("PDF quality")
                .setSingleChoiceItems(qNames, Prefs.quality(this)) { d, w ->
                    Prefs.setQuality(this, w); d.dismiss(); showTab(3)
                }.show()
        })
        col.addView(card("☁️  Backup", "Kisi bhi document pe ⋮ → Share → Google Drive chuniye") {
            info(
                "Backup kaise karein",
                "Scan Karo ki files sirf aapke phone mein rehti hain.\n\n" +
                    "Backup ke liye document ke saamne ⋮ dabaiye → Share → Google Drive (ya WhatsApp pe khud ko bhej dijiye).\n\n" +
                    "\"Phone mein save karo\" se file Downloads jaise folder mein bhi rakh sakte hain.\n\n" +
                    "Dhyan dein: app uninstall karne pe app ke andar ki files hat jaati hain."
            )
        })
        col.addView(card("🧹  Temporary files saaf karo", "Word, text aur photo exports hataye jayenge") {
            Store.exportsDir(this).deleteRecursively()
            toast("Saaf ho gaya")
        })
        col.addView(card("ℹ️  Scan Karo", "Version 4.0"))
        return ScrollView(this).apply { addView(col) }
    }

    private fun card(head: String, sub: String, onClick: (() -> Unit)? = null): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, 12)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            onClick?.let { f -> setOnClickListener { f() } }
        }
        c.addView(TextView(this).apply { text = head; textSize = 16f; setTextColor(TEXT) })
        c.addView(TextView(this).apply { text = sub; textSize = 13f; setTextColor(SUB); setPadding(0, dp(4), 0, 0) })
        return FrameLayout(this).apply {
            setPadding(0, dp(6), 0, dp(6))
            addView(c)
        }
    }

    // ---------------- Tools ----------------

    private fun homeTools() = listOf(
        Tool("📷", "Smart Scan") { newScan() },
        Tool("🧰", "PDF Tools") { showTab(2) },
        Tool("🖼️", "Import Images") { pickImages(ImgMode.PDF) },
        Tool("📥", "Import Files") { importPdfs(null) },
        Tool("🪪", "ID Card") { startScan(ScanMode.ID) },
        Tool("🔤", "To Text") { chooseOcrSource(false) },
        Tool("📝", "To Word") { chooseOcrSource(true) },
        Tool("🧾", "GST R1") { openGst(null) },
    )

    private fun scanTools() = listOf(
        Tool("📷", "Smart Scan") { newScan() },
        Tool("🪪", "ID Card") { startScan(ScanMode.ID) },
        Tool("🖼️", "Import Images") { pickImages(ImgMode.PDF) },
        Tool("📥", "Import Files") { importPdfs(null) },
    )

    private fun convertTools() = listOf(
        Tool("🔤", "To Text") { chooseOcrSource(false) },
        Tool("📝", "To Word") { chooseOcrSource(true) },
        Tool("🖼️", "PDF to Images") { chooseDoc("Kis PDF ki photos banayein?", ::toImages) },
        Tool("📄", "Images to PDF") { pickImages(ImgMode.PDF) },
    )

    private fun pdfTools() = listOf(
        Tool("🔗", "Merge PDF") { mergeTool() },
        Tool("✂️", "Pages nikalo") { chooseDoc("Kis PDF se pages nikalein?", ::extract) },
        Tool("🗑️", "Pages hatao") { chooseDoc("Kis PDF se pages hatayein?", ::removePages) },
        Tool("🔄", "Rotate") { chooseDoc("Kaunsi PDF ghumayein?", ::rotate) },
        Tool("🗜️", "Compress") { chooseDoc("Kaunsi PDF chhoti karein?", ::compress) },
        Tool("🔒", "Password lagao") { chooseDoc("Kis PDF pe password lagayein?", ::lock) },
        Tool("🔓", "Password hatao") { chooseDoc("Kis PDF se password hatayein?", ::unlock) },
        Tool("💧", "Watermark") { chooseDoc("Kis PDF pe watermark lagayein?", ::watermark) },
    )

    private fun grid(tools: List<Tool>, cols: Int): View {
        val g = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tools.chunked(cols).forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { r.addView(toolView(it), LinearLayout.LayoutParams(0, WRAP, 1f)) }
            repeat(cols - row.size) { r.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
            g.addView(r)
        }
        return g
    }

    private fun toolView(t: Tool): View {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(10), 0, dp(8))
            setOnClickListener { t.run() }
        }
        v.addView(TextView(this).apply {
            text = t.icon
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(TEXT)
            background = circle(CARD)
        }, LinearLayout.LayoutParams(dp(56), dp(56)))
        v.addView(TextView(this).apply {
            text = t.label
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(TEXT)
            maxLines = 2
            setPadding(dp(2), dp(6), dp(2), 0)
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        return v
    }

    // ---------------- Scan / Import ----------------

    /** Nayi PDF ke liye scan (kisi purani mein nahi jodna) */
    private fun newScan() {
        appendTarget = null
        startScan(ScanMode.DOC)
    }

    private fun startScan(mode: ScanMode) {
        scanMode = mode
        if (mode != ScanMode.DOC) appendTarget = null
        val b = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
        when (mode) {
            // Sirf photo lo, PDF app khud banata hai (scanner ki apni PDF 100 page pe fail ho jaati thi)
            ScanMode.DOC -> b.setPageLimit(100).setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            ScanMode.ID -> {
                b.setPageLimit(2).setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                toast("Pehle card ka aage ka hissa, phir peeche ka hissa scan kijiye")
            }
            else -> b.setPageLimit(30).setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
        }
        GmsDocumentScanning.getClient(b.build())
            .getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                scanLauncher.launch(IntentSenderRequest.Builder(sender).build())
            }
            .addOnFailureListener { e ->
                toast("Scanner shuru nahi hua: ${e.message}. Google Play Services update karke dekhiye.")
            }
    }

    private fun onScan(data: Intent?) {
        val r = GmsDocumentScanningResult.fromActivityResultIntent(data) ?: return
        val pages = r.pages?.map { it.imageUri } ?: emptyList()
        when (scanMode) {
            ScanMode.DOC -> addPages(pages, "Scan")
            ScanMode.ID -> if (pages.isNotEmpty()) {
                work("ID card ki PDF ban rahi hai…", {
                    val out = Store.newDoc(this, "ID Card ${Store.stamp()}")
                    PdfOps.idCard(this, pages, out)
                    out
                }) { created(it) }
            }
            ScanMode.TEXT -> runOcr(OcrSource.Images(pages), false)
            ScanMode.WORD -> runOcr(OcrSource.Images(pages), true)
        }
    }

    /**
     * Photos ko PDF mein badalta hai. Agar appendTarget set hai to usi PDF ke aakhir mein jodta hai,
     * warna nayi PDF banata hai. Phir pochta hai: aur scan karein, JPG save karein, ya kholein.
     */
    private fun addPages(uris: List<Uri>, base: String) {
        if (uris.isEmpty()) {
            appendTarget = null
            return
        }
        val target = appendTarget?.takeIf { it.exists() }
        appendTarget = null
        work(if (target != null) "Page jod raha hoon…" else "PDF ban rahi hai…", { p ->
            if (target != null) {
                target to PdfOps.appendImages(this, uris, target, p)
            } else {
                val out = Store.newDoc(this, "$base ${Store.stamp()}")
                PdfOps.imagesToPdf(this, uris, out, p)
                out to (Store.pageCount(out).takeIf { it > 0 } ?: uris.size)
            }
        }) { (f, total) ->
            docAdapter?.refresh()
            afterPages(f, uris.size, total)
        }
    }

    private fun afterPages(f: File, added: Int, total: Int) {
        AlertDialog.Builder(this)
            .setTitle("✅ $added page jud gaye")
            .setMessage("\"${f.nameWithoutExtension}\" mein ab kul $total page hain.\n\nAur bill hain to \"Aur scan karo\" dabaiye, naye page isi PDF mein judte jaayenge.")
            .setPositiveButton("➕ Aur scan karo") { _, _ ->
                appendTarget = f
                startScan(ScanMode.DOC)
            }
            .setNeutralButton("🖼️ JPG save") { _, _ -> toImages(f) }
            .setNegativeButton("📖 Kholo") { _, _ -> openViewer(f) }
            .show()
    }

    private fun pickImages(mode: ImgMode) {
        imgMode = mode
        imageLauncher.launch(
            PickVisualMediaRequest.Builder()
                .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                .build()
        )
    }

    private fun onImages(uris: List<Uri>) {
        when (imgMode) {
            ImgMode.PDF -> {
                appendTarget = null
                addPages(uris, "Images")
            }
            ImgMode.APPEND -> addPages(uris, "Images")
            ImgMode.TEXT -> runOcr(OcrSource.Images(uris), false)
            ImgMode.WORD -> runOcr(OcrSource.Images(uris), true)
        }
    }

    private fun importPdfs(then: ((List<File>) -> Unit)?) {
        afterImport = then
        pdfLauncher.launch(arrayOf("application/pdf"))
    }

    private fun onPdfsPicked(uris: List<Uri>) {
        val then = afterImport
        afterImport = null
        if (uris.isEmpty()) return
        work("PDF import ho rahi hai…", {
            uris.mapNotNull { u ->
                val name = displayName(u)?.substringBeforeLast('.') ?: "Imported ${Store.stamp()}"
                val out = Store.newDoc(this, name)
                if (Store.copyUriTo(this, u, out)) out else null
            }
        }) { files ->
            docAdapter?.refresh()
            if (then != null) then(files) else toast("✅ ${files.size} PDF import ho gayi")
        }
    }

    private fun displayName(u: Uri): String? = try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

    // ---------------- Text / Word ----------------

    private fun chooseOcrSource(word: Boolean) {
        val opts = arrayOf("📷  Naya scan karo", "🖼️  Gallery se photo", "📄  Saved PDF se")
        AlertDialog.Builder(this)
            .setTitle(if (word) "Word file kis cheez se banayein?" else "Text kahan se nikalein?")
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> startScan(if (word) ScanMode.WORD else ScanMode.TEXT)
                    1 -> pickImages(if (word) ImgMode.WORD else ImgMode.TEXT)
                    else -> chooseDoc("PDF chuno") { runOcr(OcrSource.Pdf(it), word) }
                }
            }.show()
    }

    private fun runOcr(source: OcrSource, word: Boolean) {
        if (source is OcrSource.Images && source.uris.isEmpty()) return
        work("Text padh raha hoon…", { p ->
            val pages = mutableListOf<List<String>>()
            val base: String
            when (source) {
                is OcrSource.Images -> {
                    base = "Text ${Store.stamp()}"
                    source.uris.forEachIndexed { i, u ->
                        p("Page ${i + 1} / ${source.uris.size} padh raha hoon…")
                        val bmp = Store.loadBitmap(this, u, 2500) ?: return@forEachIndexed
                        pages += Ocr.rows(Ocr.recognize(bmp))
                        bmp.recycle()
                    }
                }
                is OcrSource.Pdf -> {
                    base = source.file.nameWithoutExtension
                    Store.open(source.file) { r ->
                        val n = minOf(r.pageCount, 60)
                        for (i in 0 until n) {
                            p("Page ${i + 1} / $n padh raha hoon…")
                            val bmp = Store.renderPage(r, i, 1800)
                            pages += Ocr.rows(Ocr.recognize(bmp))
                            bmp.recycle()
                        }
                    }
                }
            }
            if (pages.all { rows -> rows.all { it.isBlank() } }) error("Koi text nahi mila. Saaf roshni mein dobara scan kijiye.")
            if (word) {
                Store.newFile(Store.exportsDir(this), base, "docx").also { Ocr.writeDocx(pages, it) }
            } else {
                Store.newFile(Store.exportsDir(this), base, "txt").also { it.writeText(Ocr.plain(pages)) }
            }
        }) { file ->
            if (word) wordReady(file)
            else startActivity(Intent(this, TextActivity::class.java).putExtra(TextActivity.EXTRA_FILE, file.absolutePath))
        }
    }

    private fun wordReady(f: File) {
        AlertDialog.Builder(this)
            .setTitle("📝 Word file taiyar hai")
            .setMessage("${f.name}\n\nTables aur lines jitna ho saka waise rakhe hain. Ek baar padh kar check kar lijiye.")
            .setPositiveButton("Kholo") { _, _ -> openExternal(f) }
            .setNeutralButton("Phone mein save") { _, _ -> saveToPhone(f) }
            .setNegativeButton("Share") { _, _ -> share(f) }
            .show()
    }

    // ---------------- Document actions ----------------

    private fun docActions(f: File) {
        val acts = listOf<Pair<String, () -> Unit>>(
            "📖  Kholo" to { openViewer(f) },
            "📤  Share karo" to { share(f) },
            "💾  Phone mein save karo" to { saveToPhone(f) },
            "✏️  Naam badlo" to { rename(f) },
            "🔤  Text nikalo" to { runOcr(OcrSource.Pdf(f), false) },
            "📝  Word banao" to { runOcr(OcrSource.Pdf(f), true) },
            "🧾  GST R1 mein daalo" to { openGst(f) },
            "➕  Aur pages scan karke jodo" to {
                appendTarget = f
                startScan(ScanMode.DOC)
            },
            "🖼️  Gallery se photo jodo" to {
                appendTarget = f
                pickImages(ImgMode.APPEND)
            },
            "🖼️  JPG mein save karo (har page)" to { toImages(f) },
            "🗜️  Compress karo" to { compress(f) },
            "🔄  Rotate karo" to { rotate(f) },
            "✂️  Kuch pages nikalo" to { extract(f) },
            "🗑️  Kuch pages hatao" to { removePages(f) },
            "💧  Watermark lagao" to { watermark(f) },
            "🔒  Password lagao" to { lock(f) },
            "🔓  Password hatao" to { unlock(f) },
            "❌  Delete karo" to { confirmDelete(f) },
        )
        AlertDialog.Builder(this)
            .setTitle(f.nameWithoutExtension)
            .setItems(acts.map { it.first }.toTypedArray()) { _, w -> acts[w].second() }
            .show()
    }

    private fun chooseDoc(title: String, cb: (File) -> Unit) {
        val docs = Store.listDocs(this)
        val names = arrayOf("📱  Phone se PDF chuno") + docs.map { "📄  " + it.nameWithoutExtension }
        AlertDialog.Builder(this).setTitle(title)
            .setItems(names) { _, w ->
                if (w == 0) importPdfs { it.firstOrNull()?.let(cb) } else cb(docs[w - 1])
            }.show()
    }

    private fun mergeTool() {
        val docs = Store.listDocs(this)
        if (docs.size < 2) {
            AlertDialog.Builder(this).setTitle("Merge PDF")
                .setMessage("Jodne ke liye kam se kam 2 PDF chahiye. Phone se PDF laayein?")
                .setPositiveButton("Haan") { _, _ -> importPdfs { mergeTool() } }
                .setNegativeButton("Cancel", null).show()
            return
        }
        val order = mutableListOf<File>()
        AlertDialog.Builder(this)
            .setTitle("PDF chuno (jis kram mein chunenge, usi kram mein judengi)")
            .setMultiChoiceItems(docs.map { it.nameWithoutExtension }.toTypedArray(), null) { _, w, checked ->
                if (checked) order += docs[w] else order -= docs[w]
            }
            .setPositiveButton("Jodo") { _, _ ->
                if (order.size < 2) {
                    toast("Kam se kam 2 PDF chuniye")
                } else {
                    val chosen = order.toList()
                    work("PDF jod raha hoon…", {
                        val out = Store.newDoc(this, "Merged ${Store.stamp()}")
                        PdfOps.merge(chosen, out)
                        out
                    }) { created(it) }
                }
            }
            .setNeutralButton("📱 Phone se laao") { _, _ -> importPdfs { mergeTool() } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toImages(f: File) {
        work("Photos ban rahi hain…", { p ->
            PdfOps.toImages(f, File(Store.exportsDir(this), "images"), p)
        }) { files ->
            val b = AlertDialog.Builder(this)
                .setTitle("🖼️ ${files.size} photos taiyar")
                .setNegativeButton("Share") { _, _ -> shareMany(files) }
            if (Build.VERSION.SDK_INT >= 29) {
                b.setPositiveButton("Gallery mein save") { _, _ ->
                    work("Gallery mein save ho rahi hain…", { saveToGallery(files) }) {
                        toast("✅ $it photos Gallery → Pictures/ScanKaro mein save ho gayi")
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

    private fun compress(f: File) {
        val levels = arrayOf("Thoda (achhi quality)", "Medium (recommended)", "Zyada (sabse chhoti file)")
        AlertDialog.Builder(this).setTitle("Kitna chhota karein?")
            .setItems(levels) { _, w ->
                val (dpi, q) = when (w) {
                    0 -> 130 to 0.75f
                    1 -> 100 to 0.6f
                    else -> 72 to 0.45f
                }
                work("Compress ho raha hai…", { p ->
                    val out = Store.newDoc(this, "${f.nameWithoutExtension} - Compressed")
                    PdfOps.compress(f, out, dpi, q, p)
                    out
                }) { out ->
                    created(out, "✅ ${Store.sizeText(f.length())} se ${Store.sizeText(out.length())} ho gayi")
                }
            }.show()
    }

    private fun rotate(f: File) {
        val opts = arrayOf("↻  90° right", "↺  90° left", "⟲  180° (ulta)")
        AlertDialog.Builder(this).setTitle("Kaise ghumayein?")
            .setItems(opts) { _, w ->
                val deg = when (w) { 0 -> 90; 1 -> 270; else -> 180 }
                work("Rotate ho rahi hai…", {
                    val out = Store.newDoc(this, "${f.nameWithoutExtension} - Rotated")
                    PdfOps.rotate(f, deg, out)
                    out
                }) { created(it) }
            }.show()
    }

    private fun pagesTitle(f: File, action: String): String? {
        val n = Store.pageCount(f)
        if (n < 0) {
            toast("Ye PDF password se locked hai. Pehle 'Password hatao' kijiye.")
            return null
        }
        return "$action (is PDF mein $n page hain)"
    }

    private fun extract(f: File) {
        val t = pagesTitle(f, "Kaunse pages nikalein?") ?: return
        askText(t, "jaise: 1-3, 5") { spec ->
            work("Pages nikal raha hoon…", {
                val out = Store.newDoc(this, "${f.nameWithoutExtension} - Pages")
                PdfOps.extract(f, spec, out)
                out
            }) { created(it) }
        }
    }

    private fun removePages(f: File) {
        val t = pagesTitle(f, "Kaunse pages hatayein?") ?: return
        askText(t, "jaise: 2, 4-5") { spec ->
            work("Pages hata raha hoon…", {
                val out = Store.newDoc(this, "${f.nameWithoutExtension} - Edited")
                PdfOps.removePages(f, spec, out)
                out
            }) { created(it) }
        }
    }

    private fun lock(f: File) {
        askText("Naya password rakhiye", "Password", password = true) { pw ->
            work("Password lag raha hai…", {
                val out = Store.newDoc(this, "${f.nameWithoutExtension} - Locked")
                PdfOps.lock(f, pw, out)
                out
            }) { created(it, "🔒 Password lag gaya. Password yaad rakhiye, bhoolne pe file nahi khulegi.") }
        }
    }

    private fun unlock(f: File) {
        askText("PDF ka password daaliye", "Password", password = true) { pw ->
            work("Password hata raha hoon…", {
                val out = Store.newDoc(this, "${f.nameWithoutExtension} - Unlocked")
                try {
                    PdfOps.unlock(f, pw, out)
                } catch (e: Throwable) {
                    out.delete(); throw e
                }
                out
            }) { created(it, "🔓 Password hat gaya") }
        }
    }

    private fun watermark(f: File) {
        askText("Watermark ka text", "jaise: COPY ya CONFIDENTIAL") { text ->
            work("Watermark lag raha hai…", {
                val out = Store.newDoc(this, "${f.nameWithoutExtension} - Watermark")
                try {
                    PdfOps.watermark(f, text, out)
                } catch (e: Throwable) {
                    out.delete(); throw e
                }
                out
            }) { created(it) }
        }
    }

    private fun rename(f: File) {
        askText("Naya naam", "Naam", initial = f.nameWithoutExtension) { name ->
            val target = File(f.parentFile, "${Store.cleanName(name)}.pdf")
            when {
                Store.cleanName(name).isEmpty() -> toast("Naam khaali nahi ho sakta")
                target.exists() -> toast("Is naam ki file pehle se hai")
                f.renameTo(target) -> docAdapter?.refresh()
                else -> toast("Naam nahi badla")
            }
        }
    }

    private fun confirmDelete(f: File) {
        AlertDialog.Builder(this)
            .setTitle("Delete karein?")
            .setMessage("${f.nameWithoutExtension} hamesha ke liye hat jayegi.")
            .setPositiveButton("Delete") { _, _ ->
                f.delete()
                docAdapter?.refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------- Open / Share / Save ----------------

    private fun created(f: File, msg: String? = null) {
        docAdapter?.refresh()
        toast(msg ?: "✅ ${f.nameWithoutExtension} ban gayi")
        openViewer(f)
    }

    private fun openGst(f: File?) {
        val i = Intent(this, GstActivity::class.java)
        if (f != null) i.putExtra(GstActivity.EXTRA_PDF, f.absolutePath)
        startActivity(i)
    }

    private fun openViewer(f: File) {
        startActivity(Intent(this, ViewerActivity::class.java).putExtra(ViewerActivity.EXTRA_PATH, f.absolutePath))
    }

    private fun openExternal(f: File) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Store.uriFor(this, f), Store.mimeOf(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(i)
        } catch (e: Exception) {
            toast("Is file ko kholne wala app nahi mila. Share karke WPS/Word mein kholiye.")
        }
    }

    private fun share(f: File) {
        val i = Intent(Intent.ACTION_SEND)
            .setType(Store.mimeOf(f))
            .putExtra(Intent.EXTRA_STREAM, Store.uriFor(this, f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Bhejo"))
    }

    private fun shareMany(files: List<File>) {
        val uris = ArrayList(files.map { Store.uriFor(this, it) })
        val i = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setType("image/jpeg")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Photos bhejo"))
    }

    private fun saveToPhone(f: File) {
        saveSource = f
        when (f.extension.lowercase()) {
            "pdf" -> savePdfLauncher.launch(f.name)
            "docx" -> saveDocxLauncher.launch(f.name)
            else -> saveTxtLauncher.launch(f.name)
        }
    }

    private fun writeSaved(uri: Uri) {
        val src = saveSource ?: return
        work("Save ho raha hai…", {
            contentResolver.openOutputStream(uri)?.use { o -> src.inputStream().use { it.copyTo(o) } }
                ?: error("File likh nahi paaya")
        }) { toast("✅ Phone mein save ho gaya") }
    }

    // ---------------- Helpers ----------------

    private fun askText(
        title: String, hint: String, password: Boolean = false, initial: String = "", ok: (String) -> Unit
    ) {
        val input = EditText(this).apply {
            this.hint = hint
            setText(initial)
            isSingleLine = true
            if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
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

    private fun info(title: String, msg: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()
    }

    /** Lamba kaam background mein, saath mein progress dialog */
    private fun <T> work(msg: String, task: ((String) -> Unit) -> T, done: (T) -> Unit) {
        val label = TextView(this).apply {
            text = msg
            textSize = 16f
            setPadding(dp(16), 0, 0, 0)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(ProgressBar(this@MainActivity))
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
        is SecurityException -> "Ye PDF password se locked hai. Pehle 'Password hatao' kijiye."
        is InvalidPasswordException -> "Ye PDF password se locked hai. Pehle 'Password hatao' kijiye."
        is OutOfMemoryError -> "File bahut badi hai. Kam pages ke saath dobara try kijiye."
        else -> e.message ?: "Kuch gadbad ho gayi, dobara try kijiye"
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    // ---------------- Document list ----------------

    private inner class RowHolder {
        val root = LinearLayout(this@MainActivity)
        val thumb = ImageView(this@MainActivity)
        val name = TextView(this@MainActivity)
        val sub = TextView(this@MainActivity)
        val more = TextView(this@MainActivity)
        var path = ""

        init {
            root.orientation = LinearLayout.HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.setPadding(0, dp(8), 0, dp(8))
            thumb.scaleType = ImageView.ScaleType.FIT_CENTER
            thumb.setBackgroundColor(Color.WHITE)
            root.addView(thumb, LinearLayout.LayoutParams(dp(62), dp(82)))

            val col = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(4), 0)
            }
            name.setTextColor(TEXT)
            name.textSize = 16f
            name.setTypeface(null, Typeface.BOLD)
            name.maxLines = 2
            name.ellipsize = TextUtils.TruncateAt.END
            sub.setTextColor(SUB)
            sub.textSize = 13f
            sub.setPadding(0, dp(6), 0, 0)
            col.addView(name)
            col.addView(sub)
            root.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))

            more.text = "⋮"
            more.textSize = 24f
            more.setTextColor(SUB)
            more.gravity = Gravity.CENTER
            root.addView(more, LinearLayout.LayoutParams(dp(44), dp(60)))
            root.tag = this
        }

        fun bind(f: File) {
            path = f.absolutePath
            val key = f.absolutePath + f.lastModified()
            name.text = f.nameWithoutExtension
            sub.text = subText(f, pageCounts[key])
            thumb.setImageDrawable(null)
            more.setOnClickListener { docActions(f) }
            thumbIo.execute {
                val bmp = Store.thumbnail(f, dp(62) * 2)
                val n = pageCounts[key] ?: Store.pageCount(f).also { pageCounts[key] = it }
                runOnUiThread {
                    if (path != f.absolutePath) return@runOnUiThread
                    if (bmp != null) thumb.setImageBitmap(bmp)
                    else thumb.setImageResource(android.R.drawable.ic_lock_lock)
                    sub.text = subText(f, n)
                }
            }
        }

        private fun subText(f: File, n: Int?): String {
            val pages = when {
                n == null -> "…"
                n < 0 -> "🔒 Locked"
                else -> "$n page"
            }
            return "${Store.dateText(f)}\n$pages  •  ${Store.sizeText(f.length())}"
        }
    }

    private inner class DocAdapter(
        val limit: Int, val emptyHint: TextView, val countLabel: TextView?
    ) : BaseAdapter() {
        var items: List<File> = emptyList()

        fun refresh() {
            val q = query.trim()
            val all = Store.listDocs(this@MainActivity)
                .filter { q.isEmpty() || it.nameWithoutExtension.contains(q, ignoreCase = true) }
            items = all.take(limit)
            emptyHint.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            emptyHint.text = if (q.isEmpty()) "Abhi koi document nahi hai.\nNeeche 📷 dabakar scan kijiye."
            else "\"$q\" naam ka koi document nahi mila"
            countLabel?.text = "${all.size} documents"
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val h = (convertView?.tag as? RowHolder) ?: RowHolder()
            h.bind(items[position])
            return h.root
        }
    }
}
