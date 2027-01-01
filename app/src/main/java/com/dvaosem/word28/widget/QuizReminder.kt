package com.dvaosem.word28.widget

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.dvaosem.word28.R
import com.dvaosem.word28.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Daily "time for the quiz" notification at the hour set in the app; silent on a day when the quiz is already done. */
class QuizReminder : BroadcastReceiver() {

    override fun onReceive(c: Context, i: Intent) {
        if (i.action == ACTION_QUIZ) notify(c)
        schedule(c) // also after a restart, an update or a change of the clock
    }

    companion object {
        const val ACTION_QUIZ = "com.dvaosem.word28.QUIZ"
        const val EXTRA_QUIZ = "quiz"
        private const val ID = 28
        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        fun today(now: Long = System.currentTimeMillis()): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))

        fun nextAt(now: Long, hhmm: String): Long = Calendar.getInstance().apply {
            timeInMillis = now; val m = Store.minutesOf(hhmm)
            set(Calendar.HOUR_OF_DAY, m / 60); set(Calendar.MINUTE, m % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= now) add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis

        fun schedule(c: Context) {
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(c, 7, Intent(c, QuizReminder::class.java).setAction(ACTION_QUIZ), FLAGS)
            val s = Store.settings(c)
            if (!s.optBoolean("quizOn")) { am.cancel(pi); return }
            val at = nextAt(System.currentTimeMillis(), s.optString("quizAt", "19:00"))
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }

        fun notify(c: Context) {
            val s = Store.settings(c)
            if (!s.optBoolean("quizOn") || s.optString("quizLast") == today()) return
            val en = s.optString("lang") == "en"
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel("quiz", if (en) "Daily quiz" else "Denný kvíz", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(c, 8, Intent(c, MainActivity::class.java).putExtra(EXTRA_QUIZ, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAGS)
            nm.notify(ID, NotificationCompat.Builder(c, "quiz").setSmallIcon(R.drawable.ic_quiz).setColor(0xFFD08B6C.toInt())
                .setContentTitle(if (en) "Time for the quiz" else "Čas na kvíz")
                .setContentText(if (en) "How many of today's words do you know?" else "Koľko z dnešných slov už vieš?")
                .setContentIntent(open).setAutoCancel(true).build())
        }

        fun clear(c: Context) = (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID)
    }
}
