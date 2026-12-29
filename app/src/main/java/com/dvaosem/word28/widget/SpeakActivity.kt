package com.dvaosem.word28.widget

import android.app.Activity
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.MotionEvent
import android.widget.Toast
import com.dvaosem.word28.R
import java.util.Locale

/**
 * Reads the widget's text aloud. An invisible activity rather than a service or receiver: Android lets
 * a visible app play sound at once, while a background one may be stopped. It closes when the speech ends or on a touch.
 */
class SpeakActivity : Activity() {

    companion object { const val TEXT = "text" }

    private var tts: TextToSpeech? = null
    private var ready = false
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if ((getSystemService(AUDIO_SERVICE) as AudioManager).getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return stop(R.string.muted)
        main.postDelayed({ stop() }, 20000) // whatever the speech engine does, never stay open
        tts = TextToSpeech(this) { st -> main.post {
            if (isFinishing) return@post
            ready = st == TextToSpeech.SUCCESS && (tts?.setLanguage(Locale.UK) ?: -2) >= TextToSpeech.LANG_AVAILABLE
            if (ready) say() else stop(R.string.no_voice)
        } }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { main.post { stop() } }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { main.post { stop() } }
        })
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); if (ready) say() }

    private fun say() {
        if (tts?.speak(intent.getStringExtra(TEXT).orEmpty(), TextToSpeech.QUEUE_FLUSH, null, "w28") != TextToSpeech.SUCCESS) stop(R.string.no_voice)
    }

    private fun stop(message: Int = 0) {
        if (isFinishing) return
        if (message != 0) Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean { stop(); return true }
    override fun onStop() { super.onStop(); stop() }
    override fun onDestroy() { main.removeCallbacksAndMessages(null); tts?.shutdown(); super.onDestroy() }
}
