package com.spaceq.player.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.spaceq.player.BuildConfig
import com.spaceq.player.api.ApiResult
import com.spaceq.player.api.CmsApi
import com.spaceq.player.auth.Credential
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.PlayerHub
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * App updates from GitHub builds, with an Android "Install?" prompt (no device-owner setup).
 *
 *  1. Every 6 h (or when the CMS asks), ask /api/player/update for the newest build.
 *  2. If it's newer, download it in the background and check its SHA-256.
 *  3. Show Android's install prompt. The watchdog pauses for 3 minutes so the prompt
 *     isn't covered; if nobody presses Install, the ads come back and we ask again in 6 h.
 * Android itself refuses an APK not signed with our key, so a bad file can't be installed.
 * After installing, Android restarts the app (MY_PACKAGE_REPLACED) with the same pairing.
 */
class Updater(private val context: Context, private val api: CmsApi) {
    private val dir = File(context.filesDir, "update").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("player_update", Context.MODE_PRIVATE)

    @Volatile var state: String = "up to date"
        private set
    @Volatile private var readyFile: File? = null
    @Volatile private var readyVersion: String = ""
    private var lastCheckAt = 0L
    private var lastPromptAt = 0L
    private var handledCommand: String = prefs.getString("handled_cmd", "") ?: ""

    val currentVersionCode: Int get() = BuildConfig.VERSION_CODE

    fun installAllowed(): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /**
     * Called from the sync loop. [force] = "Install update now" from the CMS or the TV menu:
     * check immediately and prompt even if we prompted recently.
     */
    fun tick(cred: Credential, autoUpdate: Boolean, commandId: String) {
        val now = SystemClock.elapsedRealtime()
        val forced = commandId.isNotBlank() && commandId != handledCommand
        if (forced) {
            handledCommand = commandId
            prefs.edit().putString("handled_cmd", commandId).apply()
            AppLog.i("CMS asked to install the latest app update")
        }
        if (!autoUpdate && !forced) { state = "auto-update off"; return }
        if (!forced && lastCheckAt != 0L && now - lastCheckAt < CHECK_EVERY_MS && readyFile == null) return
        if (readyFile == null || forced) {
            lastCheckAt = now
            check(cred)
        }
        val file = readyFile ?: return
        if (forced || lastPromptAt == 0L || now - lastPromptAt > PROMPT_EVERY_MS) {
            lastPromptAt = now
            // Automatic updates never pop Android's install screen over the ads; only a deliberate
            // "Install update now" (TV menu or CMS) may show it.
            prompt(file, manual = forced)
        }
    }

    /** From the TV's status menu. */
    fun installNow(cred: Credential) {
        lastCheckAt = SystemClock.elapsedRealtime()
        if (readyFile == null) check(cred)
        readyFile?.let { prompt(it, manual = true) }
    }

    fun readyVersionName(): String = readyVersion

    private fun check(cred: Credential) {
        val r = api.update(cred)
        if (r !is ApiResult.Ok) { if (r is ApiResult.Failed) AppLog.w("Update check failed: ${r.message}"); return }
        val latest = r.body.optJSONObject("latest") ?: run { state = "up to date"; return }
        val code = latest.optInt("versionCode", 0)
        if (code <= currentVersionCode) { state = "up to date"; cleanup(null); return }
        val name = latest.optString("versionName")
        val sha = latest.optString("sha256").lowercase()
        val url = latest.optString("url")
        val target = File(dir, "spaceq-player-$code.apk")
        if (target.exists() && sha256(target) == sha) {
            readyFile = target; readyVersion = name; state = "update $name ready to install"; return
        }
        state = "downloading update $name"
        AppLog.i("Downloading app update $name")
        try {
            val part = File(dir, "download.part")
            api.http.newCall(Request.Builder().url(url).build()).execute().use { res ->
                if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
                part.outputStream().use { out -> res.body!!.byteStream().use { it.copyTo(out) } }
            }
            if (sha256(part) != sha) { part.delete(); throw IllegalStateException("file check failed (SHA-256 mismatch)") }
            cleanup(null)
            if (!part.renameTo(target)) throw IllegalStateException("could not save update")
            readyFile = target
            readyVersion = name
            state = "update $name ready to install"
            AppLog.i("App update $name downloaded and verified")
        } catch (t: Throwable) {
            state = "update download failed: ${t.message}".take(150)
            AppLog.w("App update download failed", t)
        }
    }

    private fun prompt(file: File, manual: Boolean) {
        if (!installAllowed()) {
            state = "update $readyVersion ready: allow 'Install unknown apps' for SpaceQ Player"
            AppLog.w("Can't prompt for the update: 'Install unknown apps' is not allowed")
            return
        }
        try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(context.packageName)
            // Android 12+: update silently when the system allows it (app updating itself).
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("spaceq-player.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pi = PendingIntent.getBroadcast(context, if (manual) 78 else 77,
                    Intent(context, InstallResultReceiver::class.java).putExtra(InstallResultReceiver.EXTRA_MANUAL, manual), flags)
                session.commit(pi.intentSender)
            }
            state = if (manual) "update $readyVersion: waiting for Install on the TV" else "update $readyVersion: installing quietly"
            AppLog.i(if (manual) "Showing the install prompt for $readyVersion" else "Trying a quiet install of $readyVersion")
        } catch (t: Throwable) {
            state = "update prompt failed: ${t.message}".take(150)
            AppLog.w("Could not start the update install", t)
        }
    }

    fun openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT < 26) return
        PlayerHub.watchdogSuspendedUntil = SystemClock.elapsedRealtime() + 5 * 60_000
        try {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {
            try { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) {}
        }
    }

    private fun cleanup(keep: File?) {
        dir.listFiles()?.forEach { if (it != keep && it.name.endsWith(".apk")) it.delete() }
        if (keep == null) { readyFile = null }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun statusJson(o: JSONObject): JSONObject = o
        .put("versionCode", currentVersionCode)
        .put("updateState", state)
        .put("installAllowed", installAllowed())

    companion object {
        private const val CHECK_EVERY_MS = 6 * 60 * 60_000L
        private const val PROMPT_EVERY_MS = 6 * 60 * 60_000L
    }
}

/** Receives the installer's answer; shows Android's confirm screen when it needs the user. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if (!intent.getBooleanExtra(EXTRA_MANUAL, false)) {
                    // Automatic update needs a button press on this TV: don't cover the ads with it.
                    AppLog.i("Update ready but this TV needs a confirm: use More… → 'Install app update now' or 'Install update' in the CMS")
                    return
                }
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                // Give whoever is at the TV 3 minutes to press Install before the ads come back.
                PlayerHub.watchdogSuspendedUntil = SystemClock.elapsedRealtime() + 3 * 60_000
                try {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (t: Throwable) {
                    AppLog.w("Could not show the install prompt", t)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> AppLog.i("App update installed")
            else -> AppLog.w("App update not installed (status $status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }

    companion object { const val EXTRA_MANUAL = "manual" }
}
