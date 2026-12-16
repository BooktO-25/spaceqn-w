package com.spaceq.player.core

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.spaceq.player.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** App-wide settings. The CMS address is baked in at build time and can be changed on the TV. */
object Config {
    private const val PREFS = "player_config"

    fun baseUrl(c: Context): String {
        val custom = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("base_url", "") ?: ""
        return (custom.ifBlank { BuildConfig.CMS_BASE_URL }).trimEnd('/')
    }

    fun setBaseUrl(c: Context, url: String) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("base_url", url.trim()).commit()
    }

    /** Relaunch the player if someone opens another app. Default ON. */
    fun keepOnTop(c: Context): Boolean =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("keep_on_top", true)

    fun setKeepOnTop(c: Context, on: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("keep_on_top", on).commit()
    }

    /** Open the player automatically when the TV powers on. Default ON. */
    fun startOnBoot(c: Context): Boolean =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("start_on_boot", true)

    fun setStartOnBoot(c: Context, on: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("start_on_boot", on).commit()
    }

    /** Remembers the last power-on start so the "Start on boot" screen can show how it went. */
    fun recordBootTrigger(c: Context, action: String, uptimeMs: Long) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("boot_at", System.currentTimeMillis()).putString("boot_action", action)
            .putLong("boot_uptime", uptimeMs).putLong("boot_shown_uptime", -1).putBoolean("boot_pending", true).commit()
    }

    /** Called when the player screen opens: if a power-on start is pending, record when it appeared. */
    fun recordBootShown(c: Context, uptimeMs: Long) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.getBoolean("boot_pending", false)) return
        p.edit().putLong("boot_shown_uptime", uptimeMs).putBoolean("boot_pending", false).commit()
    }

    data class BootRecord(val at: Long, val action: String, val triggerUptime: Long, val shownUptime: Long)

    fun lastBoot(c: Context): BootRecord? {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = p.getLong("boot_at", 0L); if (at <= 0) return null
        return BootRecord(at, p.getString("boot_action", "") ?: "", p.getLong("boot_uptime", 0), p.getLong("boot_shown_uptime", -1))
    }

    /** Seconds to wait before bringing the player back. Default 10. */
    val COME_BACK_OPTIONS = intArrayOf(5, 10, 30, 60, 300)

    fun comeBackSeconds(c: Context): Int =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("come_back_sec", 10)

    fun setComeBackSeconds(c: Context, sec: Int) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("come_back_sec", sec.coerceIn(5, 3600)).commit()
    }

    /** What the watchdog actually uses: the CMS setting when one is set, otherwise the TV's own. */
    fun effectiveKeepOnTop(c: Context): Boolean = PlayerHub.remoteKeepOnTop ?: keepOnTop(c)
    fun effectiveComeBackSeconds(c: Context): Int = (PlayerHub.remoteComeBackSeconds ?: comeBackSeconds(c)).coerceIn(5, 3600)

    /** Media storage limit. Default 4 GB, always leaving 300 MB free for the system. */
    const val DEFAULT_MEDIA_LIMIT_BYTES = 4L * 1024 * 1024 * 1024
    const val SYSTEM_RESERVE_BYTES = 300L * 1024 * 1024

    val appVersion: String get() = BuildConfig.VERSION_NAME
}

/** Small persistent log so problems on a TV in the field can be read later from the status screen. */
object AppLog {
    private const val TAG = "SpaceQPlayer"
    private const val MAX_BYTES = 512 * 1024
    private var file: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    @Volatile var lastError: String = ""
        private set

    fun init(c: Context) {
        file = File(c.filesDir, "logs").apply { mkdirs() }.let { File(it, "player.log") }
    }

    fun i(msg: String) = write("I", msg, null)
    fun w(msg: String, t: Throwable? = null) = write("W", msg, t)
    fun e(msg: String, t: Throwable? = null) {
        lastError = (msg + (t?.let { ": ${it.javaClass.simpleName} ${it.message}" } ?: "")).take(200)
        write("E", msg, t)
    }

    @Synchronized
    private fun write(level: String, msg: String, t: Throwable?) {
        when (level) {
            "E" -> Log.e(TAG, msg, t)
            "W" -> Log.w(TAG, msg, t)
            else -> Log.i(TAG, msg)
        }
        val f = file ?: return
        try {
            if (f.length() > MAX_BYTES) {
                val old = File(f.parentFile, "player.old.log")
                old.delete()
                f.renameTo(old)
            }
            FileOutputStream(f, true).use { out ->
                val line = "${fmt.format(Date())} $level $msg" + (t?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: "") + "\n"
                out.write(line.toByteArray())
            }
        } catch (_: Throwable) {
        }
    }

    fun tail(maxLines: Int = 40): String = try {
        file?.takeIf { it.exists() }?.readLines()?.takeLast(maxLines)?.joinToString("\n") ?: ""
    } catch (_: Throwable) { "" }
}

/**
 * Time from the CMS server, not the TV. Many TVs boot with a wrong clock after a power
 * cut; schedules and play timestamps use this corrected clock instead.
 */
object TrustedClock {
    private const val PREFS = "player_clock"
    @Volatile private var offsetMs: Long = 0
    @Volatile var synced: Boolean = false
        private set

    fun init(c: Context) {
        offsetMs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("offset", 0L)
    }

    fun now(): Long = System.currentTimeMillis() + offsetMs
    fun skewMs(): Long = offsetMs

    /** [serverIso] is the server's time when it answered; [rttMs] the request round trip. */
    fun update(c: Context, serverIso: String?, rttMs: Long) {
        val server = parseIso(serverIso) ?: return
        val estimate = server + rttMs / 2 - System.currentTimeMillis()
        // Ignore jitter below 2 s so the persisted value doesn't churn every poll.
        if (!synced || kotlin.math.abs(estimate - offsetMs) > 2000) {
            offsetMs = estimate
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("offset", estimate).apply()
        }
        synced = true
    }

    fun parseIso(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        for (p in arrayOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
            try {
                val f = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                return f.parse(s)?.time
            } catch (_: Throwable) {
            }
        }
        return null
    }
}

/** Writes that survive a power cut mid-write: temp file, fsync, rename. */
object AtomicFiles {
    fun write(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw java.io.IOException("rename failed for ${target.name}")
        }
    }

    fun writeText(target: File, text: String) = write(target, text.toByteArray(Charsets.UTF_8))

    fun readText(f: File): String? = try {
        if (f.exists()) f.readText(Charsets.UTF_8) else null
    } catch (_: Throwable) { null }
}

/** Monotonic seconds since the process started, for uptime reporting. */
object Uptime {
    private val start = SystemClock.elapsedRealtime()
    fun seconds(): Long = (SystemClock.elapsedRealtime() - start) / 1000
}
