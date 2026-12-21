package com.scankaro.app

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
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
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** GSTR-1 (R1): bill scan → check → mahine ka JSON */
class GstActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PDF = "pdf"
        const val EXTRA_FILES = "files"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private lateinit var r1: Gst.R1
    private val pending = ArrayDeque<Gst.Inv>()
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var gstinEt: EditText
    private lateinit var fpEt: EditText
    private lateinit var summary: TextView
    private lateinit var adapter: BaseAdapter
    private var lastJson: File? = null

    private val scanLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
            if (res.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val r = GmsDocumentScanningResult.fromActivityResultIntent(res.data) ?: return@registerForActivityResult
            val pages = r.pages?.map { it.imageUri } ?: emptyList()
            if (pages.isNotEmpty()) readImages(pages)
        }
    private val imageLauncher =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
            if (uris.isNotEmpty()) readImages(uris)
        }
    private val pdfLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) work("Opening PDF…", {
                val out = Store.newFile(Store.exportsDir(this), "bill", "pdf")
                if (!Store.copyUriTo(this, uri, out)) error("The PDF could not be opened")
                out
            }) { readPdf(it) }
        }
    private val editLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res -> onEdited(res.resultCode, res.data) }
    private val saveJsonLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            val f = lastJson
            if (uri != null && f != null) {
                try {
                    contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }
                    toast("JSON saved to device")
                } catch (e: Exception) {
                    toast("Unable to save: ${e.message}")
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "GSTR-1"
        r1 = Gst.load(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        gstinEt = labeled(top, "Your GSTIN (auto-detected)", r1.gstin, 1.5f, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        gstinEt.hint = "Detected from invoices"
        fpEt = labeled(top, "Return period", "", 1.1f, InputType.TYPE_NULL)
        fpEt.isFocusable = false
        fpEt.isCursorVisible = false
        fpEt.setOnClickListener { chooseMonth() }
        root.addView(top)
        gstinEt.doAfterTextChanged {
            val g = it.toString().trim().uppercase()
            if (g != r1.gstin) { r1.gstin = g; Gst.save(this, r1); refresh() }
        }

        root.addView(TextView(this).apply {
            text = "Add sales invoices by scanning, choosing photos or PDFs. GSTIN and return period are detected automatically; tap \"Return period\" to change it (for example, to include an August invoice in the November return)."
            textSize = 13f
            alpha = 0.8f
            setPadding(0, dp(6), 0, dp(6))
        })

        val src = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        src.addView(btn("Scan") { startScan() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        src.addView(btn("Photos") {
            imageLauncher.launch(PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build())
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        src.addView(btn("PDF") { choosePdf() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        src.addView(btn("Manual") { edit(Gst.Inv(seller = r1.gstin, pos = r1.gstin.take(2)), -1, 0) }, LinearLayout.LayoutParams(0, WRAP, 1f))
        root.addView(src)
        geminiLine = TextView(this).apply {
            textSize = 13f
            setPadding(dp(14), dp(2), dp(14), dp(6))
            setTextColor(android.graphics.Color.parseColor("#19BC9C"))
            setOnClickListener { geminiKeyDialog() }
        }
        root.addView(geminiLine)
        showGemini()

        summary = TextView(this).apply {
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(10), 0, dp(6))
        }
        root.addView(summary)

        val list = ListView(this)
        adapter = object : BaseAdapter() {
            override fun getCount() = r1.invs.size
            override fun getItem(p: Int): Any = r1.invs[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
                val tv = (cv as? TextView) ?: TextView(this@GstActivity).apply { setPadding(dp(4), dp(10), dp(4), dp(10)); textSize = 15f }
                val v = r1.invs[p]
                val warn = Gst.invProblems(v, r1.gstin).isNotEmpty()
                val fix = if (v.calc.isNotBlank()) "[Corrected] " else ""
                val who = (if (v.isB2B(r1.gstin)) "B2B · ${v.party.ifBlank { v.buyer }}"
                    else if (Gst.isB2CL(v, r1.gstin)) "B2CL · ${v.party.ifBlank { "Inter-state, above ₹1 lakh" }}" else "B2C${if (v.party.isNotBlank()) " · " + v.party else ""}") +
                    (if (v.rcm) "  • RCM" else "") + (if (v.lines.any { it.rt <= 0 }) "  • Nil rated" else "")
                tv.text = "$fix${if (warn) "[Review] " else ""}${v.inum.ifBlank { "(no number)" }}  •  ${v.idt}\n$who\n" +
                    "Taxable ${Gst.money(v.txval())}  •  Tax ${Gst.money(v.tax())}" +
                    (if (v.other != 0.0) "\nOther charges (${v.otherLabel.ifBlank { "freight" }}): ${Gst.money(v.other)}" else "")
                return tv
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, p, _ -> edit(r1.invs[p], p, 0) }
        list.setOnItemLongClickListener { _, _, p, _ ->
            AlertDialog.Builder(this).setTitle("Remove invoice ${r1.invs[p].inum}?")
                .setPositiveButton("Remove") { _, _ -> r1.invs.removeAt(p); r1.autoFp(); Gst.save(this, r1); refresh() }
                .setNegativeButton("Cancel", null).show()
            true
        }
        root.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottom.addView(btn("Clients") { chooseClient() }, LinearLayout.LayoutParams(0, WRAP, 0.9f))
        bottom.addView(btn("New period") { clearAll() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bottom.addView(btn("Generate JSON") { makeJson() }, LinearLayout.LayoutParams(0, WRAP, 1.4f))
        root.addView(bottom)
        setContentView(root)
        refresh()

        if (savedInstanceState == null) {
            intent.getStringExtra(EXTRA_PDF)?.let { readPdf(File(it)) }
            intent.getStringArrayListExtra(EXTRA_FILES)?.let { readFiles(it.map(::File)) }
        }
    }

    override fun onResume() {
        super.onResume()
        // doosri screen ne data badla ho to taaza padho
        r1 = Gst.load(this)
        if (gstinEt.text.toString().trim().uppercase() != r1.gstin) gstinEt.setText(r1.gstin)
        refresh()
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menu.add(0, 1, 0, "Gemini key (auto-read handwritten bills)")
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == 1) { geminiKeyDialog(); return true }
        return super.onOptionsItemSelected(item)
    }

    private lateinit var geminiLine: TextView

    private fun showGemini() {
        geminiLine.text = if (Gemini.hasKey(this)) "Handwritten bills: auto-read with Gemini is ON  ·  change key"
        else "Handwritten bills: set up free Gemini auto-read  ›"
    }

    private fun testGemini() {
        work("Checking the key with Google…", { runCatching { Gemini.test(this) } }) { r ->
            r.onSuccess { m ->
                AlertDialog.Builder(this).setTitle("Gemini is working")
                    .setMessage("Key is valid. Models: ${m.replace("models/", "")}")
                    .setPositiveButton("OK", null).show()
            }.onFailure { e ->
                AlertDialog.Builder(this).setTitle("Gemini is not working yet")
                    .setMessage(e.message ?: e.javaClass.simpleName)
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun geminiKeyDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), 0) }
        box.addView(TextView(this).apply {
            text = "With a Gemini API key, bills the phone cannot read (handwritten) are read automatically.\n\n" +
                "Get a free key: open aistudio.google.com/apikey, sign in with Google, tap Create API key, copy it and paste below.\n\n" +
                "Free keys have a daily limit, and Google may use what is sent on the free tier to improve its products."
        })
        val et = EditText(this).apply {
            hint = "Paste key here"
            setText(Gemini.key(this@GstActivity))
            isSingleLine = true
        }
        box.addView(et)
        AlertDialog.Builder(this)
            .setTitle("Gemini key")
            .setView(box)
            .setPositiveButton("Save & test") { _, _ ->
                Gemini.setKey(this, et.text.toString())
                showGemini()
                if (Gemini.hasKey(this)) testGemini() else toast("Gemini key removed")
            }
            .setNeutralButton("Get key") { _, _ ->
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))) } catch (e: Exception) { }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showMonth() {
        fpEt.setText(
            when {
                r1.fp.length != 6 -> ""
                r1.fpManual -> Gst.fpName(r1.fp) + " (manual)"
                else -> Gst.fpName(r1.fp) + " (auto)"
            }
        )
        fpEt.hint = "Detected from invoices"
    }

    private fun chooseMonth() {
        val cal = java.util.Calendar.getInstance()
        val months = (0 until 18).map {
            val m = cal.get(java.util.Calendar.MONTH) + 1
            val y = cal.get(java.util.Calendar.YEAR)
            cal.add(java.util.Calendar.MONTH, -1)
            m.toString().padStart(2, '0') + y
        }
        val labels = arrayOf("Automatic (from invoice dates)") + months.map { Gst.fpName(it) }
        AlertDialog.Builder(this).setTitle("Select return period")
            .setItems(labels) { _, w ->
                if (w == 0) {
                    r1.fpManual = false
                    r1.autoFp()
                } else {
                    r1.fpManual = true
                    r1.fp = months[w - 1]
                }
                Gst.save(this, r1)
                refresh()
            }.show()
    }

    private fun refresh() {
        title = "GSTR-1 · " + r1.gstin.ifBlank { "New client" }
        showMonth()
        val other = r1.invs.filter { r1.fp.length == 6 && Gst.fpOf(it.idt).isNotEmpty() && Gst.fpOf(it.idt) != r1.fp }
        val b = r1.invs.count { it.isB2B(r1.gstin) }
        val tx = r1.invs.sumOf { it.txval() }
        val tax = r1.invs.sumOf { it.tax() }
        val bad = r1.invs.count { Gst.invProblems(it, r1.gstin).isNotEmpty() }
        summary.text = if (r1.invs.isEmpty()) "No invoices yet. Add invoices using the buttons above."
        else "${r1.invs.size} invoice(s) · ${Gst.fpName(r1.fp)}  •  B2B $b  •  B2C ${r1.invs.size - b}\n" +
            "Taxable ${Gst.money(tx)}  •  Tax ${Gst.money(tax)}" +
            (if (other.isNotEmpty()) "\nNote: ${other.size} invoice(s) dated ${other.map { Gst.fpName(Gst.fpOf(it.idt)) }.distinct().joinToString(", ")} will be reported in ${Gst.fpName(r1.fp)}" else "") +
            if (bad > 0) "\n$bad invoice(s) need review — tap to open" else ""
        adapter.notifyDataSetChanged()
    }

    // ---------------- Bill padhna ----------------

    private fun startScan() {
        val opts = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(50)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(opts).getStartScanIntent(this)
            .addOnSuccessListener { scanLauncher.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { toast("Unable to start the scanner: ${it.message}") }
    }

    private fun choosePdf() {
        val docs = Store.listPdfs(this)
        val names = arrayOf("Browse device…") + docs.map { it.nameWithoutExtension }
        AlertDialog.Builder(this).setTitle("Select a PDF")
            .setItems(names) { _, w -> if (w == 0) pdfLauncher.launch(arrayOf("application/pdf")) else readPdf(docs[w - 1]) }
            .show()
    }

    /** Keeps a small copy of a bill page, shown on the review screen */
    private fun keepPage(bmp: android.graphics.Bitmap): String = try {
        val dir = File(filesDir, "gstsrc").apply { mkdirs() }
        // keep only the last few hundred pages
        dir.listFiles()?.sortedBy { it.lastModified() }?.dropLast(400)?.forEach { it.delete() }
        val f = File(dir, "p${System.currentTimeMillis()}_${(0..99999).random()}.jpg")
        val w = minOf(bmp.width, 1400)
        val s = if (w == bmp.width) bmp else android.graphics.Bitmap.createScaledBitmap(bmp, w, bmp.height * w / bmp.width, true)
        f.outputStream().use { s.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, it) }
        if (s !== bmp) s.recycle()
        f.path
    } catch (e: Exception) { "" }

    private fun imageText(u: Uri): Pair<String, String> {
        val bmp = Store.loadBitmap(this, u, 2500) ?: return "" to ""
        val t = Ocr.rows(Ocr.recognize(bmp)).joinToString("\n")
        val src = keepPage(bmp)
        bmp.recycle()
        return t to src
    }

    /** Saaf (digital) PDF ka text seedha, scan wali PDF ko photo ki tarah padhta hai */
    private fun pdfTexts(f: File, p: (String) -> Unit): List<Pair<String, String>> {
        val digital = try {
            PDDocument.load(f).use { d ->
                (1..d.numberOfPages).map { n ->
                    val s = PDFTextStripper()
                    s.setSortByPosition(true)
                    s.setStartPage(n)
                    s.setEndPage(n)
                    s.getText(d)
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
        if (digital.isNotEmpty() && digital.sumOf { it.count { c -> !c.isWhitespace() } } > 80 * digital.size) return digital.map { it to "" }
        return Store.open(f) { r ->
            (0 until minOf(r.pageCount, 50)).map { i ->
                p("Reading page ${i + 1} of ${r.pageCount}…")
                val bmp = Store.renderPage(r, i, 2000)
                val t = Ocr.rows(Ocr.recognize(bmp)).joinToString("\n")
                val src = keepPage(bmp)
                bmp.recycle()
                t to src
            }
        }
    }

    private fun readImages(uris: List<Uri>) {
        work("Reading invoices…", { p ->
            val pages = uris.mapIndexed { i, u ->
                p("Reading page ${i + 1} of ${uris.size}…")
                imageText(u)
            }
            Gst.parsePages(pages.map { it.first }, r1.gstin, pages.map { it.second }, r1.defaultRate)
        }) { queue(it) }
    }

    private fun readPdf(f: File) = readFiles(listOf(f))

    /** WhatsApp/share se aayi files: har file alag bill (ya PDF me kai bill) */
    private fun readFiles(files: List<File>) {
        work("Reading invoices…", { p ->
            files.flatMapIndexed { i, f ->
                p("Reading file ${i + 1} of ${files.size}…")
                val pages = if (f.extension.equals("pdf", true)) pdfTexts(f, p) else listOf(imageText(Uri.fromFile(f)))
                Gst.parsePages(pages.map { it.first }, r1.gstin, pages.map { it.second }, r1.defaultRate)
            }
        }) { queue(it) }
    }

    /**
     * Jo bill poora aur sahi padha gaya (GSTIN, number, date, HSN, tax sab mel khaate) wo seedha jud jaata hai.
     * Sirf jisme kuch kami ho, uski check screen khulti hai.
     */
    private fun queue(invs: List<Gst.Inv>) {
        if (invs.isEmpty()) { toast("No invoices were found"); return }
        geminiDone = false
        hsnAsked = false
        r1 = Gst.load(this)
        val own = r1.gstin.uppercase()
        val skipped = mutableListOf<String>()
        val mine = mutableListOf<Gst.Inv>()
        val others = mutableListOf<Gst.Inv>()
        for (v in invs) {
            val name = v.inum.ifBlank { "(no number)" }
            when {
                v.kind.isNotEmpty() ->
                    skipped += "$name: ${v.kind}, not a tax invoice — skipped" +
                        if (v.kind.contains("note")) " (report credit/debit notes under CDNR)" else ""
                Gst.gstinOk(own) && v.buyer.equals(own, true) && !v.seller.equals(own, true) ->
                    skipped += "$name: purchase invoice (you are the recipient) — not reported in GSTR-1"
                Gst.gstinOk(own) && Gst.gstinOk(v.seller) && !v.seller.equals(own, true) -> others += v
                else -> mine += v
            }
        }
        val otherSellers = others.map { it.seller.uppercase() }.distinct()
        if (otherSellers.size == 1 && mine.isEmpty()) {
            val g = otherSellers[0]
            AlertDialog.Builder(this)
                .setTitle("Invoice belongs to another client")
                .setMessage("This invoice was issued by $g, but the open return is for $own.\n\nSwitch to $g? The return for $own is saved.")
                .setPositiveButton("Switch to $g") { _, _ ->
                    r1 = Gst.switchTo(this, r1, g)
                    gstinEt.setText(r1.gstin)
                    proceed(others, skipped)
                }
                .setNegativeButton("Skip") { _, _ -> proceed(emptyList(), skipped + "${others.size} invoice(s) of $g skipped") }
                .setCancelable(false)
                .show()
            return
        }
        others.groupBy { it.seller.uppercase() }.forEach { (g, l) ->
            skipped += "${l.size} invoice(s) of another client ($g) skipped — open $g from \"Clients\" and add them again"
        }
        proceed(mine, skipped)
    }

    /**
     * Jo bill poora aur sahi padha gaya (GSTIN, number, date, HSN, tax sab mel khaate) wo seedha jud jaata hai.
     * Sirf jisme kuch kami ho, uski check screen khulti hai.
     */
    private var geminiDone = false
    private var hsnAsked = false

    private fun proceed(invs0: List<Gst.Inv>, skipped0: List<String>) {
        r1 = Gst.load(this)
        // Bills the phone could not read (handwritten): read the photo with Gemini, if a key is set
        val hard = invs0.filter { it.src.isNotBlank() && File(it.src).exists() && it.notes.isNotBlank() }
        if (!geminiDone && hard.isNotEmpty() && Gemini.hasKey(this)) {
            geminiDone = true
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            work("Reading handwritten bills with Gemini…", { p ->
                var ok = 0
                var stop: String? = null
                val fails = LinkedHashMap<String, Int>()
                for ((i, v) in hard.withIndex()) {
                    p("Reading bill ${i + 1} of ${hard.size} with Gemini…")
                    try {
                        Gst.mergeAi(v, Gemini.read(this, File(v.src)), r1.gstin)
                        ok++
                    } catch (e: Gemini.Error) {
                        if (e.limit || e.badKey || e.net) { stop = e.message; break }
                        fails.merge(e.message ?: "Unknown error", 1, Int::plus)
                    } catch (e: Exception) {
                        fails.merge("${e.javaClass.simpleName}: ${e.message?.take(100) ?: ""}", 1, Int::plus)
                    }
                }
                val why = (listOfNotNull(stop) + fails.map { (m, n) -> "$m ($n bill${if (n > 1) "s" else ""})" }).joinToString("\n\n")
                ok to why.ifBlank { null }
            }) { (ok, stop) ->
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (stop != null) AlertDialog.Builder(this)
                    .setTitle("Gemini")
                    .setMessage("Gemini read $ok of ${hard.size} bill(s).\n\n$stop\n\nKeep Scan Karo open on screen while Gemini reads. The rest can be read with the \"Read with Claude / Gemini\" buttons on each invoice.")
                    .setPositiveButton("OK") { _, _ -> proceed(invs0, skipped0) }
                    .setCancelable(false).show()
                else proceed(invs0, skipped0)
            }
            return
        }
        // HSN aur rate khud: item ke naam se, seekhe hue se, ya bill ke text se — koi sawaal nahi
        // missing or misread dates: from the neighbouring invoice numbers of the same batch
        // checks across the whole batch: same supplier, number series, duplicates, dates in number order
        val extra = mutableListOf<String>()
        val invs = Gst.batchChecks(invs0, r1.gstin, extra)
        val skipped = skipped0 + extra
        val mem = Hsn.memory(this, r1.gstin)
        invs.forEach { v ->
            Hsn.fill(v, v.text, mem, r1)
            Gst.applyDefaults(v, r1.defaultHsn, r1.defaultRate, r1.gstin)
        }
        // items whose HSN is still unknown: ask Gemini once, by item name
        if (!hsnAsked && Gemini.hasKey(this)) {
            val names = invs.flatMap { it.lines }.filter { !Regex("^\\d{4,8}$").matches(it.hsn) && it.desc.isNotBlank() }
                .map { it.desc.trim() }.distinct().take(60)
            if (names.isNotEmpty()) {
                hsnAsked = true
                work("Finding HSN codes with Gemini…", { runCatching { Gemini.hsnFor(this, names) }.getOrNull() ?: emptyMap() }) { found ->
                    invs.forEach { Hsn.applyAi(it, found) }
                    proceed(invs, skipped)
                }
                return
            }
        }
        var auto = 0
        var replaced = 0
        var fixed = 0
        val needs = mutableListOf<Gst.Inv>()
        for (v in invs) {
            val own = r1.gstin.ifEmpty { v.seller }
            // hisaab galat ho to bill value ke hisaab se sahi karo, aur bill check ke liye dikhao
            Gst.fixCalc(v, own)?.let { v.calc = it; fixed++ }
            if (v.calc.isBlank() && v.notes.isBlank() && Gst.invProblems(v, own).isEmpty()) {
                if (addInv(v)) replaced++
                r1.autoGstin()
                auto++
            } else needs += v
        }
        if (auto > 0) {
            saveAuto()
            toast("$auto invoice(s) added" +
                (if (replaced > 0) " ($replaced updated)" else "") +
                (if (needs.isNotEmpty()) "\n${needs.size} invoice(s) need review" else ""))
        }
        pending.addAll(needs)
        val msgs = mutableListOf<String>()
        if (fixed > 0) msgs += "Calculation errors corrected in $fixed invoice(s): tax did not match the rate, or taxable value plus tax did not match the invoice value. " +
            "Figures have been recalculated from the invoice value. Freight, packing and round-off are recognised separately and are not treated as errors. Each affected invoice shows the original and corrected figures for your review."
        if (skipped.isNotEmpty()) msgs += "Skipped:\n" + skipped.take(15).joinToString("\n") { "• $it" } +
            if (skipped.size > 15) "\n…and ${skipped.size - 15} more" else ""
        if (msgs.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Please review")
                .setMessage(msgs.joinToString("\n\n"))
                .setPositiveButton("OK") { _, _ -> next() }
                .setCancelable(false)
                .show()
        } else next()
    }

    private var lastDate = ""

    /** true = is number ka bill pehle se tha aur badla gaya */
    private fun addInv(v: Gst.Inv): Boolean {
        val dup = r1.invs.indexOfFirst { it.inum.isNotBlank() && it.inum.equals(v.inum, true) }
        return if (dup >= 0) { r1.invs[dup] = v; true } else { r1.invs += v; false }
    }

    private fun saveAuto() {
        val had = gstinEt.text.toString().trim().uppercase()
        r1.autoGstin()
        r1.autoFp()
        Gst.save(this, r1)
        if (r1.gstin != had) gstinEt.setText(r1.gstin)
    }

    private fun next() {
        refresh()
        val v = pending.removeFirstOrNull() ?: return
        edit(v, -1, pending.size)
    }

    private fun edit(v: Gst.Inv, index: Int, left: Int) {
        editLauncher.launch(
            Intent(this, InvoiceActivity::class.java)
                .putExtra(InvoiceActivity.EXTRA_INV, v.toJson().toString())
                .putExtra(InvoiceActivity.EXTRA_INDEX, index)
                .putExtra(InvoiceActivity.EXTRA_OWN, r1.gstin)
                .putExtra(InvoiceActivity.EXTRA_LEFT, left)
                .putExtra(InvoiceActivity.EXTRA_LASTDATE, lastDate)
        )
    }

    private fun onEdited(code: Int, data: Intent?) {
        r1 = Gst.load(this)
        val index = data?.getIntExtra(InvoiceActivity.EXTRA_INDEX, -1) ?: -1
        if (code == Activity.RESULT_OK && data != null) {
            val v = Gst.Inv.from(JSONObject(data.getStringExtra(InvoiceActivity.EXTRA_INV) ?: "{}"))
            if (Gst.dateOk(v.idt)) lastDate = v.idt
            Hsn.learn(this, r1.gstin.ifBlank { v.seller }, v.lines)
            if (index >= 0 && index < r1.invs.size) {
                r1.invs[index] = v
            } else if (addInv(v)) {
                toast("Invoice ${v.inum} already existed and has been updated")
            }
            saveAuto()
        }
        if (index < 0) next() else refresh()
    }

    // ---------------- JSON ----------------

    private fun makeJson() {
        r1.autoGstin()
        r1.autoFp()
        val errs = Gst.validate(r1)
        if (errs.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle("Please resolve the following")
                .setMessage(errs.take(20).joinToString("\n") { "• $it" } + if (errs.size > 20) "\n…and ${errs.size - 20} more" else "")
                .setPositiveButton("OK", null).show()
            return
        }
        val json = Gst.build(r1)
        val f = File(Store.exportsDir(this), "${r1.gstin}_${r1.fp}_GSTR1.json")
        f.writeText(json)
        lastJson = f
        val b = r1.invs.count { it.isB2B(r1.gstin) }
        val other = r1.invs.count { Gst.fpOf(it.idt) != r1.fp }
        val warn = r1.invs.flatMap { v -> Gst.invProblems(v, r1.gstin).map { "${v.inum}: $it" } }
        val msg = "Return period: ${Gst.fpName(r1.fp)}\n${r1.invs.size} invoice(s)  •  B2B $b  •  B2C ${r1.invs.size - b}\n" +
            "Taxable ${Gst.money(r1.invs.sumOf { it.txval() })}\nTax ${Gst.money(r1.invs.sumOf { it.tax() })}\n\n" +
            "HSN summary and Documents Issued are included." +
            (if (other > 0) "\n\nNote: $other invoice(s) are dated outside this period and are included in this return." else "") +
            (if (warn.isNotEmpty()) "\n\nPlease review:\n" + warn.take(8).joinToString("\n") { "• $it" } else "") +
            "\n\nVerify the file in the GST Offline Tool before uploading it to the portal."
        AlertDialog.Builder(this).setTitle("GSTR-1 JSON ready")
            .setMessage(msg)
            .setPositiveButton("Save to device") { _, _ -> saveJsonLauncher.launch(f.name) }
            .setNeutralButton("View JSON") { _, _ -> showJson(json) }
            .setNegativeButton("Share") { _, _ ->
                val i = Intent(Intent.ACTION_SEND).setType("application/json")
                    .putExtra(Intent.EXTRA_STREAM, Store.uriFor(this, f))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(i, "Share JSON"))
            }.show()
    }

    private fun showJson(json: String) {
        val pretty = try { JSONObject(json).toString(2) } catch (e: Exception) { json }
        val tv = TextView(this).apply {
            text = pretty
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        AlertDialog.Builder(this).setTitle("JSON").setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Close", null).show()
    }

    private fun chooseClient() {
        Gst.save(this, r1)
        val list = Gst.clients(this)
        val labels = list.map { (g, n, fp) -> (if (g == r1.gstin) "● " else "") + "$g\n     $n invoice(s)" + if (fp.isNotEmpty()) " • ${Gst.fpName(fp)}" else "" } +
            "+ New client"
        AlertDialog.Builder(this).setTitle("Select client")
            .setItems(labels.toTypedArray()) { _, w ->
                r1 = Gst.switchTo(this, r1, if (w < list.size) list[w].first else "")
                gstinEt.setText(r1.gstin)
                refresh()
                toast(if (r1.gstin.isBlank()) "New client — add invoices and the GSTIN will be detected" else "Switched to ${r1.gstin}")
            }.show()
    }

    private fun clearAll() {
        AlertDialog.Builder(this).setTitle("Start a new return period?")
            .setMessage("All ${r1.invs.size} invoice(s) in this return will be cleared. The GSTIN is kept. Generate and save the JSON first.")
            .setPositiveButton("Clear") { _, _ ->
                r1.invs.clear(); r1.fp = ""; r1.fpManual = false; Gst.save(this, r1); refresh()
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ---------------- helpers ----------------

    private fun <T> work(msg: String, task: ((String) -> Unit) -> T, done: (T) -> Unit) {
        val label = TextView(this).apply { text = msg; textSize = 16f; setPadding(dp(16), 0, 0, 0) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(ProgressBar(this@GstActivity))
            addView(label)
        }
        val dlg = AlertDialog.Builder(this).setView(row).setCancelable(false).show()
        io.execute {
            val r = runCatching { task { m -> runOnUiThread { label.text = m } } }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                dlg.dismiss()
                r.onSuccess(done).onFailure { e ->
                    toast(if (e is SecurityException) "This PDF is password protected" else e.message ?: "Something went wrong")
                }
            }
        }
    }

    private fun labeled(parent: LinearLayout, label: String, v: String, w: Float, type: Int): EditText {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(2), 0, dp(2), 0) }
        box.addView(TextView(this).apply { text = label; textSize = 12f; alpha = 0.75f })
        val e = EditText(this).apply { setText(v); isSingleLine = true; inputType = type }
        box.addView(e)
        parent.addView(box, LinearLayout.LayoutParams(0, WRAP, w))
        return e
    }

    private fun btn(t: String, f: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        textSize = 13f
        setOnClickListener { f() }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
