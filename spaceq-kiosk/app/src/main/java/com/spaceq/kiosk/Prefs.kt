package com.spaceq.kiosk

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private fun sp(c: Context): SharedPreferences =
        c.getSharedPreferences("kiosk", Context.MODE_PRIVATE)

    fun url(c: Context): String = sp(c).getString("url", "") ?: ""
    fun reloadMinutes(c: Context): Int = sp(c).getInt("reload_min", 0)
    fun pin(c: Context): String = sp(c).getString("pin", "") ?: ""

    /** Launch the player when the device boots. Default ON. */
    fun startOnBoot(c: Context): Boolean = sp(c).getBoolean("boot", true)

    /** Relaunch the player if anyone switches to another app. Default ON. */
    fun keepOnTop(c: Context): Boolean = sp(c).getBoolean("keep_on_top", true)

    /** Setup mode: keep-on-top is paused until this time (epoch ms), then resumes by itself. */
    fun setupUntil(c: Context): Long = sp(c).getLong("setup_until", 0L)
    fun setupActive(c: Context): Boolean = System.currentTimeMillis() < setupUntil(c)
    fun setSetupMinutes(c: Context, minutes: Int) {
        sp(c).edit().putLong("setup_until", if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L).apply()
    }

    /** Max disk space for offline media, in MB. Default 1 GB. */
    fun cacheLimitMb(c: Context): Int = sp(c).getInt("cache_limit_mb", 1024)

    fun setCacheLimitMb(c: Context, mb: Int) {
        sp(c).edit().putInt("cache_limit_mb", mb).apply()
    }

    fun save(
        c: Context, url: String, reloadMin: Int, pin: String,
        boot: Boolean, keepOnTop: Boolean
    ) {
        sp(c).edit()
            .putString("url", url)
            .putInt("reload_min", reloadMin)
            .putString("pin", pin)
            .putBoolean("boot", boot)
            .putBoolean("keep_on_top", keepOnTop)
            .apply()
    }
}
