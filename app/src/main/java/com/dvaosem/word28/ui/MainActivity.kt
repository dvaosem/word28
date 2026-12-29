package com.dvaosem.word28.ui

import android.Manifest
import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.webkit.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import com.dvaosem.word28.R
import com.dvaosem.word28.widget.QuizReminder
import com.dvaosem.word28.widget.Store
import com.dvaosem.word28.widget.WordWidget
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Shows the bundled UI (web/index.html), so the app works offline. All data lives in [Store]. */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val HOST = "appassets.androidplatform.net"
        private const val START_URL = "https://$HOST/index.html"
        private const val FEED_URL = "https://dvaosem.com/word28/words.json"
    }

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    @Volatile private var pendingUpdateUrl: String? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    @Volatile private var shared = ""
    @Volatile private var wantsQuiz = false

    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> jsCall("w28OnNotify", ok.toString()) }

    private fun take(i: Intent?) {
        val text = when (i?.action) {
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }
        if (!text.isNullOrBlank()) shared = text.take(1000)
        if (i?.getBooleanExtra(QuizReminder.EXTRA_QUIZ, false) == true) wantsQuiz = true
    }

    private val fileChooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        filePathCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data))
        filePathCallback = null
    }

    private fun jsCall(fn: String, arg: String) = runOnUiThread { webView.evaluateJavascript("window.$fn&&window.$fn($arg)", null) }

    inner class Bridge {
        private val c get() = this@MainActivity

        @JavascriptInterface fun getData(): String = Store.data(c).toString()
        @JavascriptInterface fun saveData(json: String): Boolean = Store.saveData(c, json).also { WordWidget.refresh(c) }
        @JavascriptInterface fun getSettings(): String = Store.settings(c).toString()
        @JavascriptInterface fun saveSettings(json: String): Boolean = Store.saveSettings(c, json).also { WordWidget.refresh(c); QuizReminder.schedule(c) }

        @JavascriptInterface
        fun getState(): String {
            val w = Store.current(c)
            return JSONObject().put("id", w?.optString("id") ?: "").put("nextAt", Store.nextChange(System.currentTimeMillis(), Store.settings(c)))
                .put("hist", JSONArray(Store.history(c))).put("shown", JSONArray(Store.shown(c))).toString()
        }

        @JavascriptInterface fun next() { Store.next(c); WordWidget.refresh(c) }
        @JavascriptInterface fun prev() { Store.prev(c); WordWidget.refresh(c) }
        @JavascriptInterface fun show(id: String) { Store.show(c, id); WordWidget.refresh(c) }
        /** Spaced repetition; answers with the changed word. */
        @JavascriptInterface fun grade(id: String, ok: Boolean): String = (Store.grade(c, id, ok) ?: JSONObject()).toString()

        /** Text shared from another app, once; empty when there is none. */
        @JavascriptInterface fun takeShared(): String = shared.also { shared = "" }
        /** True once after a tap on the quiz notification. */
        @JavascriptInterface fun takeQuiz(): Boolean = wantsQuiz.also { wantsQuiz = false }

        @JavascriptInterface fun canNotify(): Boolean = NotificationManagerCompat.from(c).areNotificationsEnabled()
        /** Asks for the notification permission; answers via window.w28OnNotify(allowed). */
        @JavascriptInterface
        fun askNotify() = runOnUiThread { if (Build.VERSION.SDK_INT >= 33) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS) else jsCall("w28OnNotify", canNotify().toString()) }
        @JavascriptInterface
        fun openNotifySettings() = runOnUiThread { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
        @JavascriptInterface fun quizDone() = QuizReminder.clear(c)

        /** Suggested translation from MyMemory (free public service), only on the person's tap; answers via window.w28OnTranslate(source, text or null). */
        @JavascriptInterface
        fun translate(text: String) {
            Thread {
                val out = try {
                    val url = "https://api.mymemory.translated.net/get".toHttpUrl().newBuilder().addQueryParameter("q", text.take(200)).addQueryParameter("langpair", "en|sk").build()
                    OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build().newCall(Request.Builder().url(url).build()).execute().use { r ->
                        val o = JSONObject(r.body!!.string())
                        if (r.isSuccessful && o.optInt("responseStatus") == 200) o.getJSONObject("responseData").getString("translatedText").trim().takeIf { it.isNotEmpty() && !it.startsWith("MYMEMORY") } else null
                    }
                } catch (e: Exception) { null }
                jsCall("w28OnTranslate", JSONObject.quote(text) + "," + (if (out == null) "null" else JSONObject.quote(out)))
            }.start()
        }

        @JavascriptInterface fun widgetCount(): Int = WordWidget.ids(c).size

        /** False when the launcher cannot pin a widget by itself. */
        @JavascriptInterface
        fun pinWidget(): Boolean {
            val m = AppWidgetManager.getInstance(c)
            return m.isRequestPinAppWidgetSupported && m.requestPinAppWidget(ComponentName(c, WordWidget::class.java), null, null)
        }

        /** False when there is no English voice (or no speech engine) in the phone. */
        @JavascriptInterface
        fun speak(text: String): Boolean = ttsReady && tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "w28") == TextToSpeech.SUCCESS

        /** Saves into Downloads. On Android 9 and older, opens the share sheet instead. */
        @JavascriptInterface
        fun saveFile(name: String, mime: String, base64: String): String {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (Build.VERSION.SDK_INT < 29) { share(name, mime, bytes); return "share" }
            return try {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
                contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
                "saved"
            } catch (e: Exception) { "error" }
        }

        @JavascriptInterface fun shareFile(name: String, mime: String, base64: String) = share(name, mime, Base64.decode(base64, Base64.DEFAULT))

        /** Word list of dvaosem.com; answers via window.w28OnFeed(text or null, manual). */
        @JavascriptInterface
        fun fetchFeed(manual: Boolean) {
            Thread {
                val text = try {
                    OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
                        .newCall(Request.Builder().url("$FEED_URL?t=${System.currentTimeMillis() / 600000}").header("User-Agent", "Mozilla/5.0 (Linux; Android) Word28").build())
                        .execute().use { r -> if (r.isSuccessful) r.body?.string()?.also { JSONObject(it).getJSONArray("words") } else null }
                } catch (e: Exception) { null }
                jsCall("w28OnFeed", (if (text == null) "null" else JSONObject.quote(text)) + "," + manual)
            }.start()
        }

        @JavascriptInterface
        fun setBars(hex: String, light: Boolean) = runOnUiThread {
            val col = try { Color.parseColor(hex) } catch (e: Exception) { return@runOnUiThread }
            findViewById<android.view.View>(R.id.webview).setBackgroundColor(col)
            window.decorView.setBackgroundColor(col)
            @Suppress("DEPRECATION") run { window.statusBarColor = col; window.navigationBarColor = col }
            WindowInsetsControllerCompat(window, window.decorView).apply { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }
        }

        // ----- updates from GitHub Releases -----
        @JavascriptInterface fun getAppBuild(): Int = UpdateManager.currentBuild(c)

        /** Answers via window.w28OnUpdate({current, latest, notes, manual, error}). */
        @JavascriptInterface
        fun checkUpdate(manual: Boolean) {
            Thread {
                val rel = UpdateManager.latest(); pendingUpdateUrl = rel?.apkUrl
                jsCall("w28OnUpdate", JSONObject().put("current", UpdateManager.currentBuild(c)).put("latest", rel?.build ?: 0)
                    .put("notes", rel?.notes ?: "").put("manual", manual).put("error", rel == null).toString())
            }.start()
        }

        /** Progress via window.w28OnUpdateProgress(p): 0..100 download, 101 installer opened, -1 failed, -2 needs "install unknown apps". */
        @JavascriptInterface
        fun installUpdate() {
            val url = pendingUpdateUrl ?: run { jsCall("w28OnUpdateProgress", "-1"); return }
            if (!UpdateManager.canInstall(c)) {
                runOnUiThread { UpdateManager.openInstallPermissionSettings(c) }
                jsCall("w28OnUpdateProgress", "-2"); return
            }
            Thread {
                val apk = UpdateManager.download(c, url) { p -> jsCall("w28OnUpdateProgress", p.toString()) }
                if (apk == null) { jsCall("w28OnUpdateProgress", "-1"); return@Thread }
                runOnUiThread { UpdateManager.installSession(c, apk) }
                jsCall("w28OnUpdateProgress", "101")
            }.start()
        }
    }

    private fun share(name: String, mime: String, bytes: ByteArray) {
        val f = File(File(cacheDir, "shared").apply { mkdirs() }, File(name).name).apply { writeBytes(bytes) }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        runOnUiThread {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = mime; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, name))
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        webView = findViewById(R.id.webview)
        if (savedInstanceState == null) take(intent)
        QuizReminder.schedule(this)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { view, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        tts = TextToSpeech(this) { st ->
            ttsReady = st == TextToSpeech.SUCCESS && (tts?.setLanguage(Locale.UK) ?: -2) >= TextToSpeech.LANG_AVAILABLE
        }

        val loader = WebViewAssetLoader.Builder().addPathHandler("/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        webView.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            allowFileAccess = false; allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(false); textZoom = 100
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = loader.shouldInterceptRequest(request.url)
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == HOST) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (e: Exception) { }
                return true
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    // file managers disagree on the type of .csv, so any file may be picked; the UI checks its content
                    fileChooser.launch(Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")); true
                } catch (e: Exception) { filePathCallback = null; false }
            }
        }
        webView.addJavascriptInterface(Bridge(), "Word28")
        webView.loadUrl(START_URL)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("(window.w28Back&&window.w28Back())?'1':'0'") { r -> if (r?.contains("1") != true) finish() }
            }
        })
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); take(i) } // the UI picks it up in onResume
    override fun onResume() { super.onResume(); webView.onResume(); jsCall("w28OnResume", "") }
    override fun onPause() { super.onPause(); webView.onPause() }
    override fun onDestroy() { tts?.shutdown(); webView.destroy(); super.onDestroy() }
}
