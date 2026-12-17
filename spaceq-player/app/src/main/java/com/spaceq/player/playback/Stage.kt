package com.spaceq.player.playback

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.spaceq.player.R
import com.spaceq.player.core.AppLog
import com.spaceq.player.model.ContentType
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Owns everything drawn on screen and the single ExoPlayer instance.
 *
 * Swap rule: the next item is prepared invisibly; only when it has actually drawn
 * (first video frame / bitmap decoded / page painted) is it brought to the front and
 * faded in, and only then are the other layers cleared. If it never draws, the
 * current picture simply stays and the item is reported as failed.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class Stage(
    private val activity: Activity,
    private val container: FrameLayout,
    private val baseUrl: () -> String,
    private val callbacks: Callbacks,
    /** Extra zones of a split layout skip the page/website views unless they need them (memory). */
    withWeb: Boolean = true,
) {
    interface Callbacks {
        /** The slot is now visible. */
        fun onShown(slot: Slot)
        /** The slot could not be shown or broke while showing; [brokenFile] = the stored file is bad. */
        fun onFailed(slot: Slot, reason: String, brokenFile: Boolean)
        /** A video without a fixed duration reached its end. */
        fun onEnded(slot: Slot)
    }

    private val main = Handler(Looper.getMainLooper())
    /** Per instance: with several zones, each stage must cancel only its own timeouts. */
    private val TIMEOUT = Any()
    private val decoder = Executors.newSingleThreadExecutor()

    // Files are local, so a small buffer is plenty; the default (up to 50 s) wastes RAM on TVs,
    // and with split layouts there is one player per zone.
    private val player: ExoPlayer = ExoPlayer.Builder(activity)
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(3_000, 10_000, 1_000, 2_000).build())
        .build().apply {
        volume = 0f // signage default: silent, like the web player
        playWhenReady = true
    }
    /** Full-resolution video (SurfaceView on the TV's video plane). Default. */
    private val surfaceVideo: PlayerView =
        (LayoutInflater.from(activity).inflate(R.layout.stage_video_surface, container, false) as PlayerView).also {
            it.player = player
        }
    /** TextureView video: only when the picture must be rotated or zoomed (limited to UI resolution). */
    private val textureVideo: PlayerView =
        LayoutInflater.from(activity).inflate(R.layout.stage_video, container, false) as PlayerView
    /** The video view the player is currently drawing into. */
    private var videoView: PlayerView = surfaceVideo

    /** 0 = silent (default), 1 = full player volume; the TV's own volume sets the actual loudness. */
    fun setVolume(v: Float) { player.volume = v.coerceIn(0f, 1f) }

    /** Screen rotation from the CMS; anything but 0 needs the TextureView. */
    var stageRotation: Int = 0
    private val imageA = newImageView()
    private val imageB = newImageView()
    private val templateWeb: WebView? = if (withWeb) newWebView(template = true) else null
    private val siteWeb: WebView? = if (withWeb) newWebView(template = false) else null

    private val layers: List<View> = listOfNotNull(surfaceVideo, textureVideo, templateWeb, siteWeb, imageA, imageB)
    private fun isVideo(v: View?) = v === surfaceVideo || v === textureVideo

    private var token = 0
    private var front: View? = null
    private var videoSlot: Slot? = null
    private var waitingFirstFrame = false
    private var siteSlot: Slot? = null
    private var templateSlot: Slot? = null
    @Volatile private var templateReady = false
    private var lastTemplateLoadAt = 0L

    init {
        layers.forEach { v ->
            v.alpha = if (v === surfaceVideo) 1f else 0f
            container.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        // The SurfaceView layer always stays at the bottom: other layers cover it while visible,
        // and fade away to reveal it (a SurfaceView itself can't be faded or rotated).
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                val s = videoSlot ?: return
                if (waitingFirstFrame) {
                    waitingFirstFrame = false
                    reveal(videoView, s, token)
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                val s = videoSlot ?: return
                if (state == Player.STATE_ENDED && !waitingFirstFrame && isVideo(front)) callbacks.onEnded(s)
            }

            override fun onPlayerError(error: PlaybackException) {
                val s = videoSlot ?: return
                AppLog.w("Video error on ${s.content.title}: ${error.errorCodeName}")
                waitingFirstFrame = false
                videoSlot = null
                callbacks.onFailed(s, "video: ${error.errorCodeName}", brokenFile = isFileError(error))
            }
        })
        loadTemplatePage()
    }

    val canShowWeb: Boolean get() = siteWeb != null
    val canShowTemplates: Boolean get() = templateWeb != null && templateReady
    val hasPicture: Boolean get() = front != null

    /** Prepare [slot] and bring it on screen when ready. [file] is the local copy for images/videos. */
    fun present(slot: Slot, file: File?) {
        val t = ++token
        main.removeCallbacksAndMessages(TIMEOUT)
        when (slot.content.type) {
            ContentType.IMAGE -> showImage(slot, file, t)
            ContentType.VIDEO -> showVideo(slot, file, t)
            ContentType.TEMPLATE -> showTemplate(slot, t)
            ContentType.WEBSITE, ContentType.YOUTUBE -> showSite(slot, t)
            else -> callbacks.onFailed(slot, "unsupported type", false)
        }
    }

    // ---------------------------------------------------------------- images

    private fun showImage(slot: Slot, file: File?, t: Int) {
        if (file == null) { callbacks.onFailed(slot, "image not downloaded", false); return }
        val target = if (front === imageA) imageB else imageA
        // Decode at the zone's own size (a strip needs far less memory than full screen).
        val w = container.width.coerceAtLeast(320)
        val h = container.height.coerceAtLeast(180)
        decoder.execute {
            val bmp = try { decodeSampled(file, w, h) } catch (oom: OutOfMemoryError) { System.gc(); null } catch (_: Throwable) { null }
            main.post {
                if (t != token) { return@post }
                if (bmp == null) { callbacks.onFailed(slot, "image decode failed", true); return@post }
                target.scaleType = if (slot.item.fitContain) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                target.scaleX = slot.item.zoom
                target.scaleY = slot.item.zoom
                target.rotation = slot.item.rotation.toFloat()
                target.setImageBitmap(bmp)
                reveal(target, slot, t)
            }
        }
    }

    private fun decodeSampled(f: File, reqW: Int, reqH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= reqW && bounds.outHeight / (sample * 2) >= reqH) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    }

    // ---------------------------------------------------------------- video

    private fun showVideo(slot: Slot, file: File?, t: Int) {
        if (file == null) { callbacks.onFailed(slot, "video not downloaded", false); return }
        // Full quality unless this item or the whole screen has to be rotated or zoomed.
        val wanted = if (stageRotation == 0 && slot.item.rotation == 0 && slot.item.zoom == 1f) surfaceVideo else textureVideo
        if (wanted !== videoView) {
            PlayerView.switchTargetView(player, videoView, wanted)
            videoView = wanted
        }
        videoSlot = slot
        waitingFirstFrame = true
        videoView.resizeMode = if (slot.item.fitContain) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        videoView.scaleX = slot.item.zoom
        videoView.scaleY = slot.item.zoom
        videoView.rotation = slot.item.rotation.toFloat()
        player.repeatMode = if (slot.durationMs != null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.play()
        timeout(t, 12_000) {
            if (waitingFirstFrame && videoSlot === slot) {
                waitingFirstFrame = false
                videoSlot = null
                player.stop()
                callbacks.onFailed(slot, "video did not start in 12 s", false)
            }
        }
    }

    private fun isFileError(e: PlaybackException) = e.errorCode in setOf(
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    )

    // ---------------------------------------------------------------- CMS pages

    private fun loadTemplatePage() {
        val web = templateWeb ?: return
        lastTemplateLoadAt = android.os.SystemClock.elapsedRealtime()
        templateReady = false
        web.loadUrl(baseUrl() + "/player-render")
    }

    /** Retries loading the page renderer if it isn't up yet (e.g. TV booted offline). */
    fun maintain() {
        if (templateWeb != null && !templateReady &&
            android.os.SystemClock.elapsedRealtime() - lastTemplateLoadAt > 60_000) loadTemplatePage()
    }

    private fun showTemplate(slot: Slot, t: Int) {
        val web = templateWeb
        val json = slot.content.pageContentJson
        if (web == null || json == null || !templateReady) { callbacks.onFailed(slot, "page renderer not ready", false); return }
        templateSlot = slot
        web.evaluateJavascript("window.__spaceqRender && window.__spaceqRender(${JSONObject.quote(json)})", null)
        timeout(t, 6_000) { if (templateSlot === slot) { templateSlot = null; callbacks.onFailed(slot, "page did not render", false) } }
    }

    private inner class TemplateBridge {
        @JavascriptInterface fun onReady() { main.post { templateReady = true } }
        @JavascriptInterface fun onRendered(ok: Boolean) {
            main.post {
                val s = templateSlot ?: return@post
                templateSlot = null
                if (ok) reveal(templateWeb!!, s, token) else callbacks.onFailed(s, "page render error", false)
            }
        }
    }

    // ---------------------------------------------------------------- websites / YouTube

    private fun showSite(slot: Slot, t: Int) {
        val web = siteWeb
        if (web == null || slot.content.url.isBlank()) { callbacks.onFailed(slot, "web view unavailable", false); return }
        siteSlot = slot
        web.loadUrl(slot.content.url)
        timeout(t, 15_000) { if (siteSlot === slot) { siteSlot = null; callbacks.onFailed(slot, "website did not load in 15 s", false) } }
    }

    // ---------------------------------------------------------------- layer switching

    private fun reveal(view: View, slot: Slot, t: Int) {
        if (t != token) return
        main.removeCallbacksAndMessages(TIMEOUT)
        if (front === view) {
            callbacks.onShown(slot)
            return
        }
        if (view === surfaceVideo) {
            // Reveal the bottom video layer by fading out whatever covers it.
            val prev = front
            front = view
            callbacks.onShown(slot)
            if (prev == null || isVideo(prev)) { hideOthers(view); return }
            prev.animate().cancel()
            prev.animate().alpha(0f).setDuration(FADE_MS).withEndAction { if (front === view) hideOthers(view) }.start()
            return
        }
        front = view
        view.animate().cancel()
        view.bringToFront()
        view.alpha = 0f
        callbacks.onShown(slot)
        view.animate().alpha(1f).setDuration(FADE_MS).withEndAction {
            if (front === view) hideOthers(view)
        }.start()
    }

    private fun hideOthers(keep: View) {
        for (v in layers) {
            if (v === keep) continue
            v.animate().cancel()
            if (v !== surfaceVideo) v.alpha = 0f
            when (v) {
                // Don't disturb a video or site that is being prepared as the next item.
                surfaceVideo, textureVideo -> if (!isVideo(keep) && !waitingFirstFrame) { player.stop(); player.clearMediaItems(); videoSlot = null }
                siteWeb -> if (siteSlot == null) (v as WebView).loadUrl("about:blank")
                imageA, imageB -> (v as ImageView).setImageDrawable(null)
            }
        }
    }

    private fun timeout(t: Int, ms: Long, block: () -> Unit) {
        main.postAtTime({ if (t == token) block() }, TIMEOUT, android.os.SystemClock.uptimeMillis() + ms)
    }

    // ---------------------------------------------------------------- views

    private fun newImageView() = ImageView(activity).apply {
        setBackgroundColor(Color.BLACK)
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun newWebView(template: Boolean): WebView? = try {
        WebView(activity).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = false
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            webChromeClient = WebChromeClient()
            if (template) addJavascriptInterface(TemplateBridge(), "SpaceQPlayer")
            webViewClient = object : WebViewClient() {
                // CMS pages: fetch them through the app's network stack (with the DNS fallback),
                // so they still load on networks whose DNS blocks or fails for the CMS address.
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if (!template) null else CmsWeb.intercept(activity, baseUrl(), request)

                override fun onPageFinished(view: WebView, url: String) {
                    if (template || url == "about:blank") return
                    val s = siteSlot ?: return
                    // Give the page a moment to paint before showing it.
                    main.postDelayed({ if (siteSlot === s) { siteSlot = null; reveal(view, s, token) } }, 700)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) mainFrameError(template)
                }

                @Deprecated("Android 5-6 TVs")
                @Suppress("DEPRECATION")
                override fun onReceivedError(view: WebView, errorCode: Int, description: String?, failingUrl: String?) {
                    if (android.os.Build.VERSION.SDK_INT < 23) mainFrameError(template)
                }
            }
        }
    } catch (t: Throwable) {
        AppLog.e("WebView unavailable on this TV; pages and websites will be skipped", t)
        null
    }

    private fun mainFrameError(template: Boolean) {
        if (template) { templateReady = false; return }
        val s = siteSlot ?: return
        siteSlot = null
        callbacks.onFailed(s, "website error", false)
    }

    fun pause() { if (isVideo(front)) player.pause() }
    fun resume() { if (isVideo(front) || waitingFirstFrame) player.play() }

    fun release() {
        main.removeCallbacksAndMessages(null)
        decoder.shutdownNow()
        player.release()
        templateWeb?.destroy()
        siteWeb?.destroy()
    }

    private companion object {
        const val FADE_MS = 450L
    }
}


/** CMS pages in WebViews: fetched through the app's network stack (DNS fallback included). */
object CmsWeb {
    fun intercept(context: android.content.Context, baseUrl: String, request: WebResourceRequest): WebResourceResponse? {
        if (request.method != "GET") return null
        val host = request.url.host ?: return null
        val cmsHost = try { Uri.parse(baseUrl).host } catch (_: Throwable) { null }
        if (host != cmsHost && !host.endsWith("cloudinary.com")) return null
        return try {
            val req = okhttp3.Request.Builder().url(request.url.toString()).apply {
                request.requestHeaders.forEach { (k, v) -> if (!k.equals("Accept-Encoding", true)) header(k, v) }
            }.build()
            val res = com.spaceq.player.api.Http.client(context).newCall(req).execute()
            val type = res.header("Content-Type") ?: "application/octet-stream"
            val mime = type.substringBefore(';').trim()
            val charset = Regex("charset=([^;]+)").find(type)?.groupValues?.get(1)?.trim() ?: "utf-8"
            val headers = res.headers.toMultimap().mapValues { it.value.joinToString(",") }
                .filterKeys { !it.equals("Content-Encoding", true) && !it.equals("Content-Length", true) }
            WebResourceResponse(mime, charset, res.code, res.message.ifBlank { "OK" }, headers, res.body?.byteStream())
        } catch (_: Throwable) {
            null // let the WebView try on its own
        }
    }
}
