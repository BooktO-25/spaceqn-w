package com.spaceq.kiosk

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

/** Tracks whether one of our activities is on screen, and starts/stops the watchdog. */
object Foreground {
    @Volatile private var resumed = 0
    @Volatile var lastVisible: Long = SystemClock.elapsedRealtime()
        private set

    val visible: Boolean get() = resumed > 0

    fun onResume() {
        resumed++
        lastVisible = SystemClock.elapsedRealtime()
    }

    fun onPause() {
        if (resumed > 0) resumed--
        lastVisible = SystemClock.elapsedRealtime()
    }

    fun syncService(c: Context) {
        val i = Intent(c, WatchdogService::class.java)
        try {
            if (Prefs.keepOnTop(c)) {
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
            } else {
                c.stopService(i)
            }
        } catch (_: Exception) {
            // Background start not allowed right now; it will be retried on next resume/boot.
        }
    }
}
