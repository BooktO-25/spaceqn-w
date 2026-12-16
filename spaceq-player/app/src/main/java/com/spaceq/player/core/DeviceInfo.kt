package com.spaceq.player.core

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.WindowManager
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.NetworkInterface
import java.util.Locale
import java.util.TimeZone

/** Read-only facts about the TV box, shown on the "Device info" screen. Never throws. */
object DeviceInfo {

    /** Call off the main thread: probes the ADB network port. */
    fun text(ctx: Context): String = buildString {
        fun line(k: String, v: () -> String) = appendLine("$k: ${runCatching(v).getOrElse { "unknown" }}")

        appendLine("— NETWORK —")
        line("IP address") { ipAddresses().ifEmpty { listOf("none") }.joinToString(", ") }
        line("Connection") { connectionType(ctx) }

        appendLine()
        appendLine("— SECURITY / DEBUGGING —")
        val adb = globalInt(ctx, Settings.Global.ADB_ENABLED)
        val wifiAdb = globalInt(ctx, "adb_wifi_enabled")
        val dev = globalInt(ctx, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
        line("USB debugging (ADB)") { onOff(adb) }
        line("Wireless debugging") { onOff(wifiAdb) }
        line("Developer options") { onOff(dev) }
        val port = adbPortOpen()
        line("ADB network port 5555") { if (port) "OPEN" else "closed" }

        appendLine()
        appendLine("— REMOTE CONTROL FROM CLAUDE (computer) —")
        val ip = ipAddresses().firstOrNull()?.substringBefore(" ")
        when {
            port && ip != null -> {
                appendLine("✅ READY: Claude can control this TV now.")
                appendLine("   On the computer (same Wi-Fi), Claude runs:  adb connect $ip:5555")
                appendLine("   First time: accept \"Allow USB debugging?\" on this TV (tick 'Always allow').")
            }
            wifiAdb == 1 -> {
                appendLine("◐ Wireless debugging is ON (Android 11+ uses a pairing code, not port 5555).")
                appendLine("   Open Developer options → Wireless debugging → 'Pair device with pairing code'")
                appendLine("   and give Claude the IP:port and the 6-digit code shown there.")
            }
            adb == 1 -> {
                appendLine("◐ USB debugging is ON but network port 5555 is closed.")
                appendLine("   In Developer options turn on 'Network debugging' / 'ADB over network' if your TV has it,")
                appendLine("   or connect the TV by USB once and Claude runs:  adb tcpip 5555")
            }
            dev == 1 -> {
                appendLine("✗ NOT READY: Developer options are on, but USB debugging is OFF.")
                appendLine("   Press 'Developer options' below → turn on USB debugging (and Network debugging if listed).")
            }
            else -> {
                appendLine("✗ NOT READY: Developer options are hidden.")
                appendLine("   Press 'Developer options' below → it opens About → click 'Build' 7 times → come back and press it again.")
            }
        }
        if (adb == 1 || wifiAdb == 1) appendLine("   ⚠ While debugging is on, anyone on this Wi-Fi can control the TV. Turn it off when done.")

        appendLine()
        appendLine("— MEMORY —")
        line("RAM") {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            "${gb(mi.availMem)} free of ${gb(mi.totalMem)}${if (mi.lowMemory) " (LOW)" else ""}"
        }
        line("Player memory") {
            val rt = Runtime.getRuntime()
            "${mb(rt.totalMemory() - rt.freeMemory())} used of ${mb(rt.maxMemory())} allowed"
        }
        line("ROM (internal storage)") {
            val s = StatFs(Environment.getDataDirectory().path)
            "${gb(s.availableBytes)} free of ${gb(s.totalBytes)}"
        }

        appendLine()
        appendLine("— DEVICE —")
        line("Model") { "${Build.MANUFACTURER} ${Build.MODEL}".trim() }
        line("Android") { "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})" }
        line("Security patch") { if (Build.VERSION.SDK_INT >= 23) Build.VERSION.SECURITY_PATCH.ifBlank { "—" } else "—" }
        line("CPU") { "${Runtime.getRuntime().availableProcessors()} cores · ${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"} · ${Build.HARDWARE}" }
        line("Screen") {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(dm)
            "${dm.widthPixels}×${dm.heightPixels} · ${dm.densityDpi} dpi"
        }
        line("Uptime since restart") {
            val m = SystemClock.elapsedRealtime() / 60_000
            if (m < 60) "$m min" else "${m / 60} h ${m % 60} min"
        }
        line("Time zone") { TimeZone.getDefault().id }
        line("Android ID") { Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: "—" }
    }

    fun developerOptionsOn(ctx: Context) = globalInt(ctx, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED) == 1

    /** True when adbd is listening on TCP 5555 (adb tcpip / network debugging). Blocking: call off the main thread. */
    fun adbPortOpen(port: Int = 5555): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 400); true }
    }.getOrDefault(false)

    /** One line for the main status screen. */
    fun summary(ctx: Context): String = runCatching {
        val ip = ipAddresses().firstOrNull()?.substringBefore(" ") ?: "none"
        val dbg = globalInt(ctx, Settings.Global.ADB_ENABLED) == 1 || globalInt(ctx, "adb_wifi_enabled") == 1
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        "IP: $ip · Debugging: ${if (dbg) "ON ⚠" else "OFF"} · RAM free: ${gb(mi.availMem)} of ${gb(mi.totalMem)}"
    }.getOrElse { "IP/RAM: unknown" }

    private fun ipAddresses(): List<String> =
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nif -> nif.inetAddresses.toList().filterIsInstance<Inet4Address>().map { "${it.hostAddress} (${nif.name})" } }

    @Suppress("DEPRECATION")
    private fun connectionType(ctx: Context): String {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= 23) {
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "not connected"
            val kind = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet (LAN cable)"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
                else -> "Other"
            }
            val down = caps.linkDownstreamBandwidthKbps
            return if (down > 0) "$kind · link ~${down / 1000} Mbps" else kind
        }
        return cm.activeNetworkInfo?.typeName ?: "not connected"
    }

    private fun globalInt(ctx: Context, key: String): Int =
        runCatching { Settings.Global.getInt(ctx.contentResolver, key, -1) }.getOrDefault(-1)

    private fun onOff(v: Int) = when (v) { 1 -> "ON"; 0 -> "OFF"; else -> "not available" }
    private fun gb(b: Long) = String.format(Locale.US, "%.1f GB", b / 1_073_741_824.0)
    private fun mb(b: Long) = "${b / 1_048_576} MB"
}
