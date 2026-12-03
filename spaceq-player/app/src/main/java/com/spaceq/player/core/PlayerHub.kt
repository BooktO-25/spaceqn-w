package com.spaceq.player.core

import android.os.SystemClock
import com.spaceq.player.model.Manifest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the screen should be doing, decided by the sync side and rendered by PlayerActivity. */
sealed class ScreenMode {
    /** No identity yet (first boot / just reset) and nothing to play. */
    object Starting : ScreenMode()
    /** Waiting to be claimed in the CMS with this code. */
    data class Pairing(val code: String) : ScreenMode()
    /** Paired: play the active manifest. */
    data class Playing(val manifest: Manifest) : ScreenMode()
}

/** Health numbers shown on the TV's status screen and sent with each report. */
data class SyncStatus(
    val online: Boolean = false,
    val lastManifestAt: Long = 0,
    val lastReportAt: Long = 0,
    val assetsTotal: Int = 0,
    val assetsReady: Int = 0,
    val assetsDownloading: Int = 0,
    val assetsFailed: Int = 0,
    val deviceId: String = "",
    val deviceName: String = "",
    val manifestVersion: String = "",
)

/**
 * The one place the background service and the screen meet. Process-wide, so the
 * service keeps syncing while the activity is recreated, and vice versa.
 */
object PlayerHub {
    private val _mode = MutableStateFlow<ScreenMode>(ScreenMode.Starting)
    val mode: StateFlow<ScreenMode> = _mode.asStateFlow()

    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    /** Fired when a newly downloaded file may make a skipped item playable. */
    private val _mediaReady = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val mediaReady: SharedFlow<String> = _mediaReady.asSharedFlow()

    /** CMS "Turn screen off" is active: content stopped, screen black, backlight at minimum. */
    private val _sleeping = MutableStateFlow(false)
    val sleeping: StateFlow<Boolean> = _sleeping.asStateFlow()
    fun setSleeping(on: Boolean) { _sleeping.value = on }

    fun setMode(m: ScreenMode) { _mode.value = m }
    fun updateStatus(f: (SyncStatus) -> SyncStatus) { _status.value = f(_status.value) }
    fun notifyMediaReady(contentId: String) { _mediaReady.tryEmit(contentId) }

    // ---- watchdog signals ----
    @Volatile var activityResumed: Boolean = false
    @Volatile var lastActivityPauseAt: Long = 0
    /** "Come back" settings pushed from the CMS (null = not set there, use the TV's own). */
    @Volatile var remoteKeepOnTop: Boolean? = null
    @Volatile var remoteComeBackSeconds: Int? = null
    /** Set when someone opens Android settings from the status screen, so the player doesn't jump back. */
    @Volatile var watchdogSuspendedUntil: Long = 0
    /** Updated by the playback loop every time it shows or keeps an item; stale = stuck. */
    @Volatile var playbackHeartbeat: Long = SystemClock.elapsedRealtime()
    @Volatile var nowPlayingContentId: String = ""
    @Volatile var nowPlayingPlaylistId: String = ""
    /** Stored file currently on screen; never deleted by cleanup even if the CMS replaced it. */
    @Volatile var nowPlayingFileKey: String = ""

    fun beat() { playbackHeartbeat = SystemClock.elapsedRealtime() }
}
