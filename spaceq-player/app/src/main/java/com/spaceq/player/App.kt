package com.spaceq.player

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.TrustedClock
import com.spaceq.player.playback.PlayerActivity
import com.spaceq.player.service.PlayerService
import com.spaceq.player.sync.SyncEngine
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.system.exitProcess

/**
 * Process entry point. Owns the single [SyncEngine] for the whole app, so syncing,
 * downloads and reports keep running no matter what the screen is doing.
 */
class App : Application() {

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        TrustedClock.init(this)
        installCrashRecovery()
        com.spaceq.player.service.PowerControl.restore(this)
        AppLog.i("Process start, version ${BuildConfig.VERSION_NAME} on ${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})")

        val dm = resources.displayMetrics
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, t ->
            AppLog.e("Background task crashed (recovered)", t)
        })
        sync = SyncEngine(this, scope, dm.widthPixels, dm.heightPixels).also { it.start() }
        PlayerService.start(this)
        com.spaceq.player.push.Push.init(this)
    }

    /** Any crash: write it to the log, schedule a relaunch in 3 s, then exit cleanly. */
    private fun installCrashRecovery() {
        // No "app has stopped" dialog on a TV nobody is watching: log, schedule relaunch, exit.
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                AppLog.e("CRASH on ${thread.name}, restarting", error)
                scheduleRestart(this, 3_000)
            } catch (_: Throwable) {
            }
            android.os.Process.killProcess(android.os.Process.myPid())
            exitProcess(10)
        }
    }

    companion object {
        lateinit var sync: SyncEngine
            private set

        fun scheduleRestart(c: Context, delayMs: Long) {
            val intent = Intent(c, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val flags = PendingIntent.FLAG_CANCEL_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            val pi = PendingIntent.getActivity(c, 42, intent, flags)
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, pi)
        }
    }
}
