package com.swingverse.offline

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Full-screen landscape game, ONLINE or OFFLINE. Back = pause menu; two quick Backs = leave. */
class GameActivity : Activity() {

    private lateinit var web: WebView
    private var lastBack = 0L

    companion object {
        const val EXTRA_ONLINE = "online"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Entering the game, in either mode, turns the phone to landscape.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val store = SiteStore(this)
        if (!store.installed()) {
            finish()
            return
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        capRefreshRate()

        val shim = assets.open("offline-shim.js").bufferedReader().use { it.readText() }
        val server = OfflineServer(store, SiteSync(store), shim, intent.getBooleanExtra(EXTRA_ONLINE, false))

        web = WebView(this)
        web.setBackgroundColor(Color.BLACK)
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
            builtInZoomControls = false
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            safeBrowsingEnabled = false // everything is served from this app, nothing to look up
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                server.handle(request)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.host != Cfg.HOST

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // The system reclaimed the web process (memory): start the game screen again.
                finish()
                startActivity(Intent(this@GameActivity, GameActivity::class.java).putExtra(EXTRA_ONLINE, intent.getBooleanExtra(EXTRA_ONLINE, false)))
                return true
            }
        }
        setContentView(web)
        hideBars()

        web.loadUrl(Cfg.ORIGIN + "/")
    }

    /** Holds the screen at [Cfg.GAME_REFRESH_HZ] while the game is open (see Cfg). */
    private fun capRefreshRate() {
        val hz = Cfg.GAME_REFRESH_HZ
        if (hz <= 0f) return
        try {
            val lp = window.attributes
            lp.preferredRefreshRate = hz
            @Suppress("DEPRECATION")
            val display = windowManager.defaultDisplay
            val now = display.mode
            val best = display.supportedModes
                .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
                .minByOrNull { Math.abs(it.refreshRate - hz) }
            if (best != null && Math.abs(best.refreshRate - hz) < 2f) lp.preferredDisplayModeId = best.modeId
            window.attributes = lp
        } catch (e: Exception) {
            // A device that refuses the hint simply keeps its own refresh rate.
        }
    }

    private fun hideBars() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val now = SystemClock.uptimeMillis()
        if (now - lastBack < 700) {
            finish()
            return
        }
        lastBack = now
        // The game's pause menu answers to Escape.
        web.evaluateJavascript(
            "(()=>{const t=document.activeElement||document.body;" +
                "for(const n of ['keydown','keyup'])t.dispatchEvent(new KeyboardEvent(n," +
                "{key:'Escape',code:'Escape',keyCode:27,which:27,bubbles:true,cancelable:true}))})()",
            null,
        )
    }

    override fun onPause() {
        super.onPause()
        if (::web.isInitialized) web.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.onResume()
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }
}
