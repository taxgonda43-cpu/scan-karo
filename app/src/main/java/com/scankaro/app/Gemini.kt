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
Rules: copy only what is written on the bill; leave a field empty ("" or 0) if it is not written or cannot be read; never guess GSTIN characters; amounts as plain numbers; recipient_name in English letters; set tax_shown_on_bill to false if the bill shows no CGST/SGST/IGST amounts; item taxable_value is the amount written against the item. In each item description, after the name, add what the item is in plain English (e.g. "Luminous NXG2350 - solar inverter", "Amaron 200AH - battery").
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

    /** Checks the key with Google: returns the models that will be used */
    fun test(c: Context): String = models(c, key(c), refresh = true).joinToString(", ")

    /** When each model may be used again (free limits are per model) */
    private val coolUntil = HashMap<String, Long>()

    /**
     * Flash models available to this key, best first. Free limits are counted per model,
     * so when one is busy or used up the next one is tried.
     */
    private fun models(c: Context, key: String, refresh: Boolean = false): List<String> {
        if (!refresh) prefs(c).getString("models", null)?.split(",")?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.let { return it }
        val list = try { listModels(key) } catch (e: Error) {
            if (e.net || e.badKey) throw e
            emptyList()
        }.ifEmpty { listOf("models/gemini-flash-latest", "models/gemini-flash-lite-latest", "models/gemma-3-27b-it") }
        prefs(c).edit().putString("models", list.joinToString(",")).apply()
        return list
    }

    private fun listModels(key: String): List<String> {
        val (code, text) = try { http("GET", BASE + "models?pageSize=200", key, null) }
            catch (e: Exception) { throw netError(e) }
        check(code, text)
        val arr = JSONObject(text).optJSONArray("models") ?: JSONArray()
        val all = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { m -> (m.optJSONArray("supportedGenerationMethods")?.toString() ?: "").contains("generateContent") }
            .map { it.optString("name") }
        val names = all.filter { it.contains("flash") && !Regex("image|tts|audio|live|embed|robotics|computer|exp", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        // Gemma (open model on the same key): much larger free daily limit, reads images too
        val gemma = all.filter { it.contains("gemma", true) && !Regex("embed|\\d+n|e\\d+b", RegexOption.IGNORE_CASE).containsMatchIn(it.substringAfter("gemma")) }
            .sortedWith(compareByDescending<String> { versionOf(it.replace("gemma", "gemini")) }.thenByDescending { sizeOf(it) })
            .take(2)
        fun rank(n: String) = (if (n.contains("preview")) 2 else 0) + (if (n.contains("lite")) 1 else 0)
        val latest = names.filter { it.endsWith("-latest") }.sortedBy { rank(it) }
        val versioned = names.filterNot { it.endsWith("-latest") }
            .sortedWith(compareBy<String> { rank(it) }.thenByDescending { versionOf(it) })
        return ((latest + versioned).distinct().take(6) + gemma).distinct()
    }

    private fun sizeOf(name: String): Int = Regex("(\\d+)b", RegexOption.IGNORE_CASE).find(name.substringAfter("gemma"))?.groupValues?.get(1)?.toIntOrNull() ?: 0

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
        val img = Base64.encodeToString(image.readBytes(), Base64.NO_WRAP)
        return ask(c, JSONArray()
            .put(JSONObject().put("text", PROMPT.trim()))
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", img))))
    }

    /**
     * HSN and GST rate for item names the app could not place. One request for all names.
     * Returns name → (hsn, rate); names Gemini is unsure about are left out.
     */
    fun hsnFor(c: Context, names: List<String>): Map<String, Pair<String, Double>> {
        if (names.isEmpty()) return emptyMap()
        val prompt = """
For each item below sold in India, give its HSN code (4 digits) and the GST rate in force today (rates changed on 22 September 2025: slabs are 0, 5, 18 and 40 percent). Item names may be brands or model numbers; work out what the product is.
Reply with ONLY this JSON: {"items":[{"name":"<exactly as given>","hsn":"","gst_rate":0}]}
Leave hsn empty if you are not sure what the item is.
Items:
""".trim() + "\n" + names.joinToString("\n") { "- $it" }
        val o = ask(c, JSONArray().put(JSONObject().put("text", prompt)))
        val arr = o.optJSONArray("items") ?: return emptyMap()
        val out = HashMap<String, Pair<String, Double>>()
        for (i in 0 until arr.length()) {
            val j = arr.getJSONObject(i)
            val h = j.optString("hsn").filter { it.isDigit() }.take(8)
            val r = j.optString("gst_rate").replace("%", "").trim().toDoubleOrNull() ?: continue
            if (h.length >= 4) out[j.optString("name").trim()] = h to r
        }
        return out
    }

    /** One request with model rotation; returns the JSON in the reply */
    private fun ask(c: Context, parts: JSONArray): JSONObject {
        val key = key(c)
        if (key.isBlank()) throw Error("No Gemini key", badKey = true)
        fun body(model: String): String {
            val cfg = JSONObject().put("temperature", 0)
            // Gemma does not take the JSON switch; the prompt already asks for JSON only
            if (!model.contains("gemma")) cfg.put("responseMimeType", "application/json")
            return JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                .put("generationConfig", cfg)
                .toString()
        }
        var list = models(c, key)
        var refreshed = false
        var netTries = 0
        var busy = 0
        var lastErr: Error? = null
        while (true) {
            val now = System.currentTimeMillis()
            val m = list.firstOrNull { (coolUntil[it] ?: 0L) <= now }
            if (m == null) {
                // every model is resting: wait if it is short, otherwise give up for now
                val next = list.minOf { coolUntil[it] ?: 0L }
                if (next - now <= 65000L) { Thread.sleep(maxOf(1000L, next - now)); continue }
                throw lastErr ?: Error("Gemini free limit reached for today. Try again later (it resets at about 1:30 PM India time).", limit = true)
            }
            val (code, text) = try { http("POST", BASE + m + ":generateContent", key, body(m)) }
                catch (e: Exception) {
                    // mobile networks drop long requests now and then: try again twice
                    if (netTries < 2) { netTries++; Thread.sleep(3000L); continue }
                    throw netError(e)
                }
            when {
                code == 404 -> {
                    // model retired: refresh the list once, otherwise skip it
                    if (!refreshed) { refreshed = true; list = models(c, key, refresh = true) }
                    coolUntil[m] = Long.MAX_VALUE; continue
                }
                code == 429 -> {
                    val perDay = text.contains("PerDay", true)
                    val wait = Regex("\"retryDelay\"\\s*:\\s*\"(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull()
                    coolUntil[m] = now + if (perDay) 6 * 3600_000L else ((wait ?: 30L) + 2) * 1000L
                    lastErr = Error("Gemini free limit reached for today on all models. Try again later (it resets at about 1:30 PM India time).", limit = true)
                    continue
                }
                code == 400 && !text.contains("API key", true) && list.size > 1 -> {
                    // this model does not accept the request (e.g. no image support): skip it
                    coolUntil[m] = Long.MAX_VALUE; continue
                }
                code == 503 || code == 500 -> {
                    // model overloaded: rest it briefly and use another one
                    coolUntil[m] = now + 60_000L
                    if (++busy > list.size * 2) throw Error("Gemini is busy right now (high demand). Try again in a few minutes.", limit = true)
                    continue
                }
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
