package com.scankaro.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import java.io.File

/** Opens, edits and saves Excel (.xlsx) workbooks. */
class ExcelActivity : BaseActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        val GREEN = Color.parseColor("#217346")
    }

    private lateinit var file: File
    private var book: XlsxBook? = null
    private var sheetIndex = 0
    private lateinit var grid: SheetView
    private lateinit var refLabel: TextView
    private lateinit var input: EditText
    private lateinit var tabs: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH) ?: intent.data?.let { importIncoming(it, "xlsx") }?.absolutePath ?: run { finish(); return }
        intent.putExtra(EXTRA_PATH, path)
        file = File(path)
        title = file.nameWithoutExtension

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }

        // Formula bar: cell reference, value/formula, confirm
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#F3F3F3"))
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        refLabel = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.BLACK)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        bar.addView(refLabel, LinearLayout.LayoutParams(dp(56), WRAP))
        input = EditText(this).apply {
            textSize = 16f
            setTextColor(Color.BLACK)
            setHintTextColor(Color.GRAY)
            hint = "Value or =formula"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, _, _ -> commit(); true }
        }
        bar.addView(input, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(TextView(this).apply {
            text = "✓"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(GREEN, 6)
            setOnClickListener { commit() }
        }, LinearLayout.LayoutParams(dp(48), dp(40)))
        root.addView(bar)

        grid = SheetView(this) { r, c -> select(r, c) }
        root.addView(grid, LinearLayout.LayoutParams(MATCH, 0, 1f))

        tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(HorizontalScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#E6E6E6"))
            addView(tabs)
        })
        setContentView(root)

        work("Opening workbook…", { XlsxBook(file) }) { b ->
            book = b
            showSheet(0)
        }
    }

    private fun showSheet(i: Int) {
        val b = book ?: return
        sheetIndex = i
        grid.bind(b, b.sheets[i])
        tabs.removeAllViews()
        b.sheets.forEachIndexed { k, sh ->
            tabs.addView(TextView(this).apply {
                text = sh.name
                textSize = 14f
                setPadding(dp(16), dp(10), dp(16), dp(10))
                setTextColor(if (k == i) GREEN else Color.DKGRAY)
                setTypeface(null, if (k == i) Typeface.BOLD else Typeface.NORMAL)
                setBackgroundColor(if (k == i) Color.WHITE else Color.TRANSPARENT)
                setOnClickListener { commitIfChanged(); showSheet(k) }
            })
        }
        select(1, 1)
    }

    private var selRow = 1
    private var selCol = 1
    private var loaded = ""

    private fun select(r: Int, c: Int) {
        commitIfChanged()
        val b = book ?: return
        selRow = r; selCol = c
        refLabel.text = XlsxBook.ref(r, c)
        loaded = b.raw(b.sheets[sheetIndex], r, c)
        input.setText(loaded)
        input.setSelection(input.text.length)
        grid.selected(r, c)
    }

    private fun commitIfChanged() {
        if (book != null && ::input.isInitialized && input.text.toString() != loaded) commit(move = false)
    }

    private fun commit(move: Boolean = true) {
        val b = book ?: return
        val sh = b.sheets[sheetIndex]
        val v = input.text.toString()
        if (v != loaded) {
            b.set(sh, selRow, selCol, v)
            loaded = v
            grid.invalidate()
        }
        if (move) select(selRow + 1, selCol)
    }

    private fun save(then: () -> Unit = {}) {
        commitIfChanged()
        val b = book ?: return
        work("Saving…", { b.save() }) {
            onDocsChanged()
            toast("Workbook saved")
            then()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Save").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 2, 1, "Share")
        menu.add(0, 3, 2, "Save to device")
        menu.add(0, 4, 3, "Open with…")
        menu.add(0, 5, 4, "Formula help")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val dirty = book?.dirty == true || input.text.toString() != loaded
        when (item.itemId) {
            1 -> save()
            2 -> if (dirty) save { share(file) } else share(file)
            3 -> if (dirty) save { saveToDevice(file) } else saveToDevice(file)
            4 -> if (dirty) save { openExternal(file) } else openExternal(file)
            5 -> info(
                "Formulas",
                "Start with = , for example:\n\n=A1+B1\n=SUM(B2:B20)\n=AVERAGE(C2:C10)\n=ROUND(D2*18%,2)\n\n" +
                    "Supported here: + − × ÷ ^, brackets, SUM, AVERAGE, MIN, MAX, COUNT, ROUND, ABS. " +
                    "Other formulas are kept and are recalculated when the file is opened in Excel."
            )
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        commitIfChanged()
        if (book?.dirty != true) {
            @Suppress("DEPRECATION")
            super.onBackPressed(); return
        }
        AlertDialog.Builder(this).setTitle("Save changes?")
            .setPositiveButton("Save") { _, _ -> save { finish() } }
            .setNegativeButton("Discard") { _, _ -> finish() }
            .setNeutralButton("Cancel", null)
            .show()
    }

    /** Spreadsheet grid that draws only the visible cells, with frozen row and column headers */
    private class SheetView(ctx: Context, val onSelect: (Int, Int) -> Unit) : View(ctx) {
        private var book: XlsxBook? = null
        private var sheet: XlsxBook.Sheet? = null
        private val d = ctx.resources.displayMetrics.density
        private var zoom = 1f
        private val baseCellW = 96 * d
        private val baseCellH = 34 * d
        private val headW get() = 44 * d * zoom
        private val headH get() = 28 * d * zoom
        private val cellW get() = baseCellW * zoom
        private val cellH get() = baseCellH * zoom
        private var ox = 0f
        private var oy = 0f
        private var selR = 1
        private var selC = 1
        private val scroller = OverScroller(ctx)

        private val line = Paint().apply { color = Color.parseColor("#D4D4D4"); strokeWidth = 1f }
        private val headBg = Paint().apply { color = Color.parseColor("#F3F3F3") }
        private val headSel = Paint().apply { color = Color.parseColor("#D3E6DB") }
        private val headText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textAlign = Paint.Align.CENTER }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val selPaint = Paint().apply { color = GREEN; style = Paint.Style.STROKE; strokeWidth = 3 * d }

        fun bind(b: XlsxBook, s: XlsxBook.Sheet) {
            book = b; sheet = s; ox = 0f; oy = 0f; selR = 1; selC = 1
            invalidate()
        }

        fun selected(r: Int, c: Int) {
            selR = r; selC = c
            // keep the selected cell in view
            val x = (c - 1) * cellW
            val y = (r - 1) * cellH
            val vw = width - headW
            val vh = height - headH
            if (x < ox) ox = x
            if (x + cellW > ox + vw) ox = x + cellW - vw
            if (y < oy) oy = y
            if (y + cellH > oy + vh) oy = y + cellH - vh
            clamp()
            invalidate()
        }

        private fun rows() = maxOf((sheet?.maxRow ?: 0) + 50, 100)
        private fun cols() = maxOf((sheet?.maxCol ?: 0) + 8, 26)

        private fun clamp() {
            ox = ox.coerceIn(0f, maxOf(0f, cols() * cellW - (width - headW)))
            oy = oy.coerceIn(0f, maxOf(0f, rows() * cellH - (height - headH)))
        }

        private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean { scroller.forceFinished(true); return true }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                ox += dx; oy += dy; clamp(); invalidate(); return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                scroller.fling(ox.toInt(), oy.toInt(), -vx.toInt(), -vy.toInt(), 0,
                    maxOf(0, (cols() * cellW - (width - headW)).toInt()), 0, maxOf(0, (rows() * cellH - (height - headH)).toInt()))
                postInvalidateOnAnimation(); return true
            }
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (e.x < headW || e.y < headH) return false
                val c = ((e.x - headW + ox) / cellW).toInt() + 1
                val r = ((e.y - headH + oy) / cellH).toInt() + 1
                onSelect(r, c)
                return true
            }
        })

        private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(det: ScaleGestureDetector): Boolean {
                zoom = (zoom * det.scaleFactor).coerceIn(0.5f, 2.5f)
                clamp(); invalidate(); return true
            }
        })

        override fun onTouchEvent(event: MotionEvent): Boolean {
            pinch.onTouchEvent(event)
            if (!pinch.isInProgress) gestures.onTouchEvent(event)
            return true
        }

        override fun computeScroll() {
            if (scroller.computeScrollOffset()) {
                ox = scroller.currX.toFloat(); oy = scroller.currY.toFloat(); clamp(); postInvalidateOnAnimation()
            }
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.WHITE)
            val b = book ?: return
            val s = sheet ?: return
            text.textSize = 14 * d * zoom
            headText.textSize = 12 * d * zoom
            val c0 = (ox / cellW).toInt() + 1
            val r0 = (oy / cellH).toInt() + 1
            val c1 = c0 + ((width - headW) / cellW).toInt() + 1
            val r1 = r0 + ((height - headH) / cellH).toInt() + 1

            // cells
            for (r in r0..r1) {
                val y = headH + (r - 1) * cellH - oy
                for (c in c0..c1) {
                    val x = headW + (c - 1) * cellW - ox
                    val v = b.display(s, r, c)
                    if (v.isEmpty()) continue
                    canvas.save()
                    canvas.clipRect(x, y, x + cellW, y + cellH)
                    val ty = y + cellH / 2 - (text.descent() + text.ascent()) / 2
                    if (b.isNumber(s, r, c)) {
                        text.textAlign = Paint.Align.RIGHT
                        canvas.drawText(v, x + cellW - 6 * d, ty, text)
                    } else {
                        text.textAlign = Paint.Align.LEFT
                        canvas.drawText(v, x + 6 * d, ty, text)
                    }
                    canvas.restore()
                }
            }
            // grid lines
            for (c in c0..c1 + 1) {
                val x = headW + (c - 1) * cellW - ox
                canvas.drawLine(x, headH, x, height.toFloat(), line)
            }
            for (r in r0..r1 + 1) {
                val y = headH + (r - 1) * cellH - oy
                canvas.drawLine(headW, y, width.toFloat(), y, line)
            }
            // selection
            val sx = headW + (selC - 1) * cellW - ox
            val sy = headH + (selR - 1) * cellH - oy
            canvas.save()
            canvas.clipRect(headW, headH, width.toFloat(), height.toFloat())
            canvas.drawRect(sx, sy, sx + cellW, sy + cellH, selPaint)
            canvas.restore()
            // column headers
            canvas.drawRect(0f, 0f, width.toFloat(), headH, headBg)
            for (c in c0..c1) {
                val x = headW + (c - 1) * cellW - ox
                if (c == selC) canvas.drawRect(x, 0f, x + cellW, headH, headSel)
                canvas.drawLine(x, 0f, x, headH, line)
                canvas.drawText(XlsxBook.colName(c), x + cellW / 2, headH / 2 - (headText.descent() + headText.ascent()) / 2, headText)
            }
            // row headers
            canvas.drawRect(0f, headH, headW, height.toFloat(), headBg)
            for (r in r0..r1) {
                val y = headH + (r - 1) * cellH - oy
                if (y + cellH < headH) continue
                if (r == selR) canvas.drawRect(0f, y, headW, y + cellH, headSel)
                canvas.drawLine(0f, y, headW, y, line)
                canvas.drawText(r.toString(), headW / 2, y + cellH / 2 - (headText.descent() + headText.ascent()) / 2, headText)
            }
            canvas.drawRect(0f, 0f, headW, headH, headBg)
            canvas.drawLine(headW, 0f, headW, height.toFloat(), line)
            canvas.drawLine(0f, headH, width.toFloat(), headH, line)
        }
    }
}
