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
    fun isScreenOn(c: Context): Boolean = (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

    private fun admin(c: Context) = ComponentName(c, AdminReceiver::class.java)

    fun adminAllowed(c: Context): Boolean =
        (c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager).isAdminActive(admin(c))

    @Suppress("DEPRECATION")
    fun wake(c: Context) {
        AppLog.i("CMS: turn screen on")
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

    fun sleep(c: Context): Boolean {
        AppLog.i("CMS: turn screen off")
        if (!adminAllowed(c)) {
            AppLog.w("Can't turn the screen off: allow 'Screen off from CMS' on the TV first")
            return false
        }
        return try {
            (c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager).lockNow()
            true
        } catch (t: Throwable) {
            AppLog.w("Screen off failed", t)
            false
        }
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
