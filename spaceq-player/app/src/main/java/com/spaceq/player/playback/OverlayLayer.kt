package com.spaceq.player.playback

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.spaceq.player.core.AppLog
import org.json.JSONObject

/**
 * Feature Editor overlays (scrolling ticker, frame, cube, mascot, QR) on top of playback.
 * A transparent WebView shows the CMS page /player-overlay, the same drawing code the web
 * player uses, so what you design in the CMS looks the same on the TV. Settings come from
 * the manifest; the WebView is only created and shown while a screen has overlays turned on.
 */
class OverlayLayer(
    private val activity: Activity,
    private val baseUrl: () -> String,
    /** Squeeze Band: where the content goes (fractions of the screen); null = full screen. */
    private val onSqueeze: (android.graphics.RectF?) -> Unit = {},
    /** Squeeze Band: a sponsor image finished its turn (counted like a play). */
    private val onBandPlayed: (contentId: String, title: String, ms: Long) -> Unit = { _, _, _ -> },
) {
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var json = ""
    private var active = false
    private var loaded = false
    private var loading = false
    private var failures = 0

    /** The view to add above the stage (created on first use). */
    fun view(): WebView? {
        if (web == null) web = create()
        return web
    }

    fun update(overlaysJson: String, hasOverlays: Boolean) {
        json = overlaysJson
        val wasActive = active
        active = hasOverlays
        val v = view() ?: return
        if (!active) {
            onSqueeze(null)
            v.visibility = View.GONE
            if (loaded) push()
            if (wasActive) AppLog.i("Screen overlays off")
            return
        }
        v.visibility = View.VISIBLE
        if (!wasActive) AppLog.i("Screen overlays on (ticker / frame / cube / mascot / QR)")
        if (loaded) push() else load()
    }

    fun hide() { web?.visibility = View.GONE; onSqueeze(null) }
    fun show() { if (active) web?.visibility = View.VISIBLE }

    fun release() {
        main.removeCallbacksAndMessages(null)
        runCatching { web?.destroy() }
        web = null
    }

    private fun load() {
        val v = web ?: return
        if (loading) return
        loading = true
        v.loadUrl(baseUrl().trimEnd('/') + "/player-overlay")
    }

    private fun push() {
        web?.evaluateJavascript("window.__spaceqOverlay&&window.__spaceqOverlay(${JSONObject.quote(json)})", null)
    }

    /** Called from /player-overlay (JS thread): hand over to the main thread. */
    private inner class Bridge {
        @android.webkit.JavascriptInterface
        fun squeeze(x: Double, y: Double, w: Double, h: Double) {
            val full = x <= 0.001 && y <= 0.001 && w >= 0.999 && h >= 0.999
            val r = if (full || !(w > 0.2 && h > 0.2)) null
            else android.graphics.RectF(x.toFloat(), y.toFloat(), (x + w).toFloat().coerceAtMost(1f), (y + h).toFloat().coerceAtMost(1f))
            main.post { if (active || r == null) onSqueeze(r) }
        }

        @android.webkit.JavascriptInterface
        fun bandPlayed(contentId: String, title: String, ms: Double) {
            if (contentId.isBlank() || ms < 1000) return
            main.post { onBandPlayed(contentId.take(128), title.take(160), ms.toLong()) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(): WebView? = try {
        WebView(activity).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = false
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webChromeClient = WebChromeClient()
            addJavascriptInterface(Bridge(), "SpaceQOverlay")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    CmsWeb.intercept(activity, baseUrl(), request)

                override fun onPageFinished(view: WebView, url: String) {
                    if (!url.contains("/player-overlay")) return
                    loading = false
                    if (!loaded) { loaded = true; failures = 0; view.settings.cacheMode = WebSettings.LOAD_DEFAULT }
                    push()
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (!request.isForMainFrame) return
                    loading = false
                    loaded = false
                    failures++
                    // Offline after a restart: use the copy the WebView cached last time, then keep retrying.
                    view.settings.cacheMode = if (failures % 2 == 1) WebSettings.LOAD_CACHE_ELSE_NETWORK else WebSettings.LOAD_DEFAULT
                    if (failures == 1) AppLog.w("Screen overlays could not load yet; retrying")
                    main.postDelayed({ if (active) load() }, if (failures % 2 == 1) 1_000L else 30_000L)
                }
            }
        }
    } catch (t: Throwable) {
        AppLog.e("WebView unavailable on this TV; screen overlays will be skipped", t)
        null
    }
}
