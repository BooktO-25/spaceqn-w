package com.spaceq.player.playback

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.FrameLayout
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.TrustedClock
import com.spaceq.player.model.Content
import com.spaceq.player.model.ContentType
import com.spaceq.player.model.Manifest
import com.spaceq.player.report.PlayEvent
import com.spaceq.player.schedule.ScheduleResolver
import com.spaceq.player.sync.SyncEngine

/**
 * An extra region of a split layout (zone 2, 3, 4). Same rules as the main zone:
 * its own playlists and schedule, the next item is shown only once it has drawn,
 * broken items are skipped, plays are counted. The main zone (zone 1) stays in
 * PlayerActivity and alone drives the watchdog heartbeat.
 *
 * Many TVs can decode only one video at a time: if a video can't start here, this zone
 * stops trying videos and keeps to its images and pages.
 */
class SubZone(
    activity: Activity,
    val index: Int,
    val container: FrameLayout,
    baseUrl: () -> String,
    private val sync: SyncEngine,
    withWeb: Boolean,
    /** Only the largest zone plays videos (see Manifest.videoZoneIndex). */
    allowVideo: Boolean,
) : Stage.Callbacks {
    private val handler = Handler(Looper.getMainLooper())
    private val stage = Stage(activity, container, baseUrl, this, withWeb)

    fun setVolume(v: Float) = stage.setVolume(v)
    private val engine = PlaybackEngine { isPlayable(it) }
    private var manifest: Manifest? = null
    private var current: Slot? = null
    private var shownAt = 0L
    private var startedWall = 0L
    private var pending: Slot? = null
    private var pendingSince = 0L
    private var failures = 0
    private var videoFailures = 0
    private var videosOff = !allowVideo
    private var paused = false
    private val advance = Runnable { playNext() }

    val hasPicture: Boolean get() = stage.hasPicture

    var rotation: Int
        get() = stage.stageRotation
        set(v) { stage.stageRotation = v }

    fun update(m: Manifest) {
        manifest = m
        if (current == null && pending == null && !paused) handler.post { if (current == null && pending == null) playNext() }
    }

    fun pause() {
        paused = true
        handler.removeCallbacks(advance)
        endCurrentPlay()
        current = null; pending = null
        stage.pause()
    }

    fun resume() {
        paused = false
        stage.resume()
        playNext()
    }

    /** Called every 5 s by the activity's ticker. */
    fun tick() {
        if (paused) return
        val now = SystemClock.elapsedRealtime()
        val p = pending
        if (p != null && now - pendingSince > 30_000) onFailed(p, "prepare timeout", false)
        val c = current
        if (c != null && now - shownAt > (c.durationMs ?: 30 * 60_000L) + 60_000) playNext()
        stage.maintain()
        if (current == null && pending == null && !handler.hasAdvance()) playNext()
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        endCurrentPlay()
        stage.release()
    }

    private fun playNext() {
        handler.removeCallbacks(advance)
        if (paused) return
        val m = manifest ?: return
        when (val next = engine.next(m, TrustedClock.now(), SystemClock.elapsedRealtime())) {
            is Next.Play -> {
                pending = next.slot
                pendingSince = SystemClock.elapsedRealtime()
                stage.present(next.slot, sync.media.fileFor(next.slot.content))
            }
            Next.Hold -> handler.postDelayed(advance, 5_000)
            Next.Nothing -> handler.postDelayed(advance, 3_000)
        }
    }

    override fun onShown(slot: Slot) {
        if (slot !== pending) return
        endCurrentPlay()
        pending = null
        current = slot
        shownAt = SystemClock.elapsedRealtime()
        startedWall = TrustedClock.now()
        failures = 0
        if (slot.content.type == ContentType.VIDEO) videoFailures = 0
        handler.removeCallbacks(advance)
        handler.postDelayed(advance, slot.durationMs ?: 30 * 60_000L)
    }

    override fun onEnded(slot: Slot) {
        if (slot === current) playNext()
    }

    override fun onFailed(slot: Slot, reason: String, brokenFile: Boolean) {
        AppLog.w("Zone ${index + 1}: skipping \"${slot.content.title.ifBlank { slot.content.id }}\": $reason")
        engine.markBad(slot.content.id, SystemClock.elapsedRealtime())
        if (brokenFile) sync.reportBrokenFile(slot.content)
        if (slot.content.type == ContentType.VIDEO && !brokenFile && ++videoFailures >= 2 && !videosOff) {
            videosOff = true
            AppLog.w("Zone ${index + 1}: this TV can't play a second video at the same time; this zone shows its images and pages")
        }
        if (slot === pending) pending = null
        if (slot === current) { endCurrentPlay(); current = null }
        failures++
        handler.removeCallbacks(advance)
        handler.postDelayed(advance, if (failures > 5) 5_000 else 300)
    }

    private fun endCurrentPlay() {
        val c = current ?: return
        val m = manifest ?: return
        val ms = SystemClock.elapsedRealtime() - shownAt
        if (ms < 1_000) return
        sync.playLog.record(PlayEvent(
            contentId = c.content.id,
            playlistId = c.playlistId,
            title = c.content.title,
            type = c.content.type.name,
            startedAt = startedWall,
            durationMs = ms,
            day = ScheduleResolver.localDay(m.timezone, startedWall),
        ))
    }

    private fun isPlayable(c: Content): Boolean = when (c.type) {
        ContentType.IMAGE -> sync.media.isReady(c)
        ContentType.VIDEO -> !videosOff && sync.media.isReady(c)
        ContentType.TEMPLATE -> c.pageContentJson != null && stage.canShowTemplates
        ContentType.WEBSITE, ContentType.YOUTUBE -> stage.canShowWeb && sync.isOnline()
        ContentType.UNKNOWN -> false
    }

    private fun Handler.hasAdvance(): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 29) hasCallbacks(advance) else false
}
