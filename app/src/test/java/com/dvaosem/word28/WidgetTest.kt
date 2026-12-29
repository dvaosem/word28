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
    private fun set(vararg p: Pair<String, Any>) { val s = Store.DEFAULTS; p.forEach { s.put(it.first, it.second) }; Store.saveSettings(c, s.toString()) }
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
        for ((w, h) in listOf(300 to 160, 360 to 110, 160 to 200, 130 to 60)) for (word in Store.words(c)) {
            set(); val v = drawQuiet(w, h, word)
            val content = v.findViewById<View>(R.id.content) as android.view.ViewGroup
            var used = content.paddingTop + content.paddingBottom
            for (i in 0 until content.childCount) content.getChildAt(i).let { ch ->
                if (ch !is TextView && ch.visibility == View.VISIBLE) used += ch.height
                val t = ch as? TextView ?: return@let
                if (t.visibility == View.VISIBLE) {
                    used += t.height + (t.layoutParams as android.widget.LinearLayout.LayoutParams).topMargin
                    for (l in 0 until t.lineCount) assertEquals("${t.text} in $w x $h", 0, t.layout.getEllipsisCount(l))
                }
            }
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
        set(); val w = Store.words(c)[2]
        val v = drawQuiet(300, 160, w).findViewById<View>(R.id.speak)
        assertEquals(View.VISIBLE, v.visibility); v.performClick()
        val i = shadowOf(c as android.app.Application).nextStartedActivity
        assertEquals("com.dvaosem.word28.widget.SpeakActivity", i.component!!.className); assertEquals("by the way. By the way, who won?", i.getStringExtra("text"))
        drawQuiet(160, 200, w).let { n -> assertEquals(View.GONE, n.findViewById<View>(R.id.speak).visibility); assertEquals(View.VISIBLE, n.findViewById<View>(R.id.speakLow).visibility) }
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
