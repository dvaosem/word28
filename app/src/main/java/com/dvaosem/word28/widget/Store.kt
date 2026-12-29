package com.dvaosem.word28.widget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * The single source of truth: word list (files/words.json), settings and rotation state (SharedPreferences).
 * The web UI edits these through the bridge; the widget only reads them.
 */
object Store {

    private const val FILE = "words.json"
    private fun prefs(c: Context) = c.getSharedPreferences("word28", Context.MODE_PRIVATE)

    // ---------- word list: {"v":1,"words":[{id,en,sk,ex,exSk,cat,fav,known}],"removed":["en",...]} ----------

    @Synchronized
    fun data(c: Context): JSONObject {
        val f = File(c.filesDir, FILE)
        if (f.exists()) try { return JSONObject(f.readText()) } catch (e: Exception) { /* fall back to the starter list */ }
        val src = JSONObject(c.assets.open("words.json").bufferedReader().use { it.readText() })
        val words = src.getJSONArray("words")
        for (i in 0 until words.length()) words.getJSONObject(i).let { if (!it.has("id")) it.put("id", "b" + key(it.optString("en"))) }
        return JSONObject().put("v", 1).put("words", words).put("removed", JSONArray())
    }

    /** Refuses anything that is not a word list, so a bad call can never wipe the stored one. */
    @Synchronized
    fun saveData(c: Context, json: String): Boolean {
        val o = try { JSONObject(json) } catch (e: Exception) { return false }
        if (o.optJSONArray("words") == null) return false
        val tmp = File(c.filesDir, "$FILE.tmp")
        tmp.writeText(o.toString())
        return tmp.renameTo(File(c.filesDir, FILE))
    }

    fun key(en: String) = en.trim().lowercase()

    // ---------- settings ----------

    val DEFAULTS: JSONObject get() = JSONObject("""{"interval":60,"order":"smart","learn":20,"quiet":false,"qFrom":"22:00","qTo":"06:00",
        "onlyFav":false,"skipKnown":true,"catsOff":[],"showSk":true,"showEx":true,"showExSk":true,"hideSk":false,"showSpeak":true,"speakPos":"word","showGrade":false,"quizOn":false,"quizAt":"19:00","quizLast":"","quizStreak":0,"tap":"next",
        "align":"left","valign":"center","font":"sans","bold":true,"size":28,"exSize":15,"color":"#FFFFFF","shadow":true,
        "bgColor":"#1C1B19","bgAlpha":0,"autoSync":true,"lang":"sk","theme":"dark"}""")

    fun settings(c: Context): JSONObject {
        val out = DEFAULTS
        val saved = try { JSONObject(prefs(c).getString("settings", "{}")!!) } catch (e: Exception) { JSONObject() }
        for (k in saved.keys()) out.put(k, saved.get(k))
        // settings from before spaced repetition: move from the old default to the new one, once
        if (!saved.has("learn") && saved.optString("order") == "shuffle") out.put("order", "smart")
        return out
    }

    fun saveSettings(c: Context, json: String): Boolean {
        val o = try { JSONObject(json) } catch (e: Exception) { return false }
        prefs(c).edit().putString("settings", o.toString()).apply()
        return true
    }

    // ---------- rotation state: {cur, slot, revealed, seen:[ids of this round], hist:[ids], shown:{id: last time}} ----------

    private fun state(c: Context) = try { JSONObject(prefs(c).getString("state", "{}")!!) } catch (e: Exception) { JSONObject() }
    private fun saveState(c: Context, s: JSONObject) = prefs(c).edit().putString("state", s.toString()).apply()

    private fun list(a: JSONArray?): MutableList<String> = MutableList(a?.length() ?: 0) { a!!.getString(it) }

    fun words(c: Context): List<JSONObject> = data(c).getJSONArray("words").let { a -> List(a.length()) { a.getJSONObject(it) } }

    /** Words that take part in the rotation. When the filters leave nothing, all words do. */
    fun pool(words: List<JSONObject>, s: JSONObject): List<JSONObject> {
        val off = list(s.optJSONArray("catsOff")).toSet()
        val p = words.filter {
            it.optString("cat") !in off && (!s.optBoolean("onlyFav") || it.optBoolean("fav")) &&
                (!s.optBoolean("skipKnown") || !it.optBoolean("known"))
        }
        return p.ifEmpty { words }
    }

    /** The current word; moves on by one when a new time slot has begun (never during quiet hours). */
    @Synchronized
    fun current(c: Context, now: Long = System.currentTimeMillis()): JSONObject? {
        val words = words(c); if (words.isEmpty()) return null
        val s = settings(c); val st = state(c)
        val slot = slotOf(now, s.optInt("interval", 60))
        val cur = words.firstOrNull { it.optString("id") == st.optString("cur") }
        if (cur != null && (st.optLong("slot") == slot || inQuiet(now, s))) return cur
        st.put("slot", slot)
        return advance(c, words, s, st, now)
    }

    @Synchronized
    fun next(c: Context, now: Long = System.currentTimeMillis()): JSONObject? {
        current(c, now) ?: return null
        return advance(c, words(c), settings(c), state(c), now)
    }

    @Synchronized
    fun prev(c: Context, now: Long = System.currentTimeMillis()): JSONObject? {
        current(c, now) ?: return null
        val words = words(c); val st = state(c); val hist = list(st.optJSONArray("hist"))
        while (hist.isNotEmpty()) {
            val id = hist.removeAt(hist.size - 1)
            val w = words.firstOrNull { it.optString("id") == id } ?: continue
            saveState(c, st.put("hist", JSONArray(hist)).put("cur", id).put("revealed", false))
            return w
        }
        return current(c, now)
    }

    @Synchronized
    fun show(c: Context, id: String) {
        current(c)
        val st = state(c); if (words(c).none { it.optString("id") == id }) return
        remember(st, id, System.currentTimeMillis()); saveState(c, st)
    }

    // ---------- spaced repetition: a word has "box" (steps passed) and "due" (when to ask again, 0 = not graded yet) ----------

    private const val HOUR = 3600000L
    val STEPS = intArrayOf(1, 3, 7, 16, 35) // days; after the last one the word counts as learned

    /** Knowing a word before it is due changes nothing, so repeating a quiz does not push words away too fast. */
    @Synchronized
    fun grade(c: Context, id: String, ok: Boolean, now: Long = System.currentTimeMillis()): JSONObject? {
        val d = data(c); val a = d.getJSONArray("words")
        val w = (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("id") == id } ?: return null
        val box = w.optInt("box"); val due = w.optLong("due")
        if (!ok) { w.put("box", 0).put("due", now + 3 * HOUR); w.remove("known") }
        else if (due <= now) {
            w.put("box", box + 1)
            if (box >= STEPS.size) w.put("known", true).put("due", 0)
            else w.put("due", now + (STEPS[box] * 24 - 2) * HOUR)
        }
        saveData(c, d.toString())
        return w
    }

    /**
     * Due words first; then new ones until [learn] words are being learned; then the learned ones that were not graded yet, in turn.
     * A word is not shown again within three hours.
     */
    private fun smart(pool: List<JSONObject>, st: JSONObject, now: Long, learn: Int): JSONObject {
        val shown = st.optJSONObject("shown") ?: JSONObject()
        fun last(w: JSONObject) = shown.optLong(w.optString("id"))
        fun due(w: JSONObject) = w.optLong("due")
        val cand = pool.filter { it.optString("id") != st.optString("cur") }.ifEmpty { pool }
        cand.filter { due(it) in 1..now && last(it) <= now - 3 * HOUR }.minByOrNull { due(it) }?.let { return it }
        val fresh = cand.filter { last(it) == 0L && due(it) == 0L }
        val learning = pool.count { last(it) > 0 && it.optInt("box") < 3 && !it.optBoolean("known") }
        if (learning < learn && fresh.isNotEmpty()) return fresh.random()
        return cand.filter { last(it) > 0 && due(it) == 0L }.minByOrNull { last(it) }
            ?: fresh.randomOrNull() ?: cand.minByOrNull { last(it) }!!
    }

    fun shown(c: Context): List<String> = state(c).optJSONObject("shown")?.keys()?.asSequence()?.toList() ?: emptyList()

    fun revealed(c: Context) = state(c).optBoolean("revealed")
    @Synchronized fun reveal(c: Context) { saveState(c, state(c).put("revealed", true)) }
    fun history(c: Context) = list(state(c).optJSONArray("hist"))

    private fun remember(st: JSONObject, id: String, now: Long) {
        val old = st.optString("cur")
        if (old.isNotEmpty() && old != id) st.put("hist", JSONArray((list(st.optJSONArray("hist")) + old).takeLast(30)))
        val seen = list(st.optJSONArray("seen")); if (id !in seen) seen.add(id)
        st.put("cur", id).put("revealed", false).put("seen", JSONArray(seen))
            .put("shown", (st.optJSONObject("shown") ?: JSONObject()).put(id, now))
    }

    private fun advance(c: Context, words: List<JSONObject>, s: JSONObject, st: JSONObject, now: Long): JSONObject {
        val pool = pool(words, s); val cur = st.optString("cur")
        val pick = if (s.optString("order") == "smart") smart(pool, st, now, s.optInt("learn", 20))
        else if (s.optString("order") == "list") {
            val at = words.indexOfFirst { it.optString("id") == cur }
            val ids = pool.map { it.optString("id") }.toSet()
            (1..words.size).map { words[(at + it + words.size) % words.size] }.first { it.optString("id") in ids }
        } else {
            // every word once in random order, then a new round
            var seen = list(st.optJSONArray("seen")).toSet()
            var left = pool.filter { it.optString("id") !in seen }
            if (left.isEmpty()) {
                seen = emptySet(); st.put("seen", JSONArray())
                left = pool.filter { it.optString("id") != cur }.ifEmpty { pool }
            }
            left.random()
        }
        remember(st, pick.optString("id"), now); saveState(c, st)
        return pick
    }

    // ---------- time ----------

    /** Number of the time slot, counted in local time, so that 60 min changes on the hour and 1440 at midnight. */
    fun slotOf(now: Long, minutes: Int): Long = Math.floorDiv(now + TimeZone.getDefault().getOffset(now), minutes.coerceAtLeast(1) * 60000L)

    fun minutesOf(hhmm: String): Int = hhmm.split(":").let { (it.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (it.getOrNull(1)?.toIntOrNull() ?: 0) }

    fun inQuiet(now: Long, s: JSONObject): Boolean {
        if (!s.optBoolean("quiet")) return false
        val a = minutesOf(s.optString("qFrom")); val b = minutesOf(s.optString("qTo"))
        val m = Calendar.getInstance().apply { timeInMillis = now }.let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
        return if (a <= b) m in a until b else m >= a || m < b
    }

    /** The moment of the next change: the next slot, or the end of quiet hours when that slot falls into them. */
    fun nextChange(now: Long, s: JSONObject): Long {
        val step = s.optInt("interval", 60).coerceAtLeast(1) * 60000L
        val off = TimeZone.getDefault().getOffset(now)
        val slot = (Math.floorDiv(now + off, step) + 1) * step - off
        if (!inQuiet(slot, s)) return slot
        val end = minutesOf(s.optString("qTo"))
        return Calendar.getInstance().apply {
            timeInMillis = slot
            set(Calendar.HOUR_OF_DAY, end / 60); set(Calendar.MINUTE, end % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis < slot) add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
    }
}
