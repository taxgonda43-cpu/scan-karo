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
            if (uri != null) work("PDF le raha hoon…", {
                val out = Store.newFile(Store.exportsDir(this), "bill", "pdf")
                if (!Store.copyUriTo(this, uri, out)) error("PDF nahi khuli")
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
                    toast("✅ JSON phone mein save ho gaya")
                } catch (e: Exception) {
                    toast("Save nahi hua: ${e.message}")
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "GST R1 (GSTR-1 JSON)"
        r1 = Gst.load(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        gstinEt = labeled(top, "Apna GSTIN (optional)", r1.gstin, 1.5f, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        gstinEt.hint = "Bill se khud aayega"
        fpEt = labeled(top, "Return ka mahina", "", 1.1f, InputType.TYPE_NULL)
        fpEt.isFocusable = false
        fpEt.isCursorVisible = false
        fpEt.setOnClickListener { chooseMonth() }
        root.addView(top)
        gstinEt.doAfterTextChanged {
            val g = it.toString().trim().uppercase()
            if (g != r1.gstin) { r1.gstin = g; Gst.save(this, r1); refresh() }
        }

        root.addView(TextView(this).apply {
            text = "Bas sale bill scan kijiye. GSTIN aur mahina bill se khud aayenge. Mahina badalna ho (jaise Aug ka bill Nov ke return mein) to \"Return ka mahina\" dabaiye."
            textSize = 13f
            alpha = 0.8f
            setPadding(0, dp(6), 0, dp(6))
        })

        val src = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        src.addView(btn("📷 Scan") { startScan() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        src.addView(btn("🖼️ Photo") {
            imageLauncher.launch(PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build())
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        src.addView(btn("📄 PDF") { choosePdf() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        src.addView(btn("✍️ Haath se") { edit(Gst.Inv(seller = r1.gstin, pos = r1.gstin.take(2)), -1, 0) }, LinearLayout.LayoutParams(0, WRAP, 1f))
        root.addView(src)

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
                val fix = if (v.calc.isNotBlank()) "🔧 " else ""
                val who = (if (v.isB2B(r1.gstin)) "🏢 B2B ${v.party.ifBlank { v.buyer }}"
                    else if (Gst.isB2CL(v, r1.gstin)) "🧍 B2CL (doosra state, 1 lakh+) ${v.party}" else "🧍 B2C ${v.party}") +
                    (if (v.rcm) "  • RCM" else "") + (if (v.lines.any { it.rt <= 0 }) "  • 0% (Nil)" else "")
                tv.text = "$fix${if (warn) "⚠️ " else ""}${v.inum.ifBlank { "(bina number)" }}  •  ${v.idt}\n$who\n" +
                    "Taxable ${Gst.money(v.txval())}  •  Tax ${Gst.money(v.tax())}" +
                    (if (v.other != 0.0) "\n➕ ${v.otherLabel.ifBlank { "freight / extra" }} ${Gst.money(v.other)} (taxable ke bahar)" else "")
                return tv
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, p, _ -> edit(r1.invs[p], p, 0) }
        list.setOnItemLongClickListener { _, _, p, _ ->
            AlertDialog.Builder(this).setTitle("Bill ${r1.invs[p].inum} hatayein?")
                .setPositiveButton("Hatao") { _, _ -> r1.invs.removeAt(p); r1.autoFp(); Gst.save(this, r1); refresh() }
                .setNegativeButton("Cancel", null).show()
            true
        }
        root.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottom.addView(btn("👥 Client") { chooseClient() }, LinearLayout.LayoutParams(0, WRAP, 0.9f))
        bottom.addView(btn("🗑️ Naya mahina") { clearAll() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bottom.addView(btn("🧾 R1 JSON banao") { makeJson() }, LinearLayout.LayoutParams(0, WRAP, 1.4f))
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

    private fun showMonth() {
        fpEt.setText(
            when {
                r1.fp.length != 6 -> ""
                r1.fpManual -> Gst.fpName(r1.fp) + " ✏️"
                else -> Gst.fpName(r1.fp) + " (bill se)"
            }
        )
        fpEt.hint = "Bill se khud aayega"
    }

    private fun chooseMonth() {
        val cal = java.util.Calendar.getInstance()
        val months = (0 until 18).map {
            val m = cal.get(java.util.Calendar.MONTH) + 1
            val y = cal.get(java.util.Calendar.YEAR)
            cal.add(java.util.Calendar.MONTH, -1)
            m.toString().padStart(2, '0') + y
        }
        val labels = arrayOf("🔄  Bill ki date se apne aap") + months.map { Gst.fpName(it) }
        AlertDialog.Builder(this).setTitle("Ye bill kis mahine ke return mein jayenge?")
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
        title = "GST R1 • " + r1.gstin.ifBlank { "naya client" }
        showMonth()
        val other = r1.invs.filter { r1.fp.length == 6 && Gst.fpOf(it.idt).isNotEmpty() && Gst.fpOf(it.idt) != r1.fp }
        val b = r1.invs.count { it.isB2B(r1.gstin) }
        val tx = r1.invs.sumOf { it.txval() }
        val tax = r1.invs.sumOf { it.tax() }
        val bad = r1.invs.count { Gst.invProblems(it, r1.gstin).isNotEmpty() }
        summary.text = if (r1.invs.isEmpty()) "Abhi koi bill nahi. Upar se scan kijiye."
        else "${r1.invs.size} bill (${Gst.fpName(r1.fp)})  •  B2B $b  •  B2C ${r1.invs.size - b}\n" +
            "Taxable ${Gst.money(tx)}  •  Tax ${Gst.money(tax)}" +
            (if (other.isNotEmpty()) "\nℹ️ ${other.size} bill doosre mahine (${other.map { Gst.fpName(Gst.fpOf(it.idt)) }.distinct().joinToString(", ")}) ke hain — ye bhi ${Gst.fpName(r1.fp)} ke return mein jayenge" else "") +
            if (bad > 0) "\n⚠️ $bad bill me kuch theek karna hai (tap karke kholiye)" else ""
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
            .addOnFailureListener { toast("Scanner shuru nahi hua: ${it.message}") }
    }

    private fun choosePdf() {
        val docs = Store.listDocs(this)
        val names = arrayOf("📱  Phone se PDF chuno") + docs.map { "📄  " + it.nameWithoutExtension }
        AlertDialog.Builder(this).setTitle("Kaunsi PDF?")
            .setItems(names) { _, w -> if (w == 0) pdfLauncher.launch(arrayOf("application/pdf")) else readPdf(docs[w - 1]) }
            .show()
    }

    private fun imageText(u: Uri): String {
        val bmp = Store.loadBitmap(this, u, 2500) ?: return ""
        val t = Ocr.rows(Ocr.recognize(bmp)).joinToString("\n")
        bmp.recycle()
        return t
    }

    /** Saaf (digital) PDF ka text seedha, scan wali PDF ko photo ki tarah padhta hai */
    private fun pdfTexts(f: File, p: (String) -> Unit): List<String> {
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
        if (digital.isNotEmpty() && digital.sumOf { it.count { c -> !c.isWhitespace() } } > 80 * digital.size) return digital
        return Store.open(f) { r ->
            (0 until minOf(r.pageCount, 50)).map { i ->
                p("Page ${i + 1} / ${r.pageCount} padh raha hoon…")
                val bmp = Store.renderPage(r, i, 2000)
                val t = Ocr.rows(Ocr.recognize(bmp)).joinToString("\n")
                bmp.recycle()
                t
            }
        }
    }

    private fun readImages(uris: List<Uri>) {
        work("Bill padh raha hoon…", { p ->
            val texts = uris.mapIndexed { i, u ->
                p("Page ${i + 1} / ${uris.size} padh raha hoon…")
                imageText(u)
            }
            Gst.parsePages(texts, r1.gstin)
        }) { queue(it) }
    }

    private fun readPdf(f: File) = readFiles(listOf(f))

    /** WhatsApp/share se aayi files: har file alag bill (ya PDF me kai bill) */
    private fun readFiles(files: List<File>) {
        work("Bill padh raha hoon…", { p ->
            files.flatMapIndexed { i, f ->
                p("File ${i + 1} / ${files.size} padh raha hoon…")
                val texts = if (f.extension.equals("pdf", true)) pdfTexts(f, p) else listOf(imageText(Uri.fromFile(f)))
                Gst.parsePages(texts, r1.gstin)
            }
        }) { queue(it) }
    }

    /**
     * Jo bill poora aur sahi padha gaya (GSTIN, number, date, HSN, tax sab mel khaate) wo seedha jud jaata hai.
     * Sirf jisme kuch kami ho, uski check screen khulti hai.
     */
    private fun queue(invs: List<Gst.Inv>) {
        if (invs.isEmpty()) { toast("Isme koi bill nahi mila"); return }
        r1 = Gst.load(this)
        val own = r1.gstin.uppercase()
        val skipped = mutableListOf<String>()
        val mine = mutableListOf<Gst.Inv>()
        val others = mutableListOf<Gst.Inv>()
        for (v in invs) {
            val name = v.inum.ifBlank { "(bina number)" }
            when {
                v.kind.isNotEmpty() ->
                    skipped += "$name: ${v.kind} hai — sale invoice nahi, isliye nahi joda" +
                        if (v.kind.contains("note")) " (credit/debit note portal pe CDNR me alag bhariye)" else ""
                Gst.gstinOk(own) && v.buyer.equals(own, true) && !v.seller.equals(own, true) ->
                    skipped += "$name: ye kharid (purchase) bill hai — aap kharidne wale ho, R1 me nahi jaata"
                Gst.gstinOk(own) && Gst.gstinOk(v.seller) && !v.seller.equals(own, true) -> others += v
                else -> mine += v
            }
        }
        val otherSellers = others.map { it.seller.uppercase() }.distinct()
        if (otherSellers.size == 1 && mine.isEmpty()) {
            val g = otherSellers[0]
            AlertDialog.Builder(this)
                .setTitle("Ye doosre client ka bill hai")
                .setMessage("Bill $g ka hai, lekin abhi $own ka return khula hai.\n\n$g ke return pe chalein? $own ka data sambhal ke rakha rahega.")
                .setPositiveButton("Haan, $g pe chalo") { _, _ ->
                    r1 = Gst.switchTo(this, r1, g)
                    gstinEt.setText(r1.gstin)
                    proceed(others, skipped)
                }
                .setNegativeButton("Nahi, chhodo") { _, _ -> proceed(emptyList(), skipped + "${others.size} bill $g ke the — chhod diye") }
                .setCancelable(false)
                .show()
            return
        }
        others.groupBy { it.seller.uppercase() }.forEach { (g, l) ->
            skipped += "${l.size} bill doosre client ($g) ke the — nahi jode. \"👥 Client\" se $g chun kar dobara daaliye"
        }
        proceed(mine, skipped)
    }

    /**
     * Jo bill poora aur sahi padha gaya (GSTIN, number, date, HSN, tax sab mel khaate) wo seedha jud jaata hai.
     * Sirf jisme kuch kami ho, uski check screen khulti hai.
     */
    private fun proceed(invs: List<Gst.Inv>, skipped: List<String>) {
        r1 = Gst.load(this)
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
            toast("✅ $auto bill seedhe jud gaye" +
                (if (replaced > 0) " ($replaced pehle se the, naye se badle)" else "") +
                (if (needs.isNotEmpty()) "\n${needs.size} bill me kuch kami hai, check kar lijiye" else ""))
        }
        pending.addAll(needs)
        val msgs = mutableListOf<String>()
        if (fixed > 0) msgs += "🔧 $fixed bill ki calculation galat thi (tax rate ke hisaab se nahi, ya taxable + tax bill ki kul rakam se mel nahi). " +
            "Bill value ko sahi maan kar theek kiya hai. Freight / packing / round off wale bill isme nahi gine. Agle screen pe laal sandesh mein pehle aur baad ka hisaab hai."
        if (skipped.isNotEmpty()) msgs += "⏭️ Ye nahi jode:\n" + skipped.take(15).joinToString("\n") { "• $it" } +
            if (skipped.size > 15) "\n…aur ${skipped.size - 15}" else ""
        if (msgs.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Dhyan dein")
                .setMessage(msgs.joinToString("\n\n"))
                .setPositiveButton("OK") { _, _ -> next() }
                .setCancelable(false)
                .show()
        } else next()
    }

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
        )
    }

    private fun onEdited(code: Int, data: Intent?) {
        r1 = Gst.load(this)
        val index = data?.getIntExtra(InvoiceActivity.EXTRA_INDEX, -1) ?: -1
        if (code == Activity.RESULT_OK && data != null) {
            val v = Gst.Inv.from(JSONObject(data.getStringExtra(InvoiceActivity.EXTRA_INV) ?: "{}"))
            if (index >= 0 && index < r1.invs.size) {
                r1.invs[index] = v
            } else if (addInv(v)) {
                toast("Bill ${v.inum} pehle se tha — naye se badal diya")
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
            AlertDialog.Builder(this).setTitle("Pehle ye theek kijiye")
                .setMessage(errs.take(20).joinToString("\n") { "• $it" } + if (errs.size > 20) "\n…aur ${errs.size - 20}" else "")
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
        val msg = "Mahina: ${Gst.fpName(r1.fp)}\n${r1.invs.size} bill  •  B2B $b  •  B2C ${r1.invs.size - b}\n" +
            "Taxable ${Gst.money(r1.invs.sumOf { it.txval() })}\nTax ${Gst.money(r1.invs.sumOf { it.tax() })}\n\n" +
            "HSN summary aur Docs Issued bhi bhar diye hain." +
            (if (other > 0) "\n\n⚠️ $other bill doosre mahine ki date ke hain, unhe bhi isi return mein daala hai." else "") +
            (if (warn.isNotEmpty()) "\n\nEk baar dekh lijiye:\n" + warn.take(8).joinToString("\n") { "• $it" } else "") +
            "\n\nUpload se pehle GST portal ke offline tool ya apne GSTR-1 JSON Maker mein khol kar milaa lijiye."
        AlertDialog.Builder(this).setTitle("🧾 R1 JSON taiyar")
            .setMessage(msg)
            .setPositiveButton("Phone mein save") { _, _ -> saveJsonLauncher.launch(f.name) }
            .setNeutralButton("JSON dekho") { _, _ -> showJson(json) }
            .setNegativeButton("Share") { _, _ ->
                val i = Intent(Intent.ACTION_SEND).setType("application/json")
                    .putExtra(Intent.EXTRA_STREAM, Store.uriFor(this, f))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(i, "JSON bhejo"))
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
            .setPositiveButton("Band karo", null).show()
    }

    private fun chooseClient() {
        Gst.save(this, r1)
        val list = Gst.clients(this)
        val labels = list.map { (g, n, fp) -> (if (g == r1.gstin) "✅ " else "") + "$g\n     $n bill" + if (fp.isNotEmpty()) " • ${Gst.fpName(fp)}" else "" } +
            "➕ Naya client (khaali return)"
        AlertDialog.Builder(this).setTitle("Kis client ka return?")
            .setItems(labels.toTypedArray()) { _, w ->
                r1 = Gst.switchTo(this, r1, if (w < list.size) list[w].first else "")
                gstinEt.setText(r1.gstin)
                refresh()
                toast(if (r1.gstin.isBlank()) "Naya client — bill daaliye, GSTIN bill se aa jayega" else "Ab ${r1.gstin} ka return khula hai")
            }.show()
    }

    private fun clearAll() {
        AlertDialog.Builder(this).setTitle("Naya mahina shuru karein?")
            .setMessage("Is return ke saare ${r1.invs.size} bill list se hat jayenge. GSTIN yaad rahega. Pehle JSON bana kar save kar lijiye.")
            .setPositiveButton("Haan, saaf karo") { _, _ ->
                r1.invs.clear(); r1.fp = ""; r1.fpManual = false; Gst.save(this, r1); refresh()
            }
            .setNegativeButton("Rehne do", null).show()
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
                    toast(if (e is SecurityException) "PDF password se locked hai" else e.message ?: "Kuch gadbad ho gayi")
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
