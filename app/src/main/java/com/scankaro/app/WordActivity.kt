package com.scankaro.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.AbsoluteSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.w3c.dom.Element
import java.io.File

/** Opens, edits and saves Word (.docx) documents. */
class WordActivity : BaseActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        /** Display size (sp) for 1 pt of Word font size */
        private const val SP_PER_PT = 1.4f
        private const val DEFAULT_PT = 11f
    }

    private class Field(val p: Element, val edit: EditText, var align: String)

    private lateinit var file: File
    private lateinit var docx: DocxDoc
    private lateinit var page: LinearLayout
    private val fields = ArrayList<Field>()
    private var focused: Field? = null
    private var dirty = false
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH) ?: intent.data?.let { importIncoming(it, "docx") }?.absolutePath ?: run { finish(); return }
        intent.putExtra(EXTRA_PATH, path)
        file = File(path)
        title = file.nameWithoutExtension

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        root.addView(toolbar())
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(20), dp(24), dp(20), dp(40))
            elevation = dp(2).toFloat()
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#3A3B3F"))
            isFillViewport = true
            addView(FrameLayout(this@WordActivity).apply {
                setPadding(dp(10), dp(12), dp(10), dp(12))
                addView(page)
            })
        }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        setContentView(root)
        load()
    }

    private fun load() {
        work("Opening document…", { DocxDoc(file) }) { d ->
            docx = d
            render()
        }
    }

    private fun render() {
        loading = true
        page.removeAllViews()
        fields.clear()
        for (b in docx.blocks()) when (b) {
            is DocxDoc.Block.Para -> page.addView(paragraphView(b.p))
            is DocxDoc.Block.Table -> page.addView(tableView(b.tbl))
            is DocxDoc.Block.Other -> page.addView(readOnly(b.text))
        }
        loading = false
    }

    // ---------------- Views ----------------

    private fun paragraphView(p: Element): View {
        if (!docx.editable(p)) return readOnly(docx.readOnlyText(p).ifEmpty { "[Picture or object]" })
        val align = docx.align(p)
        val e = EditText(this).apply {
            background = null
            setTextColor(Color.BLACK)
            textSize = DEFAULT_PT * SP_PER_PT
            setPadding(0, dp(2), 0, dp(2))
            gravity = gravityOf(align)
            setText(toSpannable(docx.segments(p)))
        }
        val f = Field(p, e, align)
        e.setOnFocusChangeListener { _, has -> if (has) focused = f }
        e.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { if (!loading) dirty = true }
        })
        fields += f
        return e
    }

    private fun tableView(tbl: Element): View {
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = border()
        }
        for (row in docx.cells(tbl)) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (cell in row) {
                val c = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = border()
                    setPadding(dp(6), dp(4), dp(6), dp(4))
                }
                cell.forEach { c.addView(paragraphView(it)) }
                r.addView(c, LinearLayout.LayoutParams(dp(140), MATCH))
            }
            grid.addView(r)
        }
        return HorizontalScrollView(this).apply {
            addView(grid)
            setPadding(0, dp(6), 0, dp(6))
        }
    }

    private fun readOnly(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor("#666666"))
        textSize = DEFAULT_PT * SP_PER_PT
        setTypeface(null, Typeface.ITALIC)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun border() = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        setStroke(1, Color.parseColor("#999999"))
    }

    private fun gravityOf(a: String) = when (a) {
        "center" -> Gravity.CENTER_HORIZONTAL
        "right", "end" -> Gravity.END
        else -> Gravity.START
    } or Gravity.TOP

    private fun toolbar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(SURFACE)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        fun t(label: String, style: Int = Typeface.NORMAL, underline: Boolean = false, onClick: () -> Unit) {
            bar.addView(TextView(this).apply {
                text = label
                textSize = 18f
                setTextColor(TEXT)
                setTypeface(Typeface.SERIF, style)
                if (underline) paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                gravity = Gravity.CENTER
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
        }
        t("B", Typeface.BOLD) { format { it.copy(b = !it.b) } }
        t("I", Typeface.ITALIC) { format { it.copy(i = !it.i) } }
        t("U", underline = true) { format { it.copy(u = !it.u) } }
        t("A−") { format { it.copy(sz = ((it.sz ?: DEFAULT_PT) - 1f).coerceAtLeast(6f)) } }
        t("A+") { format { it.copy(sz = ((it.sz ?: DEFAULT_PT) + 1f).coerceAtMost(72f)) } }
        t("⇤") { setAlign("left") }
        t("≡") { setAlign("center") }
        t("⇥") { setAlign("right") }
        return HorizontalScrollView(this).apply { addView(bar, FrameLayout.LayoutParams(resources.displayMetrics.widthPixels, WRAP)) }
    }

    // ---------------- Formatting ----------------

    private data class Fmt(val b: Boolean = false, val i: Boolean = false, val u: Boolean = false, val sz: Float? = null)

    private fun toSpannable(segs: List<Seg>): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        for (s in segs) {
            val st = sb.length
            sb.append(s.text)
            val en = sb.length
            val flag = Spanned.SPAN_EXCLUSIVE_INCLUSIVE
            if (s.b && s.i) sb.setSpan(StyleSpan(Typeface.BOLD_ITALIC), st, en, flag)
            else if (s.b) sb.setSpan(StyleSpan(Typeface.BOLD), st, en, flag)
            else if (s.i) sb.setSpan(StyleSpan(Typeface.ITALIC), st, en, flag)
            if (s.u) sb.setSpan(UnderlineSpan(), st, en, flag)
            s.sz?.let { sb.setSpan(AbsoluteSizeSpan(Math.round(it * SP_PER_PT), true), st, en, flag) }
        }
        return sb
    }

    private fun fmtAt(t: Spanned, i: Int): Fmt {
        var b = false; var it = false; var u = false; var sz: Float? = null
        for (s in t.getSpans(i, i + 1, Any::class.java)) {
            if (t.getSpanStart(s) > i || t.getSpanEnd(s) <= i) continue
            when (s) {
                is StyleSpan -> when (s.style) {
                    Typeface.BOLD -> b = true
                    Typeface.ITALIC -> it = true
                    Typeface.BOLD_ITALIC -> { b = true; it = true }
                }
                is UnderlineSpan -> u = true
                is AbsoluteSizeSpan -> sz = Math.round(s.size / SP_PER_PT * 2) / 2f
            }
        }
        return Fmt(b, it, u, sz)
    }

    private fun segmentsOf(t: Spanned): List<Seg> {
        val out = ArrayList<Seg>()
        var start = 0
        var cur: Fmt? = null
        for (i in 0..t.length) {
            val f = if (i < t.length) fmtAt(t, i) else null
            if (i == t.length || f != cur) {
                if (cur != null && i > start) out += Seg(t.subSequence(start, i).toString(), cur.b, cur.i, cur.u, cur.sz)
                start = i
                cur = f
            }
        }
        return out
    }

    /** Applies a formatting change to the selection, or to the whole paragraph when nothing is selected */
    private fun format(change: (Seg) -> Seg) {
        val f = focused ?: run { toast("Tap inside the text first"); return }
        val e = f.edit
        val text = e.text ?: return
        var a = e.selectionStart.coerceAtLeast(0)
        var b = e.selectionEnd.coerceAtLeast(0)
        if (a > b) { val x = a; a = b; b = x }
        if (a == b) { a = 0; b = text.length }
        if (text.isEmpty()) return
        val chars = (0 until text.length).map { i ->
            val fm = fmtAt(text, i)
            Seg(text[i].toString(), fm.b, fm.i, fm.u, fm.sz)
        }.toMutableList()
        // toggles use the state of the first selected character, so the whole selection ends the same way
        val first = change(chars[a])
        for (i in a until b) {
            val c = chars[i]
            chars[i] = c.copy(b = first.b, i = first.i, u = first.u, sz = if (first.sz != chars[a].sz) first.sz else c.sz)
        }
        val merged = ArrayList<Seg>()
        for (c in chars) {
            val last = merged.lastOrNull()
            if (last != null && last.b == c.b && last.i == c.i && last.u == c.u && last.sz == c.sz) merged[merged.size - 1] = last.copy(text = last.text + c.text)
            else merged += c
        }
        loading = true
        e.setText(toSpannable(merged))
        loading = false
        e.setSelection(a, b)
        dirty = true
    }

    private fun setAlign(a: String) {
        val f = focused ?: run { toast("Tap inside the text first"); return }
        f.align = a
        f.edit.gravity = gravityOf(a)
        dirty = true
    }

    // ---------------- Save / export ----------------

    private fun commit() {
        for (f in fields) docx.write(f.p, segmentsOf(f.edit.text ?: SpannableStringBuilder()), f.align)
    }

    private fun save(then: () -> Unit = {}) {
        if (!::docx.isInitialized) return
        work("Saving…", {
            runOnUiThreadBlocking { commit() }
            docx.save()
        }) {
            dirty = false
            onDocsChanged()
            toast("Document saved")
            // reload so that new paragraphs created from line breaks become separate fields
            docx = DocxDoc(file)
            render()
            then()
        }
    }

    private fun <T> runOnUiThreadBlocking(block: () -> T): T {
        var r: Result<T>? = null
        val lock = Object()
        runOnUiThread {
            synchronized(lock) { r = runCatching(block); lock.notifyAll() }
        }
        synchronized(lock) { while (r == null) lock.wait() }
        return r!!.getOrThrow()
    }

    /** Renders the page as shown on screen into an A4 PDF */
    private fun exportPdf() {
        currentFocus?.clearFocus()
        val out = Store.newDoc(this, file.nameWithoutExtension)
        try {
            val pdf = PdfDocument()
            val pageW = 595
            val pageH = 842
            val scale = pageW.toFloat() / page.width
            val sliceH = (pageH / scale).toInt()
            var y = 0
            var n = 1
            while (y < page.height) {
                val pg = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, n++).create())
                val c: Canvas = pg.canvas
                c.drawColor(Color.WHITE)
                c.scale(scale, scale)
                c.translate(0f, -y.toFloat())
                c.clipRect(0, y, page.width, y + sliceH)
                page.draw(c)
                pdf.finishPage(pg)
                y += sliceH
            }
            out.outputStream().use { pdf.writeTo(it) }
            pdf.close()
            onDocsChanged()
            toast("PDF saved: ${out.nameWithoutExtension}")
            openDocument(out)
        } catch (e: Exception) {
            out.delete()
            toast("Unable to create PDF: ${e.message}")
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Save").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 2, 1, "Share")
        menu.add(0, 3, 2, "Save as PDF")
        menu.add(0, 4, 3, "Save to device")
        menu.add(0, 5, 4, "Open with…")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> save()
            2 -> if (dirty) save { share(file) } else share(file)
            3 -> exportPdf()
            4 -> if (dirty) save { saveToDevice(file) } else saveToDevice(file)
            5 -> if (dirty) save { openExternal(file) } else openExternal(file)
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!dirty) {
            @Suppress("DEPRECATION")
            super.onBackPressed(); return
        }
        AlertDialog.Builder(this).setTitle("Save changes?")
            .setPositiveButton("Save") { _, _ -> save { finish() } }
            .setNegativeButton("Discard") { _, _ -> finish() }
            .setNeutralButton("Cancel", null)
            .show()
    }
}
