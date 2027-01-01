package com.dvaosem.word28

import android.app.AlarmManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.dvaosem.word28.widget.QuizReminder
import com.dvaosem.word28.widget.Store
import com.dvaosem.word28.widget.WordWidget
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetTest {
    private lateinit var c: Context
    private val H = 3600000L

    @Before fun setUp() { TimeZone.setDefault(TimeZone.getTimeZone("Europe/Bratislava")); c = RuntimeEnvironment.getApplication() }

    private fun at(h: Int, m: Int = 0, day: Int = 29) = Calendar.getInstance().apply { clear(); set(2026, 11, day, h, m) }.timeInMillis
    private fun set(vararg p: Pair<String, Any>) { val s = Store.DEFAULTS.put("order", "shuffle"); p.forEach { s.put(it.first, it.second) }; Store.saveSettings(c, s.toString()) }
    private fun id(w: JSONObject?) = w!!.getString("id")

    @Test fun changesOncePerSlotAndNeverRepeatsInARound() {
        set()
        val n = Store.words(c).size; assertTrue(n >= 100)
        val a = id(Store.current(c, at(8, 0))); assertEquals(a, id(Store.current(c, at(8, 59))))
        val seen = mutableSetOf(a)
        for (i in 1 until n) seen.add(id(Store.current(c, at(8) + i * H)))
        assertEquals(n, seen.size)
        assertNotEquals(id(Store.current(c, at(8) + (n - 1) * H)), id(Store.current(c, at(8) + n * H)))
    }

    @Test fun listOrderNextPrev() {
        set("order" to "list"); val w = Store.words(c)
        assertEquals(id(w[0]), id(Store.current(c, at(8)))); assertEquals(id(w[1]), id(Store.next(c, at(8)))); assertEquals(id(w[0]), id(Store.prev(c, at(8))))
        Store.show(c, id(w[w.size - 1])); assertEquals(id(w[0]), id(Store.next(c)))
    }

    @Test fun quietHours() {
        set("quiet" to true); val s = Store.settings(c)
        assertEquals(at(21), Store.nextChange(at(20, 10), s)); assertEquals(at(6, 0, 30), Store.nextChange(at(21, 30), s)); assertEquals(at(6), Store.nextChange(at(3), s))
        val a = id(Store.current(c, at(21, 30))); assertEquals(a, id(Store.current(c, at(2, 0, 30)))); assertNotEquals(a, id(Store.current(c, at(6, 0, 30))))
    }

    @Test fun filtersAndBadData() {
        val d = JSONObject().put("words", JSONArray(listOf(JSONObject("""{"id":"1","en":"a","sk":"x","fav":true}"""), JSONObject("""{"id":"2","en":"b","sk":"y","known":true}"""))))
        assertTrue(Store.saveData(c, d.toString())); assertFalse(Store.saveData(c, "{}")); assertFalse(Store.saveData(c, "nonsense"))
        set("onlyFav" to true); repeat(5) { assertEquals("1", id(Store.next(c))) }
        set("catsOff" to JSONArray(listOf(""))); assertNotNull(Store.next(c))
        Store.saveData(c, """{"words":[]}"""); assertNull(Store.current(c))
        draw("empty", 300, 120)
    }

    @Test fun oldSettingsMoveToSmartOrderOnce() {
        Store.saveSettings(c, """{"order":"shuffle","size":40}"""); assertEquals("smart", Store.settings(c).getString("order")); assertEquals(40, Store.settings(c).getInt("size"))
        Store.saveSettings(c, """{"order":"list"}"""); assertEquals("list", Store.settings(c).getString("order"))
        Store.saveSettings(c, Store.DEFAULTS.put("order", "shuffle").toString()); assertEquals("shuffle", Store.settings(c).getString("order"))
    }

    private val D = 24 * H

    @Test fun gradingAndUpgrade() {
        val w = id(Store.words(c)[0])
        assertEquals(1, Store.grade(c, w, false)!!.getInt("miss")); assertTrue(Store.grade(c, w, true)!!.run { getBoolean("known") && !has("miss") }); assertFalse(Store.grade(c, w, false)!!.has("known"))
        Store.saveData(c, """{"words":[{"id":"1","en":"a","sk":"x","box":2,"due":5},{"id":"2","en":"b","sk":"y","box":0,"due":5},{"id":"3","en":"c","sk":"z"}]}""")
        val l = Store.words(c); assertTrue(l[0].getBoolean("known")); assertEquals(1, l[1].getInt("miss")); assertTrue(l.none { it.has("box") || it.has("due") || l[2].has("miss") })
    }

    @Test fun wordsOfTheDay() {
        set("order" to "smart", "perDay" to 10)
        val day1 = Store.today(c, at(7)); assertEquals(10, day1.toSet().size); assertEquals(day1, Store.today(c, at(22)))
        val shown = (0 until 10).map { id(Store.current(c, at(8) + it * H)) }
        assertEquals("the widget shows exactly the quiz words", day1.toSet(), shown.toSet())
        day1.take(7).forEach { Store.grade(c, it, true) }; day1.drop(7).forEach { Store.grade(c, it, false) }
        for (h in 19..22) assertTrue("known ones drop out", id(Store.current(c, at(h))) in day1.drop(7))
        val day2 = Store.today(c, at(7) + D)
        assertTrue("the wrong ones are back", day2.containsAll(day1.drop(7))); assertTrue("known are not", day2.none { it in day1.take(7) }); assertEquals(10, day2.size)
        // ten days without any quiz: at least half of each day is new
        var seen = (day1 + day2).toSet()
        for (d in 2..11) { val t = Store.today(c, at(7) + d * D); assertTrue(t.count { it !in seen } >= 5); seen = seen + t }
        set("order" to "smart", "perDay" to 14); val more = Store.today(c, at(9) + 11 * D); assertEquals(14, more.toSet().size)
        Store.words(c).forEach { Store.grade(c, id(it), true) }; assertEquals(14, Store.today(c, at(7) + 20 * D).size); assertNotNull(Store.current(c, at(8) + 20 * D))
    }

    @Test fun feedAddsOnlyNewWords() {
        val d = Store.data(c); d.getJSONArray("removed").put("gone"); Store.saveData(c, d.toString()); val n = Store.words(c).size
        val feed = """{"words":[{"en":"By the way","sk":"x"},{"en":"Gone","sk":"x"},{"en":"","sk":"x"},{"en":"brand new","sk":"nový","ex":"E.","exSk":"P.","cat":"K"},{"en":"brand new","sk":"2"},5]}"""
        assertEquals(1, Store.merge(c, feed)); assertEquals(0, Store.merge(c, feed)); assertEquals(n + 1, Store.words(c).size); assertEquals("brand new", Store.words(c)[0].getString("en"))
    }

    @Test fun widgetGrades() {
        set("showGrade" to true, "hideSk" to true); val w = Store.words(c)[2]
        assertEquals("not before the translation", View.GONE, drawQuiet(300, 200, w).findViewById<View>(R.id.grade).visibility)
        Store.current(c); Store.reveal(c); val v = drawQuiet(300, 200, w)
        assertEquals(View.VISIBLE, v.findViewById<View>(R.id.grade).visibility); v.findViewById<View>(R.id.know).performClick()
        val i = shadowOf(c as android.app.Application).broadcastIntents.last(); WordWidget().onReceive(c, i)
        assertTrue(Store.words(c)[2].getBoolean("known"))
        set("showGrade" to true); draw("grade", 300, 200, w); draw("gradeNarrow", 170, 220, Store.words(c)[3])
    }

    @Test fun quizReminder() {
        val am = shadowOf(c.getSystemService(Context.ALARM_SERVICE) as AlarmManager); val nm = shadowOf(c.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
        assertEquals(at(19), QuizReminder.nextAt(at(8), "19:00")); assertEquals(at(19, 0, 30), QuizReminder.nextAt(at(19), "19:00"))
        set(); QuizReminder.schedule(c); assertNull(am.nextScheduledAlarm); QuizReminder.notify(c); assertEquals(0, nm.size())
        set("quizOn" to true, "quizLast" to QuizReminder.today()); QuizReminder.schedule(c); assertNotNull(am.nextScheduledAlarm); QuizReminder.notify(c); assertEquals(0, nm.size())
        set("quizOn" to true); QuizReminder().onReceive(c, Intent(QuizReminder.ACTION_QUIZ)); assertEquals(1, nm.size())
        set("quizOn" to false); QuizReminder.schedule(c); assertNull(am.nextScheduledAlarm)
    }

    private fun draw(name: String, w: Int, h: Int, word: JSONObject? = Store.current(c)): View {
        val o = Bundle().apply { putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, w); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, h) }
        val v = WordWidget.views(c, Store.settings(c), word, o).apply(c, FrameLayout(c)); val d = c.resources.displayMetrics.density
        val pw = (w * d).toInt(); val ph = (h * d).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY)); v.layout(0, 0, pw, ph)
        val b = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888); val cv = Canvas(b)
        assertTrue("transparent", b.getPixel(pw / 2, 1) == 0)
        cv.drawColor(0xFF6B6257.toInt()); v.draw(cv)
        File("build/shots").mkdirs(); File("build/shots/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        return v
    }

    @Test fun drawsAndNothingIsCut() {
        for (pos in listOf("word", "left")) for (g in listOf(false, true)) for ((w, h) in listOf(300 to 160, 360 to 110, 160 to 200, 130 to 60)) for (word in Store.words(c)) {
            set("showGrade" to g, "speakPos" to pos); val v = drawQuiet(w, h, word)
            val content = v.findViewById<View>(R.id.content) as android.view.ViewGroup
            var used = content.paddingTop + content.paddingBottom
            fun whole(t: TextView) { for (l in 0 until t.lineCount) assertEquals("${t.text} in $w x $h $pos", 0, t.layout.getEllipsisCount(l)) }
            for (i in 0 until content.childCount) content.getChildAt(i).let { ch ->
                if (ch.visibility != View.VISIBLE) return@let
                used += ch.height + (ch.layoutParams as android.widget.LinearLayout.LayoutParams).topMargin
                if (ch is TextView) whole(ch)
            }
            whole(v.findViewById(R.id.word))
            v.findViewById<View>(R.id.speakWord).let { if (it.visibility == View.VISIBLE) assertTrue("speaker kept beside ${word.getString("en")}", it.width >= 44 * 3 - 1) }
            assertTrue("${word.getString("en")} $w x $h uses $used of ${v.height}", used <= v.height + 3)
        }
        val w = Store.words(c)
        draw("default", 300, 160, w[2]); draw("narrow", 160, 200, w[6]); draw("flat", 360, 70, w[0])
        set("align" to "center", "font" to "serif", "bgAlpha" to 60, "shadow" to false, "hideSk" to true, "size" to 34, "color" to "#E8B79E"); draw("styled", 340, 200, w[3])
        set("align" to "right", "valign" to "bottom", "font" to "condensed"); draw("right", 300, 200, w[4])
    }

    private fun drawQuiet(w: Int, h: Int, word: JSONObject): View {
        val o = Bundle().apply { putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, w); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, h) }
        val v = WordWidget.views(c, Store.settings(c), word, o).apply(c, FrameLayout(c)); val d = c.resources.displayMetrics.density
        v.measure(View.MeasureSpec.makeMeasureSpec((w * d).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((h * d).toInt(), View.MeasureSpec.EXACTLY)); v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    @Test fun tapRevealsThenMovesOnAndAlarmIsSet() {
        set("hideSk" to true)
        val m = AppWidgetManager.getInstance(c); val wid = shadowOf(m).createWidget(WordWidget::class.java, R.layout.widget_word)
        val a = id(Store.current(c)); val tap = Intent(c, WordWidget::class.java).setAction(WordWidget.ACTION_TAP)
        WordWidget().onReceive(c, tap); assertEquals(a, id(Store.current(c))); assertTrue(Store.revealed(c))
        WordWidget().onReceive(c, tap); assertNotEquals(a, id(Store.current(c))); assertFalse(Store.revealed(c))
        assertNotNull(shadowOf(m).getViewFor(wid))
        assertNotNull(shadowOf(c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).nextScheduledAlarm)
    }

    @Test fun speakerReadsWhatIsShown() {
        val w = Store.words(c)[2]
        set("speakPos" to "left"); assertEquals(View.VISIBLE, drawQuiet(300, 160, w).findViewById<View>(R.id.speakLeft).visibility); draw("left", 300, 160, w)
        set("speakPos" to "right"); assertEquals(View.VISIBLE, drawQuiet(300, 160, w).findViewById<View>(R.id.speak).visibility)
        set(); val v = drawQuiet(300, 160, w).findViewById<View>(R.id.speakWord)
        assertTrue(v.width >= 44 * 3 - 1)
        assertEquals(View.VISIBLE, v.visibility); v.performClick()
        val i = shadowOf(c as android.app.Application).nextStartedActivity
        assertEquals("com.dvaosem.word28.widget.SpeakActivity", i.component!!.className); assertEquals("by the way. By the way, who won?", i.getStringExtra("text"))
        drawQuiet(160, 200, w).let { n -> assertEquals(View.GONE, n.findViewById<View>(R.id.speak).visibility); assertEquals(View.VISIBLE, n.findViewById<View>(R.id.speakWord).visibility) }
        set("showSpeak" to false); assertEquals(View.GONE, drawQuiet(300, 160, w).findViewById<View>(R.id.speak).visibility)

        org.robolectric.shadows.ShadowTextToSpeech.addLanguageAvailability(java.util.Locale.UK)
        val am = c.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager; am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 5, 0)
        val a = org.robolectric.Robolectric.buildActivity(com.dvaosem.word28.widget.SpeakActivity::class.java, i).setup()
        val t = org.robolectric.shadows.ShadowTextToSpeech.getLastTextToSpeechInstance()
        shadowOf(t).onInitListener.onInit(android.speech.tts.TextToSpeech.SUCCESS); org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(i.getStringExtra("text"), shadowOf(t).lastSpokenText)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(21, java.util.concurrent.TimeUnit.SECONDS); assertTrue(a.get().isFinishing)
    }
}
