package com.scankaro.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.max

/**
 * GSTR-1 (R1) — bill padhna, data rakhna aur GST portal ka offline JSON (GST3.2.2) banana.
 * Format user ke "GSTR-1 JSON Maker" tool jaisa hi: b2b, b2cs, hsn (hsn_b2b / hsn_b2c), doc_issue.
 */
object Gst {

    val RATES = doubleArrayOf(0.0, 0.1, 0.25, 1.0, 1.5, 3.0, 5.0, 6.0, 7.5, 12.0, 18.0, 28.0, 40.0)
    val UQC = ("NA BAG BAL BDL BKL BOU BOX BTL BUN CAN CBM CCM CMS CTN DOZ DRM GGK GMS GRS GYD KGS KLR KME " +
        "LTR MLT MTR MTS NOS OTH PAC PCS PRS QTL ROL SET SQF SQM SQY TBS TGM THD TON TUB UGS UNT YDS").split(" ")
    val STATES = linkedMapOf(
        "01" to "Jammu & Kashmir", "02" to "Himachal Pradesh", "03" to "Punjab", "04" to "Chandigarh",
        "05" to "Uttarakhand", "06" to "Haryana", "07" to "Delhi", "08" to "Rajasthan", "09" to "Uttar Pradesh",
        "10" to "Bihar", "11" to "Sikkim", "12" to "Arunachal Pradesh", "13" to "Nagaland", "14" to "Manipur",
        "15" to "Mizoram", "16" to "Tripura", "17" to "Meghalaya", "18" to "Assam", "19" to "West Bengal",
        "20" to "Jharkhand", "21" to "Odisha", "22" to "Chhattisgarh", "23" to "Madhya Pradesh", "24" to "Gujarat",
        "26" to "Dadra Nagar Haveli & Daman Diu", "27" to "Maharashtra", "29" to "Karnataka", "30" to "Goa",
        "31" to "Lakshadweep", "32" to "Kerala", "33" to "Tamil Nadu", "34" to "Puducherry",
        "35" to "Andaman & Nicobar", "36" to "Telangana", "37" to "Andhra Pradesh", "38" to "Ladakh",
        "96" to "Foreign Country", "97" to "Other Territory"
    )
    val MON = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    private val MONS = MON.mapIndexed { i, m -> m.lowercase() to i + 1 }.toMap()

    fun r2(x: Double): Double = Math.round(x * 100.0) / 100.0
    fun nearRate(x: Double): Double = RATES.minByOrNull { abs(it - x) } ?: 0.0

    // ---------------- GSTIN ----------------

    private const val CH = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private val G1 = Regex("^[0-9]{2}[A-Z0-9]{10}[0-9A-Z]Z[0-9A-Z]$")
    private val G2 = Regex("^[0-9]{2}[A-Z0-9]{11}[0-9A-Z]$")

    fun gstinOk(g0: String?): Boolean {
        val g = (g0 ?: "").uppercase()
        if (!G1.matches(g) && !G2.matches(g)) return false
        var s = 0
        for (i in 0 until 14) {
            val p = CH.indexOf(g[i]) * (if (i % 2 == 1) 2 else 1)
            s += p / 36 + p % 36
        }
        return CH[(36 - s % 36) % 36] == g[14]
    }

    private fun toDigit(c: Char) = when (c) {
        'O', 'D', 'Q' -> '0'; 'I', 'L' -> '1'; 'Z' -> '2'; 'S' -> '5'; 'B' -> '8'; 'G' -> '6'; else -> c
    }

    private fun toAlpha(c: Char) = when (c) {
        '0' -> 'O'; '1' -> 'I'; '2' -> 'Z'; '5' -> 'S'; '8' -> 'B'; '6' -> 'G'; else -> c
    }

    /** Photo padhne me O/0, I/1, S/5 jaisi galti ho jaati hai — GSTIN ke dhaanche se theek karta hai */
    private fun fixGstin(t: String): String? {
        if (gstinOk(t)) return t
        if (t.length != 15) return null
        val c = t.toCharArray()
        for (i in intArrayOf(0, 1, 7, 8, 9, 10)) c[i] = toDigit(c[i])
        for (i in intArrayOf(2, 3, 4, 5, 6, 11)) c[i] = toAlpha(c[i])
        if (c[13] == '2') c[13] = 'Z'
        val s = String(c)
        return if (gstinOk(s)) s else null
    }

    fun findGstins(text: String): List<String> =
        Regex("[0-9A-Z]{15}").findAll(text.uppercase()).mapNotNull { fixGstin(it.value) }.distinct().toList()

    // ---------------- Data ----------------

    class Line(
        var hsn: String = "", var desc: String = "", var uqc: String = "NOS", var qty: Double = 0.0,
        var rt: Double = 18.0, var txval: Double = 0.0, var iamt: Double = 0.0, var camt: Double = 0.0,
        var samt: Double = 0.0, var csamt: Double = 0.0
    ) {
        fun tax() = iamt + camt + samt + csamt

        fun toJson() = JSONObject().put("hsn", hsn).put("desc", desc).put("uqc", uqc).put("qty", qty).put("rt", rt)
            .put("txval", txval).put("iamt", iamt).put("camt", camt).put("samt", samt).put("csamt", csamt)

        companion object {
            fun from(o: JSONObject) = Line(
                o.optString("hsn"), o.optString("desc"), o.optString("uqc", "NOS"), o.optDouble("qty", 0.0),
                o.optDouble("rt", 18.0), o.optDouble("txval", 0.0), o.optDouble("iamt", 0.0),
                o.optDouble("camt", 0.0), o.optDouble("samt", 0.0), o.optDouble("csamt", 0.0)
            )
        }
    }

    class Inv(
        var seller: String = "", var buyer: String = "", var party: String = "", var inum: String = "",
        var idt: String = "", var pos: String = "", var value: Double = 0.0,
        val lines: MutableList<Line> = mutableListOf(), var notes: String = "",
        /** galat calculation sahi ki gayi ho to uska sandesh */
        var calc: String = "",
        /** taxable ke bahar jo rakam bill value me judi: freight, packing, round off (+), discount (-) */
        var other: Double = 0.0,
        var otherLabel: String = "",
        var rcm: Boolean = false,
        /** Bill image shown on the review screen: a file path, or "pdf:<path>#<page>" */
        var src: String = "",
        /** "" = sale invoice; warna credit note / debit note / challan (R1 me nahi jodte) */
        var kind: String = "",
        /** Bill ka padha hua text (sirf padhte waqt, save nahi hota) — HSN dhoondhne ke liye */
        var text: String = ""
    ) {
        fun isB2B(own: String) = gstinOk(buyer) && !buyer.equals(own, true)
        fun txval() = lines.sumOf { it.txval }
        fun tax() = lines.sumOf { it.tax() }

        fun toJson(): JSONObject = JSONObject().put("seller", seller).put("buyer", buyer).put("party", party)
            .put("inum", inum).put("idt", idt).put("pos", pos).put("value", value).put("notes", notes).put("calc", calc).put("other", other).put("otherLabel", otherLabel).put("rcm", rcm).put("src", src)
            .put("lines", JSONArray().apply { lines.forEach { put(it.toJson()) } })

        companion object {
            fun from(o: JSONObject): Inv {
                val arr = o.optJSONArray("lines") ?: JSONArray()
                return Inv(
                    o.optString("seller"), o.optString("buyer"), o.optString("party"), o.optString("inum"),
                    o.optString("idt"), o.optString("pos"), o.optDouble("value", 0.0),
                    MutableList(arr.length()) { Line.from(arr.getJSONObject(it)) }, o.optString("notes"), o.optString("calc"),
                    o.optDouble("other", 0.0), o.optString("otherLabel"), o.optBoolean("rcm", false), o.optString("src")
                )
            }
        }
    }

    class R1(
        var gstin: String = "", var fp: String = "", val invs: MutableList<Inv> = mutableListOf(),
        /** true = mahina user ne khud chuna, bill ki date se nahi badlega */
        var fpManual: Boolean = false,
        /** GST rate used when a bill does not show one (e.g. handwritten bills) */
        var defaultRate: Double = 18.0,
        /** HSN/SAC used when a bill does not show one */
        var defaultHsn: String = ""
    ) {
        /** Mahina khud chuna ho to wahi, warna bills me sabse aakhri mahina */
        fun autoFp() {
            if (fpManual && fp.length == 6) return
            fp = invs.map { fpOf(it.idt) }.filter { it.length == 6 }
                .maxByOrNull { it.substring(2) + it.take(2) } ?: ""
        }

        /** GSTIN khaali ho to bills me sabse zyada aane wala bechne wala GSTIN */
        fun autoGstin() {
            if (gstinOk(gstin)) return
            invs.map { it.seller.uppercase() }.filter { gstinOk(it) }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.let { gstin = it.key }
        }
    }

    private fun r1File(c: Context) = File(c.filesDir, "r1_current.json")

    fun load(c: Context): R1 = try {
        val o = JSONObject(r1File(c).readText())
        val arr = o.optJSONArray("invs") ?: JSONArray()
        R1(o.optString("gstin"), o.optString("fp"), MutableList(arr.length()) { Inv.from(arr.getJSONObject(it)) }, o.optBoolean("fpManual", false), o.optDouble("defaultRate", 18.0), o.optString("defaultHsn"))
    } catch (e: Exception) {
        R1()
    }

    private fun clientFile(c: Context, gstin: String) = File(c.filesDir, "r1_client_${gstin.uppercase()}.json")

    fun save(c: Context, r: R1) {
        val o = JSONObject().put("gstin", r.gstin).put("fp", r.fp).put("fpManual", r.fpManual).put("defaultRate", r.defaultRate).put("defaultHsn", r.defaultHsn)
            .put("invs", JSONArray().apply { r.invs.forEach { put(it.toJson()) } })
        val txt = o.toString()
        r1File(c).writeText(txt)
        // har client ka return alag bhi rakho, taaki client badalne pe kuch na khoye
        if (gstinOk(r.gstin)) clientFile(c, r.gstin).writeText(txt)
    }

    /** Saare client jinka return app me hai: GSTIN → (bill, mahina) */
    fun clients(c: Context): List<Triple<String, Int, String>> =
        (c.filesDir.listFiles { f -> f.name.startsWith("r1_client_") } ?: emptyArray()).mapNotNull { f ->
            try {
                val o = JSONObject(f.readText())
                Triple(o.optString("gstin"), o.optJSONArray("invs")?.length() ?: 0, o.optString("fp"))
            } catch (e: Exception) { null }
        }.sortedBy { it.first }

    /** Doosre client pe jaana: abhi wala sambhal kar, us client ka return kholna (na ho to naya) */
    fun switchTo(c: Context, current: R1, gstin: String): R1 {
        save(c, current)
        val f = clientFile(c, gstin)
        val r = if (gstin.isNotEmpty() && f.exists()) try {
            r1File(c).writeText(f.readText()); load(c)
        } catch (e: Exception) { R1(gstin = gstin) } else R1(gstin = gstin)
        save(c, r)
        return r
    }

    fun deleteClient(c: Context, gstin: String) { clientFile(c, gstin).delete() }

    // ---------------- Bill padhna ----------------

    private val MONEY = Regex("(?:\\d{1,3}(?:,\\d{2,3})+|\\d+)\\.\\d{2}\\b")
    const val DATE_RX = "(\\d{1,2}[-/. ](?:\\d{1,2}|[A-Za-z]{3,9})[-/. ,]+\\d{2,4})"
    private val IC = setOf(RegexOption.IGNORE_CASE)

    /**
     * Client defaults for bills that do not show them (handwritten bills): fills a missing HSN and,
     * where the tax was worked out from the total, works it out again at the client's rate.
     */
    fun applyDefaults(v: Inv, hsn: String, rate: Double, own: String) {
        if (hsn.isNotBlank()) v.lines.filter { !Regex("^\\d{4,8}$").matches(it.hsn) }.forEach { it.hsn = hsn }
        val inferred = v.notes.contains("Tax not shown")
        // a line with an HSN already has its rate from the item (Gemini or the HSN list): leave it
        if (inferred && v.lines.size == 1 && v.value > 0 && !Regex("^\\d{4,8}$").matches(v.lines[0].hsn)) {
            val l = v.lines[0]
            val r = nearRate(rate)
            val base = r2((v.value - v.other) / (1 + r / 100))
            val tt = r2(v.value - v.other - base)
            l.rt = r; l.txval = base
            if (l.iamt > 0) { l.iamt = tt } else { l.camt = r2(tt / 2); l.samt = r2(tt - r2(tt / 2)) }
        }
        v.notes = v.notes.split(" • ").filter { it.isNotBlank() }
            .filterNot { hsn.isNotBlank() && it.startsWith("HSN/SAC") }
            .map { if (it.startsWith("Tax not shown") && v.lines.size == 1) "Tax not shown on the bill: worked out at ${numStr(v.lines[0].rt)}% from the total (tax-inclusive), check the rate" else it }
            .joinToString(" • ")
    }

    /** Fills an invoice from a Gemini/Claude JSON reply (fields left empty in the reply keep what was read offline) */
    fun mergeAi(v: Inv, o: org.json.JSONObject, own: String) {
        fun str(k: String) = o.optString(k, "").trim().takeIf { it.isNotEmpty() && it != "null" }
        fun numOf(j: org.json.JSONObject, k: String) =
            j.optString(k, "").replace(",", "").replace("₹", "").trim().toDoubleOrNull() ?: 0.0
        str("supplier_gstin")?.uppercase()?.replace(" ", "")?.takeIf { gstinOk(it) }?.let { v.seller = it }
        str("recipient_gstin")?.uppercase()?.replace(" ", "")?.takeIf { gstinOk(it) }?.let { v.buyer = it }
        str("recipient_name")?.let { v.party = it.take(40) }
        str("invoice_no")?.takeIf { Regex("^[A-Za-z0-9/-]{1,16}$").matches(it) }?.let { v.inum = it }
        str("invoice_date")?.let { normDate(it) }?.takeIf { dateOk(it) }?.let { v.idt = it }
        val home = own.ifEmpty { v.seller }.take(2)
        str("place_of_supply_state_code")?.filter { it.isDigit() }?.padStart(2, '0')?.takeIf { STATES.containsKey(it) }?.let { v.pos = it }
        if (v.pos.isBlank()) v.pos = if (v.buyer.length == 15) v.buyer.take(2) else home
        val oldHsn = v.lines.firstOrNull()?.hsn ?: ""
        val oldRate = v.lines.firstOrNull()?.rt ?: 18.0
        val arr = o.optJSONArray("items") ?: org.json.JSONArray()
        val lines = (0 until arr.length()).map { arr.getJSONObject(it) }.map { j ->
            val r = numOf(j, "gst_rate_percent")
            Line(
                hsn = j.optString("hsn", "").filter { it.isDigit() }.take(8).ifEmpty { oldHsn },
                desc = j.optString("description", "").trim().take(60),
                qty = numOf(j, "qty"), rt = if (r > 0) nearRate(r) else oldRate,
                txval = numOf(j, "taxable_value"),
                iamt = numOf(j, "igst"), camt = numOf(j, "cgst"), samt = numOf(j, "sgst")
            )
        }.filter { it.txval > 0 || it.desc.isNotBlank() }
        val total = numOf(o, "invoice_total")
        val other = numOf(o, "other_charges")
        if (lines.isNotEmpty()) { v.lines.clear(); v.lines.addAll(lines) }
        if (total > 0) v.value = r2(total)
        v.other = r2(other)
        val intra = v.pos == home
        fun setTax(l: Line) {
            val t = r2(l.txval * l.rt / 100)
            if (intra) { l.camt = r2(t / 2); l.samt = r2(t - r2(t / 2)); l.iamt = 0.0 } else { l.iamt = t; l.camt = 0.0; l.samt = 0.0 }
        }
        val taxShown = o.optBoolean("tax_shown_on_bill", true)
        if (!taxShown && total > 0 && v.lines.isNotEmpty()) {
            // only a total on the bill: it is tax-inclusive, shared over items by their amounts
            val base = total - other
            val w = v.lines.map { maxOf(it.txval, 0.0) }
            val wSum = w.sum()
            v.lines.forEachIndexed { i, l ->
                val share = if (wSum > 0) base * w[i] / wSum else base / v.lines.size
                l.txval = r2(share / (1 + l.rt / 100)); setTax(l)
            }
        } else v.lines.filter { it.iamt + it.camt + it.samt == 0.0 && it.txval > 0 }.forEach(::setTax)
        if (v.value == 0.0) v.value = r2(v.txval() + v.tax() + v.other)
        v.calc = ""
        v.notes = "Read by Gemini from the photo: please compare with the bill before saving" +
            if (!taxShown) " • Tax not shown on the bill: worked out from the total (tax-inclusive), check the rate" else ""
    }

    /** Total written by hand: OCR often reads 0 as o/O and 1 as l/I/| */
    fun handTotal(lines: List<String>): Double? {
        fun amount(s: String): Double? = Regex("[0-9oOlI|,.]{3,}").findAll(s)
            .map { it.value.trim('.', ',') }
            .filter { v -> v.count { it.isDigit() } >= 2 }
            .mapNotNull { v -> v.replace(Regex("[oO]"), "0").replace(Regex("[lI|]"), "1").replace(",", "").toDoubleOrNull() }
            .filter { it >= 10 }.lastOrNull()
        for (label in listOf(Regex("grand\\s*total", IC), Regex("^\\s*total\\b", IC))) {
            val i = lines.indexOfLast { label.containsMatchIn(it) }
            if (i < 0) continue
            val after = label.find(lines[i])!!.range.last + 1
            amount(lines[i].substring(after))?.let { return it }
            for (k in i + 1..minOf(i + 2, lines.size - 1)) {
                if (Regex("[A-Za-z]{4,}").containsMatchIn(lines[k])) break
                amount(lines[k])?.let { return it }
            }
        }
        return null
    }

    private fun num(s: String) = s.replace(",", "").toDoubleOrNull() ?: 0.0

    fun normDate(v0: String): String {
        // Hindi / other digits → 0-9, any separators allowed ("1 11 2026", "1/11/26", "01.11.2026", "01112026")
        val v1 = v0.map { ch -> if (Character.isDigit(ch)) ('0' + Character.getNumericValue(ch)) else ch }.joinToString("").trim()
        looseDate(v1)?.let { return it }
        val v = v1
        Regex("^(\\d{1,2})[-/. ](\\d{1,2})[-/. ](\\d{2,4})").find(v)?.let { m ->
            val (d, mo, y) = m.destructured
            return d.padStart(2, '0') + "-" + mo.padStart(2, '0') + "-" + (if (y.length == 2) "20$y" else y)
        }
        Regex("^(\\d{1,2})[-/. ]([A-Za-z]{3,9})[-/. ,]+(\\d{2,4})").find(v)?.let { m ->
            val mo = MONS[m.groupValues[2].take(3).lowercase()] ?: return v
            val y = m.groupValues[3]
            return m.groupValues[1].padStart(2, '0') + "-" + mo.toString().padStart(2, '0') + "-" +
                (if (y.length == 2) "20$y" else y)
        }
        Regex("^(\\d{4})-(\\d{2})-(\\d{2})").find(v)?.let {
            return "${it.groupValues[3]}-${it.groupValues[2]}-${it.groupValues[1]}"
        }
        return v
    }

    private fun looseDate(v: String): String? {
        if (v.any { it.isLetter() }) return null
        val g = Regex("\\d+").findAll(v).map { it.value }.toList()
        val (d, m, y) = when {
            g.size == 3 && g[0].length <= 2 && g[1].length <= 2 && (g[2].length == 2 || g[2].length == 4) -> Triple(g[0], g[1], g[2])
            g.size == 3 && g[0].length == 4 -> Triple(g[2], g[1], g[0])
            g.size == 1 && g[0].length == 8 -> Triple(g[0].substring(0, 2), g[0].substring(2, 4), g[0].substring(4))
            g.size == 1 && g[0].length == 6 -> Triple(g[0].substring(0, 2), g[0].substring(2, 4), g[0].substring(4))
            else -> return null
        }
        val out = d.padStart(2, '0') + "-" + m.padStart(2, '0') + "-" + (if (y.length == 2) "20$y" else y)
        return if (dateOk(out)) out else null
    }

    /**
     * Rules that hold for a batch of one supplier's sales bills, so the user does not have to correct them by hand:
     * 1. One supplier: a missing or slightly misread supplier GSTIN takes the batch's GSTIN.
     * 2. Recipient GSTIN equal to the supplier's is a misread (B2C bill) and is cleared.
     * 3. Invoice numbers run in page order: a number that breaks the series between two neighbours is corrected.
     * 4. The same bill scanned twice (same number, value and date) is kept once.
     * 5. Dates: no future dates; a date far from the rest is misread; missing dates come from neighbouring numbers;
     *    a later-numbered bill cannot be dated before an earlier one.
     * 6. Place of supply: recipient's state when a GSTIN is known, otherwise the supplier's state.
     * Every change is written on the invoice ("please check"), nothing is changed silently.
     */
    fun batchChecks(all: List<Inv>, own: String, skipped: MutableList<String>): List<Inv> {
        fun note(v: Inv, s: String) { if (!v.notes.contains(s)) v.notes = (v.notes.split(" • ").filter { it.isNotBlank() } + s).joinToString(" • ") }
        fun diff(a: String, b: String) = if (a.length != b.length) 99 else a.indices.count { a[it] != b[it] }

        // 1. supplier GSTIN
        val main = own.uppercase().takeIf { gstinOk(it) }
            ?: all.map { it.seller.uppercase() }.filter { gstinOk(it) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        if (main != null) for (v in all) {
            val s = v.seller.uppercase()
            if (s == main) continue
            if (s.isBlank() || !gstinOk(s) || diff(s, main) <= 2) {
                if (s.isNotBlank()) note(v, "Supplier GSTIN read as $s: set to $main like the other bills")
                v.seller = main
            }
        }
        // 2. recipient = supplier is a misread
        for (v in all) if (v.buyer.isNotBlank() && v.buyer.equals(v.seller, true)) v.buyer = ""

        // 4. duplicates (same bill twice)
        val seen = HashSet<String>()
        val invs = all.filter { v ->
            val k = v.inum.uppercase() + "|" + v.value + "|" + v.idt
            if (v.inum.isBlank() || seen.add(k)) true else { skipped += "${v.inum}: same bill appears twice, kept once"; false }
        }

        // 3. number series in page order
        fun num(n: String) = Regex("^(.*?)(\\d{1,9})$").find(n.trim())?.let { it.groupValues[1] to it.groupValues[2].toLong() }
        for (i in 1 until invs.size - 1) {
            val p = num(invs[i - 1].inum) ?: continue
            val q = num(invs[i + 1].inum) ?: continue
            if (p.first != q.first || q.second - p.second != 2L) continue
            val want = p.first + (p.second + 1)
            val cur = invs[i].inum.trim()
            if (cur != want) {
                note(invs[i], if (cur.isBlank()) "Invoice number not readable: set to $want from the bills before and after"
                    else "Invoice number read as $cur: set to $want from the bills before and after")
                invs[i].inum = want
            }
        }

        // 5. dates
        val today = java.util.Calendar.getInstance().let { it.get(java.util.Calendar.YEAR) * 372 + (it.get(java.util.Calendar.MONTH) + 1) * 31 + it.get(java.util.Calendar.DAY_OF_MONTH) }
        fun day(d: String) = d.substring(6).toInt() * 372 + d.substring(3, 5).toInt() * 31 + d.substring(0, 2).toInt()
        for (v in invs) if (plausibleDate(v.idt) && day(v.idt) > today) { note(v, "Date read as ${v.idt} is in the future"); v.idt = "" }
        fillDates(invs)
        val ordered = invs.mapNotNull { v -> num(v.inum)?.let { Triple(it.first, it.second, v) } }
            .groupBy { it.first }.values.map { g -> g.sortedBy { it.second }.map { it.third } }
        for (g in ordered) for (i in 1 until g.size) {
            val a = g[i - 1]; val v = g[i]
            if (!plausibleDate(a.idt) || !plausibleDate(v.idt)) continue
            if (day(v.idt) < day(a.idt)) {
                val next = g.getOrNull(i + 1)?.idt
                if (next == null || !plausibleDate(next) || day(next) >= day(a.idt)) {
                    note(v, "Date read as ${v.idt} is before bill ${a.inum} (${a.idt}): set to ${a.idt}, please check")
                    v.idt = a.idt
                }
            }
        }

        // 6. place of supply
        for (v in invs) if (v.pos.isBlank() || !STATES.containsKey(v.pos)) {
            v.pos = if (gstinOk(v.buyer)) v.buyer.take(2) else (v.seller.ifBlank { own }).take(2)
        }
        return invs
    }

    /**
     * Bills of one PDF / batch run in number order, so their dates do too.
     * A date that is far from the rest is treated as misread; a missing date is taken from the
     * neighbouring invoice numbers (same date before and after → that date, else the previous one).
     * Each filled date is noted on the invoice for checking.
     */
    fun fillDates(invs: List<Inv>) {
        fun day(d: String) = d.substring(6).toInt() * 372 + d.substring(3, 5).toInt() * 31 + d.substring(0, 2).toInt()
        fun parts(n: String): Pair<String, Long>? = Regex("^(.*?)(\\d+)$").find(n.trim())?.let { it.groupValues[1].uppercase() to (it.groupValues[2].takeLast(12).toLongOrNull() ?: return null) }
        fun note(v: Inv, s: String) { v.notes = (v.notes.split(" • ").filter { it.isNotBlank() } + s).joinToString(" • ") }

        val dated = invs.filter { plausibleDate(it.idt) }
        if (dated.size >= 3) {
            val days = dated.map { day(it.idt) }.sorted()
            val median = days[days.size / 2]
            for (v in dated) if (kotlin.math.abs(day(v.idt) - median) > 90) {
                note(v, "Date read as ${v.idt} does not match the other bills")
                v.idt = ""
            }
        }
        val good = invs.filter { plausibleDate(it.idt) }
        if (good.isEmpty()) return
        val common = good.groupingBy { it.idt }.eachCount().maxByOrNull { it.value }?.key
        for (v in invs) {
            if (plausibleDate(v.idt)) continue
            val p = parts(v.inum)
            val same = if (p == null) emptyList() else good.mapNotNull { g -> parts(g.inum)?.takeIf { it.first == p.first }?.let { it.second to g } }
            val prev = p?.let { same.filter { it.first < p.second }.maxByOrNull { it.first }?.second }
            val next = p?.let { same.filter { it.first > p.second }.minByOrNull { it.first }?.second }
            val (d, from) = when {
                prev != null && next != null && prev.idt == next.idt -> prev.idt to "invoices ${prev.inum} and ${next.inum}"
                prev != null -> prev.idt to "invoice ${prev.inum}"
                next != null -> next.idt to "invoice ${next.inum}"
                common != null -> common to "most bills in this batch"
                else -> continue
            }
            v.idt = d
            note(v, "Date not readable on the bill: taken as $d from $from, please check")
        }
    }

    /** A valid date within the last three years or next year; anything else is treated as unread */
    fun plausibleDate(d: String): Boolean {
        if (!dateOk(d)) return false
        val y = d.substring(6).toInt()
        val now = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        return y in (now - 3)..(now + 1)
    }

    fun dateOk(d: String) = Regex("^(0[1-9]|[12]\\d|3[01])-(0[1-9]|1[0-2])-20\\d{2}$").matches(d)

    fun normUqc(u0: String): String {
        val u = u0.uppercase().trim().split(Regex("[-\\s]"))[0].replace(".", "")
        val al = mapOf(
            "BAGS" to "BAG", "BOTTLES" to "BTL", "CARTONS" to "CTN", "ROLLS" to "ROL", "PKT" to "PAC",
            "PACKETS" to "PAC", "TONNES" to "TON", "QUINTAL" to "QTL", "QNTL" to "QTL", "SQFT" to "SQF",
            "PIECES" to "PCS", "PIECE" to "PCS", "PC" to "PCS", "NO" to "NOS", "NUMBERS" to "NOS", "KG" to "KGS",
            "KILOGRAMS" to "KGS", "MT" to "MTS", "TONNE" to "TON", "LITRE" to "LTR", "LTRS" to "LTR",
            "BOXES" to "BOX", "PAIR" to "PRS", "SETS" to "SET", "UNITS" to "UNT", "DOZEN" to "DOZ", "GM" to "GMS",
            "GRAMS" to "GMS", "MTRS" to "MTR", "METER" to "MTR"
        )
        val v = al[u] ?: u
        return if (v in UQC) v else if (v.isEmpty()) "NOS" else "OTH"
    }

    fun findInum(t: String): String {
        val m = Regex(
            "(?:invoice|inv|bill)\\.?\\s*(?:no|number|num|#)\\.?\\s*[:\\-]?\\s*([A-Za-z0-9][A-Za-z0-9/\\-_.]{0,24})", IC
        ).find(t) ?: return ""
        val v = m.groupValues[1].trimEnd('.', ',', '-')
        // unreadable (e.g. handwritten) numbers are left blank rather than filled with garbage
        return if (v.any { it.isDigit() } && Regex("^[A-Za-z0-9/-]{1,16}$").matches(v)) v else ""
    }

    /**
     * Bill ka text padh kar jitna mil sake utna bharta hai.
     * Jo nahi mila wo "notes" me likhta hai, taaki check screen pe user bhar de.
     */
    fun parse(text: String, own: String, defaultRate: Double = 18.0): Inv {
        val t = text.replace(Regex("₹|Rs\\.?|INR"), " ").replace('\t', ' ')
        val lines = t.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val inv = Inv(text = t)
        val notes = mutableListOf<String>()
        val ownU = own.uppercase()

        val gs = findGstins(t)
        inv.seller = if (ownU.isNotEmpty() && ownU in gs) ownU else gs.firstOrNull() ?: ""
        inv.buyer = gs.firstOrNull { it != inv.seller } ?: ""

        inv.inum = findInum(t)
        val dm = Regex("(?:invoice|inv|bill)\\.?\\s*date\\s*[:\\-]?\\s*$DATE_RX", IC).find(t)
            ?: Regex("\\bdated?\\s*[:\\-]?\\s*$DATE_RX", IC).find(t)
            ?: Regex(DATE_RX).find(t)
        inv.idt = dm?.let { normDate(it.groupValues[1]) }?.takeIf { plausibleDate(it) } ?: ""

        fun amtOn(rx: Regex): Double? {
            var v: Double? = null
            for (l in lines) {
                val mm = rx.find(l) ?: continue
                val ms = MONEY.findAll(l.substring(mm.range.last + 1)).toList()
                if (ms.isNotEmpty()) v = num(ms.last().value)
            }
            return v
        }

        var tx = amtOn(Regex("sub\\s*-?\\s*total|taxable\\s*(?:value|amount|amt)|total\\s*taxable|total\\s*before\\s*tax|assessable\\s*value", IC))
        val cg = amtOn(Regex("\\bcgst\\b(?!.*\\bsgst\\b)", IC)) ?: 0.0
        val sg = amtOn(Regex("\\b(?:sgst|utgst)\\b(?!.*\\bcgst\\b)", IC)) ?: 0.0
        val ig = amtOn(Regex("\\bigst\\b", IC)) ?: 0.0
        val cs = amtOn(Regex("\\bcess\\b", IC)) ?: 0.0
        val totRx = Regex("(?:grand|invoice|net|bill)\\s*total|total\\s*(?:invoice\\s*)?(?:amount|value)|amount\\s*payable|total\\s*amt|^total\\b", IC)
        var tot = amtOn(totRx) ?: handTotal(lines)
        val tax = cg + sg + ig + cs

        // Tax ke baad aur Grand Total se pehle: freight, packing, round off, discount jaisi rakam
        var adj = 0.0
        val adjNames = LinkedHashSet<String>()
        val lastTax = lines.indexOfLast {
            Regex("\\b(cgst|sgst|utgst|igst|cess)\\b", IC).containsMatchIn(it) && MONEY.containsMatchIn(it)
        }
        if (lastTax >= 0) for (k in lastTax + 1 until lines.size) {
            val l = lines[k]
            if (totRx.containsMatchIn(l)) break
            val ms = MONEY.findAll(l).toList()
            if (ms.isEmpty()) continue
            val a = num(ms.last().value)
            when {
                Regex("round", IC).containsMatchIn(l) -> {
                    adj += if (Regex("less|\\(-\\)|-\\s*[\\d.]", IC).containsMatchIn(l)) -a else a
                    adjNames += "round off"
                }
                Regex("^\\s*less\\b|discount|\\bdisc\\b|\\(-\\)|^\\s*-", IC).containsMatchIn(l) -> {
                    adj -= a; adjNames += "discount"
                }
                Regex("freight|cartage|carriage|transport|bhada|packing|forwarding|loading|unloading|labour|hammali|insurance|courier|delivery|tcs|charge|^\\s*add\\b|\\(\\+\\)", IC).containsMatchIn(l) -> {
                    adj += a
                    adjNames += Regex("freight|cartage|carriage|transport|bhada|packing|forwarding|loading|unloading|labour|hammali|insurance|courier|delivery|tcs", IC)
                        .find(l)?.value?.lowercase() ?: "extra charge"
                }
            }
        }
        inv.other = r2(adj)
        inv.otherLabel = adjNames.joinToString(", ")
        if (tx == null && tot != null) tx = r2(tot - tax - adj)
        if (tot == null && tx != null) tot = r2(tx + tax + adj)

        val pct = { rx: Regex -> rx.find(t)?.groupValues?.get(1)?.toDoubleOrNull() }
        var rt = if (ig > 0) pct(Regex("\\bigst\\b[^%\\n]{0,12}?(\\d+(?:\\.\\d+)?)\\s*%", IC)) ?: 0.0
        else (pct(Regex("\\bcgst\\b[^%\\n]{0,12}?(\\d+(?:\\.\\d+)?)\\s*%", IC)) ?: 0.0) * 2
        if (rt == 0.0 && tax > 0 && (tx ?: 0.0) > 0) rt = (cg + sg + ig) / tx!! * 100
        // no tax shown at all (common on handwritten bills): use the client's usual rate
        if (rt == 0.0 && tax == 0.0) rt = defaultRate
        rt = nearRate(rt)

        // Rate-wise tax table (Busy/Tally): "Tax Rate | Taxable | CGST | SGST | Total" ke neeche "5% ..." "18% ..."
        // index: 0 taxable, 1 igst, 2 cgst, 3 sgst, 4 cess
        val groups = LinkedHashMap<Double, DoubleArray>()
        run {
            val hi = lines.indexOfFirst { Regex("taxable", IC).containsMatchIn(it) && Regex("\\b(cgst|igst)\\b", IC).containsMatchIn(it) }
            if (hi < 0) return@run
            val h = lines[hi].lowercase()
            val cols = listOf(
                0 to Regex("taxable"), 2 to Regex("\\bcgst"), 3 to Regex("\\b(sgst|utgst)"),
                1 to Regex("\\bigst"), 4 to Regex("\\bcess"), -1 to Regex("total\\s*tax|tax\\s*amount|total")
            ).mapNotNull { (k, r) -> r.find(h)?.let { k to it.range.first } }.sortedBy { it.second }.map { it.first }
            for (k in hi + 1 until minOf(lines.size, hi + 10)) {
                val m = Regex("^\\s*(\\d+(?:\\.\\d+)?)\\s*%\\s+(.*)$").find(lines[k]) ?: break
                val vs = MONEY.findAll(m.groupValues[2]).map { num(it.value) }.toList()
                if (vs.size < 2) break
                val r = nearRate(m.groupValues[1].toDouble())
                val g = groups.getOrPut(r) { DoubleArray(5) }
                cols.forEachIndexed { j, c -> if (c >= 0 && j < vs.size) g[c] = r2(g[c] + vs[j]) }
            }
            // jaanch: har rate ka tax rate ke hisaab se ho, warna table pe bharosa mat karo
            if (groups.any { (r, g) -> abs(g[0] * r / 100 - (g[1] + g[2] + g[3])) > max(1.5, g[0] * 0.003) }) groups.clear()
        }
        // Bill shows only a total and no tax (typical handwritten bill): treat the total as tax-inclusive
        if (groups.isEmpty() && tax == 0.0 && (tot ?: 0.0) > 0 && rt > 0) {
            val home = ownU.ifEmpty { inv.seller }.take(2)
            val intra = inv.buyer.isEmpty() || inv.buyer.take(2) == home
            val base = r2((tot!! - adj) / (1 + rt / 100))
            val tt = r2(tot!! - adj - base)
            tx = base
            groups[rt] = if (intra) doubleArrayOf(base, 0.0, r2(tt / 2), r2(tt - r2(tt / 2)), 0.0)
            else doubleArrayOf(base, tt, 0.0, 0.0, 0.0)
            notes += "Tax not shown on the bill: worked out at ${numStr(rt)}% from the total (tax-inclusive), check the rate"
        }
        if (groups.isEmpty()) groups[rt] = doubleArrayOf(tx ?: 0.0, ig, cg, sg, cs)
        else if (tx == null || groups.size > 1) tx = r2(groups.values.sumOf { it[0] })

        // Items: "1. Naam ... HSN qty unit ... amount"
        class It(val name: String, val hsn: String, val qty: Double, val uqc: String, val w: Double, var rt: Double?)
        val items = mutableListOf<It>()
        val irx = Regex("^\\s*\\d{1,3}[.)]?\\s+(.+?)\\s+(\\d{4}|\\d{6}|\\d{8})\\b(?:\\s+(\\d+(?:\\.\\d+)?)\\s*([A-Za-z][A-Za-z.]{0,9})?)?")
        for (l in lines) {
            val m = irx.find(l) ?: continue
            val ms = MONEY.findAll(l).toList()
            if (ms.isEmpty()) continue
            // item ki line me rate: "18%" ya "9% 9%"
            val ps = Regex("(\\d+(?:\\.\\d+)?)\\s*%").findAll(l).mapNotNull { it.groupValues[1].toDoubleOrNull() }.filter { it > 0 }.toList()
            val lr = when {
                ps.size >= 2 && ps[0] == ps[1] && groups.containsKey(ps[0] * 2) -> ps[0] * 2
                else -> ps.firstOrNull { groups.containsKey(it) }
            }
            items += It(
                m.groupValues[1].trim().take(60), m.groupValues[2], m.groupValues[3].toDoubleOrNull() ?: 0.0,
                normUqc(m.groupValues[4]), num(ms.last().value), lr
            )
        }
        // bina rate wale item: ek hi rate ho to wahi, warna jis rate ka taxable item ki rakam se mile
        for (item in items.filter { x -> x.rt == null }) {
            item.rt = if (groups.size == 1) groups.keys.first()
            else groups.entries.firstOrNull { (r, g) -> abs(g[0] - item.w) <= 1.0 && items.none { o -> o.rt == r } }?.key
        }

        // har rate ka taxable/tax us rate ke items me line rakam ke anupaat me baantna
        for ((r, g) in groups) {
            var its = items.filter { it.rt == r }
            if (its.isEmpty()) {
                val h = if (groups.size == 1)
                    Regex("\\b(?:hsn|sac)(?:\\s*/\\s*sac)?(?:\\s*code)?\\s*[:\\-]?\\s*(\\d{4,8})\\b", IC).find(t)?.groupValues?.get(1) ?: ""
                else ""
                its = listOf(It("", h, 0.0, "NOS", g[0], r))
            }
            val anyW = its.sumOf { it.w } > 0
            val wSum = if (anyW) its.sumOf { it.w } else its.size.toDouble()
            val acc = DoubleArray(5)
            its.forEachIndexed { k, item ->
                val f = (if (anyW) item.w else 1.0) / wSum
                val last = k == its.size - 1
                val v = DoubleArray(5) { q -> if (last) r2(g[q] - acc[q]) else r2(g[q] * f) }
                for (q in 0 until 5) acc[q] = r2(acc[q] + v[q])
                inv.lines += Line(item.hsn, item.name, item.uqc, item.qty, r, v[0], v[1], v[2], v[3], v[4])
            }
        }
        val txv = tx ?: 0.0

        // Credit / debit note, challan, quotation — ye sale invoice nahi
        val head = lines.take(15).joinToString(" ")
        inv.kind = when {
            Regex("credit\\s*note", IC).containsMatchIn(head) -> "Credit note"
            Regex("debit\\s*note", IC).containsMatchIn(head) -> "Debit note"
            Regex("delivery\\s*challan|quotation|proforma|pro-forma|estimate\\b|purchase\\s*order", IC).containsMatchIn(head) -> "Challan / quotation"
            else -> ""
        }
        inv.rcm = Regex("reverse\\s*charge\\s*(?:applicable)?\\s*[:\\-]?\\s*(y|yes)\\b", IC).containsMatchIn(t)

        // Recipient name: after "Billed to / Bill to / Buyer / M/S"
        lines.indexOfFirst { Regex("^(billed\\s*to|bill\\s*to|buyer|sold\\s*to|customer|m\\s*/\\s*s)\\b", IC).containsMatchIn(it) }.takeIf { it >= 0 }?.let { i ->
            val same = lines[i].replace(Regex("^(billed\\s*to|bill\\s*to|buyer|sold\\s*to|customer|m\\s*/\\s*s)\\s*[:.\\-]*", IC), "")
                .replace(Regex("(shipped|ship)\\s*to.*", IC), "").trim()
            val nm = (if (same.length > 2) same else lines.getOrNull(i + 1) ?: "").replace(Regex("\\.{2,}"), " ").trim()
            // Billed to / Shipped to on one line repeats the name
            val dup = nm.length > 6 && nm.length % 2 == 1 && nm.substring(0, nm.length / 2).trim() == nm.substring(nm.length / 2 + 1).trim()
            val name = (if (dup) nm.substring(0, nm.length / 2) else nm).trim().take(40)
            val letters = name.count { it.isLetter() || it == ' ' || it == '&' }
            val labels = Regex("gstin|mob|address|transport|invoice|date|phone|state", IC)
            // keep only names that read like names; unreadable handwriting is left blank
            if (name.length >= 3 && letters >= name.length * 0.8 && !labels.containsMatchIn(name)) inv.party = name
        }

        // Place of supply
        val pm = Regex("(?:place\\s*of\\s*supply|state\\s*code)\\s*[:\\-(]*\\s*(\\d{2})\\b", IC).find(t)
        inv.pos = pm?.groupValues?.get(1)?.takeIf { STATES.containsKey(it) } ?: run {
            val l = lines.firstOrNull { Regex("place\\s*of\\s*supply", IC).containsMatchIn(it) }
            STATES.entries.firstOrNull { e -> l != null && l.contains(e.value, true) }?.key
        } ?: (inv.buyer.ifEmpty { inv.seller }).take(2)
        inv.value = r2(tot ?: 0.0)

        if (inv.seller.isEmpty()) notes += "Seller GSTIN not found"
        if (inv.inum.isEmpty()) notes += "Invoice number not found"
        if (!dateOk(inv.idt)) notes += "Invoice date not found"
        if (txv == 0.0) notes += "Taxable value not found"
        if (inv.lines.any { !Regex("^\\d{4,8}$").matches(it.hsn) }) notes += "HSN/SAC code not found"
        inv.notes = notes.joinToString(" • ")
        return inv
    }

    /**
     * Kai pages: naya invoice number aane pe naya bill, bina number wala page pichhle bill ka hissa.
     */
    fun parsePages(pages: List<String>, own: String, srcs: List<String> = emptyList(), defaultRate: Double = 18.0): List<Inv> {
        val groups = mutableListOf<StringBuilder>()
        val first = mutableListOf<Int>()
        var cur = ""
        pages.forEachIndexed { i, p ->
            val n = findInum(p)
            // every page that looks like a new invoice (or has its own heading) starts a new bill
            val fresh = groups.isEmpty() || (n.isNotEmpty() && n != cur) ||
                (n.isEmpty() && Regex("tax\\s*/?\\s*sel+\\s*invoice|tax\\s*invoice|invoice\\s*no", IC).containsMatchIn(p))
            if (fresh) {
                groups += StringBuilder(p)
                first += i
                cur = n
            } else {
                groups.last().append('\n').append(p)
            }
        }
        return groups.mapIndexed { k, g ->
            parse(g.toString(), own, defaultRate).also { it.src = srcs.getOrNull(first[k]) ?: "" }
        }
    }

    // ---------------- Jaanch ----------------

    fun invProblems(v: Inv, own: String): List<String> {
        val p = mutableListOf<String>()
        if (v.inum.isBlank()) p += "Invoice number is missing"
        if (v.inum.length > 16) p += "Invoice number exceeds 16 characters"
        if (v.inum.isNotBlank() && !Regex("^[A-Za-z0-9/-]+$").matches(v.inum)) p += "Invoice number may contain only letters, digits, / and - (no spaces or dots)"
        if (!dateOk(v.idt)) p += "Invoice date must be in dd-mm-yyyy format"
        if (!STATES.containsKey(v.pos)) p += "Place of supply (state code) is invalid"
        if (v.buyer.isNotBlank() && !gstinOk(v.buyer)) p += "Recipient GSTIN is invalid (leave blank for B2C)"
        if (own.isNotEmpty() && v.seller.isNotBlank() && !v.seller.equals(own, true)) p += "Invoice does not appear to belong to your GSTIN (${v.seller})"
        if (v.lines.isEmpty()) p += "No line items"
        val intra = v.pos == own.take(2)
        v.lines.forEachIndexed { i, l ->
            val n = "Item ${i + 1}"
            if (!Regex("^\\d{4,8}$").matches(l.hsn)) p += "$n: HSN/SAC must be 4 to 8 digits"
            if (l.txval <= 0) p += "$n: taxable value is missing"
            if (RATES.none { it == l.rt }) p += "$n: ${l.rt}% is not a valid GST rate"
            if (own.isNotEmpty() && l.rt > 0) {
                if (intra && l.iamt > 0) p += "$n: intra-state supply must carry CGST + SGST, not IGST"
                if (!intra && (l.camt > 0 || l.samt > 0)) p += "$n: inter-state supply must carry IGST"
            }
            val want = l.txval * l.rt / 100
            if (abs(want - (l.iamt + l.camt + l.samt)) > max(1.5, l.txval * 0.002)) p += "$n: tax amount does not match the rate"
        }
        val tot = v.txval() + v.tax() + v.other
        if (v.value > 0 && v.lines.isNotEmpty() && abs(tot - v.value) > 1.0)
            p += "Taxable + tax" + (if (v.other != 0.0) " + other charges" else "") +
                " (${money(tot)}) does not match invoice value (${money(v.value)})"
        return p
    }

    /**
     * Bill ka hisaab jaanchta hai. Galat ho to bill value (invoice value) ko sahi maan kar
     * taxable aur CGST/SGST/IGST dobara nikalta hai, aur kya badla uska sandesh deta hai.
     * Sab sahi ho to null.
     */
    fun fixCalc(v: Inv, own: String): String? {
        if (v.lines.isEmpty()) return null
        // nothing was read (no taxable value and no invoice value): there is nothing to correct
        if (v.txval() <= 0 && v.value <= 0) return null
        val home = own.ifEmpty { v.seller }.take(2)
        val intra = if (STATES.containsKey(home) && STATES.containsKey(v.pos)) v.pos == home
        else v.lines.any { it.camt > 0 || it.samt > 0 }
        val t = v.txval()
        val gst = v.lines.sumOf { it.iamt + it.camt + it.samt }
        val cess = v.lines.sumOf { it.csamt }
        val want = v.lines.sumOf { it.txval * it.rt / 100 }
        val tol = max(1.0, t * 0.001)

        val typeWrong = v.lines.any { it.rt > 0 && (if (intra) it.iamt > 0 else it.camt > 0 || it.samt > 0) }
        val taxWrong = t > 0 && abs(gst - want) > tol
        val gap = r2(v.value - (t + gst + cess + v.other))

        // Taxable aur tax aapas me sahi hain, sirf bill value me farq hai:
        // ye freight / packing / round off / discount jaisi rakam hai, galti nahi.
        if (t > 0 && !taxWrong && !typeWrong) {
            if (v.value > 0 && abs(gap) > 1.0) {
                v.other = r2(v.other + gap)
                v.otherLabel = if (v.otherLabel.isBlank())
                    (if (gap > 0) "Freight / other charges" else "Discount") + " (derived from invoice value)"
                else v.otherLabel + " + balance"
            }
            return null
        }
        val totalWrong = v.value > 0 && abs(gap) > 1.0

        val why = mutableListOf<String>()
        if (t <= 0) why += "taxable value was missing"
        else {
            if (totalWrong) why += "taxable value + tax (${money(t + gst + cess + v.other)}) did not match the invoice value (${money(v.value)})"
            if (taxWrong) why += "tax charged was ${money(gst)}; at the stated rate it should be ${money(want)}"
        }
        if (typeWrong) why += if (intra) "IGST was charged on an intra-state supply; CGST + SGST applies"
        else "CGST + SGST was charged on an inter-state supply; IGST applies"
        val before = "Taxable ${money(t)}, tax ${money(gst)}"

        // Bill value pakki maan kar taxable dobara nikalna (kai item ho to unke hisse ke anupaat me)
        if (v.value > 0 && (totalWrong || taxWrong || t <= 0)) {
            val n = v.lines.size
            val w = v.lines.map { if (t > 0) it.txval / t else 1.0 / n }
            val denom = v.lines.indices.sumOf { w[it] * (1 + v.lines[it].rt / 100) }
            val base = v.value - cess - v.other
            v.lines.forEachIndexed { i, l ->
                l.txval = if (i < n - 1) r2(base / denom * w[i]) else {
                    // aakhri item me bacha hua, taaki kul bill value theek baithe
                    val rest = base - v.lines.take(n - 1).sumOf { x -> x.txval * (1 + x.rt / 100) }
                    r2(rest / (1 + l.rt / 100))
                }
            }
        }
        for (l in v.lines) {
            if (intra) {
                val h = r2(l.txval * l.rt / 200)
                l.camt = h; l.samt = h; l.iamt = 0.0
            } else {
                l.iamt = r2(l.txval * l.rt / 100); l.camt = 0.0; l.samt = 0.0
            }
        }
        if (v.value <= 0) v.value = r2(v.txval() + v.tax() + v.other)
        val after = "Taxable ${money(v.txval())}, tax ${money(v.lines.sumOf { it.iamt + it.camt + it.samt })}"
        return "Reason: " + why.joinToString("; ") +
            ".\nCorrected: $before → $after" + if (v.value > 0) " (based on invoice value ${money(v.value)}" +
            (if (v.other != 0.0) ", excluding ${v.otherLabel.ifBlank { "other charges" }} ${money(v.other)})" else ")") else ""
    }

    // ---------------- JSON ----------------

    private fun obj(vararg p: Pair<String, Any?>): TreeMap<String, Any?> = TreeMap<String, Any?>().apply { p.forEach { put(it.first, it.second) } }

    private fun numStr(d: Double): String {
        val b = BigDecimal(d).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (b.signum() == 0) "0" else b.toPlainString()
    }

    private fun write(v: Any?): String = when (v) {
        null -> "null"
        is String -> JSONObject.quote(v)
        is Int, is Long -> v.toString()
        is Double -> numStr(v)
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { JSONObject.quote(it.key.toString()) + ":" + write(it.value) }
        is List<*> -> v.joinToString(",", "[", "]") { write(it) }
        else -> JSONObject.quote(v.toString())
    }

    /** CGST aur SGST me 1-2 paise ka farq ho to barabar */
    private fun eqCS(c: Double, s: Double): Pair<Double, Double> =
        if (c != 0.0 && s != 0.0 && c != s && abs(c - s) <= 0.05) r2((c + s) / 2).let { it to it } else c to s

    private fun taxObj(l: Line, intra: Boolean): TreeMap<String, Any?> {
        val o = obj("csamt" to r2(l.csamt))
        if (intra) {
            val e = eqCS(r2(l.camt), r2(l.samt))
            o["camt"] = e.first; o["samt"] = e.second
        } else o["iamt"] = r2(l.iamt)
        return o
    }

    private fun sum(ls: List<Line>) = Line(
        txval = ls.sumOf { it.txval }, iamt = ls.sumOf { it.iamt }, camt = ls.sumOf { it.camt },
        samt = ls.sumOf { it.samt }, csamt = ls.sumOf { it.csamt }
    )

    private fun dateKey(d: String) = Regex("^(\\d{2})-(\\d{2})-(\\d{4})$").find(d)?.let {
        it.groupValues[3] + it.groupValues[2] + it.groupValues[1]
    } ?: d

    private fun ascii(s: String) = s.replace("₹", "Rs ").replace(Regex("[^\\x20-\\x7E]"), "")
        .replace(Regex("\\s+"), " ").trim().take(30)

    private fun hsnArr(lines: List<Line>): List<TreeMap<String, Any?>> {
        val m = LinkedHashMap<String, Line>()
        for (l in lines) {
            val sv = l.hsn.startsWith("99")
            val u = if (sv) "NA" else if (l.uqc.isNotEmpty() && l.uqc != "NA") l.uqc else "OTH"
            val rt = nearRate(l.rt)
            val k = "${l.hsn}|$u|$rt"
            val o = m.getOrPut(k) { Line(hsn = l.hsn, desc = ascii(l.desc), uqc = u, qty = 0.0, rt = rt) }
            if (!sv) o.qty = r2(o.qty + l.qty)
            o.txval = r2(o.txval + l.txval); o.iamt = r2(o.iamt + l.iamt); o.camt = r2(o.camt + l.camt)
            o.samt = r2(o.samt + l.samt); o.csamt = r2(o.csamt + l.csamt)
        }
        return m.values.mapIndexed { i, o ->
            obj(
                "num" to i + 1, "hsn_sc" to o.hsn, "uqc" to o.uqc, "qty" to o.qty, "rt" to o.rt,
                "txval" to o.txval, "iamt" to o.iamt, "camt" to o.camt, "samt" to o.samt, "csamt" to o.csamt
            ).apply { if (o.desc.isNotEmpty()) put("desc", o.desc) }
        }
    }

    class Series(val from: String, val to: String, val totnum: Int, val cancel: Int)

    /** Bill numbers se Docs Issued ki series: beech ke gayab number = cancelled */
    fun series(inums: List<String>): List<Series> {
        val out = mutableListOf<Series>()
        val tail = Regex("(\\d+)(\\D*)$")
        val groups = LinkedHashMap<String, MutableList<Pair<Long, String>>>()
        for (n in inums.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
            val m = tail.find(n)
            if (m == null || m.groupValues[1].length > 15) { out += Series(n, n, 1, 0); continue }
            val key = n.substring(0, m.range.first) + "#" + m.groupValues[2] + "|" +
                (if (m.groupValues[1].startsWith("0")) m.groupValues[1].length else 0)
            groups.getOrPut(key) { mutableListOf() } += m.groupValues[1].toLong() to n
        }
        for (g in groups.values) {
            val s = g.sortedBy { it.first }
            val span = (s.last().first - s.first().first + 1).toInt()
            val tot = if (span > s.size + 500) s.size else span
            out += Series(s.first().second.take(16), s.last().second.take(16), tot, tot - s.size)
        }
        return out
    }

    fun build(r: R1): String {
        val own = r.gstin.uppercase()
        val st = own.take(2)
        val root = obj("gstin" to own, "fp" to r.fp, "version" to "GST3.2.2", "hash" to "hash")
        val b2b = r.invs.filter { it.isB2B(own) }
        val b2c = r.invs.filter { !it.isB2B(own) }
        // B2CL: bina GSTIN wale grahak ko doosre state me 1 lakh se upar ka bill
        val b2cl = b2c.filter { isB2CL(it, own) }
        val b2cs = b2c.filter { !isB2CL(it, own) }
        val taxed = { ls: List<Line> -> ls.filter { it.rt > 0 } }

        val b2bInv = b2b.filter { taxed(it.lines).isNotEmpty() }
        if (b2bInv.isNotEmpty()) {
            root["b2b"] = b2bInv.groupBy { it.buyer.uppercase() }.toSortedMap().map { (ctin, invs) ->
                obj("ctin" to ctin, "inv" to invs.sortedWith(compareBy({ dateKey(it.idt) }, { it.inum })).map { v ->
                    val intra = v.pos == st
                    obj(
                        "inum" to v.inum.trim(), "idt" to v.idt, "val" to r2(v.value), "pos" to v.pos,
                        "rchrg" to (if (v.rcm) "Y" else "N"), "inv_typ" to "R",
                        "itms" to taxed(v.lines).groupBy { nearRate(it.rt) }.toSortedMap().map { (rt, ls) ->
                            val s = sum(ls)
                            obj("num" to (Math.round(rt * 100) + 1).toInt(), "itm_det" to taxObj(s, intra).apply {
                                put("rt", rt); put("txval", r2(s.txval))
                            })
                        })
                })
            }
        }

        val b2clInv = b2cl.filter { taxed(it.lines).isNotEmpty() }
        if (b2clInv.isNotEmpty()) {
            root["b2cl"] = b2clInv.groupBy { it.pos }.toSortedMap().map { (pos, invs) ->
                obj("pos" to pos, "inv" to invs.sortedWith(compareBy({ dateKey(it.idt) }, { it.inum })).map { v ->
                    obj(
                        "inum" to v.inum.trim(), "idt" to v.idt, "val" to r2(v.value),
                        "itms" to taxed(v.lines).groupBy { nearRate(it.rt) }.toSortedMap().map { (rt, ls) ->
                            val s = sum(ls)
                            obj("num" to (Math.round(rt * 100) + 1).toInt(), "itm_det" to obj(
                                "rt" to rt, "txval" to r2(s.txval), "iamt" to r2(s.iamt + s.camt + s.samt), "csamt" to r2(s.csamt)
                            ))
                        })
                })
            }
        }

        if (b2cs.isNotEmpty()) {
            val m = TreeMap<String, MutableList<Line>>()
            b2cs.forEach { v -> taxed(v.lines).forEach { l -> m.getOrPut(v.pos + "|" + String.format(java.util.Locale.US, "%06.2f", nearRate(l.rt))) { mutableListOf() } += l } }
            if (m.isNotEmpty()) root["b2cs"] = m.map { (k, ls) ->
                val pos = k.substringBefore('|')
                val intra = pos == st
                val s = sum(ls)
                taxObj(s, intra).apply {
                    put("sply_ty", if (intra) "INTRA" else "INTER"); put("pos", pos); put("typ", "OE")
                    put("rt", nearRate(ls[0].rt)); put("txval", r2(s.txval))
                }
            }
        }

        // 0% wali bikri: Table 8 (Nil rated)
        val nil = TreeMap<String, Double>()
        r.invs.forEach { v ->
            val z = v.lines.filter { it.rt <= 0 }.sumOf { it.txval }
            if (z > 0) {
                val ty = (if (v.pos == st) "INTRA" else "INTR") + (if (v.isB2B(own)) "B2B" else "B2C")
                nil[ty] = r2((nil[ty] ?: 0.0) + z)
            }
        }
        if (nil.isNotEmpty()) {
            root["nil"] = obj("inv" to nil.map { (ty, a) ->
                obj("sply_ty" to ty, "nil_amt" to a, "expt_amt" to 0.0, "ngsup_amt" to 0.0)
            })
        }

        val hb = hsnArr(b2b.flatMap { it.lines })
        val hc = hsnArr(b2c.flatMap { it.lines })
        if (hb.isNotEmpty() || hc.isNotEmpty()) {
            root["hsn"] = obj().apply {
                if (hb.isNotEmpty()) put("hsn_b2b", hb)
                if (hc.isNotEmpty()) put("hsn_b2c", hc)
            }
        }

        val ser = series(r.invs.map { it.inum })
        if (ser.isNotEmpty()) {
            root["doc_issue"] = obj("doc_det" to listOf(obj(
                "doc_num" to 1, "doc_typ" to "Invoices for outward supply",
                "docs" to ser.mapIndexed { i, s ->
                    obj("num" to i + 1, "from" to s.from, "to" to s.to, "totnum" to s.totnum,
                        "cancel" to s.cancel, "net_issue" to s.totnum - s.cancel)
                }
            )))
        }
        return write(root)
    }

    fun isB2CL(v: Inv, own: String): Boolean =
        !v.isB2B(own) && v.pos != own.take(2) && v.value > B2CL_LIMIT

    /** B2CL ki seema (1 Aug 2024 se ₹1 lakh) */
    const val B2CL_LIMIT = 100000.0

    /** Return banane se pehle rokne wali galtiyan */
    fun validate(r: R1): List<String> {
        val e = mutableListOf<String>()
        if (!gstinOk(r.gstin)) e += "Your GSTIN could not be detected — please enter it at the top"
        if (!Regex("^(0[1-9]|1[0-2])20\\d{2}$").matches(r.fp)) e += "Return period not detected — tap \"Return period\" to select it"
        if (r.invs.isEmpty()) e += "No invoices added"
        val seen = HashSet<String>()
        r.invs.forEach { v ->
            if (!seen.add(v.inum.trim().uppercase())) e += "Invoice ${v.inum} appears more than once"
            invProblems(v, r.gstin).filter { !it.contains("does not match") && !it.contains("does not appear") }
                .forEach { e += "Invoice ${v.inum.ifBlank { "(no number)" }}: $it" }
        }
        return e
    }

    fun fpOf(idt: String): String = if (dateOk(idt)) idt.substring(3, 5) + idt.substring(6) else ""
    fun fpName(fp: String) = if (fp.length == 6) (MON.getOrNull(fp.take(2).toInt() - 1) ?: "?") + " " + fp.substring(2) else fp
    fun money(x: Double) = "₹" + String.format(java.util.Locale("en", "IN"), "%,.2f", x)
}
