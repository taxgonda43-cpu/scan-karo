package com.scankaro.app

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads bill photos with the Gemini API, using the user's own (free tier) key from Google AI Studio.
 * Used only for bills the phone could not read offline.
 */
object Gemini {
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta/"

    class Error(msg: String, val limit: Boolean = false, val badKey: Boolean = false, val net: Boolean = false) : Exception(msg)

    const val PROMPT = """
Read this Indian GST invoice image (it may be handwritten, Hindi or English). Reply with ONLY this JSON:
{"supplier_gstin":"","recipient_gstin":"","recipient_name":"","invoice_no":"","invoice_date":"dd-mm-yyyy","place_of_supply_state_code":"","items":[{"description":"","hsn":"","qty":0,"gst_rate_percent":0,"taxable_value":0,"cgst":0,"sgst":0,"igst":0}],"other_charges":0,"invoice_total":0,"tax_shown_on_bill":true}
Rules: copy only what is written on the bill; leave a field empty ("" or 0) if it is not written or cannot be read; never guess GSTIN characters; amounts as plain numbers; recipient_name in English letters; set tax_shown_on_bill to false if the bill shows no CGST/SGST/IGST amounts; item taxable_value is the amount written against the item.
"""

    private fun prefs(c: Context) = c.getSharedPreferences("gemini", Context.MODE_PRIVATE)
    fun key(c: Context): String = prefs(c).getString("key", "") ?: ""
    fun setKey(c: Context, k: String) = prefs(c).edit().putString("key", k.trim()).remove("model").apply()
    fun hasKey(c: Context) = key(c).isNotBlank()

    private fun http(method: String, url: String, key: String, body: String?): Pair<Int, String> {
        val con = URL(url).openConnection() as HttpURLConnection
        con.requestMethod = method
        con.connectTimeout = 20000
        con.readTimeout = 90000
        con.setRequestProperty("x-goog-api-key", key)
        if (body != null) {
            con.doOutput = true
            con.setRequestProperty("Content-Type", "application/json")
            con.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = con.responseCode
        val text = (if (code in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        con.disconnect()
        return code to text
    }

    /** Network failure, with the actual reason so it can be fixed */
    private fun netError(e: Exception): Error {
        val why = when (e) {
            is java.net.UnknownHostException -> "Could not reach Google (generativelanguage.googleapis.com). Check internet, or turn off any ad-blocker / Private DNS / VPN."
            is java.net.SocketTimeoutException -> "Google took too long to answer. Try again."
            is javax.net.ssl.SSLException -> "Secure connection to Google failed (${e.message?.take(80)}). Check the phone's date and time."
            is SecurityException -> "Scan Karo is not allowed to use the internet on this phone. Allow it in Settings → Apps → Scan Karo → Mobile data & Wi-Fi."
            else -> "Connection problem: ${e.javaClass.simpleName} ${e.message?.take(100) ?: ""}"
        }
        return Error(why, net = true)
    }

    /** Checks the key with Google: returns the model that will be used */
    fun test(c: Context): String = model(c, key(c), refresh = true)

    /** Picks a current Flash model available to this key (model names change over time) */
    private fun model(c: Context, key: String, refresh: Boolean = false): String {
        if (!refresh) prefs(c).getString("model", null)?.let { return it }
        return try { listModel(c, key) } catch (e: Error) {
            if (e.net || e.badKey || e.limit) throw e else "models/gemini-flash-latest"
        }
    }

    private fun listModel(c: Context, key: String): String {
        val (code, text) = try { http("GET", BASE + "models?pageSize=200", key, null) }
            catch (e: Exception) { throw netError(e) }
        check(code, text)
        val arr = JSONObject(text).optJSONArray("models") ?: JSONArray()
        val names = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { m ->
                val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                methods.contains("generateContent")
            }.map { it.optString("name") }
        val skip = Regex("image|tts|audio|live|embed|thinking|exp|preview|lite|robotics|computer", RegexOption.IGNORE_CASE)
        val pick = names.firstOrNull { it.endsWith("flash-latest") }
            ?: names.filter { it.contains("flash") && !skip.containsMatchIn(it) }.maxByOrNull { versionOf(it) }
            ?: names.firstOrNull { it.contains("flash") }
            ?: throw Error("No suitable Gemini model is available for this key")
        prefs(c).edit().putString("model", pick).apply()
        return pick
    }

    private fun versionOf(name: String): Double =
        Regex("(\\d+(?:\\.\\d+)?)").find(name.substringAfter("gemini-"))?.value?.toDoubleOrNull() ?: 0.0

    private fun check(code: Int, text: String) {
        if (code in 200..299) return
        val msg = try { JSONObject(text).getJSONObject("error").optString("message") } catch (e: Exception) { "" }
        when {
            code == 429 -> throw Error("Gemini free limit reached. Try again later (the daily limit resets at about 1:30 PM India time).", limit = true)
            code == 400 && msg.contains("API key", true) || code == 401 || code == 403 ->
                throw Error("The Gemini key is not valid. Check it in Gemini key settings.", badKey = true)
            else -> throw Error("Gemini error ($code)${if (msg.isNotBlank()) ": " + msg.take(160) else ""}")
        }
    }

    /** Sends one bill photo, returns the JSON reply. Waits and retries briefly on the per-minute limit. */
    fun read(c: Context, image: File): JSONObject {
        val key = key(c)
        if (key.isBlank()) throw Error("No Gemini key", badKey = true)
        val img = Base64.encodeToString(image.readBytes(), Base64.NO_WRAP)
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", PROMPT.trim()))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", img))))))
            .put("generationConfig", JSONObject().put("temperature", 0).put("responseMimeType", "application/json"))
            .toString()
        var m = model(c, key)
        var attempt = 0
        var netTries = 0
        while (true) {
            val (code, text) = try { http("POST", BASE + m + ":generateContent", key, body) }
                catch (e: Exception) {
                    // mobile networks drop long requests now and then: try again twice
                    if (netTries < 2) { netTries++; Thread.sleep(3000L); continue }
                    throw netError(e)
                }
            if (code == 404 && attempt == 0) { m = model(c, key, refresh = true); attempt++; continue }
            if (code == 429 && attempt < 3 && !text.contains("PerDay", true)) {
                // per-minute limit: wait and try again
                Thread.sleep(20000L); attempt++; continue
            }
            check(code, text)
            val parts = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts") ?: throw Error("Gemini gave no reply for this bill")
            // skip "thinking" parts, keep only the answer
            val reply = (0 until parts.length()).map { parts.getJSONObject(it) }
                .filterNot { it.optBoolean("thought", false) }.joinToString("") { it.optString("text") }
            val a = reply.indexOf('{'); val b = reply.lastIndexOf('}')
            if (a < 0 || b <= a) throw Error("Gemini reply could not be understood")
            return JSONObject(reply.substring(a, b + 1))
        }
    }
}
