package com.hisaabkaro.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.webkit.WebViewAssetLoader
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var assetLoader: WebViewAssetLoader
    private lateinit var scanLauncher: ActivityResultLauncher<IntentSenderRequest>
    private lateinit var pickImageLauncher: ActivityResultLauncher<String>
    private lateinit var pickFileLauncher: ActivityResultLauncher<String>
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val billsDir by lazy { File(filesDir, "bills").apply { mkdirs() } }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        scanLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
            val result = GmsDocumentScanningResult.fromActivityResultIntent(res.data)
            val uri = result?.pages?.firstOrNull()?.imageUri
            if (uri != null) processImage(uri) else sendScan(null, "cancelled")
        }
        pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) processImage(uri) else sendScan(null, "cancelled")
        }
        pickFileLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            fileCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
            fileCallback = null
        }

        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/bills/", WebViewAssetLoader.InternalStoragePathHandler(this, billsDir))
            .build()

        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            textZoom = 100
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                assetLoader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == "appassets.androidplatform.net") return false
                // whatsapp:, tel:, upi:, external links -> open outside
                try { startActivity(Intent(Intent.ACTION_VIEW, url)) } catch (_: Exception) {}
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView, filePathCallback: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = filePathCallback
                val type = params.acceptTypes.firstOrNull { it.isNotBlank() } ?: "*/*"
                pickFileLauncher.launch(if (type.startsWith(".")) "*/*" else type)
                return true
            }
        }
        web.addJavascriptInterface(Bridge(), "Android")
        web.loadUrl("https://appassets.androidplatform.net/assets/www/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("window.__onBack ? window.__onBack() : false") { r ->
                    if (r != "true") finish()
                }
            }
        })
    }

    // ---------- Scan + OCR ----------

    private fun startScan() {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(1)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            .addOnSuccessListener { sender -> scanLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener { pickImageLauncher.launch("image/*") }
    }

    private fun processImage(uri: Uri) {
        Thread {
            try {
                val bmp = loadScaled(uri, 1800) ?: throw Exception("Photo open nahi hui")
                val name = UUID.randomUUID().toString().substring(0, 12) + ".jpg"
                FileOutputStream(File(billsDir, name)).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                val recognizer = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
                recognizer.process(InputImage.fromBitmap(bmp, 0))
                    .addOnSuccessListener { text ->
                        val lines = JSONArray()
                        for (block in text.textBlocks) for (line in block.lines) {
                            val b = line.boundingBox ?: continue
                            lines.put(JSONObject().put("t", line.text).put("x", b.left).put("y", b.top)
                                .put("w", b.width()).put("h", b.height()))
                        }
                        val out = JSONObject().put("file", name).put("text", text.text).put("lines", lines)
                            .put("width", bmp.width).put("height", bmp.height)
                        sendScan(out, null)
                    }
                    .addOnFailureListener { e ->
                        sendScan(JSONObject().put("file", name).put("text", "").put("lines", JSONArray()), e.message)
                    }
            } catch (e: Exception) {
                sendScan(null, e.message ?: "error")
            }
        }.start()
    }

    private fun loadScaled(uri: Uri, maxSide: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while (opts.outWidth / sample > maxSide * 2 || opts.outHeight / sample > maxSide * 2) sample *= 2
        val dec = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, dec) } ?: return null
        val rotation = try {
            contentResolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) { 0f }
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        if (scale < 1f || rotation != 0f) {
            val m = Matrix().apply { postScale(scale, scale); postRotate(rotation) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        return bmp
    }

    private fun sendScan(data: JSONObject?, error: String?) {
        val payload = JSONObject().put("ok", data != null).put("error", error ?: "")
        if (data != null) payload.put("data", data)
        runOnUiThread {
            web.evaluateJavascript("window.__onScan && window.__onScan(${JSONObject.quote(payload.toString())})", null)
        }
    }

    // ---------- Share ----------

    private fun shareBytes(bytes: ByteArray, name: String, mime: String) {
        val dir = File(cacheDir, "shared").apply { mkdirs() }
        val safe = name.replace(Regex("[^A-Za-z0-9._ -]"), "_")
        val f = File(dir, safe)
        f.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        val i = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(i, "Share / Save"))
    }

    inner class Bridge {
        @JavascriptInterface
        fun scanBill() = runOnUiThread { startScan() }

        @JavascriptInterface
        fun pickImage() = runOnUiThread { pickImageLauncher.launch("image/*") }

        @JavascriptInterface
        fun shareFile(base64: String, name: String, mime: String) {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            runOnUiThread {
                try { shareBytes(bytes, name, mime) } catch (e: Exception) { toast(e.message ?: "Share error") }
            }
        }

        @JavascriptInterface
        fun shareBill(name: String) {
            val f = File(billsDir, File(name).name)
            if (f.exists()) runOnUiThread { shareBytes(f.readBytes(), f.name, "image/jpeg") }
        }

        @JavascriptInterface
        fun shareText(text: String) = runOnUiThread {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
            }, "Share"))
        }

        @JavascriptInterface
        fun deleteBill(name: String) { File(billsDir, File(name).name).delete() }

        @JavascriptInterface
        fun billBase64(name: String): String {
            val f = File(billsDir, File(name).name)
            return if (f.exists()) Base64.encodeToString(f.readBytes(), Base64.NO_WRAP) else ""
        }

        @JavascriptInterface
        fun toast(msg: String) = runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }

        @JavascriptInterface
        fun version(): String = "1.0"
    }
}
