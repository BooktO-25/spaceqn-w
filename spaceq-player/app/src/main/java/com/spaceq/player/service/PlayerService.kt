package com.spaceq.player.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import com.spaceq.player.App
import com.spaceq.player.R
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.Config
import com.spaceq.player.core.PlayerHub
import com.spaceq.player.core.ScreenMode
import com.spaceq.player.playback.PlayerActivity

/**
 * Keeps the process alive (foreground service) and watches the screen:
 *  - brings the player back if another app takes over (unless turned off),
 *  - restarts the whole app if playback stops advancing for 2 minutes.
 */
class PlayerService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val watchdog = object : Runnable {
        override fun run() {
            try { check() } catch (t: Throwable) { AppLog.e("Watchdog error", t) }
            handler.postDelayed(this, 10_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        goForeground()
        handler.postDelayed(watchdog, 15_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Someone swiped the app away: come straight back.
        App.scheduleRestart(this, 2_000)
        super.onTaskRemoved(rootIntent)
    }

    private fun check() {
        val now = SystemClock.elapsedRealtime()
        val watchdogSuspended = now < PlayerHub.watchdogSuspendedUntil
        // The owner switched the TV to standby: don't fight it, and don't wake it up.
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return

        if (!PlayerHub.activityResumed && !watchdogSuspended && Config.keepOnTop(this) &&
            now - PlayerHub.lastActivityPauseAt > 8_000) {
            launchPlayer(this)
        }

        val playing = PlayerHub.mode.value is ScreenMode.Playing
        if (PlayerHub.activityResumed && playing && now - PlayerHub.playbackHeartbeat > 120_000) {
            AppLog.e("Playback stuck for 2 minutes, restarting the app")
            App.scheduleRestart(this, 1_500)
            android.os.Process.killProcess(android.os.Process.myPid())
        }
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
            try {
                c.startActivity(Intent(c, PlayerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            } catch (t: Throwable) {
                AppLog.w("Launching player failed", t)
            }
        }
    }
}

/** Starts everything on power-on (and after an app update). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AppLog.i("Start trigger: ${intent.action}")
        PlayerService.start(context)
        PlayerService.launchPlayer(context)
    }
}
