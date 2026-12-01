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
