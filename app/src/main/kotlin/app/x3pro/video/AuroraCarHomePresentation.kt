package app.x3pro.video

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.preference.PreferenceManager
import app.x3pro.obd.ObdClient
import app.x3pro.obd.ObdSnapshot
import app.x3pro.settings.AppSettings
import app.x3pro.widgets.NowPlayingInfo
import org.json.JSONArray
import org.json.JSONObject

/**
 * Aurora Drive's alternative home presentation. Runs in the existing car
 * VirtualDisplay, leaving the original protocol, navigation, media and apps intact.
 * The illustrated home map is a shortcut, NOT live Google Maps navigation.
 */
class AuroraCarHomePresentation(
    context: Context,
    display: Display,
    private val tiles: List<CarHomePresentation.Tile>,
    private val onHome: () -> Unit,
) : CarScreenPresentation(context, display, onHome) {
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var ready = false
    private var statusText = ""
    private var weather: WeatherProvider.Weather? = null
    private var obdSnapshot = ObdSnapshot()
    private var obd: ObdClient? = null

    override fun onNavBack(): Boolean = true

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = app.x3pro.i18n.AppLanguage.uiContext(this.context)
        val frame = FrameLayout(ui).apply { setBackgroundColor(Color.parseColor("#0c1117")) }
        val screen = WebView(ui).apply {
            setBackgroundColor(Color.parseColor("#0c1117"))
            overScrollMode = WebView.OVER_SCROLL_NEVER
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.allowFileAccess = true
            settings.allowContentAccess = false
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.mediaPlaybackRequiresUserGesture = true
            addJavascriptInterface(Bridge(), "AuroraAndroid")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                override fun onPageFinished(view: WebView, url: String) {
                    if (url == HOME_URL) {
                        ready = true
                        refresh()
                    }
                }
            }
            loadUrl(HOME_URL)
        }
        web = screen
        frame.addView(screen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        YouTubeMusicHolder.attachBackgroundHost(frame)
        addFrameTicker(frame, Color.parseColor("#0c1117"))
        setContentView(frame)

        obd = ObdClient(ui, AppSettings.obdAddress(ui)) { next ->
            obdSnapshot = next
            sendTelemetry()
        }.also { it.start() }
        main.post(mediaTick)
    }

    fun setStatus(text: String) { statusText = text; sendStatus() }
    fun setWeather(data: WeatherProvider.Weather?) { weather = data; sendWeather() }

    private fun evaluate(command: String) {
        if (ready) web?.evaluateJavascript(command, null)
    }
    private fun sendStatus() { evaluate("window.AuroraSetStatus(${JSONObject.quote(statusText)});") }
    private fun sendWeather() { evaluate("window.AuroraSetWeather(${weather?.temp ?: "null"});") }
    private fun sendTiles() {
        val array = JSONArray()
        tiles.forEach { array.put(JSONObject().put("key", it.key).put("label", it.label)) }
        evaluate("window.AuroraSetTiles($array);")
    }
    private fun sendTelemetry() {
        val s = obdSnapshot
        val data = JSONObject().apply {
            put("connected", s.connected)
            put("speedKmh", if (s.connected) s.speedKmh ?: JSONObject.NULL else JSONObject.NULL)
            put("rpm", if (s.connected) s.rpm ?: JSONObject.NULL else JSONObject.NULL)
            put("coolantC", if (s.connected) s.coolantC ?: JSONObject.NULL else JSONObject.NULL)
            put("throttlePct", if (s.connected) s.loadPct ?: JSONObject.NULL else JSONObject.NULL)
            put("voltage", if (s.connected) s.batteryV?.replace("V", "")?.trim()?.toDoubleOrNull() ?: JSONObject.NULL else JSONObject.NULL)
        }
        evaluate("window.AuroraSetTelemetry($data);")
    }

    private fun sendMedia() {
        YouTubeMusicHolder.refreshState()
        val quran = QuranPlayerHolder.isActive()
        val radio = RadioPlayerHolder.isActive()
        val music = !quran && !radio && YouTubeMusicHolder.isActive()
        val external = !quran && !radio && !music && NowPlayingInfo.hasExternalSession()
        val title = when {
            quran -> "Quran recitation"
            radio -> "Internet radio"
            music -> YouTubeMusicHolder.title ?: "YouTube Music"
            external -> NowPlayingInfo.title ?: "Now playing"
            else -> "No media playing"
        }
        val artist = when {
            music -> YouTubeMusicHolder.artist ?: "YouTube Music"
            external -> NowPlayingInfo.artist ?: "Media player"
            quran -> "Quran"
            radio -> "Radio"
            else -> "Open an app to listen"
        }
        val playing = when {
            quran -> QuranPlayerHolder.player?.playWhenReady == true
            radio -> RadioPlayerHolder.player?.playWhenReady == true
            music -> YouTubeMusicHolder.isPlaying
            external -> NowPlayingInfo.isPlaying
            else -> false
        }
        evaluate("window.AuroraSetMedia(${JSONObject().put("title", title).put("artist", artist).put("playing", playing)});")
    }
    private val mediaTick = object : Runnable {
        override fun run() {
            sendMedia()
            main.postDelayed(this, 3000L)
        }
    }

    private fun refresh() { sendTiles(); sendStatus(); sendWeather(); sendTelemetry(); sendMedia() }
    private inner class Bridge {
        @JavascriptInterface fun launch(name: String?) {
            if (name.isNullOrBlank() || name.length > 100) return
            main.post { perform(name) }
        }
    }

    private fun tap(key: String) { tiles.firstOrNull { it.key == key }?.onTap?.invoke() }
    private fun media(action: String) {
        when (action) {
            "previous" -> when {
                QuranPlayerHolder.isActive() -> QuranPlayerHolder.player?.seekToPreviousMediaItem()
                YouTubeMusicHolder.isActive() -> YouTubeMusicHolder.prevTrack()
                NowPlayingInfo.hasExternalSession() -> NowPlayingInfo.prevTrack(context)
            }
            "next" -> when {
                QuranPlayerHolder.isActive() -> QuranPlayerHolder.player?.seekToNextMediaItem()
                YouTubeMusicHolder.isActive() -> YouTubeMusicHolder.nextTrack()
                NowPlayingInfo.hasExternalSession() -> NowPlayingInfo.nextTrack(context)
            }
            "toggle" -> when {
                QuranPlayerHolder.player != null -> QuranPlayerHolder.player?.let { it.playWhenReady = !it.playWhenReady }
                RadioPlayerHolder.player != null -> RadioPlayerHolder.player?.let { it.playWhenReady = !it.playWhenReady }
                YouTubeMusicHolder.isActive() -> YouTubeMusicHolder.togglePlayPause()
                NowPlayingInfo.hasExternalSession() -> NowPlayingInfo.togglePlayPause(context)
            }
        }
        sendMedia()
    }
    private fun perform(action: String) {
        when {
            action == "classic" -> {
                PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .putBoolean("aurora_home_enabled", false).apply()
                onHome()
            }
            action == "home" -> onHome()
            action.startsWith("tile:") -> tap(action.removePrefix("tile:"))
            action.startsWith("media:") -> media(action.removePrefix("media:"))
        }
    }

    override fun onStop() {
        main.removeCallbacks(mediaTick)
        obd?.stop()
        obd = null
        ready = false
        web?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.removeJavascriptInterface("AuroraAndroid")
            it.stopLoading()
            it.destroy()
        }
        web = null
        super.onStop()
    }

    companion object { private const val HOME_URL = "file:///android_asset/aurora/aurora.html" }
}
