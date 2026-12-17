package com.spaceq.player.playback

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import com.spaceq.player.App
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.Config
import com.spaceq.player.core.PlayerHub
import com.spaceq.player.core.ScreenMode
import com.spaceq.player.core.TrustedClock
import com.spaceq.player.model.Content
import com.spaceq.player.model.ContentType
import com.spaceq.player.model.Manifest
import com.spaceq.player.report.PlayEvent
import com.spaceq.player.schedule.ScheduleResolver
import com.spaceq.player.service.PlayerService
import com.spaceq.player.ui.IdleScreen
import com.spaceq.player.ui.PairingScreen
import com.spaceq.player.ui.RotatedStage
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val POPUP_IDLE_MS = 30_000L

/**
 * The only screen. Shows the pairing code, a first-run idle screen, or the content
 * loop, and records every play. Swapping items is delegated to [Stage]; choosing them
 * to [PlaybackEngine]; data comes from the app-wide SyncEngine via [PlayerHub].
 */
class PlayerActivity : Activity(), Stage.Callbacks {
    private val scope = MainScope()
    private val handler = Handler(Looper.getMainLooper())
    private val sync get() = App.sync

    private lateinit var rotated: RotatedStage
    /** Split layouts: zone 1 is [stage]; zones 2+ are [subZones]. */
    private lateinit var zones: ZoneLayout
    private lateinit var mainZone: FrameLayout
    private val subZones = mutableListOf<SubZone>()
    private var zoneKey = ""
    /** False when a bigger zone plays the videos (zone 1 then shows images and pages). */
    private var mainZoneVideos = true
    private lateinit var overlays: OverlayLayer
    private lateinit var overlay: FrameLayout
    private lateinit var pairing: PairingScreen
    private lateinit var idle: IdleScreen
    private lateinit var stage: Stage

    private val engine = PlaybackEngine { isPlayable(it) }
    private var manifest: Manifest? = null
    private var mode: ScreenMode = ScreenMode.Starting

    /** On screen now. */
    private var current: Slot? = null
    private var currentShownAt = 0L      // elapsedRealtime
    private var currentStartedWall = 0L  // trusted wall clock, for the play log
    /** Handed to the stage, not drawn yet. */
    private var pendingSlot: Slot? = null
    private var pendingSince = 0L
    private var failuresInARow = 0

    private val advance = Runnable { playNext() }
    private lateinit var sleepCover: View

    companion object { const val EXTRA_WAKE = "spaceq_wake" }

    /** Woken by "Turn screen on" from the CMS: make sure this window switches the panel on. */
    @Suppress("DEPRECATION")
    private fun applyWake(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_WAKE, false) != true) return
        if (Build.VERSION.SDK_INT >= 27) { setTurnScreenOn(true); setShowWhenLocked(true) }
        else window.addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        // Only for this wake-up: later launches must never switch on a TV the owner turned off.
        handler.postDelayed({
            if (Build.VERSION.SDK_INT >= 27) setTurnScreenOn(false)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }, 15_000)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        applyWake(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Config.recordBootShown(this, SystemClock.elapsedRealtime())
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        rotated = RotatedStage(this)
        val content = ZoneLayout(this).apply { setBackgroundColor(Color.BLACK) }
        zones = content
        mainZone = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        content.addView(mainZone)
        overlay = FrameLayout(this)
        pairing = PairingScreen(this).apply { visibility = View.GONE }
        idle = IdleScreen(this).apply { visibility = View.GONE }
        overlay.addView(idle, FrameLayout.LayoutParams(-1, -1))
        overlay.addView(pairing, FrameLayout.LayoutParams(-1, -1))
        rotated.addView(content)
        rotated.addView(overlay)
        root.addView(rotated, FrameLayout.LayoutParams(-1, -1))
        // Feature Editor overlays (ticker, frame, cube, mascot, QR), above the content.
        overlays = OverlayLayer(this, { Config.baseUrl(this) }, ::squeezeTo, ::recordBandPlay)
        overlays.view()?.let { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        // "Turn screen off" from the CMS: covers everything, fully black.
        sleepCover = View(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE }
        root.addView(sleepCover, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        stage = Stage(this, mainZone, { Config.baseUrl(this) }, this)
        applyWake(intent)
        PlayerService.start(this)

        scope.launch { PlayerHub.mode.collect { onMode(it) } }
        scope.launch { PlayerHub.status.collect { refreshOverlays() } }
        scope.launch { PlayerHub.sleeping.collect { applySleep(it) } }
        scope.launch { PlayerHub.mediaReady.collect { if (current == null && pendingSlot == null) kick() } }
        handler.post(ticker)
    }

    // ------------------------------------------------------------------ modes

    private fun onMode(m: ScreenMode) {
        mode = m
        when (m) {
            is ScreenMode.Playing -> {
                // Zone 1 plays its own playlists; the other zones get theirs below.
                manifest = if (m.manifest.zones.isEmpty()) m.manifest else m.manifest.forZone(0)
                applyZones(m.manifest)
                rotated.rotationDegrees = m.manifest.rotation
                stage.stageRotation = m.manifest.rotation
                applySound(m.manifest)
                overlays.update(m.manifest.overlaysJson, m.manifest.hasOverlays)
                if (current == null && pendingSlot == null) kick()
            }
            else -> {
                // Pairing / starting: this TV has no content (or it was just removed). Stop the loop.
                endCurrentPlay()
                current = null
                pendingSlot = null
                handler.removeCallbacks(advance)
                manifest = null
                applyZones(null)
                rotated.rotationDegrees = 0
                overlays.update("{}", false)
            }
        }
        refreshOverlays()
    }

    private fun refreshOverlays() {
        val st = PlayerHub.status.value
        val footer = "Display ${st.deviceId.ifBlank { "—" }} · v${Config.appVersion} · ${if (st.online) "online" else "offline"}"
        when (val m = mode) {
            is ScreenMode.Pairing -> {
                pairing.bind(m.code, "${Config.baseUrl(this)}/?claim=${m.code}", footer)
                pairing.visibility = View.VISIBLE
                idle.visibility = View.GONE
            }
            ScreenMode.Starting -> {
                pairing.visibility = View.GONE
                idle.bind("Connecting to SpaceQ…", if (sync.isOnline()) "Getting a pairing code" else "Waiting for internet (Wi-Fi or cable)")
                idle.visibility = View.VISIBLE
            }
            is ScreenMode.Playing -> {
                pairing.visibility = View.GONE
                // Only before the very first picture: after that the last frame always stays up.
                if (!stage.hasPicture && subZones.none { it.hasPicture }) {
                    val detail = if (st.assetsTotal > 0) "Downloading content: ${st.assetsReady} of ${st.assetsTotal} ready" else "No content assigned to this display yet"
                    idle.bind(st.deviceName.ifBlank { "SpaceQ Display" }, detail)
                    idle.visibility = View.VISIBLE
                } else {
                    idle.visibility = View.GONE
                }
            }
        }
    }

    // ------------------------------------------------------------------ squeeze band

    private var squeezeAnim: android.animation.ValueAnimator? = null
    private var squeezeNow = RectF(0f, 0f, 1f, 1f)

    /**
     * Squeeze Band: move the whole content area into [target] (fractions of the screen), or back
     * to full screen. Done with layout bounds (not view scaling) so the video surface follows.
     */
    private fun squeezeTo(target: RectF?) {
        val to = target ?: RectF(0f, 0f, 1f, 1f)
        if (to == squeezeNow && squeezeAnim == null) return
        squeezeAnim?.cancel()
        val from = RectF(squeezeNow)
        AppLog.i(if (target == null) "Squeeze band off: content full screen" else "Squeeze band on")
        squeezeAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 600
            interpolator = android.view.animation.DecelerateInterpolator()
            var lastStep = -1
            addUpdateListener { a ->
                val f = a.animatedFraction
                val step = (f * 12).toInt()          // ~12 relayouts: smooth enough, light on the TV
                if (step == lastStep && f < 1f) return@addUpdateListener
                lastStep = step
                squeezeNow = RectF(from.left + (to.left - from.left) * f, from.top + (to.top - from.top) * f,
                    from.right + (to.right - from.right) * f, from.bottom + (to.bottom - from.bottom) * f)
                placeContent(squeezeNow)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { squeezeAnim = null; squeezeNow = RectF(to); placeContent(to) }
            })
            start()
        }
    }

    private fun placeContent(r: RectF) {
        val root = rotated.parent as? View ?: return
        val w = root.width; val h = root.height
        if (w <= 0 || h <= 0) return
        val lp = rotated.layoutParams as FrameLayout.LayoutParams
        val l = Math.round(w * r.left); val t = Math.round(h * r.top)
        lp.leftMargin = l; lp.topMargin = t
        lp.width = Math.round(w * r.right) - l; lp.height = Math.round(h * r.bottom) - t
        if (r.left <= 0f && r.top <= 0f && r.right >= 1f && r.bottom >= 1f) { lp.width = -1; lp.height = -1 }
        rotated.layoutParams = lp
    }

    private fun recordBandPlay(contentId: String, title: String, ms: Long) {
        val m = manifest ?: return
        val start = TrustedClock.now() - ms
        sync.playLog.record(PlayEvent(
            contentId = contentId, playlistId = "squeeze-band", title = title, type = "IMAGE",
            startedAt = start, durationMs = ms, day = ScheduleResolver.localDay(m.timezone, start),
        ))
    }

    // ------------------------------------------------------------------ split-screen zones

    /** Builds (or updates) the zones of a split layout. Zones are rebuilt only when the layout changes. */
    private fun applyZones(m: Manifest?) {
        val list = m?.zones.orEmpty()
        val key = list.joinToString("|") { z ->
            val zm = m!!.forZone(z.index)
            val web = zm.playlists.any { p -> p.items.any { i -> zm.contents[i.contentId]?.type.let { it == ContentType.TEMPLATE || it == ContentType.WEBSITE || it == ContentType.YOUTUBE } } }
            "${z.index}:${z.x},${z.y},${z.w},${z.h}:$web"
        } + (if (list.isNotEmpty()) "|video=${m!!.videoZoneIndex}" else "")
        if (key != zoneKey) {
            zoneKey = key
            subZones.forEach { it.release(); zones.removeView(it.container) }
            subZones.clear()
            val rects = mutableListOf<RectF>()
            val z0 = list.firstOrNull { it.index == 0 }
            rects += if (z0 != null) RectF(z0.x, z0.y, z0.x + z0.w, z0.y + z0.h) else RectF(0f, 0f, 1f, 1f)
            for (z in list.filter { it.index != 0 }) {
                val box = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
                zones.addView(box)
                rects += RectF(z.x, z.y, z.x + z.w, z.y + z.h)
                val needsWeb = key.split("|").firstOrNull { it.startsWith("${z.index}:") }?.endsWith(":true") == true
                subZones += SubZone(this, z.index, box, { Config.baseUrl(this) }, sync, needsWeb, allowVideo = z.index == m!!.videoZoneIndex)
                subZones.last().setVolume(if (m!!.soundOn) 1f else 0f)
            }
            zones.setRects(rects)
            mainZoneVideos = list.isEmpty() || m?.videoZoneIndex == 0
            if (list.isNotEmpty()) AppLog.i("Split layout: ${list.size} zones; videos play in zone ${m!!.videoZoneIndex + 1}, other zones show images and pages")
        }
        if (m != null) subZones.forEach { sz ->
            sz.rotation = m.rotation
            sz.update(m.forZone(sz.index))
            if (PlayerHub.sleeping.value) sz.pause()
        }
    }

    // ------------------------------------------------------------------ the loop

    private fun kick() = handler.post { if (current == null && pendingSlot == null) playNext() }

    private fun applySleep(on: Boolean) {
        val lp = window.attributes
        if (on) {
            handler.removeCallbacks(advance)
            endCurrentPlay()
            current = null
            pendingSlot = null
            stage.pause()
            subZones.forEach { it.pause() }
            sleepCover.visibility = View.VISIBLE
            sleepCover.bringToFront()
            lp.screenBrightness = 0f // backlight to minimum where the TV allows it
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) // let the TV's own sleep timer act
        } else {
            sleepCover.visibility = View.GONE
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            stage.resume()
            subZones.forEach { it.resume() }
            if (mode is ScreenMode.Playing) kick()
        }
        window.attributes = lp
    }

    private fun playNext() {
        handler.removeCallbacks(advance)
        if (PlayerHub.sleeping.value) { PlayerHub.beat(); return }
        val m = manifest ?: return
        when (val next = engine.next(m, TrustedClock.now(), SystemClock.elapsedRealtime())) {
            is Next.Play -> {
                pendingSlot = next.slot
                pendingSince = SystemClock.elapsedRealtime()
                stage.present(next.slot, sync.media.fileFor(next.slot.content))
            }
            Next.Hold -> {
                PlayerHub.beat()
                handler.postDelayed(advance, 5_000)
            }
            Next.Nothing -> {
                // Keep whatever is on screen; check again shortly (downloads, schedules, network).
                PlayerHub.beat()
                refreshOverlays()
                handler.postDelayed(advance, 3_000)
            }
        }
    }

    override fun onShown(slot: Slot) {
        if (slot !== pendingSlot) return
        endCurrentPlay()
        pendingSlot = null
        current = slot
        currentShownAt = SystemClock.elapsedRealtime()
        currentStartedWall = TrustedClock.now()
        failuresInARow = 0
        PlayerHub.nowPlayingContentId = slot.content.id
        PlayerHub.nowPlayingPlaylistId = slot.playlistId
        PlayerHub.nowPlayingFileKey = if (slot.content.type.isFile) sync.media.key(slot.content) else ""
        PlayerHub.beat()
        idle.visibility = View.GONE
        handler.removeCallbacks(advance)
        // Fixed-length items advance on a timer; videos without one advance when they end
        // (with a 30-minute safety net).
        handler.postDelayed(advance, slot.durationMs ?: 30 * 60_000L)
    }

    override fun onEnded(slot: Slot) {
        if (slot === current) playNext()
    }

    override fun onFailed(slot: Slot, reason: String, brokenFile: Boolean) {
        AppLog.w("Skipping \"${slot.content.title.ifBlank { slot.content.id }}\": $reason")
        engine.markBad(slot.content.id, SystemClock.elapsedRealtime())
        if (brokenFile) sync.reportBrokenFile(slot.content)
        if (slot === pendingSlot) pendingSlot = null
        if (slot === current) { endCurrentPlay(); current = null }
        failuresInARow++
        handler.removeCallbacks(advance)
        handler.postDelayed(advance, if (failuresInARow > 5) 5_000 else 300)
    }

    /** Records the item that is leaving the screen. Plays shorter than a second aren't counted. */
    private fun endCurrentPlay() {
        val c = current ?: return
        val m = manifest ?: return
        val shownMs = SystemClock.elapsedRealtime() - currentShownAt
        if (shownMs < 1_000) return
        sync.playLog.record(PlayEvent(
            contentId = c.content.id,
            playlistId = c.playlistId,
            title = c.content.title,
            type = c.content.type.name,
            startedAt = currentStartedWall,
            durationMs = shownMs,
            day = ScheduleResolver.localDay(m.timezone, currentStartedWall),
        ))
    }

    private fun isPlayable(c: Content): Boolean = when (c.type) {
        ContentType.IMAGE -> sync.media.isReady(c)
        ContentType.VIDEO -> mainZoneVideos && sync.media.isReady(c)
        ContentType.TEMPLATE -> c.pageContentJson != null && stage.canShowTemplates
        ContentType.WEBSITE, ContentType.YOUTUBE -> stage.canShowWeb && sync.isOnline()
        ContentType.UNKNOWN -> false
    }

    /** Every 5 s: prove the loop is healthy to the watchdog, retry anything waiting. */
    private val ticker = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val cur = current
            val overdue = cur != null && now - currentShownAt > (cur.durationMs ?: 30 * 60_000L) + 60_000
            val stuckPreparing = pendingSlot != null && now - pendingSince > 30_000
            if (stuckPreparing) {
                AppLog.w("Item took too long to prepare, skipping")
                pendingSlot?.let { onFailed(it, "prepare timeout", false) }
            }
            if (!overdue || PlayerHub.sleeping.value) PlayerHub.beat()
            stage.maintain()
            subZones.forEach { it.tick() }
            if (idle.visibility == View.VISIBLE && subZones.any { it.hasPicture }) refreshOverlays()
            sync.tick()
            if (!PlayerHub.sleeping.value && mode is ScreenMode.Playing && current == null && pendingSlot == null && !handler.hasCallbacksCompat()) playNext()
            handler.postDelayed(this, 5_000)
        }
    }

    private fun Handler.hasCallbacksCompat(): Boolean =
        if (Build.VERSION.SDK_INT >= 29) hasCallbacks(advance) else false

    // ------------------------------------------------------------------ lifecycle

    override fun onResume() {
        super.onResume()
        PlayerHub.activityResumed = true
        immersive()
    }

    override fun onPause() {
        PlayerHub.activityResumed = false
        PlayerHub.lastActivityPauseAt = SystemClock.elapsedRealtime()
        super.onPause()
    }

    override fun onStart() { super.onStart(); stage.resume() }
    override fun onStop() { stage.pause(); super.onStop() }

    override fun onDestroy() {
        endCurrentPlay()
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        stage.release()
        subZones.forEach { it.release() }
        overlays.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    @Suppress("DEPRECATION")
    private fun immersive() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    // ------------------------------------------------------------------ hidden status menu
    // Open with: MENU / SETTINGS / INFO key, BACK ×5, long-press OK, or tap the top-left corner ×5.

    private val backTaps = ArrayList<Long>()
    private val cornerTaps = ArrayList<Long>()

    private fun tapCount(list: ArrayList<Long>): Int {
        val now = SystemClock.elapsedRealtime()
        list.add(now)
        list.removeAll { now - it > 3_000 }
        return list.size
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Screen switched off from the CMS: any remote button switches it back on.
        if (PlayerHub.sleeping.value) {
            com.spaceq.player.service.PowerControl.wakeLocally(this)
            return true
        }
        if (event.repeatCount == 0 && unlockSequence(keyCode)) return true
        if (!remoteUnlocked()) {
            // Locked (default): the remote opens nothing. Volume still reaches the TV.
            return when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> super.onKeyDown(keyCode, event)
                else -> true
            }
        }
        when (keyCode) {
            // Only a real, single press opens the menu: held keys auto-repeat and used to stack dialogs.
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_INFO -> { if (event.repeatCount == 0) showStatus(); return true }
            KeyEvent.KEYCODE_BACK -> { if (tapCount(backTaps) >= 5) { backTaps.clear(); showStatus() }; return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { event.startTracking(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (!remoteUnlocked()) return true
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) { showStatus(); return true }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN && remoteUnlocked()) {
            val corner = 120 * resources.displayMetrics.density
            if (ev.x < corner && ev.y < corner && tapCount(cornerTaps) >= 5) { cornerTaps.clear(); showStatus() }
        }
        return true
    }

    private var statusDialog: AlertDialog? = null

    // ------------------------------------------------------------------ remote lock

    /** Remote menus stay locked unless the CMS unlocked them, or the secret sequence was pressed. */
    private var localUnlockUntil = 0L
    private val recentKeys = ArrayDeque<Pair<Int, Long>>()
    private val secret = intArrayOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
    )

    private fun remoteUnlocked(): Boolean =
        SystemClock.elapsedRealtime() < localUnlockUntil ||
            com.spaceq.player.core.TrustedClock.now() < (manifest?.remoteUnlockUntil ?: 0L)

    /** Up Up Down Down Left Right Left Right within 15 s: unlock for 15 min and open the menu. */
    private fun unlockSequence(keyCode: Int): Boolean {
        val now = SystemClock.elapsedRealtime()
        recentKeys.addLast(keyCode to now)
        while (recentKeys.size > secret.size) recentKeys.removeFirst()
        if (recentKeys.size < secret.size || now - recentKeys.first().second > 15_000) return false
        if (recentKeys.map { it.first } != secret.toList()) return false
        recentKeys.clear()
        localUnlockUntil = now + 15 * 60_000L
        AppLog.i("Remote unlocked at the TV for 15 minutes")
        runCatching { android.widget.Toast.makeText(this, "Remote unlocked for 15 minutes", android.widget.Toast.LENGTH_SHORT).show() }
        showStatus()
        return true
    }

    /** Every popup closes by itself after 30 s with no remote input, so none stays on a live screen. */
    private fun AlertDialog.Builder.showAutoClose(): AlertDialog {
        val d = create()
        val close = Runnable { runCatching { if (d.isShowing) d.dismiss() } }
        d.setOnKeyListener { _, _, _ -> handler.removeCallbacks(close); handler.postDelayed(close, POPUP_IDLE_MS); false }
        d.setOnDismissListener { handler.removeCallbacks(close) }
        d.show()
        handler.postDelayed(close, POPUP_IDLE_MS)
        return d
    }

    @Suppress("DEPRECATION")
    private fun showStatus() {
        // One menu at a time (closes itself after 30 s without input, see showAutoClose).
        if (statusDialog?.isShowing == true) return
        val st = PlayerHub.status.value
        val fmt = SimpleDateFormat("dd MMM HH:mm:ss", Locale.US)
        fun t(ms: Long) = if (ms <= 0) "never" else fmt.format(Date(ms))
        val media = sync.media
        val text = buildString {
            appendLine("Display ID: ${st.deviceId.ifBlank { "not registered" }}")
            appendLine("Name: ${st.deviceName.ifBlank { "—" }}")
            appendLine("App: v${Config.appVersion} (build ${sync.updater.currentVersionCode}) · CMS: ${Config.baseUrl(this@PlayerActivity)}")
            appendLine("App update: ${sync.updater.state}")
            appendLine("Network: ${if (sync.isOnline()) "connected" else "OFFLINE"} · CMS reachable: ${if (st.online) "yes" else "no"}")
            appendLine(com.spaceq.player.core.DeviceInfo.summary(this@PlayerActivity))
            appendLine("Last sync: ${t(st.lastManifestAt)} · Last report: ${t(st.lastReportAt)}")
            appendLine("Media: ${st.assetsReady}/${st.assetsTotal} ready, ${st.assetsDownloading} downloading, ${st.assetsFailed} failed")
            appendLine("Storage: ${media.usedBytes() / 1_048_576} MB used, ${media.freeBytes() / 1_048_576} MB free")
            appendLine("Plays waiting to upload: ${sync.playLog.queuedCount()}")
            appendLine("Now playing: ${current?.content?.title ?: "—"}")
            appendLine("Clock correction: ${TrustedClock.skewMs() / 1000} s")
            appendLine("Display over other apps: ${if (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this@PlayerActivity)) "allowed" else "NOT allowed (player can't come back by itself)"}")
            appendLine("Come back: ${if (Config.effectiveKeepOnTop(this@PlayerActivity)) "ON, after ${Config.effectiveComeBackSeconds(this@PlayerActivity)} s" else "OFF"}" +
                if (PlayerHub.remoteKeepOnTop != null || PlayerHub.remoteComeBackSeconds != null) " (set from CMS)" else "")
            if (AppLog.lastError.isNotBlank()) appendLine("Last error: ${AppLog.lastError}")
            appendLine()
            append(AppLog.tail(12))
        }
        statusDialog = AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("SpaceQ Player status")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .setNeutralButton("Sync now") { _, _ -> sync.syncNow() }
            .setNegativeButton("More…") { _, _ -> showMore() }
            .showAutoClose()
    }

    @Suppress("DEPRECATION")
    private fun showMore() {
        val keep = Config.keepOnTop(this)
        val cmsKeep = PlayerHub.remoteKeepOnTop
        val cmsDelay = PlayerHub.remoteComeBackSeconds
        val items = arrayOf(
            "Device info & remote control (IP, debugging, port 5555, RAM, storage)",
            "Start on boot: ${if (Config.startOnBoot(this)) "ON" else "OFF"}",
            "Re-pair this TV (shows a new code)",
            "Change CMS address",
            "Keep player on top: ${if (cmsKeep != null) "${if (cmsKeep) "ON" else "OFF"} (set from CMS)" else if (keep) "ON" else "OFF"}",
            "Come back after: ${cmsDelay?.let { "$it s (set from CMS)" } ?: "${Config.comeBackSeconds(this)} s"}",
            "Allow 'Display over other apps'",
            "Open Android settings (player pauses 10 min)",
            "Install app update now${sync.updater.readyVersionName().let { if (it.isNotBlank()) " ($it)" else "" }}",
            "Allow 'Install unknown apps' (needed for updates): ${if (sync.updater.installAllowed()) "allowed" else "NOT allowed"}",
            "Allow 'Screen off from CMS': ${if (com.spaceq.player.service.PowerControl.adminAllowed(this)) "allowed" else "NOT allowed"}",
        )
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Player settings")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showDeviceInfo()
                    1 -> showStartOnBoot()
                    2 -> confirmRepair()
                    3 -> editBaseUrl()
                    4 -> if (cmsKeep != null) cmsManaged() else Config.setKeepOnTop(this, !keep)
                    5 -> if (cmsDelay != null) cmsManaged() else chooseComeBackDelay()
                    6 -> openOverlaySettings()
                    7 -> openAndroidSettings()
                    8 -> { PlayerHub.watchdogSuspendedUntil = SystemClock.elapsedRealtime() + 3 * 60_000; sync.installUpdateNow() }
                    9 -> sync.updater.openInstallPermissionSettings()
                    10 -> com.spaceq.player.service.PowerControl.requestAdmin(this)
                }
            }
            .setNegativeButton("Back", null)
            .showAutoClose()
    }

    /** Last sound setting applied, so the TV remote's volume keys aren't overridden every sync. */
    private var appliedSound: Pair<Boolean, Int>? = null

    /**
     * Sound from the CMS. Muted: the video player is silent. On: the player plays at full level and the
     * TV's media volume is set to the CMS value (0–100) once, each time the CMS setting changes.
     */
    private fun applySound(m: com.spaceq.player.model.Manifest) {
        val v = if (m.soundOn) 1f else 0f
        stage.setVolume(v); subZones.forEach { it.setVolume(v) }
        val now = m.soundOn to m.volume
        if (now == appliedSound) return
        appliedSound = now
        if (m.soundOn) runCatching {
            val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
            val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(max * m.volume / 100f), 0)
            AppLog.i("Sound ON from CMS at ${m.volume}")
        }.onFailure { AppLog.w("Could not set TV volume", it) }
        else AppLog.i("Sound muted from CMS")
    }

    @Suppress("DEPRECATION")
    private fun showDeviceInfo() {
        val st = PlayerHub.status.value
        val ctx = applicationContext
        // The port probe opens a socket, so build the text off the main thread.
        Thread {
            val body = runCatching { com.spaceq.player.core.DeviceInfo.text(ctx) }.getOrElse { "Could not read device info: ${it.message}" }
            val text = "Display ID: ${st.deviceId.ifBlank { "not registered" }} · App v${Config.appVersion}\n\n$body"
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("Device info")
                    .setMessage(text)
                    .setPositiveButton("Close", null)
                    .setNeutralButton("Refresh") { _, _ -> showDeviceInfo() }
                    .setNegativeButton("Developer options") { _, _ -> openDeveloperOptions() }
                    .showAutoClose()
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun showStartOnBoot() {
        val on = Config.startOnBoot(this)
        val overlayOk = Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(this)
        val fmt = SimpleDateFormat("dd MMM, hh:mm a", Locale.US)
        val text = buildString {
            appendLine("Start on boot: ${if (on) "ON — the player opens by itself when the TV is switched on" else "OFF — the player will NOT open after power-on"}")
            appendLine()
            val b = Config.lastBoot(this@PlayerActivity)
            if (b == null) appendLine("Last power-on: not recorded yet (switch the TV off and on once to test).")
            else {
                appendLine("Last power-on: ${fmt.format(Date(b.at))}")
                appendLine("  Android told the player ${b.triggerUptime / 1000} s after power-on (${b.action})")
                if (b.shownUptime > 0) appendLine("  Player was on screen ${b.shownUptime / 1000} s after power-on ✓")
                else appendLine("  ⚠ The player did not open by itself that time (opened by hand or not at all)")
            }
            appendLine()
            appendLine("Needed for this TV:")
            appendLine("  • Display over other apps: ${if (overlayOk) "allowed ✓" else "NOT allowed ✗ (Android ${Build.VERSION.RELEASE} blocks opening at boot without it)"}")
            appendLine("  • Some TVs (Mi/Xiaomi, Hisense, TCL…) also have 'Autostart' or 'App auto-launch' in Settings → Apps → SpaceQ Player. If the player doesn't open after power-on, turn that on.")
            appendLine("  • Power-on with a smart plug: set the TV's 'Power on behaviour' to 'Always on' so it boots when power returns.")
        }
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Start on boot")
            .setMessage(text)
            .setPositiveButton(if (on) "Turn OFF" else "Turn ON") { _, _ ->
                Config.setStartOnBoot(this, !on)
                AppLog.i("Start on boot turned ${if (!on) "ON" else "OFF"} on the TV")
                showStartOnBoot()
            }
            .setNeutralButton(if (overlayOk) "App settings" else "Allow overlay") { _, _ ->
                if (overlayOk) openAppSettings() else openOverlaySettings()
            }
            .setNegativeButton("Back") { _, _ -> showMore() }
            .showAutoClose()
    }

    /** Android's page for this app (where some TVs keep Autostart). Player pauses 10 min. */
    private fun openAppSettings() {
        PlayerHub.watchdogSuspendedUntil = SystemClock.elapsedRealtime() + 10 * 60_000
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) { openAndroidSettings() }
    }

    /** Opens Developer options, or About (to tap Build 7 times) when they are still hidden. Player pauses 10 min. */
    private fun openDeveloperOptions() {
        PlayerHub.watchdogSuspendedUntil = SystemClock.elapsedRealtime() + 10 * 60_000
        val dev = com.spaceq.player.core.DeviceInfo.developerOptionsOn(this)
        val tries = if (dev) listOf(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, Settings.ACTION_SETTINGS)
                    else listOf(Settings.ACTION_DEVICE_INFO_SETTINGS, Settings.ACTION_SETTINGS)
        AppLog.i(if (dev) "Opening Developer options from the TV" else "Opening About: click Build 7 times to unlock Developer options")
        for (a in tries) {
            try { startActivity(Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Throwable) {}
        }
    }

    @Suppress("DEPRECATION")
    private fun chooseComeBackDelay() {
        val options = Config.COME_BACK_OPTIONS
        val labels = options.map { if (it < 60) "$it seconds" else "${it / 60} minute${if (it >= 120) "s" else ""}" }.toTypedArray()
        val current = options.indexOf(Config.comeBackSeconds(this)).coerceAtLeast(0)
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Come back after")
            .setSingleChoiceItems(labels, current) { d, which ->
                Config.setComeBackSeconds(this, options[which])
                AppLog.i("Come-back delay set on the TV: ${options[which]} s")
                d.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .showAutoClose()
    }

    @Suppress("DEPRECATION")
    private fun cmsManaged() {
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Managed from the CMS")
            .setMessage("This setting is controlled from the SpaceQ dashboard (Devices → this screen → Player behaviour). Change it there, or set it back to \"Use the TV's setting\".")
            .setPositiveButton("OK", null)
            .showAutoClose()
    }

    @Suppress("DEPRECATION")
    private fun confirmRepair() {
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Re-pair this TV?")
            .setMessage("This TV forgets its pairing and shows a new code. Delete the old display in the CMS afterwards.")
            .setPositiveButton("Re-pair") { _, _ -> sync.resetIdentity() }
            .setNegativeButton("Cancel", null)
            .showAutoClose()
    }

    @Suppress("DEPRECATION")
    private fun editBaseUrl() {
        val input = EditText(this).apply {
            setText(Config.baseUrl(this@PlayerActivity))
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("CMS address")
            .setView(input)
            .setNeutralButton("Reset to default") { _, _ ->
                Config.setBaseUrl(this, "")
                AppLog.i("CMS address reset to default ${Config.baseUrl(this)}")
                sync.syncNow()
            }
            .setPositiveButton("Save") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("https://")) {
                    Config.setBaseUrl(this, url)
                    AppLog.i("CMS address changed to $url")
                    sync.syncNow()
                }
            }
            .setNegativeButton("Cancel", null)
            .showAutoClose()
    }

    private fun openOverlaySettings() {
        if (Build.VERSION.SDK_INT < 23) return
        PlayerHub.watchdogSuspendedUntil = SystemClock.elapsedRealtime() + 5 * 60_000
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Throwable) {
            try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) } catch (_: Throwable) {}
        }
    }

    private fun openAndroidSettings() {
        PlayerHub.watchdogSuspendedUntil = SystemClock.elapsedRealtime() + 10 * 60_000
        try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Throwable) {}
    }
}
