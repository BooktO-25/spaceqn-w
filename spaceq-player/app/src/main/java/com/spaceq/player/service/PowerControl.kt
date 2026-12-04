package com.spaceq.player.service

import android.app.Activity
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.PlayerHub
import com.spaceq.player.playback.PlayerActivity

/** Lets the CMS switch the screen off ("lock") once the owner allows it as a device admin. */
class AdminReceiver : DeviceAdminReceiver()

/**
 * Screen on/off on request from the CMS.
 *  - Wake: a screen wake lock with ACQUIRE_CAUSES_WAKEUP turns the panel on (works while the
 *    TV is in network standby and this app is still running), then the player is brought up.
 *  - Sleep: DevicePolicyManager.lockNow() turns the screen off; needs device admin.
 */
object PowerControl {
    private fun prefs(c: Context) = c.getSharedPreferences("player_power", Context.MODE_PRIVATE)

    /** Restores "screen off" after a restart, so a power cut doesn't switch content back on. */
    fun restore(c: Context) {
        if (!prefs(c).getBoolean("sleeping", false)) return
        // Turned off into real standby, and now the screen is on: someone switched the TV on.
        if (prefs(c).getString("sleep_kind", "") != "black" && isScreenOn(c)) {
            AppLog.i("TV was switched on after a CMS 'turn off'; showing content")
            setSleeping(c, false)
            return
        }
        PlayerHub.setSleeping(true)
    }

    /** Screen came on (power button, Google Home, CMS wake). Any of these means "show content". */
    fun onScreenTurnedOn(c: Context) {
        if (!PlayerHub.sleeping.value) return
        AppLog.i("TV switched on; showing content")
        setSleeping(c, false)
    }

    private fun setSleeping(c: Context, on: Boolean) {
        val e = prefs(c).edit().putBoolean("sleeping", on)
        if (!on) e.remove("sleep_kind")
        e.commit()
        PlayerHub.setSleeping(on)
    }

    /** What the CMS shows: "on", "standby" (panel really off) or "black" (player's screen-off mode). */
    fun screenMode(c: Context): String = when {
        !isScreenOn(c) -> "standby"
        PlayerHub.sleeping.value -> "black"
        else -> "on"
    }

    /** Remote button pressed during screen-off: someone at the TV wants it on. */
    fun wakeLocally(c: Context) {
        if (!PlayerHub.sleeping.value) return
        AppLog.i("Screen switched back on from the remote")
        setSleeping(c, false)
    }
    fun isScreenOn(c: Context): Boolean = (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

    private fun admin(c: Context) = ComponentName(c, AdminReceiver::class.java)

    fun adminAllowed(c: Context): Boolean =
        (c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager).isAdminActive(admin(c))

    @Suppress("DEPRECATION")
    fun wake(c: Context) {
        AppLog.i("CMS: turn screen on")
        setSleeping(c, false)
        try {
            val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "spaceq:wake",
            ).acquire(15_000)
        } catch (t: Throwable) {
            AppLog.w("Screen wake lock failed", t)
        }
        PlayerHub.watchdogSuspendedUntil = 0
        try {
            c.startActivity(Intent(c, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_WAKE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (t: Throwable) {
            AppLog.w("Could not bring the player up after waking", t)
        }
    }

    /**
     * Content stops and the screen goes black at minimum backlight immediately (works on every
     * TV, no permission needed). If "Screen off from CMS" is allowed, Android's real standby is
     * also requested; many TVs honour it, some (e.g. this Thomson/Skyworth) only show a lock
     * screen, which the black screen then covers.
     */
    fun sleep(c: Context): Boolean {
        AppLog.i("CMS: turn screen off")
        setSleeping(c, true)
        if (adminAllowed(c)) {
            try {
                (c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager).lockNow()
            } catch (t: Throwable) {
                AppLog.w("Standby request failed: ${t.message}")
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                val standby = !isScreenOn(c)
                if (PlayerHub.sleeping.value) prefs(c).edit().putString("sleep_kind", if (standby) "standby" else "black").apply()
                AppLog.i(if (standby) "TV is in standby" else "TV ignored standby; screen is black with backlight at minimum instead")
            }, 5_000)
        } else {
            prefs(c).edit().putString("sleep_kind", "black").apply()
            AppLog.i("Screen off: black screen, backlight at minimum (allow 'Screen off from CMS' for real standby)")
        }
        return true
    }

    /** Opens Android's "activate device admin" screen (status menu). */
    fun requestAdmin(a: Activity) {
        PlayerHub.watchdogSuspendedUntil = SystemClock.elapsedRealtime() + 3 * 60_000
        try {
            a.startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin(a))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Lets your SpaceQ dashboard switch this screen off and on remotely."))
        } catch (t: Throwable) {
            AppLog.w("Device admin screen unavailable on this TV", t)
        }
    }
}
