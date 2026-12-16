package com.spaceq.player.service

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.spaceq.player.App
import com.spaceq.player.R
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.Config
import com.spaceq.player.core.PlayerHub
import com.spaceq.player.core.ScreenMode
import com.spaceq.player.playback.PlayerActivity

/**
 * Keeps the process alive (foreground service) and watches the screen:
 *  - brings the player back if another app takes over, after the configured delay
 *    (TV setting or CMS setting; the CMS wins), retrying until it's back,
 *  - restarts the whole app if playback stops advancing for 2 minutes.
 *
 * Coming back from the background is restricted on Android 10+. With "Display over
 * other apps" allowed, the service keeps a 1×1 invisible overlay window; an app with a
 * visible window may start activities, which makes the relaunch reliable on strict TVs.
 */
class PlayerService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val watchdog = object : Runnable {
        override fun run() {
            try { check() } catch (t: Throwable) { AppLog.e("Watchdog error", t) }
            handler.postDelayed(this, CHECK_EVERY_MS)
        }
    }

    private var cpuLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        goForeground()
        holdStandbyLocks()
        handler.postDelayed(watchdog, 15_000)
        // Someone switched the TV on (remote power button, Google Home): show content again.
        try {
            val f = android.content.IntentFilter(Intent.ACTION_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOn, f, Context.RECEIVER_EXPORTED) else registerReceiver(screenOn, f)
        } catch (t: Throwable) { AppLog.w("Screen-on listener failed", t) }
    }

    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = PowerControl.onScreenTurnedOn(c)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        removeAnchor()
        try { unregisterReceiver(screenOn) } catch (_: Throwable) {}
        try { cpuLock?.release() } catch (_: Throwable) {}
        try { wifiLock?.release() } catch (_: Throwable) {}
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Someone swiped the app away: come straight back.
        App.scheduleRestart(this, 2_000)
        super.onTaskRemoved(rootIntent)
    }

    private var lastLaunchAttempt = 0L
    private var loggedAbsence = -1L
    private var anchor: View? = null

    private fun check() {
        val now = SystemClock.elapsedRealtime()
        val watchdogSuspended = now < PlayerHub.watchdogSuspendedUntil
        val keepOnTop = Config.effectiveKeepOnTop(this)
        // The anchor window helps relaunching; drop it while someone is using Android settings.
        if (keepOnTop && !watchdogSuspended) ensureAnchor() else removeAnchor()

        // The owner switched the TV to standby: don't fight it, and don't wake it up.
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return

        val delayMs = Config.effectiveComeBackSeconds(this) * 1000L
        if (!PlayerHub.activityResumed && !watchdogSuspended && keepOnTop &&
            now - PlayerHub.lastActivityPauseAt >= delayMs &&
            now - lastLaunchAttempt >= RETRY_EVERY_MS) {
            lastLaunchAttempt = now
            if (loggedAbsence != PlayerHub.lastActivityPauseAt) {
                loggedAbsence = PlayerHub.lastActivityPauseAt
                AppLog.i("Player left the screen, bringing it back (every ${RETRY_EVERY_MS / 1000}s until it is)")
            }
            launchPlayer(this)
        }

        val playing = PlayerHub.mode.value is ScreenMode.Playing
        if (PlayerHub.activityResumed && playing && now - PlayerHub.playbackHeartbeat > 120_000) {
            AppLog.e("Playback stuck for 2 minutes, restarting the app")
            App.scheduleRestart(this, 1_500)
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    /**
     * While the TV is in standby (screen off), keep the processor and Wi-Fi awake so the
     * player keeps syncing and can still receive "Turn screen on" from the CMS. The screen
     * itself stays off; this only works when the TV's network standby keeps Android running.
     */
    @Suppress("DEPRECATION")
    private fun holdStandbyLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            cpuLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spaceq:standby").apply { setReferenceCounted(false); acquire() }
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "spaceq:standby").apply { setReferenceCounted(false); acquire() }
        } catch (t: Throwable) {
            AppLog.w("Standby locks unavailable: ${t.message}")
        }
    }

    /** 1×1 transparent, untouchable overlay window (needs "Display over other apps"). */
    private fun ensureAnchor() {
        if (anchor != null) return
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) return
        try {
            val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            val lp = WindowManager.LayoutParams(1, 1, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
            val v = View(this)
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(v, lp)
            anchor = v
            AppLog.i("Overlay anchor active (reliable come-back)")
        } catch (t: Throwable) {
            AppLog.w("Overlay anchor unavailable: ${t.message}")
        }
    }

    private fun removeAnchor() {
        val v = anchor ?: return
        anchor = null
        try { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Throwable) {}
    }

    private fun goForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "SpaceQ Player", NotificationManager.IMPORTANCE_MIN))
        }
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        val n = builder.setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("SpaceQ Player")
            .setContentText("Playing and syncing content")
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
        } catch (t: Throwable) {
            AppLog.w("Could not enter foreground mode", t)
        }
    }

    companion object {
        private const val CHANNEL = "player"
        private const val NOTIFICATION_ID = 7
        private const val CHECK_EVERY_MS = 3_000L
        private const val RETRY_EVERY_MS = 5_000L
        @Volatile private var lastOverlayWarnAt = 0L

        fun start(c: Context) {
            val i = Intent(c, PlayerService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
            } catch (t: Throwable) {
                AppLog.w("Service start deferred: ${t.message}")
            }
        }

        fun launchPlayer(c: Context) {
            if (Build.VERSION.SDK_INT >= 29 && !Settings.canDrawOverlays(c) &&
                SystemClock.elapsedRealtime() - lastOverlayWarnAt > 10 * 60_000) {
                // Android 10+ only allows this with "Display over other apps".
                lastOverlayWarnAt = SystemClock.elapsedRealtime()
                AppLog.w("Can't bring the player to front: 'Display over other apps' is not allowed")
            }
            val intent = Intent(c, PlayerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            // 1) Direct start (works on Android <= 9, and on 10+ with the overlay permission/anchor).
            try {
                c.startActivity(intent)
            } catch (t: Throwable) {
                AppLog.w("Direct relaunch failed: ${t.message}")
            }
            // 2) Also via a PendingIntent that explicitly allows a background start (Android 14+ rule).
            try {
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
                val pi = PendingIntent.getActivity(c, 43, intent, flags)
                if (Build.VERSION.SDK_INT >= 34) {
                    val opts = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    pi.send(c, 0, null, null, null, null, opts.toBundle())
                } else {
                    pi.send()
                }
            } catch (t: Throwable) {
                AppLog.w("PendingIntent relaunch failed: ${t.message}")
            }
        }
    }
}

/** Starts everything on power-on (and after an app update). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: ""
        val isUpdate = action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!isUpdate && !Config.startOnBoot(context)) {
            AppLog.i("Power-on ($action): 'Start on boot' is OFF, not opening the player")
            return
        }
        if (!isUpdate) Config.recordBootTrigger(context, action.substringAfterLast('.'), SystemClock.elapsedRealtime())
        AppLog.i("Start trigger: $action (${SystemClock.elapsedRealtime() / 1000}s after power-on)")
        PlayerService.start(context)
        PlayerService.launchPlayer(context)
    }
}
