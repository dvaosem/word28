package com.dvaosem.word28.widget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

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
        if (f.exists()) try { return JSONObject(f.readText()).also(::upgrade) } catch (e: Exception) { /* fall back to the starter list */ }
        val src = JSONObject(c.assets.open("words.json").bufferedReader().use { it.readText() })
        val words = src.getJSONArray("words")
        for (i in 0 until words.length()) words.getJSONObject(i).let { if (!it.has("id")) it.put("id", "b" + key(it.optString("en"))) }
        return JSONObject().put("v", 1).put("words", words).put("removed", JSONArray())
    }

    /** Version 4 kept steps (box) and dates (due): a word answered right is now known, one answered wrong comes back. */
    private fun upgrade(d: JSONObject) {
        val a = d.optJSONArray("words") ?: return
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { w ->
            if (w.optInt("box") > 0) w.put("known", true) else if (w.optLong("due") > 0 && !w.optBoolean("known")) w.put("miss", 1)
            w.remove("box"); w.remove("due")
        }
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

    val DEFAULTS: JSONObject get() = JSONObject("""{"interval":60,"order":"smart","perDay":10,"quiet":false,"qFrom":"22:00","qTo":"06:00",
        "onlyFav":false,"skipKnown":true,"catsOff":[],"showSk":true,"showEx":true,"showExSk":true,"hideSk":false,"showSpeak":true,"speakPos":"word","showGrade":false,"quizOn":false,"quizAt":"19:00","quizLast":"","quizStreak":0,"tap":"next",
        "align":"left","valign":"center","font":"sans","bold":true,"size":28,"exSize":15,"color":"#FFFFFF","shadow":true,
        "bgColor":"#1C1B19","bgAlpha":0,"autoSync":true,"lang":"sk","theme":"dark"}""")

    fun settings(c: Context): JSONObject {
        val out = DEFAULTS
        val saved = try { JSONObject(prefs(c).getString("settings", "{}")!!) } catch (e: Exception) { JSONObject() }
        for (k in saved.keys()) out.put(k, saved.get(k))
        // settings from before the words of the day: move from the old default to the new one, once
        if (!saved.has("learn") && !saved.has("perDay") && saved.optString("order") == "shuffle") out.put("order", "smart")
        return out
    }

    fun saveSettings(c: Context, json: String): Boolean {
        val o = try { JSONObject(json) } catch (e: Exception) { return false }
        prefs(c).edit().putString("settings", o.toString()).apply()
        return true
    }

    // ---------- rotation state: {cur, slot, revealed, seen:[ids of this round], hist:[ids], shown:{id: last time}, day, set:[ids of the day], used:{id: last day set}} ----------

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

    // ---------- learning: "known" words are done; "miss" counts wrong answers and brings a word back ----------

    @Synchronized
    fun grade(c: Context, id: String, ok: Boolean): JSONObject? {
        val d = data(c); val a = d.getJSONArray("words")
        val w = (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("id") == id } ?: return null
        if (ok) { w.put("known", true); w.remove("miss") } else { w.remove("known"); w.put("miss", w.optInt("miss") + 1) }
        saveData(c, d.toString())
        return w
    }

    private fun dayOf(now: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))

    /**
     * The words of the day: the widget shows them all day and the evening quiz asks exactly these.
     * At most half of them are old ones (wrong before, or shown on another day and never confirmed), so every day brings something new.
     */
    private fun daySet(words: List<JSONObject>, s: JSONObject, st: JSONObject, now: Long): List<JSONObject> {
        val n = s.optInt("perDay", 10).coerceIn(4, 30); val day = dayOf(now); val same = st.optString("day") == day
        val byId = words.associateBy { it.optString("id") }
        val have = if (same) list(st.optJSONArray("set")).mapNotNull { byId[it] } else emptyList()
        if (same && have.isNotEmpty() && st.optInt("setSize") == n) return have
        val used = st.optJSONObject("used") ?: JSONObject()
        fun id(w: JSONObject) = w.optString("id")
        val off = list(s.optJSONArray("catsOff")).toSet(); val taken = have.map(::id).toSet()
        val free = words.filter { id(it) !in taken }
        val learn = free.filter { !it.optBoolean("known") && it.optString("cat") !in off && (!s.optBoolean("onlyFav") || it.optBoolean("fav")) }
        fun old(w: JSONObject) = w.optInt("miss") > 0 || used.has(id(w))
        val back = learn.filter(::old).sortedBy { used.optLong(id(it)) }; val half = (n / 2 - have.count(::old)).coerceAtLeast(0)
        val rest = learn.filterNot(::old).shuffled() + back.drop(half) + free.filter { it !in learn && !it.optBoolean("known") }.shuffled() + free.filter { it.optBoolean("known") }.shuffled()
        val set = (have + back.take(half) + rest).take(n)
        set.forEach { used.put(id(it), now) }
        st.put("day", day).put("setSize", n).put("set", JSONArray(set.map(::id))).put("used", used)
        return set
    }

    @Synchronized
    fun today(c: Context, now: Long = System.currentTimeMillis()): List<String> {
        val st = state(c); val set = daySet(words(c), settings(c), st, now); saveState(c, st)
        return set.map { it.optString("id") }
    }

    /** The day's words in turn, the longest unseen first; those marked as known drop out. */
    private fun smart(words: List<JSONObject>, s: JSONObject, st: JSONObject, now: Long): JSONObject {
        val set = daySet(words, s, st, now); val shown = st.optJSONObject("shown") ?: JSONObject()
        val others = set.filter { it.optString("id") != st.optString("cur") }
        return others.filter { !it.optBoolean("known") }.ifEmpty { others }.ifEmpty { set }.minByOrNull { shown.optLong(it.optString("id")) }!!
    }

    // ---------- new words from dvaosem.com ----------

    private const val FEED_URL = "https://dvaosem.com/word28/words.json"

    /** Adds the words that are neither in the list nor deleted from it. */
    @Synchronized
    fun merge(c: Context, feed: String): Int {
        val src = JSONObject(feed).getJSONArray("words"); val d = data(c); val a = d.getJSONArray("words")
        val have = (0 until a.length()).map { key(a.getJSONObject(it).optString("en")) }.toMutableSet().apply { addAll(list(d.optJSONArray("removed"))) }
        val out = JSONArray(); var n = 0
        for (i in 0 until src.length()) {
            val w = src.optJSONObject(i) ?: continue
            val en = w.optString("en").trim().take(120); val sk = w.optString("sk").trim().take(200)
            if (en.isEmpty() || sk.isEmpty() || !have.add(key(en))) continue
            out.put(JSONObject().put("id", "b" + key(en)).put("en", en).put("sk", sk).put("ex", w.optString("ex").take(400)).put("exSk", w.optString("exSk").take(400)).put("cat", w.optString("cat").take(60))); n++
        }
        if (n == 0) return 0
        for (i in 0 until a.length()) out.put(a.get(i))
        return if (saveData(c, d.put("words", out).toString())) n else -1
    }

    /** Number of new words, or -1 when the list could not be loaded. Blocking. */
    fun sync(c: Context, seconds: Long = 20): Int = try {
        val text = OkHttpClient.Builder().callTimeout(seconds, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url("$FEED_URL?t=${System.currentTimeMillis() / 600000}").header("User-Agent", "Mozilla/5.0 (Linux; Android) Word28").build())
            .execute().use { if (it.isSuccessful) it.body!!.string() else null }
        if (text == null) -1 else merge(c, text).also { if (it >= 0) prefs(c).edit().putLong("sync", System.currentTimeMillis()).apply() }
    } catch (e: Exception) { -1 }

    fun syncDue(c: Context) = settings(c).optBoolean("autoSync") && System.currentTimeMillis() - prefs(c).getLong("sync", 0) > 20 * 3600000L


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
        val pick = if (s.optString("order") == "smart") smart(words, s, st, now)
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
