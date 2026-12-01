package com.spaceq.kiosk

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout

class MainActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private val handler = Handler(Looper.getMainLooper())

    private var loadedUrl: String? = null
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var tapCount = 0
    private var lastTapTime = 0L

    private val retryRunnable = Runnable {
        loadedUrl?.let { loadPage(it) }
    }

    private val reloadRunnable = object : Runnable {
        override fun run() {
            loadedUrl?.let { loadPage(it) }
            scheduleReload()
        }
    }

    @Suppress("DEPRECATION")
    private fun online(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        return if (Build.VERSION.SDK_INT >= 23) {
            val n = cm.activeNetwork ?: return false
            val c = cm.getNetworkCapabilities(n) ?: return false
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } else {
            cm.activeNetworkInfo?.isConnected == true
        }
    }

    /** Offline: load the page shell from the WebView cache instead of failing. */
    private fun loadPage(url: String) {
        webView.settings.cacheMode =
            if (online()) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
        webView.loadUrl(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            loadWithOverviewMode = true
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        webView.addJavascriptInterface(NativeBridge(), "SpaceQNative")

        webView.webViewClient = object : WebViewClient() {
            // Serve stored images/videos from disk (offline + no repeat Cloudinary downloads).
            override fun shouldInterceptRequest(
                view: WebView, request: WebResourceRequest
            ): WebResourceResponse? =
                MediaCache.serve(request.url.toString(), request.method, request.requestHeaders)

            override fun onReceivedError(
                view: WebView, request: WebResourceRequest, error: WebResourceError
            ) {
                if (request.isForMainFrame) onLoadFailed()
            }

            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun onReceivedError(
                view: WebView, errorCode: Int, description: String?, failingUrl: String?
            ) {
                if (failingUrl != null && failingUrl == loadedUrl) onLoadFailed()
            }

            @TargetApi(26)
            override fun onRenderProcessGone(
                view: WebView, detail: RenderProcessGoneDetail
            ): Boolean {
                handler.post { recreate() }
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            // Replace the white "play triangle" WebView paints while a video loads/stalls.
            override fun getDefaultVideoPoster(): android.graphics.Bitmap? {
                val b = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
                b.eraseColor(Color.BLACK)
                return b
            }

            override fun getVideoLoadingProgressView(): View? = View(this@MainActivity).apply {
                setBackgroundColor(Color.BLACK)
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customCallback = callback
                view.setBackgroundColor(Color.BLACK)
                root.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }

            override fun onHideCustomView() {
                hideCustomView()
            }
        }

        root.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        Foreground.onResume()
        hideSystemUi()

        val url = Prefs.url(this)
        if (url.isBlank()) {
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }
        Foreground.syncService(this)
        webView.onResume()
        if (url != loadedUrl) {
            loadedUrl = url
            loadPage(url)
        }
        scheduleReload()
    }

    override fun onPause() {
        handler.removeCallbacks(reloadRunnable)
        handler.removeCallbacks(retryRunnable)
        webView.onPause()
        Foreground.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        root.removeAllViews()
        webView.destroy()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    // ---- helpers -------------------------------------------------------

    private fun scheduleReload() {
        handler.removeCallbacks(reloadRunnable)
        val minutes = Prefs.reloadMinutes(this)
        if (minutes > 0) handler.postDelayed(reloadRunnable, minutes * 60_000L)
    }

    private fun onLoadFailed() {
        webView.loadDataWithBaseURL(
            null,
            "<html><body style='margin:0;background:#000'></body></html>",
            "text/html", "utf-8", null
        )
        handler.removeCallbacks(retryRunnable)
        handler.postDelayed(retryRunnable, 10_000L)
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    private fun hideCustomView() {
        customView?.let { root.removeView(it) }
        customView = null
        customCallback?.onCustomViewHidden()
        customCallback = null
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 5 quick taps on the top-left corner (touch) or 5 quick BACK presses (remote) = settings. */
    private fun escapeTap() {
        val now = SystemClock.elapsedRealtime()
        tapCount = if (now - lastTapTime > 3000) 1 else tapCount + 1
        lastTapTime = now
        if (tapCount >= 5) {
            tapCount = 0
            openSettings()
        }
    }

    private fun openSettings() {
        val pin = Prefs.pin(this)
        if (pin.isEmpty()) {
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "PIN"
        }
        AlertDialog.Builder(this)
            .setTitle("Enter PIN")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                if (input.text.toString() == pin) {
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- input ---------------------------------------------------------

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN && ev.x < dp(100) && ev.y < dp(100)) {
            escapeTap()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> {
                    openSettings()
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (customView != null) hideCustomView() else escapeTap()
                    return true
                }
            }
        }
        if (e.keyCode == KeyEvent.KEYCODE_BACK) return true
        return super.dispatchKeyEvent(e)
    }
}
