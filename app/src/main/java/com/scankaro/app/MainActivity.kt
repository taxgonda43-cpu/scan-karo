package com.scankaro.app

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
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
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class MainActivity : BaseActivity() {

    private class Tool(val iconRes: Int, val tint: Int, val label: String, val run: () -> Unit)

    private val thumbIo = Executors.newFixedThreadPool(2)
    private val pageCounts = ConcurrentHashMap<String, Int>()
    private val selected = LinkedHashSet<String>()

    private lateinit var content: FrameLayout
    private lateinit var fab: View
    private lateinit var selectionBar: LinearLayout
    private lateinit var selectionCount: TextView
    private val navItems = mutableListOf<Pair<ImageView, TextView>>()
    private var tab = 0
    private var query = ""
    private var sortByName = false
    private var docAdapter: DocAdapter? = null

    private val cTeal = Color.parseColor("#19BC9C")
    private val cRed = Color.parseColor("#F0563E")
    private val cGreen = Color.parseColor("#2BC48A")
    private val cBlue = Color.parseColor("#3D8BFF")
    private val cIndigo = Color.parseColor("#4F6BFF")
    private val cGold = Color.parseColor("#F5B800")
    private val cPurple = Color.parseColor("#9C6BFF")
    private val cOrange = Color.parseColor("#FF9442")
    private val cWord = Color.parseColor("#4A7FD4")
    private val cExcel = Color.parseColor("#2E9B5F")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply { setBackgroundColor(BG) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        selectionBar = buildSelectionBar()
        column.addView(selectionBar, LinearLayout.LayoutParams(MATCH, WRAP))
        content = FrameLayout(this)
        column.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        column.addView(buildNav(), LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(column, FrameLayout.LayoutParams(MATCH, MATCH))

        fab = FrameLayout(this).apply {
            background = circle(ACCENT)
            elevation = dp(8).toFloat()
            addView(icon(R.drawable.ic_photo_camera, Color.WHITE, 32), FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
            setOnClickListener { startScan(ScanMode.DOC) }
            contentDescription = "Scan"
        }
        root.addView(fab, FrameLayout.LayoutParams(dp(72), dp(72), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(20), dp(96))
        })
        setContentView(root)
        showTab(savedInstanceState?.getInt("tab") ?: 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    override fun onResume() {
        super.onResume()
        Setup.resume(this)
        Setup.check(this)
        if (tab == 3) showTab(3) else onDocsChanged()
    }

    override fun onDocsChanged() {
        selected.removeAll { !File(it).exists() }
        docAdapter?.refresh()
        updateSelection()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (selected.isNotEmpty()) {
            selected.clear(); updateSelection(); docAdapter?.notifyDataSetChanged(); return
        }
        if (tab != 0) { showTab(0); return }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    // ---------------- Navigation ----------------

    private fun buildNav(): View {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(NAV)
            setPadding(0, dp(10), 0, dp(10))
        }
        listOf(
            R.drawable.ic_home to "Home", R.drawable.ic_folder to "Files",
            R.drawable.ic_handyman to "Tools", R.drawable.ic_person to "Me"
        ).forEachIndexed { i, (ic, lb) ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setOnClickListener { showTab(i) }
            }
            val iv = icon(ic, SUB, 28)
            val tv = TextView(this).apply { text = lb; textSize = 13f; gravity = Gravity.CENTER; setPadding(0, dp(2), 0, 0) }
            item.addView(iv)
            item.addView(tv)
            navItems += iv to tv
            nav.addView(item, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        return nav
    }

    private fun showTab(i: Int) {
        tab = i
        query = ""
        selected.clear()
        updateSelection()
        navItems.forEachIndexed { j, (iv, tv) ->
            val c = if (j == i) ACCENT else SUB
            iv.imageTintList = ColorStateList.valueOf(c)
            tv.setTextColor(c)
            tv.setTypeface(null, if (j == i) Typeface.BOLD else Typeface.NORMAL)
        }
        content.removeAllViews()
        docAdapter = null
        content.addView(
            when (i) { 0 -> homePage(); 1 -> filesPage(); 2 -> toolsPage(); else -> mePage() },
            FrameLayout.LayoutParams(MATCH, MATCH)
        )
        fab.visibility = if (i <= 1) View.VISIBLE else View.GONE
    }

    // ---------------- Selection ----------------

    private fun buildSelectionBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(SURFACE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            visibility = View.GONE
        }
        bar.addView(iconButton(R.drawable.ic_close, TEXT) {
            selected.clear(); updateSelection(); docAdapter?.notifyDataSetChanged()
        })
        selectionCount = TextView(this).apply {
            textSize = 18f; setTextColor(TEXT); setTypeface(null, Typeface.BOLD); setPadding(dp(8), 0, 0, 0)
        }
        bar.addView(selectionCount, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(iconButton(R.drawable.ic_select_all, TEXT) {
            docAdapter?.items?.forEach { selected += it.absolutePath }
            updateSelection(); docAdapter?.notifyDataSetChanged()
        })
        bar.addView(iconButton(R.drawable.ic_share, TEXT) { shareFiles(selectedFiles()) })
        bar.addView(iconButton(R.drawable.ic_merge_type, TEXT) {
            val f = selectedFiles().filter { it.extension.equals("pdf", true) }
            if (f.size < 2) toast("Select at least two PDF documents to merge") else mergeFiles(f)
        })
        bar.addView(iconButton(R.drawable.ic_delete, DANGER) {
            confirmDeleteMany(selectedFiles()) { selected.clear(); updateSelection() }
        })
        return bar
    }

    private fun selectedFiles(): List<File> = selected.map(::File).filter { it.exists() }

    private fun updateSelection() {
        if (!::selectionBar.isInitialized) return
        selectionBar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        selectionCount.text = "${selected.size} selected"
    }

    private fun toggle(f: File) {
        if (!selected.remove(f.absolutePath)) selected += f.absolutePath
        updateSelection()
        docAdapter?.notifyDataSetChanged()
    }

    // ---------------- Pages ----------------

    private fun searchRow(showGst: Boolean): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(CARD, 10)
            setPadding(dp(14), 0, dp(10), 0)
        }
        box.addView(icon(R.drawable.ic_search, SUB, 26))
        box.addView(EditText(this).apply {
            hint = "Search"
            setHintTextColor(SUB)
            setTextColor(TEXT)
            textSize = 18f
            isSingleLine = true
            background = null
            setPadding(dp(12), dp(14), dp(4), dp(14))
            doAfterTextChanged { s -> query = s?.toString() ?: ""; docAdapter?.refresh() }
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(box, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (showGst) {
            row.addView(iconButton(R.drawable.ic_receipt_long, cGold, 30) { openGst(null) }.apply {
                contentDescription = "GSTR-1"
            }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { setMargins(dp(10), 0, 0, 0) })
        }
        return row
    }

    private fun sectionTitle(t: String, size: Float = 26f) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(TEXT)
        setTypeface(null, Typeface.BOLD)
        setPadding(dp(2), dp(18), 0, dp(10))
    }

    private fun emptyHint() = TextView(this).apply {
        setTextColor(SUB)
        textSize = 15f
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(40), dp(16), dp(40))
    }

    private fun docList(header: View, limit: Int, emptyHint: TextView, count: TextView?): ListView {
        val list = ListView(this).apply {
            divider = null
            dividerHeight = 0
            setSelector(android.R.color.transparent)
            clipToPadding = false
            setPadding(0, 0, 0, dp(110))
        }
        list.addHeaderView(header, null, false)
        val adapter = DocAdapter(limit, emptyHint, count)
        docAdapter = adapter
        list.adapter = adapter
        list.setOnItemClickListener { parent, _, pos, _ ->
            val f = parent.getItemAtPosition(pos) as? File ?: return@setOnItemClickListener
            if (selected.isNotEmpty()) toggle(f) else openAny(f)
        }
        list.setOnItemLongClickListener { parent, _, pos, _ ->
            (parent.getItemAtPosition(pos) as? File)?.let { f -> if (selected.isEmpty()) docActions(f) else toggle(f) }
            true
        }
        adapter.refresh()
        return list
    }

    private fun homePage(): View {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(searchRow(true), LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(16), dp(14), dp(16), dp(6)) })

        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        header.addView(grid(homeTools(), 4), LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(8), 0, dp(8), dp(14)) })
        val sheetTop = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(SURFACE)
                val r = dp(26).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(dp(16), dp(10), dp(16), 0)
        }
        sheetTop.addView(sectionTitle("Recents"))
        val hint = emptyHint()
        sheetTop.addView(hint)
        header.addView(sheetTop)

        val list = docList(header, 50, hint, null)
        list.setBackgroundColor(SURFACE)
        page.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))
        return page
    }

    private fun filesPage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(8), 0)
        }
        head.addView(sectionTitle("Files"), LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(iconButton(R.drawable.ic_sort, TEXT) {
            AlertDialog.Builder(this).setTitle("Sort by")
                .setSingleChoiceItems(arrayOf("Date modified", "Name"), if (sortByName) 1 else 0) { d, w ->
                    sortByName = w == 1; d.dismiss(); docAdapter?.refresh()
                }.show()
        })
        head.addView(iconButton(R.drawable.ic_upload_file, TEXT) { importAny() })
        page.addView(head)
        page.addView(searchRow(false), LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(16), 0, dp(16), dp(4)) })

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
        }
        val count = TextView(this).apply {
            setTextColor(SUB)
            textSize = 14f
            setPadding(dp(2), dp(12), 0, dp(4))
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
            setPadding(dp(12), dp(4), dp(12), dp(32))
        }
        col.addView(sectionTitle("Tools"))
        fun section(title: String, tools: List<Tool>) {
            col.addView(TextView(this).apply {
                text = title
                textSize = 15f
                setTextColor(SUB)
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(6), dp(16), 0, dp(4))
            })
            col.addView(grid(tools, 4))
        }
        section("Scan", listOf(
            Tool(R.drawable.ic_document_scanner, cTeal, "Smart Scan") { startScan(ScanMode.DOC) },
            Tool(R.drawable.ic_badge, cBlue, "ID Card") { startScan(ScanMode.ID) },
            Tool(R.drawable.ic_image, cGreen, "Import Images") { pickImages(ImgMode.PDF) },
            Tool(R.drawable.ic_upload_file, cBlue, "Import Files") { importAny() },
        ))
        section("Office", listOf(
            Tool(R.drawable.ic_description, cWord, "New Word") { newOffice(true) },
            Tool(R.drawable.ic_grid_view, cExcel, "New Excel") { newOffice(false) },
            Tool(R.drawable.ic_folder, cGold, "Open File") { importAny() },
        ))
        section("Convert", listOf(
            Tool(R.drawable.ic_text_snippet, cTeal, "To Text") { chooseOcrSource(false) },
            Tool(R.drawable.ic_description, cIndigo, "To Word") { chooseOcrSource(true) },
            Tool(R.drawable.ic_grid_view, cExcel, "To Excel") { chooseOcrSource(Out.EXCEL) },
            Tool(R.drawable.ic_collections, cGreen, "PDF to Images") { chooseDoc("Select a PDF", ::toImages) },
            Tool(R.drawable.ic_picture_as_pdf, cRed, "Images to PDF") { pickImages(ImgMode.PDF) },
        ))
        section("Edit PDF", listOf(
            Tool(R.drawable.ic_merge_type, cOrange, "Merge") { mergeTool() },
            Tool(R.drawable.ic_content_cut, cPurple, "Extract Pages") { chooseDoc("Select a PDF", ::extract) },
            Tool(R.drawable.ic_delete_sweep, cRed, "Delete Pages") { chooseDoc("Select a PDF", ::removePages) },
            Tool(R.drawable.ic_rotate_right, cTeal, "Rotate") { chooseDoc("Select a PDF", ::rotate) },
            Tool(R.drawable.ic_compress, cBlue, "Compress") { chooseDoc("Select a PDF", ::compress) },
            Tool(R.drawable.ic_lock, cGold, "Protect") { chooseDoc("Select a PDF", ::lock) },
            Tool(R.drawable.ic_lock_open, cGreen, "Unlock") { chooseDoc("Select a PDF", ::unlock) },
            Tool(R.drawable.ic_branding_watermark, cIndigo, "Watermark") { chooseDoc("Select a PDF", ::watermark) },
        ))
        section("GST", listOf(
            Tool(R.drawable.ic_receipt_long, cGold, "GSTR-1 JSON") { openGst(null) },
        ))
        return ScrollView(this).apply { addView(col) }
    }

    private fun mePage(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(32))
        }
        col.addView(sectionTitle("Me"))

        val profile = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(SURFACE, 16)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        profile.addView(FrameLayout(this).apply {
            background = circle(ACCENT)
            addView(icon(R.drawable.ic_document_scanner, Color.WHITE, 30), FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(56), dp(56)))
        val docs = Store.listDocs(this)
        val pText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
        pText.addView(TextView(this).apply { text = "Scan Karo"; textSize = 20f; setTextColor(TEXT); setTypeface(null, Typeface.BOLD) })
        pText.addView(TextView(this).apply {
            text = "${docs.size} documents · ${Store.sizeText(docs.sumOf { it.length() })}"
            textSize = 14f; setTextColor(SUB)
        })
        profile.addView(pText)
        col.addView(profile)

        val qNames = arrayOf("High (sharper, larger files)", "Standard (recommended)", "Compact (smaller files)")
        col.addView(sectionLabel("Preferences"))
        col.addView(settingRow(R.drawable.ic_settings, "PDF quality", qNames[Prefs.quality(this)]) {
            AlertDialog.Builder(this).setTitle("PDF quality")
                .setSingleChoiceItems(qNames, Prefs.quality(this)) { d, w -> Prefs.setQuality(this, w); d.dismiss(); showTab(3) }
                .show()
        })
        col.addView(sectionLabel("GST"))
        col.addView(settingRow(R.drawable.ic_receipt_long, "GSTR-1 returns", "Prepare GSTR-1 JSON from invoices") { openGst(null) })
        col.addView(sectionLabel("Data"))
        col.addView(settingRow(R.drawable.ic_cloud_upload, "Backup", "Share documents to Google Drive or save them to your device") {
            info(
                "Backup",
                "Documents are stored only on this device.\n\n" +
                    "To back up, open a document and tap Share → Drive, or use \"Save to device\".\n\n" +
                    "Uninstalling the app removes its documents."
            )
        })
        col.addView(settingRow(R.drawable.ic_cleaning_services, "Clear cache", "Remove temporary exports") {
            Store.exportsDir(this).deleteRecursively()
            toast("Cache cleared")
        })
        col.addView(sectionLabel("About"))
        col.addView(settingRow(R.drawable.ic_info, "Scan Karo", "Version " + versionName()))
        return ScrollView(this).apply { addView(col) }
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Exception) { "" }

    private fun sectionLabel(t: String) = TextView(this).apply {
        text = t.uppercase()
        textSize = 13f
        setTextColor(SUB)
        letterSpacing = 0.08f
        setPadding(dp(4), dp(22), 0, dp(8))
    }

    private fun settingRow(iconRes: Int, head: String, sub: String, onClick: (() -> Unit)? = null): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(SURFACE, 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            onClick?.let { f -> setOnClickListener { f() } }
        }
        row.addView(icon(iconRes, ACCENT, 26))
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, 0, 0) }
        t.addView(TextView(this).apply { text = head; textSize = 16f; setTextColor(TEXT) })
        t.addView(TextView(this).apply { text = sub; textSize = 13f; setTextColor(SUB); setPadding(0, dp(2), 0, 0) })
        row.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
        return FrameLayout(this).apply {
            setPadding(0, dp(4), 0, dp(4))
            addView(row)
        }
    }

    // ---------------- Tools grid ----------------

    private fun homeTools() = listOf(
        Tool(R.drawable.ic_document_scanner, cTeal, "Smart Scan") { startScan(ScanMode.DOC) },
        Tool(R.drawable.ic_picture_as_pdf, cRed, "PDF Tools") { showTab(2) },
        Tool(R.drawable.ic_image, cGreen, "Import Images") { pickImages(ImgMode.PDF) },
        Tool(R.drawable.ic_upload_file, cBlue, "Import Files") { importAny() },
        Tool(R.drawable.ic_badge, cBlue, "ID Card") { startScan(ScanMode.ID) },
        Tool(R.drawable.ic_text_snippet, cTeal, "To Text") { chooseOcrSource(false) },
        Tool(R.drawable.ic_description, cIndigo, "To Word") { chooseOcrSource(true) },
        Tool(R.drawable.ic_apps, cGreen, "All") { showTab(2) },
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
            setPadding(0, dp(10), 0, dp(10))
            setOnClickListener { t.run() }
        }
        v.addView(FrameLayout(this).apply {
            background = circle(CARD)
            addView(icon(t.iconRes, t.tint, 32), FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(64), dp(64)))
        v.addView(TextView(this).apply {
            text = t.label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(TEXT)
            setTypeface(null, Typeface.BOLD)
            maxLines = 2
            setPadding(dp(2), dp(8), dp(2), 0)
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        return v
    }

    private fun iconButton(res: Int, color: Int, sizeDp: Int = 26, onClick: () -> Unit): View =
        FrameLayout(this).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            addView(icon(res, color, sizeDp), FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.CENTER))
            setOnClickListener { onClick() }
        }

    // ---------------- Document list ----------------

    private val dateFmt = SimpleDateFormat("dd/MM/yy HH:mm", Locale.US)

    private inner class RowHolder {
        val root = LinearLayout(this@MainActivity)
        val thumb = ImageView(this@MainActivity)
        val lock = ImageView(this@MainActivity)
        val name = TextView(this@MainActivity)
        val date = TextView(this@MainActivity)
        val pages = TextView(this@MainActivity)
        val check = ImageView(this@MainActivity)
        var path = ""

        init {
            root.orientation = LinearLayout.HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.setPadding(dp(16), dp(10), dp(12), dp(10))

            val frame = FrameLayout(this@MainActivity).apply {
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(6).toFloat()
                    setStroke(dp(1), Color.parseColor("#44FFFFFF"))
                }
                setPadding(dp(2), dp(2), dp(2), dp(2))
            }
            thumb.scaleType = ImageView.ScaleType.CENTER_CROP
            frame.addView(thumb, FrameLayout.LayoutParams(MATCH, MATCH))
            lock.setImageResource(R.drawable.ic_lock)
            lock.imageTintList = ColorStateList.valueOf(Color.GRAY)
            frame.addView(lock, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
            root.addView(frame, LinearLayout.LayoutParams(dp(104), dp(104)))

            val col = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), 0, dp(8), 0)
            }
            name.setTextColor(TEXT)
            name.textSize = 18f
            name.setTypeface(null, Typeface.BOLD)
            name.maxLines = 2
            name.ellipsize = TextUtils.TruncateAt.END
            date.setTextColor(SUB)
            date.textSize = 14f
            date.setPadding(0, dp(10), 0, 0)
            val pr = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, 0)
            }
            pr.addView(icon(R.drawable.ic_file_copy, SUB, 18))
            pages.setTextColor(SUB)
            pages.textSize = 14f
            pages.setPadding(dp(6), 0, 0, 0)
            pr.addView(pages)
            col.addView(name)
            col.addView(date)
            col.addView(pr)
            root.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))

            check.setPadding(dp(8), dp(8), dp(8), dp(8))
            root.addView(check, LinearLayout.LayoutParams(dp(44), dp(44)))
            root.tag = this
        }

        fun bind(f: File) {
            path = f.absolutePath
            val key = f.absolutePath + f.lastModified()
            name.text = f.nameWithoutExtension
            date.text = "Modified: " + dateFmt.format(Date(f.lastModified()))
            pages.text = pageCounts[key]?.let { pageText(it) } ?: "…"
            val sel = selected.contains(f.absolutePath)
            check.setImageResource(if (sel) R.drawable.ic_check_circle else R.drawable.ic_radio_button_unchecked)
            check.imageTintList = ColorStateList.valueOf(if (sel) ACCENT else SUB)
            check.setOnClickListener { toggle(f) }
            thumb.setImageDrawable(null)
            lock.visibility = View.GONE
            val ext = f.extension.lowercase()
            if (ext != "pdf") {
                val word = ext == "docx"
                lock.setImageResource(if (word) R.drawable.ic_description else R.drawable.ic_grid_view)
                lock.imageTintList = ColorStateList.valueOf(if (word) cWord else cExcel)
                lock.visibility = View.VISIBLE
                pages.text = if (word) "Word document · ${Store.sizeText(f.length())}" else "Excel workbook · ${Store.sizeText(f.length())}"
                return
            }
            lock.setImageResource(R.drawable.ic_lock)
            lock.imageTintList = ColorStateList.valueOf(Color.GRAY)
            thumbIo.execute {
                val bmp = Store.thumbnail(f, dp(104) * 2)
                val n = pageCounts[key] ?: Store.pageCount(f).also { pageCounts[key] = it }
                runOnUiThread {
                    if (path != f.absolutePath) return@runOnUiThread
                    if (bmp != null) thumb.setImageBitmap(bmp) else lock.visibility = View.VISIBLE
                    pages.text = pageText(n)
                }
            }
        }

        private fun pageText(n: Int) = if (n < 0) "Protected" else n.toString()
    }

    private inner class DocAdapter(
        val limit: Int, val emptyHint: TextView, val countLabel: TextView?
    ) : BaseAdapter() {
        var items: List<File> = emptyList()

        fun refresh() {
            val q = query.trim()
            var all = Store.listDocs(this@MainActivity)
                .filter { q.isEmpty() || it.nameWithoutExtension.contains(q, ignoreCase = true) }
            if (sortByName) all = all.sortedBy { it.nameWithoutExtension.lowercase() }
            items = all.take(limit)
            emptyHint.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            emptyHint.text = if (q.isEmpty()) "No documents yet.\nTap the camera button to scan your first document."
            else "No documents match \"$q\""
            countLabel?.text = "All documents (${all.size})"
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
