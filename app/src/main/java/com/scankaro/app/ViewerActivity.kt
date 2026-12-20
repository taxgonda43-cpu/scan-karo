package com.scankaro.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors

/** App ke andar PDF dekhne ke liye */
class ViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_PAGE = "page"
    }

    private lateinit var file: File
    private var pfd: ParcelFileDescriptor? = null
    @Volatile private var renderer: PdfRenderer? = null
    private val exec = Executors.newSingleThreadExecutor()
    private var ratios: List<Float> = emptyList()
    private val cache = object : LruCache<Int, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH)
        if (path == null) { finish(); return }
        file = File(path)
        title = file.nameWithoutExtension

        try {
            val p = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd = p
            val r = PdfRenderer(p)
            renderer = r
            ratios = (0 until r.pageCount).map { i ->
                val page = r.openPage(i)
                val ratio = page.height.toFloat() / page.width
                page.close()
                ratio
            }
        } catch (e: Exception) {
            Toast.makeText(
                this, "This PDF cannot be displayed here (it may be password protected). Opening in another app.",
                Toast.LENGTH_LONG
            ).show()
            openExternal()
            finish()
            return
        }

        supportActionBar?.subtitle = "${ratios.size} page(s) · ${Store.sizeText(file.length())}"
        val width = minOf(resources.displayMetrics.widthPixels, 1400)
        val list = ListView(this).apply {
            setBackgroundColor(Color.parseColor("#2B2B2B"))
            divider = ColorDrawable(Color.parseColor("#2B2B2B"))
            dividerHeight = (10 * resources.displayMetrics.density).toInt()
        }
        list.adapter = object : BaseAdapter() {
            override fun getCount() = ratios.size
            override fun getItem(position: Int): Any = position
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val iv = (convertView as? ImageView) ?: ImageView(this@ViewerActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    setBackgroundColor(Color.WHITE)
                }
                val h = (resources.displayMetrics.widthPixels * ratios[position]).toInt()
                iv.layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h)
                iv.tag = position
                val cached = cache.get(position)
                if (cached != null) {
                    iv.setImageBitmap(cached)
                } else {
                    iv.setImageDrawable(null)
                    exec.execute {
                        val r = renderer ?: return@execute
                        val bmp = try { Store.renderPage(r, position, width) } catch (e: Exception) { null }
                            ?: return@execute
                        cache.put(position, bmp)
                        runOnUiThread { if (iv.tag == position) iv.setImageBitmap(bmp) }
                    }
                }
                return iv
            }
        }
        setContentView(list)
        list.setSelection(intent.getIntExtra(EXTRA_PAGE, 0).coerceIn(0, (ratios.size - 1).coerceAtLeast(0)))
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Share").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 2, 1, "Open with…")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> {
                val i = Intent(Intent.ACTION_SEND)
                    .setType("application/pdf")
                    .putExtra(Intent.EXTRA_STREAM, Store.uriFor(this, file))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(i, "Share"))
            }
            2 -> openExternal()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun openExternal() {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Store.uriFor(this, file), "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(this, "No app found to open PDF files", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        val r = renderer
        val p = pfd
        renderer = null
        exec.execute {
            try { r?.close() } catch (_: Exception) {}
            try { p?.close() } catch (_: Exception) {}
        }
        exec.shutdown()
    }
}
