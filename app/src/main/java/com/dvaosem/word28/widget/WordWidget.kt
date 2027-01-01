package com.dvaosem.word28.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AlignmentSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.RemoteViews
import com.dvaosem.word28.R
import com.dvaosem.word28.ui.MainActivity
import org.json.JSONObject
import kotlin.math.ceil

/** Home-screen widget: only text on a transparent ground (the ground can be switched on in the app). */
class WordWidget : AppWidgetProvider() {

    override fun onUpdate(c: Context, mgr: AppWidgetManager, ids: IntArray) = refresh(c)
    override fun onAppWidgetOptionsChanged(c: Context, mgr: AppWidgetManager, id: Int, o: Bundle) = refresh(c)
    override fun onDisabled(c: Context) { alarms(c).cancel(tick(c)) }

    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            ACTION_TAP -> {
                val s = Store.settings(c)
                val hidden = s.optBoolean("hideSk") && !Store.revealed(c)
                Store.current(c)
                if (hidden) Store.reveal(c) else Store.next(c)
                refresh(c)
            }
            ACTION_KNOW, ACTION_DONT -> {
                i.getStringExtra("id")?.let { Store.grade(c, it, i.action == ACTION_KNOW) }
                Store.next(c); refresh(c)
            }
            ACTION_TICK -> {
                refresh(c)
                // once a day, new words come in even when the app is never opened
                if (Store.syncDue(c)) { val done = goAsync(); Thread { try { Store.sync(c, 8) } finally { done?.finish() } }.start() }
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> refresh(c)
            else -> super.onReceive(c, i)
        }
    }

    companion object {
        const val ACTION_TAP = "com.dvaosem.word28.TAP"
        const val ACTION_KNOW = "com.dvaosem.word28.KNOW"
        const val ACTION_DONT = "com.dvaosem.word28.DONT"
        const val ACTION_TICK = "com.dvaosem.word28.TICK"
        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        private fun alarms(c: Context) = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        private fun send(c: Context, action: String, req: Int) =
            PendingIntent.getBroadcast(c, req, Intent(c, WordWidget::class.java).setAction(action), FLAGS)
        private fun tick(c: Context) = send(c, ACTION_TICK, 1)

        fun ids(c: Context): IntArray =
            AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, WordWidget::class.java))

        /** Redraws every placed widget and plans the next change. */
        fun refresh(c: Context) {
            val ids = ids(c); if (ids.isEmpty()) return
            val mgr = AppWidgetManager.getInstance(c)
            val s = Store.settings(c); val w = Store.current(c)
            for (id in ids) mgr.updateAppWidget(id, views(c, s, w, mgr.getAppWidgetOptions(id)))
            // RTC without wake-up: the alarm waits for the screen instead of draining the battery at night
            val at = Store.nextChange(System.currentTimeMillis(), s) + 500
            if (Build.VERSION.SDK_INT < 31 || alarms(c).canScheduleExactAlarms()) alarms(c).setExact(AlarmManager.RTC, at, tick(c))
            else alarms(c).set(AlarmManager.RTC, at, tick(c))
        }

        fun views(c: Context, s: JSONObject, w: JSONObject?, options: Bundle?): RemoteViews {
            val rv = RemoteViews(c.packageName, if (s.optBoolean("shadow")) R.layout.widget_word_shadow else R.layout.widget_word)
            val full = (options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0).let { if (it > 0) it else 250 }
            // The speaker: right after the word, or at one side of the whole text (a narrow widget has no room for that)
            val wanted = if (w == null || !s.optBoolean("showSpeak")) "" else if (full < 230) "word" else s.optString("speakPos", "word")
            val width = full - 24 - (if (wanted == "left" || wanted == "right") 48 else 0)
            // on the smallest widgets a long phrase needs the whole width, so it goes without the speaker
            val tight = wanted == "word" && w!!.optString("en").let { e -> val z = 14 * c.resources.configuration.fontScale; lines(e, z, width - 44) > 2 || e.split(" ").maxOf { it.length } * CH * z > width - 44 }
            val speaker = if (tight) "" else wanted
            val wordWidth = width - (if (speaker == "word") 44 else 0)
            val height = (options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) ?: 0).let { if (it > 0) it else 110 } - 16
            val scale = c.resources.configuration.fontScale

            val color = color(s.optString("color"), Color.WHITE)
            val soft = Color.argb(215, Color.red(color), Color.green(color), Color.blue(color))
            val alpha = (s.optInt("bgAlpha").coerceIn(0, 100) * 255) / 100
            rv.setViewVisibility(R.id.bg, if (alpha == 0) View.GONE else View.VISIBLE)
            rv.setInt(R.id.bg, "setColorFilter", color(s.optString("bgColor"), Color.BLACK))
            rv.setInt(R.id.bg, "setImageAlpha", alpha)
            val vertical = when (s.optString("valign")) { "top" -> Gravity.TOP; "bottom" -> Gravity.BOTTOM; else -> Gravity.CENTER_VERTICAL }
            rv.setInt(R.id.content, "setGravity", vertical or when (s.optString("align")) { "center" -> Gravity.CENTER_HORIZONTAL; "right" -> Gravity.END; else -> Gravity.START })
            rv.setInt(R.id.row, "setGravity", vertical)

            val open = PendingIntent.getActivity(c, 3, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAGS)
            val hide = s.optBoolean("hideSk") && !Store.revealed(c)
            rv.setOnClickPendingIntent(R.id.root, if (w == null || (s.optString("tap") == "open" && !hide)) open else send(c, ACTION_TAP, 2))

            val en = w?.optString("en") ?: c.getString(R.string.widget_empty)
            val sk = w?.optString("sk").orEmpty(); val ex = w?.optString("ex").orEmpty(); val exSk = w?.optString("exSk").orEmpty()

            // The word shrinks until its longest part fits the width; it takes two lines, three only when it is already at its smallest.
            var size = s.optInt("size", 28).coerceIn(14, 60).toFloat(); val sub = s.optInt("exSize", 15).coerceIn(10, 30).toFloat()
            while (size > 14 && (en.split(" ").maxOf { it.length } * CH * size * scale > wordWidth || lines(en, size * scale, wordWidth) > 2)) size -= 1
            val skSize = sub * 1.15f
            // In a low widget the word gives way to its translation.
            fun high(t: String, sz: Float) =
                if (t === en) maxOf(lines(t, sz * scale, wordWidth) * sz * scale * LINE, if (speaker == "word") 28f else 0f)
                else lines(t, sz * scale, width, CH_TEXT) * sz * scale * LINE
            if (s.optBoolean("showSk") && sk.isNotEmpty()) {
                var low = size
                while (low > 16 && high(en, low) + high(sk, skSize) + 4 > height) low -= 1
                if (high(en, low) + high(sk, skSize) + 4 <= height) size = low
            }

            // What does not fit the height is left out whole: first the translated sentence, then the sentence, then the translation.
            var left = height - high(en, size)
            // "I know / I don't" come with the translation, never before it
            val grades = w != null && s.optBoolean("showGrade") && !hide && width >= 110 && left >= GRADE + high(sk, skSize) + 4
            if (grades) left -= GRADE
            fun room(on: Boolean, t: String, sz: Float): Boolean {
                if (!on || t.isEmpty()) return false
                val need = high(t, sz) + 4
                if (need > left) return false
                left -= need; return true
            }
            val showSk = room(s.optBoolean("showSk"), sk, skSize)
            val showEx = room(s.optBoolean("showEx"), ex, sub)
            val showExSk = showEx && room(s.optBoolean("showExSk"), exSk, sub)

            fun put(id: Int, text: String, sz: Float, ink: Int, bold: Boolean, on: Boolean) {
                rv.setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
                rv.setTextViewText(id, styled(text, s, bold))
                rv.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, sz)
                rv.setTextColor(id, ink)
            }
            put(R.id.word, en, size, color, s.optBoolean("bold", true), true)
            put(R.id.sk, if (hide) "• • •" else sk, skSize, soft, false, showSk)
            put(R.id.ex, ex, sub, color, false, showEx)
            put(R.id.exSk, if (hide) "• • •" else exSk, sub, soft, false, showExSk)

            // The text travels in the intent: what is read is always what is shown.
            val aloud = listOf(en, if (s.optBoolean("showEx")) ex else "").filter { it.isNotEmpty() }.joinToString(". ")
            val speak = PendingIntent.getActivity(c, 4, Intent(c, SpeakActivity::class.java).putExtra(SpeakActivity.TEXT, aloud)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION), FLAGS)
            for ((id, on) in listOf(R.id.speakWord to (speaker == "word"), R.id.speakLeft to (speaker == "left"), R.id.speak to (speaker == "right"))) {
                rv.setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
                rv.setInt(id, "setColorFilter", soft)
                rv.setOnClickPendingIntent(id, speak)
            }
            rv.setViewVisibility(R.id.grade, if (grades) View.VISIBLE else View.GONE)
            val en28 = s.optString("lang") == "en"
            for ((id, action, req, label) in listOf(Quad(R.id.dont, ACTION_DONT, 5, if (en28) "Don't know" else "Neviem"), Quad(R.id.know, ACTION_KNOW, 6, if (en28) "I know" else "Viem"))) {
                rv.setTextViewText(id, label); rv.setTextColor(id, color)
                rv.setOnClickPendingIntent(id, PendingIntent.getBroadcast(c, req, Intent(c, WordWidget::class.java).setAction(action).putExtra("id", w?.optString("id")), FLAGS))
            }
            return rv
        }

        private data class Quad(val view: Int, val action: String, val req: Int, val label: String)

        private const val CH = 0.6f       // average width of a letter, in type sizes: the bold word
        private const val CH_TEXT = 0.55f // and the text under it
        private const val LINE = 1.22f
        private const val GRADE = 46

        fun lines(t: String, size: Float, width: Int, ch: Float = CH): Int {
            var n = 1; var x = 0f; val space = 0.28f * size
            for (word in t.split(" ")) {
                val l = word.length * ch * size
                if (x > 0 && x + space + l > width) { n++; x = l } else x += (if (x > 0) space else 0f) + l
                if (l > width) n += ceil(l / width).toInt() - 1
            }
            return n
        }

        private fun color(hex: String, fallback: Int) = try { Color.parseColor(hex) } catch (e: Exception) { fallback }

        /** Font, weight and alignment travel as spans: RemoteViews has no setters for them. */
        private fun styled(text: String, s: JSONObject, bold: Boolean): CharSequence = SpannableString(text).apply {
            val f = Spanned.SPAN_INCLUSIVE_INCLUSIVE
            val family = when (s.optString("font")) { "serif" -> "serif"; "mono" -> "monospace"; "condensed" -> "sans-serif-condensed"; "light" -> "sans-serif-light"; else -> "sans-serif" }
            setSpan(TypefaceSpan(family), 0, length, f)
            if (bold) setSpan(StyleSpan(Typeface.BOLD), 0, length, f)
            val a = when (s.optString("align")) { "center" -> Layout.Alignment.ALIGN_CENTER; "right" -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
            setSpan(AlignmentSpan.Standard(a), 0, length, f)
        }
    }
}
