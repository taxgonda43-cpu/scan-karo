package com.scankaro.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import java.io.File
import java.util.concurrent.Executors

/** A scanned document shown as a grid of pages, with editing tools at the bottom. */
class DocumentActivity : BaseActivity() {

    companion object {
        const val EXTRA_PATH = "path"
    }

    private lateinit var file: File
    private lateinit var titleView: TextView
    private lateinit var infoView: TextView
    private lateinit var grid: GridView
    private lateinit var empty: TextView
    private val renderExec = Executors.newSingleThreadExecutor()
    @Volatile private var renderer: PdfRenderer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var viewCopy: File? = null
    private var ratios: List<Float> = emptyList()
    @Volatile private var generation = 0
    private val cache = object : LruCache<Int, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val path = savedInstanceState?.getString(EXTRA_PATH) ?: intent.getStringExtra(EXTRA_PATH)
        if (path == null) { finish(); return }
        file = File(path)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }

        // Top bar
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(SURFACE)
            setPadding(dp(4), dp(10), dp(4), dp(10))
        }
        top.addView(iconBtn(R.drawable.ic_arrow_back) { finish() })
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), 0, dp(4), 0) }
        titleView = TextView(this).apply {
            textSize = 20f
            setTextColor(TEXT)
            setTypeface(null, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { rename(file, ::onRenamed) }
        }
        infoView = TextView(this).apply { textSize = 13f; setTextColor(SUB) }
        titles.addView(titleView)
        titles.addView(infoView)
        top.addView(titles, LinearLayout.LayoutParams(0, WRAP, 1f))
        top.addView(iconBtn(R.drawable.ic_drive_file_rename_outline) { rename(file, ::onRenamed) })
        top.addView(iconBtn(R.drawable.ic_view_agenda) { openPage(0) })
        root.addView(top)

        // Pages
        val body = FrameLayout(this)
        grid = GridView(this).apply {
            numColumns = 2
            horizontalSpacing = dp(14)
            verticalSpacing = dp(18)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            setPadding(dp(14), dp(16), dp(14), dp(16))
            clipToPadding = false
            setSelector(android.R.color.transparent)
            adapter = PageAdapter()
            setOnItemClickListener { _, _, pos, _ -> if (pos >= ratios.size) addPages() else openPage(pos) }
            setOnItemLongClickListener { _, _, pos, _ -> if (pos < ratios.size) pageActions(pos); true }
        }
        body.addView(grid)
        empty = TextView(this).apply {
            setTextColor(SUB)
            gravity = Gravity.CENTER
            textSize = 15f
            visibility = View.GONE
        }
        body.addView(empty, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // Bottom toolbar
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(NAV)
            setPadding(0, dp(8), 0, dp(8))
        }
        bar.addView(barItem(R.drawable.ic_edit, "Edit PDF") { editMenu() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(barItem(R.drawable.ic_share, "Share") { shareMenu() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(FrameLayout(this).apply {
            addView(FrameLayout(this@DocumentActivity).apply {
                background = rounded(ACCENT, 12)
                addView(icon(R.drawable.ic_add, Color.WHITE, 34), FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
                setOnClickListener { addPages() }
            }, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(barItem(R.drawable.ic_text_fields, "Convert") { convertMenu() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(barItem(R.drawable.ic_more_vert, "More") { moreMenu() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        root.addView(bar)

        setContentView(root)
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::file.isInitialized) outState.putString(EXTRA_PATH, file.absolutePath)
    }

    override fun onDocsChanged() {
        if (!file.exists()) { finish(); return }
        load()
    }

    private fun onRenamed(f: File) {
        file = f
        load()
    }

    /** Renders from a private copy, so editing the document never disturbs the open renderer */
    private fun load() {
        titleView.text = file.nameWithoutExtension
        val gen = ++generation
        val old = renderer
        val oldPfd = pfd
        val oldCopy = viewCopy
        renderer = null
        cache.evictAll()
        renderExec.execute {
            try { old?.close() } catch (_: Exception) {}
            try { oldPfd?.close() } catch (_: Exception) {}
            oldCopy?.delete()
            val copy = File(cacheDir, "view_${System.nanoTime()}.pdf")
            var locked = false
            fun tryOpen(f: File) = try {
                val p = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                try {
                    val r = PdfRenderer(p)
                    val rs = (0 until r.pageCount).map { i ->
                        val page = r.openPage(i)
                        val ratio = page.height.toFloat() / page.width
                        page.close()
                        ratio
                    }
                    Triple(p, r, rs)
                } catch (e: Exception) { p.close(); null }
            } catch (e: Exception) { null }
            val result = try {
                file.copyTo(copy, overwrite = true)
                tryOpen(copy) ?: try {
                    // Repairs PDFs the phone's viewer rejects (owner-only restrictions, damaged structure)
                    com.tom_roush.pdfbox.pdmodel.PDDocument.load(file).use { d ->
                        if (d.isEncrypted) d.isAllSecurityToBeRemoved = true
                        d.save(copy)
                    }
                    tryOpen(copy)
                } catch (e: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {
                    locked = true; null
                } catch (e: Exception) { null }
            } catch (e: Exception) { null }
            runOnUiThread {
                if (gen != generation || isDestroyed) {
                    result?.let { renderExec.execute { it.second.close(); it.first.close(); copy.delete() } }
                    return@runOnUiThread
                }
                if (result == null) {
                    copy.delete()
                    ratios = emptyList()
                    empty.text = if (locked) "This PDF is password protected.\nTap here to enter the password."
                    else "This PDF could not be displayed.\nTry More → Open with…"
                    empty.visibility = View.VISIBLE
                    empty.setOnClickListener(if (locked) View.OnClickListener { askPassword() } else null)
                    if (locked) askPassword()
                    infoView.text = Store.sizeText(file.length())
                } else {
                    pfd = result.first
                    renderer = result.second
                    viewCopy = copy
                    ratios = result.third
                    empty.visibility = View.GONE
                    infoView.text = "${ratios.size} page${if (ratios.size == 1) "" else "s"} · ${Store.sizeText(file.length())}"
                }
                (grid.adapter as BaseAdapter).notifyDataSetChanged()
            }
        }
    }

    /** Unlocks a password-protected PDF (e.g. ITR acknowledgements) and keeps the unlocked copy */
    private fun askPassword() {
        askText(
            "Password protected PDF",
            "Password (ITR: PAN in small letters + DOB ddmmyyyy)",
            password = true
        ) { pw ->
            work("Unlocking…", { replaceInPlace(file) { out -> PdfOps.unlock(file, pw, out) } }) {
                toast("Unlocked. Scan Karo's copy is now saved without a password.")
                onDocsChanged()
            }
        }
    }

    // ---------------- Menus ----------------

    private fun editMenu() {
        val acts = listOf<Pair<String, () -> Unit>>(
            "Rotate all pages" to { rotate(file) },
            "Delete pages" to { removePages(file) },
            "Extract pages" to { extract(file) },
            "Compress" to { compress(file) },
            "Add watermark" to { watermark(file) },
            "Set password" to { lock(file) },
            "Remove password" to { unlock(file) },
            "Merge with other documents" to { mergeTool() },
        )
        menu("Edit PDF", acts)
    }

    private fun shareMenu() {
        menu("Share", listOf(
            "Share as PDF" to { share(file) },
            "Share as images" to { toImages(file) },
            "Save to device" to { saveToDevice(file) },
        ))
    }

    private fun convertMenu() {
        menu("Convert", listOf(
            "Extract text" to { runOcr(OcrSource.Pdf(file), false) },
            "Convert to Word" to { runOcr(OcrSource.Pdf(file), true) },
            "Export as images" to { toImages(file) },
            "Add to GSTR-1 (GST R1)" to { openGst(file) },
        ))
    }

    private fun moreMenu() {
        menu("More", listOf(
            "Rename" to { rename(file, ::onRenamed) },
            "Save to device" to { saveToDevice(file) },
            "Open with…" to { openExternal(file) },
            "Delete document" to { confirmDelete(file) { finish() } },
        ))
    }

    /** Opens the camera straight away; the scanner itself offers gallery import */
    private fun addPages() {
        addTarget = file
        startScan(ScanMode.ADD)
    }

    private fun pageActions(i: Int) {
        val n = ratios.size
        menu("Page ${i + 1}", listOf(
            "View" to { openPage(i) },
            "Rotate right" to { editPage { out -> PdfOps.rotatePages(file, listOf(i), 90, out) } },
            "Rotate left" to { editPage { out -> PdfOps.rotatePages(file, listOf(i), 270, out) } },
            "Share page as image" to { sharePageImage(i) },
            "Save page as new PDF" to {
                work("Saving page…", {
                    val out = Store.newDoc(this, "${file.nameWithoutExtension} (Page ${i + 1})")
                    PdfOps.extract(file, "${i + 1}", out)
                    out
                }) { created(it) }
            },
            "Delete page" to {
                if (n <= 1) toast("A document must have at least one page")
                else AlertDialog.Builder(this).setTitle("Delete page ${i + 1}?")
                    .setPositiveButton("Delete") { _, _ -> editPage { out -> PdfOps.removePages(file, "${i + 1}", out) } }
                    .setNegativeButton("Cancel", null).show()
            },
        ))
    }

    private fun editPage(op: (File) -> Unit) {
        work("Updating…", { replaceInPlace(file, op) }) { onDocsChanged() }
    }

    private fun sharePageImage(i: Int) {
        work("Preparing image…", {
            val out = File(Store.exportsDir(this), "${Store.cleanName(file.nameWithoutExtension)} page ${i + 1}.jpg")
            Store.open(file) { r ->
                val bmp = Store.renderPage(r, i, 1600)
                out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                bmp.recycle()
            }
            out
        }) { share(it) }
    }

    private fun openPage(i: Int) {
        if (ratios.isEmpty()) return
        startActivity(
            Intent(this, ViewerActivity::class.java)
                .putExtra(ViewerActivity.EXTRA_PATH, file.absolutePath)
                .putExtra(ViewerActivity.EXTRA_PAGE, i)
        )
    }

    private fun menu(title: String, acts: List<Pair<String, () -> Unit>>) {
        AlertDialog.Builder(this).setTitle(title)
            .setItems(acts.map { it.first }.toTypedArray()) { _, w -> acts[w].second() }
            .show()
    }

    // ---------------- Views ----------------

    private fun iconBtn(res: Int, onClick: () -> Unit) = FrameLayout(this).apply {
        setPadding(dp(10), dp(10), dp(10), dp(10))
        addView(icon(res, TEXT, 26), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        setOnClickListener { onClick() }
    }

    private fun barItem(res: Int, label: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(0, dp(4), 0, dp(4))
        addView(icon(res, TEXT, 28))
        addView(TextView(this@DocumentActivity).apply {
            text = label
            textSize = 13f
            setTextColor(TEXT)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        })
        setOnClickListener { onClick() }
    }

    private inner class PageAdapter : BaseAdapter() {
        /** Pages plus a final "Tap to add pages" tile */
        override fun getCount() = if (ratios.isEmpty()) 0 else ratios.size + 1
        override fun getItem(position: Int): Any = position
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (position >= ratios.size) 1 else 0

        private fun addTile(parent: ViewGroup?): View {
            val colW = ((parent?.width ?: resources.displayMetrics.widthPixels) - dp(14) * 3) / 2
            val h = (colW * (ratios.lastOrNull() ?: 1.41f)).toInt().coerceIn(dp(120), dp(420))
            val tile = LinearLayout(this@DocumentActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    setColor(SURFACE)
                    setStroke(dp(2), Color.parseColor("#66FFFFFF"), dp(8).toFloat(), dp(6).toFloat())
                    cornerRadius = dp(3).toFloat()
                }
                addView(icon(R.drawable.ic_photo_camera, Color.parseColor("#CCFFFFFF"), 44))
                addView(TextView(this@DocumentActivity).apply {
                    text = "Tap to add pages"
                    textSize = 16f
                    setTextColor(Color.parseColor("#CCFFFFFF"))
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(10), dp(8), 0)
                })
            }
            val wrap = LinearLayout(this@DocumentActivity).apply { orientation = LinearLayout.VERTICAL }
            wrap.addView(tile, LinearLayout.LayoutParams(MATCH, h))
            wrap.layoutParams = AbsListView.LayoutParams(MATCH, WRAP)
            return wrap
        }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            if (position >= ratios.size) return addTile(parent)
            val cell = (convertView as? LinearLayout)?.takeIf { it.childCount == 2 } ?: LinearLayout(this@DocumentActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val frame = FrameLayout(this@DocumentActivity).apply {
                    background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(3).toFloat() }
                    elevation = dp(2).toFloat()
                }
                frame.addView(ImageView(this@DocumentActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(frame, LinearLayout.LayoutParams(MATCH, dp(200)))
                addView(TextView(this@DocumentActivity).apply {
                    textSize = 16f
                    setTextColor(TEXT)
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(8), 0, 0)
                })
            }
            val frame = cell.getChildAt(0) as FrameLayout
            val iv = frame.getChildAt(0) as ImageView
            val label = cell.getChildAt(1) as TextView
            label.text = String.format("%02d", position + 1)

            val colW = ((parent?.width ?: resources.displayMetrics.widthPixels) - dp(14) * 3) / 2
            val h = (colW * ratios[position]).toInt().coerceIn(dp(120), dp(420))
            frame.layoutParams = LinearLayout.LayoutParams(MATCH, h)
            cell.layoutParams = AbsListView.LayoutParams(MATCH, WRAP)

            iv.tag = generation * 10000 + position
            val cached = cache.get(position)
            if (cached != null) {
                iv.setImageBitmap(cached)
            } else {
                iv.setImageDrawable(null)
                val gen = generation
                renderExec.execute {
                    val r = renderer ?: return@execute
                    if (gen != generation) return@execute
                    val bmp = try { Store.renderPage(r, position, colW.coerceAtLeast(200)) } catch (e: Exception) { null }
                        ?: return@execute
                    runOnUiThread {
                        if (gen != generation) return@runOnUiThread
                        cache.put(position, bmp)
                        if (iv.tag == gen * 10000 + position) iv.setImageBitmap(bmp)
                    }
                }
            }
            return cell
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        generation++
        val r = renderer
        val p = pfd
        val c = viewCopy
        renderer = null
        renderExec.execute {
            try { r?.close() } catch (_: Exception) {}
            try { p?.close() } catch (_: Exception) {}
            c?.delete()
        }
        renderExec.shutdown()
    }
}
