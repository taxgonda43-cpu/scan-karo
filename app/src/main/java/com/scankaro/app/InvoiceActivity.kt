package com.scankaro.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import org.json.JSONObject

/** Ek bill ko check karke theek karne ki screen */
class InvoiceActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INV = "inv"
        const val EXTRA_INDEX = "index"
        const val EXTRA_OWN = "own"
        const val EXTRA_LEFT = "left"
        const val EXTRA_LASTDATE = "lastdate"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private inner class LineViews(val root: View) {
        lateinit var hsn: EditText
        lateinit var desc: EditText
        lateinit var qty: EditText
        lateinit var uqc: Spinner
        lateinit var rt: Spinner
        lateinit var tx: EditText
        lateinit var ig: EditText
        lateinit var cg: EditText
        lateinit var sg: EditText
        lateinit var cs: EditText
    }

    private var index = -1
    private val hsnMem by lazy { Hsn.memory(this, own) }
    private var own = ""
    private var calcNote = ""
    private var otherLabel = ""
    private lateinit var otherEt: EditText
    private lateinit var rcmCb: android.widget.CheckBox
    private lateinit var calcView: TextView
    private lateinit var seller: EditText
    private lateinit var buyer: EditText
    private lateinit var party: EditText
    private lateinit var inum: EditText
    private lateinit var idt: EditText
    private lateinit var pos: EditText
    private lateinit var posName: TextView
    private lateinit var value: EditText
    private lateinit var kind: TextView
    private lateinit var linesBox: LinearLayout
    private val lineViews = mutableListOf<LineViews>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val inv = Gst.Inv.from(JSONObject(intent.getStringExtra(EXTRA_INV) ?: "{}"))
        index = intent.getIntExtra(EXTRA_INDEX, -1)
        own = intent.getStringExtra(EXTRA_OWN) ?: ""
        val left = intent.getIntExtra(EXTRA_LEFT, 0)
        title = if (index >= 0) "Edit invoice" else "Review invoice" + if (left > 0) " ($left more)" else ""

        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(20))
        }
        calcNote = inv.calc
        calcView = TextView(this).apply {
            setTextColor(Color.parseColor("#FF6B5E"))
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(8))
        }
        form.addView(calcView)
        showCalc()
        billImage(inv.src)?.let {
            form.addView(it)
            billSrc = inv.src
            val ai = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            ai.addView(button("Read with Claude") { askAi(CLAUDE) }, LinearLayout.LayoutParams(0, WRAP, 1f))
            ai.addView(button("Read with Gemini") { if (Gemini.hasKey(this)) geminiDirect() else askAi(GEMINI) }, LinearLayout.LayoutParams(0, WRAP, 1f))
            form.addView(ai)
            form.addView(button("Paste reply from Claude / Gemini") { pasteAi(true) })
        }
        if (inv.notes.isNotBlank()) {
            form.addView(TextView(this).apply {
                text = "Please check: " + inv.notes + "."
                setTextColor(Color.parseColor("#F0C050"))
                setPadding(0, 0, 0, dp(8))
            })
        } else if (index < 0) {
            form.addView(TextView(this).apply {
                text = "Details read from the invoice. Please verify before saving."
                setPadding(0, 0, 0, dp(8))
            })
        }

        kind = TextView(this).apply { setTypeface(null, Typeface.BOLD); setPadding(0, dp(4), 0, dp(4)) }
        form.addView(kind)
        seller = field(form, "Supplier GSTIN (yours)", inv.seller, caps = true)
        buyer = field(form, "Recipient GSTIN (leave blank for unregistered / B2C)", inv.buyer, caps = true)
        party = field(form, "Recipient name (for your reference only)", inv.party)
        inum = field(form, "Invoice number", inv.inum)
        idt = field(form, "Invoice date (dd-mm-yyyy · 1 11 26 also works)", inv.idt)
        val last = intent.getStringExtra(EXTRA_LASTDATE) ?: ""
        if (inv.idt.isBlank() && last.isNotBlank()) {
            form.addView(button("Use previous invoice date: $last") { idt.setText(last) })
        }
        pos = field(form, "Place of supply — state code (e.g. 09 for Uttar Pradesh)", inv.pos, number = true)
        posName = TextView(this).apply { setPadding(dp(4), 0, 0, dp(6)); textSize = 13f }
        form.addView(posName)
        value = field(form, "Invoice value (including tax)", fmt(inv.value), decimal = true)
        rcmCb = android.widget.CheckBox(this).apply { text = "Supply attracts reverse charge"; isChecked = inv.rcm }
        form.addView(rcmCb)
        otherLabel = inv.otherLabel
        otherEt = field(
            form, "Other charges outside taxable value (freight, packing, round-off)" +
                (if (inv.otherLabel.isNotBlank()) " (${inv.otherLabel})" else "") + " · enter discounts as negative", fmt(inv.other), decimal = true
        )
        otherEt.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED

        buyer.doAfterTextChanged { refreshKind() }
        pos.doAfterTextChanged { refreshKind() }

        form.addView(TextView(this).apply {
            text = "Line items"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(16), 0, dp(4))
        })
        linesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        form.addView(linesBox)
        (if (inv.lines.isEmpty()) listOf(Gst.Line()) else inv.lines).forEach(::addLine)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("+ Add item") { addLine(Gst.Line(rt = selectedRate(lineViews.lastOrNull()))) }, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(button("Calculate tax") { autoTax() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        form.addView(row)
        form.addView(button("Recalculate from invoice value") { fixFromValue() })
        form.addView(button("Find HSN with Gemini") { findHsn() })

        val scroll = ScrollView(this).apply { addView(form) }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        bottom.addView(button(if (index >= 0) "Cancel" else "Skip invoice") { setResult(Activity.RESULT_CANCELED); finish() },
            LinearLayout.LayoutParams(0, WRAP, 1f))
        bottom.addView(button("Save") { save() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(bottom)
        setContentView(root)
        refreshKind()
    }

    private var billSrc = ""
    private var waitingForAi = false
    private var lastPasted = ""

    private val CLAUDE = "com.anthropic.claude"
    private val GEMINI = "com.google.android.apps.bard"

    private val aiPrompt = """
Read this Indian GST invoice image (it may be handwritten). Reply with ONLY this JSON, no other text:
{"scankaro":1,"supplier_gstin":"","recipient_gstin":"","recipient_name":"","invoice_no":"","invoice_date":"dd-mm-yyyy","place_of_supply_state_code":"","items":[{"description":"","hsn":"","qty":0,"gst_rate_percent":0,"taxable_value":0,"cgst":0,"sgst":0,"igst":0}],"other_charges":0,"invoice_total":0,"tax_shown_on_bill":true}
Rules: copy only what is written on the bill; leave a field empty ("" or 0) if it is not written or cannot be read; do not guess GSTIN digits; amounts as plain numbers; set tax_shown_on_bill to false if the bill shows no CGST/SGST/IGST amounts.
""".trim()

    /**
     * Sends the bill photo to the Claude or Gemini app on this phone (the user's own signed-in app).
     * The user taps Send, copies the reply and comes back: the reply is filled in automatically.
     */
    private fun askAi(pkg: String) {
        val name = if (pkg == CLAUDE) "Claude" else "Gemini"
        AlertDialog.Builder(this)
            .setTitle("Read with $name")
            .setMessage(
                "1. $name will open with the bill photo attached.\n\n" +
                "2. Long-press the message box and tap Paste. This pastes the reading instructions (already copied). Then Send.\n\n" +
                "3. When the reply comes, tap Copy under it and come back here. The form fills by itself."
            )
            .setPositiveButton("Open $name") { _, _ -> openAi(pkg) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openAi(pkg: String) {
        val f = java.io.File(billSrc)
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Scan Karo prompt", aiPrompt))
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, Store.uriFor(this@InvoiceActivity, f))
            putExtra(Intent.EXTRA_TEXT, aiPrompt)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val name = if (pkg == CLAUDE) "Claude" else "Gemini"
        val opened = try {
            startActivity(Intent(send).setPackage(pkg)); true
        } catch (e: Exception) { false }
        if (!opened) {
            AlertDialog.Builder(this)
                .setMessage("The $name app is not installed on this phone. Install it from the Play Store and sign in once, then try again.")
                .setPositiveButton("Open Play Store") { _, _ ->
                    try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$pkg"))) } catch (e: Exception) { }
                }
                .setNegativeButton("Cancel", null).show()
            return
        }
        waitingForAi = true
        android.widget.Toast.makeText(this, "Long-press the message box → Paste → Send", android.widget.Toast.LENGTH_LONG).show()
    }

    /** With a Gemini key: read the photo directly, no app switching */
    private fun geminiDirect() {
        val dlg = AlertDialog.Builder(this).setMessage("Reading the bill with Gemini…").setCancelable(false).show()
        Thread {
            val r = runCatching { Gemini.read(this, java.io.File(billSrc)) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                dlg.dismiss()
                r.onSuccess { o ->
                    fillFromAi(o)
                    AlertDialog.Builder(this).setTitle("Filled by Gemini")
                        .setMessage("Please compare with the bill photo before saving. AI can misread handwriting.")
                        .setPositiveButton("OK", null).show()
                }.onFailure { e ->
                    AlertDialog.Builder(this).setMessage(e.message ?: "Gemini could not read this bill")
                        .setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    /** Asks Gemini for HSN and rate of items that have a name but no HSN */
    private fun findHsn() {
        if (!Gemini.hasKey(this)) {
            AlertDialog.Builder(this).setMessage("Set up the Gemini key first (GSTR-1 screen → green line).")
                .setPositiveButton("OK", null).show(); return
        }
        val todo = lineViews.filter { !Regex("^\\d{4,8}$").matches(it.hsn.text.toString().trim()) && it.desc.text.isNotBlank() }
        if (todo.isEmpty()) {
            AlertDialog.Builder(this).setMessage("Every item already has an HSN code, or has no name to look up.")
                .setPositiveButton("OK", null).show(); return
        }
        val dlg = AlertDialog.Builder(this).setMessage("Finding HSN codes with Gemini…").setCancelable(false).show()
        val names = todo.map { it.desc.text.toString().trim() }
        Thread {
            val r = runCatching { Gemini.hsnFor(this, names) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                dlg.dismiss()
                r.onSuccess { found ->
                    var n = 0
                    var rateChanged = false
                    for (lv in todo) {
                        val (h, rate) = found[lv.desc.text.toString().trim()] ?: continue
                        lv.hsn.setText(h)
                        val i = Gst.RATES.indexOfFirst { it == Gst.nearRate(rate) }
                        if (i >= 0 && i != lv.rt.selectedItemPosition) { lv.rt.setSelection(i); rateChanged = true }
                        n++
                    }
                    AlertDialog.Builder(this).setMessage(
                        if (n == 0) "Gemini could not tell the HSN for these items. Please enter it yourself."
                        else "HSN filled for $n item(s). Please check it." +
                            if (rateChanged) "\n\nThe GST rate changed. Tap \"Recalculate from invoice value\" so the taxable value and tax match the bill total." else ""
                    ).setPositiveButton("OK", null).show()
                }.onFailure { e ->
                    AlertDialog.Builder(this).setMessage(e.message ?: "Gemini could not answer").setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // clipboard can only be read while this screen has focus
        if (hasFocus && waitingForAi) pasteAi(false)
    }

    private fun pasteAi(manual: Boolean) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
        val a = t.indexOf('{'); val b = t.lastIndexOf('}')
        val json = (if (a >= 0 && b > a) try { JSONObject(t.substring(a, b + 1)) } catch (e: Exception) { null } else null)
            ?.takeIf { it.has("invoice_no") || it.has("items") }
            ?: if (t != aiPrompt) proseReply(t) else null
        if (json == null || t == aiPrompt) {
            if (manual) AlertDialog.Builder(this)
                .setMessage("No reply found. In Claude or Gemini, copy the whole reply (the part that starts with { ), then come back and tap Paste again.")
                .setPositiveButton("OK", null).show()
            return
        }
        if (!manual && t == lastPasted) return
        lastPasted = t
        waitingForAi = false
        fillFromAi(json)
        AlertDialog.Builder(this)
            .setTitle("Filled from the reply")
            .setMessage("Please compare with the bill photo before saving. AI can misread handwriting.")
            .setPositiveButton("OK", null).show()
    }

    /**
     * The reply was written in words instead of JSON (instructions not pasted):
     * picks out GSTIN, invoice number, date, items and total.
     */
    private fun proseReply(t0: String): JSONObject? {
        val t = t0.replace("*", "")
        val money = "₹?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)"
        fun amt(s: String) = s.replace(",", "").toDoubleOrNull() ?: 0.0
        val gs = Gst.findGstins(t)
        val sellerG = Regex("(?:seller|supplier|from)[^\\n]{0,20}?gstin[^A-Z0-9\\n]*([0-9A-Z]{15})", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)
            ?: gs.firstOrNull()
        val buyerG = gs.firstOrNull { it != sellerG && Regex("(?:buyer|recipient|party|customer)[^\\n]{0,25}?$it", RegexOption.IGNORE_CASE).containsMatchIn(t) } ?: ""
        val inum = Regex("invoice\\s*(?:no|number)\\.?[^:\\n]{0,12}:\\s*([A-Za-z0-9/\\-]{1,16})", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1) ?: ""
        val date = Regex(Gst.DATE_RX).findAll(t).map { Gst.normDate(it.groupValues[1]) }.firstOrNull { Gst.dateOk(it) } ?: ""
        val items = org.json.JSONArray()
        for (l in t.lines()) {
            val m = Regex("item\\s*\\d+\\s*[:.\\-]\\s*(.+)", RegexOption.IGNORE_CASE).find(l) ?: continue
            val body = m.groupValues[1]
            val price = Regex("₹\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)").findAll(body).lastOrNull()?.groupValues?.get(1) ?: continue
            val qty = Regex("\\b(\\d+)\\s*(?:pc|pcs|nos|no|piece|qty|unit)", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.toDouble() ?: 0.0
            val hsn = Regex("hsn[^0-9\\n]{0,6}(\\d{4,8})", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1) ?: ""
            items.put(JSONObject().put("description", body.substringBefore(",").substringBefore("(").trim())
                .put("qty", qty).put("taxable_value", amt(price)).put("hsn", hsn))
        }
        val total = Regex("(?:grand\\s*total|invoice\\s*total|total\\s*amount|total)[^0-9₹\\n]{0,12}$money", RegexOption.IGNORE_CASE)
            .findAll(t).lastOrNull()?.groupValues?.get(1)?.let(::amt) ?: 0.0
        val tax = Regex("\\b(cgst|sgst|igst)\\b[^\\n]{0,20}?₹\\s*[1-9]", RegexOption.IGNORE_CASE).containsMatchIn(t)
        if (inum.isEmpty() && items.length() == 0 && total == 0.0) return null
        return JSONObject().put("supplier_gstin", sellerG ?: "").put("recipient_gstin", buyerG)
            .put("invoice_no", inum).put("invoice_date", date).put("items", items)
            .put("invoice_total", total).put("tax_shown_on_bill", tax)
    }

    private fun fillFromAi(o: JSONObject) {
        fun str(k: String) = o.optString(k, "").trim().takeIf { it.isNotEmpty() && it != "null" }
        fun numOf(j: JSONObject, k: String) = j.optString(k, "").replace(",", "").replace("₹", "").trim().toDoubleOrNull() ?: 0.0
        str("supplier_gstin")?.uppercase()?.replace(" ", "")?.takeIf { Gst.gstinOk(it) }?.let { seller.setText(it) }
        str("recipient_gstin")?.uppercase()?.replace(" ", "")?.takeIf { Gst.gstinOk(it) }?.let { buyer.setText(it) }
        str("recipient_name")?.let { party.setText(it.take(40)) }
        str("invoice_no")?.let { inum.setText(it.take(16)) }
        str("invoice_date")?.let { Gst.normDate(it) }?.takeIf { Gst.dateOk(it) }?.let { idt.setText(it) }
        str("place_of_supply_state_code")?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }?.let { pos.setText(it.padStart(2, '0')) }
        val total = numOf(o, "invoice_total")
        val other = numOf(o, "other_charges")
        val taxShown = o.optBoolean("tax_shown_on_bill", true)
        val oldHsn = lineViews.firstOrNull()?.hsn?.text?.toString() ?: ""
        val oldRate = selectedRate(lineViews.firstOrNull())
        val arr = o.optJSONArray("items") ?: org.json.JSONArray()
        val lines = (0 until arr.length()).map { arr.getJSONObject(it) }.map { j ->
            val r = numOf(j, "gst_rate_percent")
            val g = Hsn.guess(j.optString("description", ""), hsnMem)
            Gst.Line(
                hsn = j.optString("hsn", "").filter { it.isDigit() }
                    .ifEmpty { g?.hsn ?: oldHsn },
                desc = j.optString("description", "").take(60),
                qty = numOf(j, "qty"), rt = if (r > 0) Gst.nearRate(r) else g?.rt ?: oldRate,
                txval = numOf(j, "taxable_value"),
                iamt = numOf(j, "igst"), camt = numOf(j, "cgst"), samt = numOf(j, "sgst")
            )
        }.filter { it.txval > 0 || it.desc.isNotBlank() }
        if (lines.isNotEmpty()) {
            linesBox.removeAllViews(); lineViews.clear()
            lines.forEach(::addLine)
        }
        if (total > 0) value.setText(fmt(total))
        otherEt.setText(fmt(other))
        if (!taxShown && total > 0) {
            // only a total on the bill: tax-inclusive at each item's rate, split by item amounts
            val base = total - other
            val w = lineViews.map { maxOf(d(it.tx), 0.0) }
            val wSum = w.sum()
            lineViews.forEachIndexed { i, lv ->
                val share = if (wSum > 0) base * w[i] / wSum else base / lineViews.size
                lv.tx.setText(fmt(Gst.r2(share / (1 + selectedRate(lv) / 100))))
            }
            autoTax()
            calcNote = "Tax not shown on the bill: worked out from the total (tax-inclusive). Check the rate."
            calcView.text = calcNote
            calcView.visibility = View.VISIBLE
        } else if (lineViews.all { d(it.ig) + d(it.cg) + d(it.sg) == 0.0 } && lineViews.any { d(it.tx) > 0 }) {
            autoTax()
        }
    }

    /** The bill itself, so handwritten details can be typed in without leaving this screen; tap to enlarge */
    private fun billImage(src: String): View? {
        val f = java.io.File(src)
        if (src.isBlank() || !f.exists()) return null
        val bmp = android.graphics.BitmapFactory.decodeFile(f.path) ?: return null
        val img = android.widget.ImageView(this).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setPadding(0, 0, 0, dp(10))
            // tap: open the bill full screen (zoom with the photo viewer)
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Store.uriFor(this@InvoiceActivity, f), "image/jpeg")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (e: Exception) { }
            }
        }
        return img
    }

    private fun showCalc() {
        calcView.visibility = if (calcNote.isBlank()) View.GONE else View.VISIBLE
        calcView.text = "This invoice has a calculation error\n$calcNote"
    }

    /** Bill ki kul rakam ko sahi maan kar taxable aur tax dobara nikalna */
    private fun fixFromValue() {
        val v = collect()
        if (d(value) <= 0) {
            AlertDialog.Builder(this).setMessage("Please enter the invoice value first.").setPositiveButton("OK", null).show()
            return
        }
        val before = v.other
        val note = Gst.fixCalc(v, own)
        if (note == null) {
            val msg = if (v.other != before) {
                otherEt.setText(fmt(v.other))
                otherLabel = v.otherLabel
                "Taxable value and tax are consistent.\n\nThe invoice value differs by ${Gst.money(v.other - before)}. This has been recorded as other charges (freight etc.) outside the taxable value. Enter a negative amount for a discount."
            } else "The calculation is correct — taxable value, tax and invoice value agree."
            AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show()
            return
        }
        linesBox.removeAllViews()
        lineViews.clear()
        v.lines.forEach(::addLine)
        value.setText(fmt(v.value))
        calcNote = note
        showCalc()
    }

    private fun refreshKind() {
        val b = buyer.text.toString().trim().uppercase()
        val p = pos.text.toString().trim()
        posName.text = Gst.STATES[p]?.let { "$it" + if (own.isNotEmpty()) (if (p == own.take(2)) " — intra-state (CGST + SGST)" else " — inter-state (IGST)") else "" }
            ?: "Invalid state code"
        kind.text = when {
            b.isEmpty() -> "B2C invoice (unregistered recipient)"
            Gst.gstinOk(b) -> "B2B invoice (registered recipient)"
            else -> "Recipient GSTIN appears to be invalid"
        }
    }

    private fun addLine(l: Gst.Line) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setStroke(dp(1), Color.parseColor("#555555"))
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        val lv = LineViews(card)
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(this).apply { text = "Item"; setTypeface(null, Typeface.BOLD) }, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(Button(this).apply {
            text = "Remove"
            isAllCaps = false
            setOnClickListener {
                if (lineViews.size > 1) { linesBox.removeView(card); lineViews.remove(lv) }
            }
        })
        card.addView(head)
        lv.desc = field(card, "Description", l.desc)
        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lv.hsn = field(r1, "HSN / SAC", l.hsn, number = true, weight = true)
        lv.qty = field(r1, "Qty", fmt(l.qty), decimal = true, weight = true)
        card.addView(r1)
        val r2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        lv.uqc = spinner(r2, "Unit", Gst.UQC, Gst.UQC.indexOf(Gst.normUqc(l.uqc)).coerceAtLeast(0))
        lv.rt = spinner(r2, "GST %", Gst.RATES.map { fmt(it) + "%" }, Gst.RATES.indexOfFirst { it == Gst.nearRate(l.rt) }.coerceAtLeast(0))
        card.addView(r2)
        lv.tx = field(card, "Taxable value", fmt(l.txval), decimal = true)
        val r3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lv.cg = field(r3, "CGST", fmt(l.camt), decimal = true, weight = true)
        lv.sg = field(r3, "SGST", fmt(l.samt), decimal = true, weight = true)
        card.addView(r3)
        val r4 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lv.ig = field(r4, "IGST", fmt(l.iamt), decimal = true, weight = true)
        lv.cs = field(r4, "Cess", fmt(l.csamt), decimal = true, weight = true)
        card.addView(r4)
        // naam likhte hi HSN aur rate khud (jab tak HSN khaali ho ya hum ne hi bhara ho)
        var autoHsn = l.hsn.isBlank()
        lv.hsn.doAfterTextChanged { if (lv.hsn.hasFocus()) autoHsn = false }
        lv.desc.doAfterTextChanged { e ->
            if (!autoHsn) return@doAfterTextChanged
            val g = Hsn.guess(e?.toString() ?: "", hsnMem) ?: return@doAfterTextChanged
            lv.hsn.setText(g.hsn)
            Gst.RATES.indexOfFirst { it == Gst.nearRate(g.rt) }.takeIf { it >= 0 }?.let { lv.rt.setSelection(it) }
        }
        lineViews += lv
        linesBox.addView(card, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(0, dp(6), 0, dp(6)) })
    }

    private fun selectedRate(lv: LineViews?): Double = lv?.let { Gst.RATES[it.rt.selectedItemPosition] } ?: 18.0

    private fun d(e: EditText) = e.text.toString().replace(",", "").trim().toDoubleOrNull() ?: 0.0

    private fun autoTax() {
        val p = pos.text.toString().trim()
        val home = own.ifEmpty { seller.text.toString().trim() }.take(2)
        val intra = p == home
        lineViews.forEach { lv ->
            val rt = selectedRate(lv)
            val tx = d(lv.tx)
            if (intra) {
                val h = Gst.r2(tx * rt / 200)
                lv.cg.setText(fmt(h)); lv.sg.setText(fmt(h)); lv.ig.setText("0")
            } else {
                lv.ig.setText(fmt(Gst.r2(tx * rt / 100))); lv.cg.setText("0"); lv.sg.setText("0")
            }
        }
        val total = lineViews.sumOf { d(it.tx) + d(it.ig) + d(it.cg) + d(it.sg) + d(it.cs) }
        if (d(value) == 0.0) value.setText(fmt(Gst.r2(total)))
    }

    private fun collect(): Gst.Inv = Gst.Inv(
        seller = seller.text.toString().trim().uppercase(),
        buyer = buyer.text.toString().trim().uppercase().replace(" ", ""),
        party = party.text.toString().trim(),
        inum = inum.text.toString().trim(),
        idt = Gst.normDate(idt.text.toString()),
        pos = pos.text.toString().trim().padStart(2, '0'),
        value = d(value),
        other = d(otherEt),
        rcm = rcmCb.isChecked,
        otherLabel = if (d(otherEt) != 0.0) otherLabel.ifBlank { "Other charges" } else "",
        lines = lineViews.map { lv ->
            Gst.Line(
                hsn = lv.hsn.text.toString().replace(Regex("\\D"), ""),
                desc = lv.desc.text.toString().trim(),
                uqc = Gst.UQC[lv.uqc.selectedItemPosition],
                qty = d(lv.qty), rt = selectedRate(lv), txval = d(lv.tx),
                iamt = d(lv.ig), camt = d(lv.cg), samt = d(lv.sg), csamt = d(lv.cs)
            )
        }.filter { it.txval != 0.0 || it.hsn.isNotEmpty() || it.desc.isNotEmpty() }.toMutableList()
    )

    private fun save() {
        val v = collect()
        if (v.value == 0.0) v.value = Gst.r2(v.txval() + v.tax())
        val probs = Gst.invProblems(v, own.ifEmpty { v.seller })
        if (probs.isEmpty()) {
            finishWith(v)
        } else {
            AlertDialog.Builder(this)
                .setTitle("Please review")
                .setMessage(probs.joinToString("\n") { "• $it" })
                .setPositiveButton("Edit", null)
                .setNegativeButton("Save anyway") { _, _ -> finishWith(v) }
                .show()
        }
    }

    private fun finishWith(v: Gst.Inv) {
        v.notes = ""
        v.calc = calcNote
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_INV, v.toJson().toString()).putExtra(EXTRA_INDEX, index))
        finish()
    }

    // ---------------- helpers ----------------

    private fun fmt(x: Double): String =
        if (x == 0.0) "" else if (x == Math.floor(x)) x.toLong().toString() else Gst.r2(x).toString()

    private fun field(
        parent: LinearLayout, label: String, v: String, caps: Boolean = false, number: Boolean = false,
        decimal: Boolean = false, weight: Boolean = false
    ): EditText {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(4), dp(2), 0)
        }
        box.addView(TextView(this).apply { text = label; textSize = 12f; alpha = 0.75f })
        val e = EditText(this).apply {
            setText(v)
            isSingleLine = true
            inputType = when {
                decimal -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                number -> InputType.TYPE_CLASS_NUMBER
                caps -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                else -> InputType.TYPE_CLASS_TEXT
            }
        }
        box.addView(e)
        parent.addView(box, if (weight) LinearLayout.LayoutParams(0, WRAP, 1f) else LinearLayout.LayoutParams(MATCH, WRAP))
        return e
    }

    private fun spinner(parent: LinearLayout, label: String, items: List<String>, sel: Int): Spinner {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(4), dp(2), 0)
        }
        box.addView(TextView(this).apply { text = label; textSize = 12f; alpha = 0.75f })
        val s = Spinner(this).apply {
            adapter = ArrayAdapter(this@InvoiceActivity, android.R.layout.simple_spinner_dropdown_item, items)
            setSelection(sel)
        }
        box.addView(s)
        parent.addView(box, LinearLayout.LayoutParams(0, WRAP, 1f))
        return s
    }

    private fun button(t: String, f: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setOnClickListener { f() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
