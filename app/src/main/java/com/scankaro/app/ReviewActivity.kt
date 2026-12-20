package com.scankaro.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Review screen shown after scanning or importing images, before the PDF is created:
 * page preview, enhancement filters, rotate, delete and text recognition.
 */
class ReviewActivity : BaseActivity() {

    companion object {
        const val EXTRA_IMAGES = "images"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TARGET = "target"
        /** Result: processed JPEG paths, in order */
        const val RESULT_IMAGES = "result_images"
        const val RESULT_TITLE = "result_title"
    }

    private class Page(val src: File, var rotation: Int = 0, var filter: Filters.Type = Filters.Type.MAGIC)

    private val pages = mutableListOf<Page>()
    private var current = 0
    private var docTitle = ""
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var token = 0
    private val previewCache = HashMap<String, Bitmap>()

    private lateinit var titleView: TextView
    private lateinit var image: ImageView
    private lateinit var spinner: ProgressBar
    private lateinit var counter: TextView
    private lateinit var strip: LinearLayout
    private val filterViews = mutableListOf<Pair<Filters.Type, View>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        val state = savedInstanceState?.getString("state")
        if (state != null) restore(state) else {
            docTitle = intent.getStringExtra(EXTRA_TITLE) ?: "Scan Karo ${Store.stamp()}"
            intent.getStringArrayListExtra(EXTRA_IMAGES)?.forEach { pages += Page(File(it)) }
        }
        if (pages.isEmpty()) { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }

        // Top bar with editable title
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(SURFACE)
            setPadding(dp(4), dp(10), dp(12), dp(10))
        }
        top.addView(btn(R.drawable.ic_arrow_back) { confirmDiscard() })
        titleView = TextView(this).apply {
            textSize = 20f
            setTextColor(TEXT)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            setOnClickListener {
                askText("Document name", "Name", initial = docTitle) { t -> docTitle = t; titleView.text = t }
            }
        }
        titleView.text = docTitle
        top.addView(titleView, LinearLayout.LayoutParams(0, WRAP, 1f))
        root.addView(top)

        // Page preview with swipe
        val stage = FrameLayout(this)
        image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        stage.addView(image, FrameLayout.LayoutParams(MATCH, MATCH))
        spinner = ProgressBar(this)
        stage.addView(spinner, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        counter = TextView(this).apply {
            setTextColor(TEXT)
            textSize = 14f
            background = rounded(Color.parseColor("#99000000"), 14)
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        stage.addView(counter, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(10)
        })
        val swipe = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (abs(vx) < abs(vy)) return false
                go(if (vx < 0) current + 1 else current - 1)
                return true
            }
        })
        stage.setOnTouchListener { _, ev -> swipe.onTouchEvent(ev) }
        root.addView(stage, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // Filter strip
        strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(8), dp(6), dp(8))
        }
        Filters.Type.values().forEach { t ->
            val cell = FrameLayout(this).apply {
                setOnClickListener { setFilter(t) }
            }
            cell.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(MATCH, MATCH))
            cell.addView(TextView(this).apply {
                text = t.label
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setShadowLayer(4f, 0f, 1f, Color.BLACK)
                setPadding(0, 0, 0, dp(6))
            }, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
            filterViews += t to cell
            strip.addView(cell, LinearLayout.LayoutParams(dp(104), dp(76)).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(SURFACE)
            addView(strip)
        })

        // Bottom toolbar
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(NAV)
            setPadding(dp(4), dp(8), dp(12), dp(8))
        }
        bar.addView(tool(R.drawable.ic_rotate_right, "Rotate") {
            pages[current].rotation = (pages[current].rotation + 90) % 360; render()
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(tool(R.drawable.ic_layers, "Apply to all") {
            val f = pages[current].filter
            pages.forEach { it.filter = f }
            toast("${f.label} applied to all ${pages.size} pages")
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(tool(R.drawable.ic_text_snippet, "To Text") { pageToText() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(tool(R.drawable.ic_delete, "Delete") { deletePage() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(FrameLayout(this).apply {
            background = rounded(ACCENT, 10)
            addView(icon(R.drawable.ic_check_circle, Color.WHITE, 30), FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
            setOnClickListener { finishReview() }
            contentDescription = "Done"
        }, LinearLayout.LayoutParams(dp(84), dp(52)).apply { setMargins(dp(8), 0, 0, 0) })
        root.addView(bar)

        setContentView(root)
        go(current)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val arr = JSONArray()
        pages.forEach { arr.put(JSONObject().put("src", it.src.absolutePath).put("rot", it.rotation).put("f", it.filter.name)) }
        outState.putString("state", JSONObject().put("title", docTitle).put("cur", current).put("pages", arr).toString())
    }

    private fun restore(s: String) {
        val o = JSONObject(s)
        docTitle = o.optString("title")
        current = o.optInt("cur")
        val arr = o.getJSONArray("pages")
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            val f = File(p.getString("src"))
            if (f.exists()) pages += Page(f, p.optInt("rot"), runCatching { Filters.Type.valueOf(p.optString("f")) }.getOrDefault(Filters.Type.MAGIC))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = confirmDiscard()

    private fun confirmDiscard() {
        AlertDialog.Builder(this).setTitle("Discard scan?")
            .setMessage("The scanned pages will not be saved.")
            .setPositiveButton("Discard") { _, _ -> setResult(Activity.RESULT_CANCELED); finish() }
            .setNegativeButton("Keep editing", null).show()
    }

    // ---------------- Page display ----------------

    private fun go(i: Int) {
        if (pages.isEmpty()) return
        current = i.coerceIn(0, pages.size - 1)
        render()
        refreshStrip()
    }

    private fun previewBase(p: Page): Bitmap? {
        val key = p.src.absolutePath + "|" + p.rotation
        previewCache[key]?.let { return it }
        val maxDim = maxOf(resources.displayMetrics.widthPixels, 1200)
        val raw = Store.loadBitmap(this, Uri.fromFile(p.src), maxDim) ?: return null
        val rot = Filters.rotate(raw, p.rotation)
        if (rot !== raw) raw.recycle()
        synchronized(previewCache) {
            if (previewCache.size > 6) previewCache.clear()
            previewCache[key] = rot
        }
        return rot
    }

    private fun render() {
        val p = pages[current]
        val t = ++token
        counter.text = "${current + 1} / ${pages.size}"
        spinner.visibility = View.VISIBLE
        filterViews.forEach { (type, v) ->
            v.background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                if (type == p.filter) setStroke(dp(3), ACCENT)
                cornerRadius = dp(4).toFloat()
            }
            v.setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        exec.execute {
            val base = previewBase(p)
            val out = base?.let { runCatching { Filters.apply(it, p.filter) }.getOrNull() }
            runOnUiThread {
                if (t != token || isDestroyed) return@runOnUiThread
                spinner.visibility = View.GONE
                if (out != null) image.setImageBitmap(out) else toast("This image could not be opened")
            }
        }
    }

    private fun refreshStrip() {
        val p = pages[current]
        val t = token
        exec.execute {
            val base = previewBase(p) ?: return@execute
            val small = Bitmap.createScaledBitmap(base, 220, (220f * base.height / base.width).toInt().coerceAtLeast(1), true)
            Filters.Type.values().forEach { type ->
                val b = runCatching { Filters.apply(small, type) }.getOrNull() ?: return@forEach
                runOnUiThread {
                    if (t != token && pages.getOrNull(current) !== p) return@runOnUiThread
                    filterViews.firstOrNull { it.first == type }?.second?.let { v ->
                        ((v as FrameLayout).getChildAt(0) as ImageView).setImageBitmap(b)
                    }
                }
            }
        }
    }

    private fun setFilter(t: Filters.Type) {
        pages[current].filter = t
        render()
    }

    private fun deletePage() {
        if (pages.size == 1) { confirmDiscard(); return }
        AlertDialog.Builder(this).setTitle("Delete page ${current + 1}?")
            .setPositiveButton("Delete") { _, _ ->
                pages.removeAt(current)
                go(current)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun pageToText() {
        val p = pages[current]
        work("Preparing page…", { processPage(p, File(cacheDir, "review_text.jpg")) }) { f ->
            runOcr(OcrSource.Images(listOf(Uri.fromFile(f))), false)
        }
    }

    // ---------------- Finish ----------------

    private fun processPage(p: Page, out: File): File {
        val maxDim = when (Prefs.quality(this)) { 0 -> 2400; 2 -> 1300; else -> 1800 }
        val raw = Store.loadBitmap(this, Uri.fromFile(p.src), maxDim) ?: error("A page could not be opened")
        val rot = Filters.rotate(raw, p.rotation)
        if (rot !== raw) raw.recycle()
        val res = Filters.apply(rot, p.filter)
        if (res !== rot) rot.recycle()
        out.outputStream().use { res.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        res.recycle()
        return out
    }

    private fun finishReview() {
        val dir = File(cacheDir, "review_out_${System.currentTimeMillis()}").apply { mkdirs() }
        val list = pages.toList()
        work("Enhancing pages…", { prog ->
            list.mapIndexed { i, p ->
                prog("Enhancing page ${i + 1} of ${list.size}…")
                processPage(p, File(dir, "page_%03d.jpg".format(i + 1))).absolutePath
            }
        }) { paths ->
            setResult(
                Activity.RESULT_OK,
                Intent().putStringArrayListExtra(RESULT_IMAGES, ArrayList(paths))
                    .putExtra(RESULT_TITLE, docTitle)
                    .putExtra(EXTRA_TARGET, intent.getStringExtra(EXTRA_TARGET))
            )
            finish()
        }
    }

    // ---------------- Views ----------------

    private fun btn(res: Int, onClick: () -> Unit) = FrameLayout(this).apply {
        setPadding(dp(10), dp(10), dp(10), dp(10))
        addView(icon(res, TEXT, 26), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        setOnClickListener { onClick() }
    }

    private fun tool(res: Int, label: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(icon(res, TEXT, 26))
        addView(TextView(this@ReviewActivity).apply {
            text = label
            textSize = 12f
            setTextColor(SUB)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(0, dp(4), 0, 0)
        })
        setOnClickListener { onClick() }
    }

    override fun onDestroy() {
        super.onDestroy()
        exec.shutdownNow()
    }
}
