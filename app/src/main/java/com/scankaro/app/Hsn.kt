package com.scankaro.app

import android.content.Context
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * HSN aur GST rate khud pehchanna — user se poochhe bina.
 *
 * 1. Item ke naam se: pehle wo jo user ne is client ke liye pehle khud bhara/sudhara (seekha hua),
 *    phir app ki apni list (battery → 8507, inverter → 8504 …, GST 2.0 ke rate).
 * 2. Haath se likhe bill me item ki line na bane to bill ke text me item dhoondh kar,
 *    aur do alag item hon to unki rakam padh kar bill ko do line me baant deta hai.
 * 3. Kuch na mile to client ke pichhle bills ka HSN (agar client hamesha ek hi cheez bechta hai).
 * Fir bhi na mile tabhi wo ek bill check screen pe jaata hai — koi popup nahi.
 */
object Hsn {

    class Item(val hsn: String, val rt: Double, val label: String)

    private class Rule(val rx: Regex, val item: Item)

    private val IC = setOf(RegexOption.IGNORE_CASE)
    private fun rule(rx: String, hsn: String, rt: Double, label: String) = Rule(Regex(rx, IC), Item(hsn, rt, label))

    /** Aam dukaan ki cheezein; rate GST 2.0 (22-09-2025 se) ke hisaab se. Pehle wali rule pehle jeetati hai. */
    private val RULES = listOf(
        rule("solar\\s*(panel|plate|module)|सोलर\\s*(पैनल|प्लेट)", "8541", 5.0, "Solar panel"),
        // solar inverter / PCU / charge controller: HSN 8504; rate is 5% only when supplied as part of a solar power system, else 18%
        rule("solar\\s*(inverter|invertor|pcu|ups|charge|controller)|\\bnxg\\s*\\d|\\bpcu\\b|mppt|सोलर\\s*इन्वर्टर", "8504", 18.0, "Solar inverter"),
        rule("inverter|invertor|इन्वर्टर|इनवर्टर|\\bups\\b|\\b\\d{3,5}\\s*va\\b|stabili[sz]er|स्टेबलाइजर", "8504", 18.0, "Inverter / UPS"),
        rule("batt?ery|batt?ry|बैट्री|बैटरी|बेट्री|amaron|exide|\\b\\d{2,3}\\s*ah\\b", "8507", 18.0, "Battery"),
        rule("\\bac\\b|air\\s*condition|एसी", "8415", 18.0, "Air conditioner"),
        rule("\\b(led|lcd)\\s*tv\\b|television|टीवी|\\btv\\b", "8528", 18.0, "Television"),
        rule("fridge|refrigerator|फ्रिज", "8418", 18.0, "Refrigerator"),
        rule("washing\\s*machine|वाशिंग", "8450", 18.0, "Washing machine"),
        rule("cooler|कूलर", "8479", 18.0, "Air cooler"),
        rule("\\bfans?\\b|पंखा|ceiling\\s*fan", "8414", 18.0, "Fan"),
        rule("mixer|grinder|मिक्सर", "8509", 18.0, "Mixer grinder"),
        rule("geyser|गीजर|\\biron\\b|प्रेस", "8516", 18.0, "Geyser / iron"),
        rule("\\bwires?\\b|cable|तार", "8544", 18.0, "Wire / cable"),
        rule("\\bswitch|\\bmcb\\b|socket", "8536", 18.0, "Switch / MCB"),
        rule("mobile|smart\\s*phone|मोबाइल", "8517", 18.0, "Mobile phone"),
        rule("cement|सीमेंट", "2523", 18.0, "Cement"),
        rule("sariya|सरिया|\\btmt\\b", "7214", 18.0, "TMT bar"),
        rule("\\bpaint|पेंट|emulsion|distemper", "3209", 18.0, "Paint"),
        rule("pvc\\s*pipe|cpvc|पाइप", "3917", 18.0, "PVC pipe"),
        rule("\\btiles?\\b|टाइल", "6907", 18.0, "Tiles"),
        rule("\\btyres?\\b|\\btires?\\b|टायर", "4011", 18.0, "Tyre"),
        rule("engine\\s*oil|lubricant|mobil\\s*oil", "2710", 18.0, "Engine oil"),
        rule("furniture|almirah|अलमारी|sofa|सोफा", "9403", 18.0, "Furniture"),
        rule("\\burea\\b|यूरिया|\\bdap\\b|fertili[sz]er|खाद", "3105", 5.0, "Fertiliser"),
        rule("\\blpg\\b|gas\\s*refill|सिलेंडर", "2711", 5.0, "LPG"),
        rule("tablet|capsule|syrup|medicine|दवा", "3004", 5.0, "Medicine")
    )

    /** App ki apni list se: item ke naam/line se HSN */
    fun builtIn(s: String): Item? = RULES.firstOrNull { it.rx.containsMatchIn(s) }?.item

    // ---------------- Seekhna ----------------

    private val STOP = setOf("the", "and", "for", "with", "pcs", "nos", "qty", "rate", "amount", "total", "item", "new", "set")

    private fun tokens(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{M}0-9]+"))
        .filter { it.length >= 3 && it.any { c -> c.isLetter() } && it !in STOP }.distinct()

    private fun learnFile(c: Context) = File(c.filesDir, "hsn_learned.json")

    /** client GSTIN → { shabd → { hsn → "rate,ginti" } } */
    private fun loadAll(c: Context): JSONObject = try { JSONObject(learnFile(c).readText()) } catch (e: Exception) { JSONObject() }

    class Memory(private val words: JSONObject, private val all: JSONObject) {
        /** Is client ke seekhe shabdon se vote; na mile to kisi bhi client ka */
        fun guess(desc: String): Item? = vote(words, desc) ?: run {
            val merged = JSONObject()
            all.keys().forEach { g -> val w = all.optJSONObject(g) ?: return@forEach; w.keys().forEach { k -> if (!merged.has(k)) merged.put(k, w.get(k)) } }
            vote(merged, desc)
        }

        private fun vote(m: JSONObject, desc: String): Item? {
            val score = HashMap<String, Pair<Int, Double>>()
            for (tk in tokens(desc)) {
                val h = m.optJSONObject(tk) ?: continue
                h.keys().forEach { hsn ->
                    val p = h.optString(hsn).split(",")
                    val rt = p.getOrNull(0)?.toDoubleOrNull() ?: 18.0
                    val n = p.getOrNull(1)?.toIntOrNull() ?: 1
                    val o = score[hsn]
                    score[hsn] = Pair((o?.first ?: 0) + n, rt)
                }
            }
            val best = score.maxByOrNull { it.value.first } ?: return null
            return Item(best.key, best.value.second, "")
        }
    }

    fun memory(c: Context, gstin: String): Memory {
        val all = loadAll(c)
        return Memory(all.optJSONObject(gstin.uppercase()) ?: JSONObject(), all)
    }

    /** User ne jo HSN bhara/sudhara, use yaad rakhna — agli baar wahi naam aaye to khud bhar dena */
    fun learn(c: Context, gstin: String, lines: List<Gst.Line>) {
        if (gstin.isBlank()) return
        val all = loadAll(c)
        val w = all.optJSONObject(gstin.uppercase()) ?: JSONObject().also { all.put(gstin.uppercase(), it) }
        var changed = false
        for (l in lines) {
            if (!Regex("^\\d{4,8}$").matches(l.hsn)) continue
            for (tk in tokens(l.desc)) {
                val h = w.optJSONObject(tk) ?: JSONObject().also { w.put(tk, it) }
                val n = h.optString(l.hsn).split(",").getOrNull(1)?.toIntOrNull() ?: 0
                h.put(l.hsn, "${l.rt},${n + 1}")
                changed = true
            }
        }
        if (changed) try { learnFile(c).writeText(all.toString()) } catch (e: Exception) { }
    }

    /** Item ke naam se: seekha hua pehle, phir app ki list */
    fun guess(desc: String, mem: Memory?): Item? {
        if (desc.isBlank()) return null
        val b = builtIn(desc)
        val m = mem?.guess(desc)
        return when {
            m != null -> Item(m.hsn, m.rt, b?.label ?: "")
            else -> b
        }
    }

    /** Client hamesha ek hi cheez bechta ho (80%+ rakam ek HSN ki) to wahi */
    private fun clientUsual(r1: Gst.R1): Item? {
        val byHsn = HashMap<String, Pair<Double, Double>>()
        r1.invs.flatMap { it.lines }.filter { Regex("^\\d{4,8}$").matches(it.hsn) }.forEach {
            val o = byHsn[it.hsn]
            byHsn[it.hsn] = Pair((o?.first ?: 0.0) + it.txval, it.rt)
        }
        val tot = byHsn.values.sumOf { it.first }
        val best = byHsn.maxByOrNull { it.value.first } ?: return null
        return if (tot > 0 && best.value.first >= tot * 0.8) Item(best.key, best.value.second, "") else null
    }

    // ---------------- Bill me bharna ----------------

    private fun hsnOk(h: String) = Regex("^\\d{4,8}$").matches(h)

    /** Haath ki likhi rakam: o→0, l/I/|→1 */
    private fun amountIn(s: String): Double? = Regex("[0-9oOlI|,.]{3,}").findAll(s)
        .map { it.value.trim('.', ',') }
        .filter { v -> v.count { it.isDigit() } >= 3 }
        .mapNotNull { v -> v.replace(Regex("[oO]"), "0").replace(Regex("[lI|]"), "1").replace(",", "").toDoubleOrNull() }
        .filter { it >= 50 }.maxOrNull()

    /** Bill ke text me items wala hissa: "Particulars" ke baad se "Total" tak (dukaan ka naam aur sharten chhod kar) */
    private fun itemArea(text: String): List<String> {
        val ls = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (ls.isEmpty()) return ls
        val head = Regex("particular|description|item\\s*name|goods|विवरण|\\bs\\.?\\s*no\\b|\\bs\\.?\\s*n\\b", IC)
        val end = Regex("^\\s*(grand\\s*)?total\\b|\\bcgst\\b|\\bsgst\\b|bank\\s*details|terms|a/c\\s*[:\\-]|ifsc", IC)
        var s = ls.indexOfFirst { head.containsMatchIn(it) }
        s = if (s >= 0) s + 1 else ls.size / 4
        var e = (s until ls.size).firstOrNull { end.containsMatchIn(ls[it]) } ?: (ls.size * 4 / 5)
        if (e <= s) e = ls.size
        return ls.subList(s, e)
    }

    /** Tax-inclusive rakam ko us rate pe line me badalna */
    /** HSN/rate that Gemini suggested from item names (only lines still without a valid HSN) */
    fun applyAi(v: Gst.Inv, found: Map<String, Pair<String, Double>>) {
        val inclusive = v.notes.contains("Tax not shown")
        val inter = v.lines.any { it.iamt > 0 }
        var used = false
        for (l in v.lines) {
            if (hsnOk(l.hsn) || l.desc.isBlank()) continue
            val (h, r) = found[l.desc.trim()] ?: continue
            l.hsn = h
            val rt = Gst.nearRate(r)
            if (inclusive) incl(l, l.txval + l.tax(), rt, inter)
            else if (l.tax() == 0.0) { l.rt = rt }
            used = true
        }
        if (!used) return
        var notes = v.notes.split(" • ").filter { it.isNotBlank() }
        if (v.lines.all { hsnOk(it.hsn) }) notes = notes.filterNot { it.startsWith("HSN/SAC") }
        if (inclusive) notes = notes.filterNot { it.startsWith("Tax not shown") }
        notes = notes + "HSN and rate suggested by Gemini from the item name: please check"
        v.notes = notes.joinToString(" • ")
    }

    private fun incl(l: Gst.Line, gross: Double, rt: Double, inter: Boolean) {
        val base = Gst.r2(gross / (1 + rt / 100))
        val tt = Gst.r2(gross - base)
        l.rt = rt; l.txval = base
        if (inter) { l.iamt = tt; l.camt = 0.0; l.samt = 0.0 } else { l.iamt = 0.0; l.camt = Gst.r2(tt / 2); l.samt = Gst.r2(tt - Gst.r2(tt / 2)) }
    }

    /**
     * Bill me jahan HSN/rate nahi hai wahan khud bharta hai. Jo pakka na ho sake usi ke liye note chhodta hai,
     * taaki sirf wo bill check screen pe jaaye.
     */
    fun fill(v: Gst.Inv, text: String, mem: Memory, r1: Gst.R1) {
        val inclusive = v.notes.contains("Tax not shown")
        val inter = v.lines.any { it.iamt > 0 }
        var rateFromHsn = false
        var extraNote: String? = null
        val out = mutableListOf<Gst.Line>()

        for (l in v.lines) {
            if (hsnOk(l.hsn)) { out += l; continue }
            val g = guess(l.desc, mem)
            if (g != null) {
                l.hsn = g.hsn
                if (inclusive) { incl(l, l.txval + l.tax(), g.rt, inter); rateFromHsn = true }
                out += l; continue
            }
            // Item ka naam nahi padha gaya (haath ka bill): bill ke text me dhoondo
            val area = itemArea(text)
            data class Hit(val item: Item, val amt: Double?)
            val hits = LinkedHashMap<String, Hit>()
            area.forEachIndexed { i, line ->
                val it0 = builtIn(line)?.let { b -> mem.guess(line)?.let { m -> Item(m.hsn, m.rt, b.label) } ?: b }
                    ?: mem.guess(line)?.takeIf { line.any { c -> c.isLetter() } }
                    ?: return@forEachIndexed
                if (hits.containsKey(it0.hsn)) return@forEachIndexed
                // rakam: usi line me, ya agli do line me (jo khud kisi item ki line na ho)
                var amt = amountIn(line.replace(Regex("\\b\\d{2,5}\\s*(ah|va)\\b", IC), " "))
                if (amt == null) for (k in i + 1..minOf(i + 2, area.size - 1)) {
                    if (builtIn(area[k]) != null) break
                    amt = amountIn(area[k]); if (amt != null) break
                }
                hits[it0.hsn] = Hit(it0, amt)
            }
            val gross = l.txval + l.tax()
            when {
                hits.size == 1 -> {
                    val h = hits.values.first().item
                    l.hsn = h.hsn
                    if (l.desc.isBlank()) l.desc = h.label
                    if (inclusive) { incl(l, gross, h.rt, inter); rateFromHsn = true }
                    out += l
                }
                hits.size > 1 && hits.values.all { it.amt != null } &&
                    abs(hits.values.sumOf { it.amt!! } - gross) <= max(2.0, gross * 0.01) -> {
                    // do (ya zyada) alag cheezein: rakam ke hisaab se alag line
                    val hs = hits.values.toList()
                    var used = 0.0
                    hs.forEachIndexed { k, h ->
                        val part = if (k == hs.size - 1) Gst.r2(gross - used) else h.amt!!
                        used = Gst.r2(used + part)
                        val n = Gst.Line(hsn = h.item.hsn, desc = h.item.label, uqc = l.uqc, qty = 1.0)
                        if (inclusive) incl(n, part, h.item.rt, inter)
                        else {
                            // tax bill pe tha: usi rate se anupaat me baanto
                            val f = part / gross
                            n.rt = l.rt; n.txval = Gst.r2(l.txval * f); n.iamt = Gst.r2(l.iamt * f)
                            n.camt = Gst.r2(l.camt * f); n.samt = Gst.r2(l.samt * f)
                        }
                        out += n
                    }
                    if (inclusive) rateFromHsn = true
                }
                hits.size > 1 -> {
                    // cheezein mili par rakam nahi padh paaye: pehli wali bhar do, user sirf baant de
                    val h = hits.values.first().item
                    l.hsn = h.hsn
                    if (l.desc.isBlank()) l.desc = h.label
                    if (inclusive) incl(l, gross, h.rt, inter)
                    extraNote = "Bill has more than one item (" + hits.values.joinToString(", ") { it.item.label } +
                        "): add a line for each with its HSN and amount"
                    out += l
                }
                else -> {
                    val u = clientUsual(r1)
                    if (u != null) {
                        l.hsn = u.hsn
                        if (inclusive) { incl(l, gross, u.rt, inter); rateFromHsn = true }
                    }
                    out += l
                }
            }
        }
        v.lines.clear(); v.lines.addAll(out)

        var notes = v.notes.split(" • ").filter { it.isNotBlank() }
        if (v.lines.all { hsnOk(it.hsn) }) notes = notes.filterNot { it.startsWith("HSN/SAC") }
        // rate HSN se pakka ho gaya to "tax not shown" wala sawaal nahi bachta
        if (rateFromHsn && extraNote == null) notes = notes.filterNot { it.startsWith("Tax not shown") }
        extraNote?.let { notes = notes + it }
        v.notes = notes.joinToString(" • ")
    }
}
