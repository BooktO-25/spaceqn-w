package com.spaceq.player.sync

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import com.spaceq.player.api.ApiResult
import com.spaceq.player.api.CmsApi
import com.spaceq.player.auth.Credential
import com.spaceq.player.auth.CredentialStore
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.Config
import com.spaceq.player.core.PlayerHub
import com.spaceq.player.core.ScreenMode
import com.spaceq.player.core.TrustedClock
import com.spaceq.player.core.Uptime
import com.spaceq.player.media.AssetState
import com.spaceq.player.media.MediaRepository
import com.spaceq.player.model.Content
import com.spaceq.player.model.ContentType
import com.spaceq.player.model.Manifest
import com.spaceq.player.report.PlayLog
import com.spaceq.player.schedule.ScheduleResolver
import com.spaceq.player.store.ManifestStore
import com.spaceq.player.update.Updater
import com.spaceq.player.service.PowerControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * The background brain of the player. Three independent loops:
 *  - manifest loop: identity, pairing, polling the CMS for changes (ETag, 60 s)
 *  - download loop: fetches media for the newest manifest, current playlist first
 *  - report loop:   heartbeat + play batches every 60 s
 * A new manifest goes live only when it can actually play (see [shouldActivate]).
 */
class SyncEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val screenW: Int,
    private val screenH: Int,
) {
    private val api = CmsApi(context)
    private val creds = CredentialStore(context)
    private val store = ManifestStore(context)
    val media = MediaRepository(context, api.http)
    val playLog = PlayLog(context)
    val updater = Updater(context, api)

    @Volatile private var active: Manifest? = store.loadActive()
    @Volatile private var pending: Manifest? = store.loadPending()
    @Volatile private var pendingSince: Long = SystemClock.elapsedRealtime()
    @Volatile private var lastManifestOkAt: Long = 0
    @Volatile private var lastReportOkAt: Long = 0

    private var revokeCount = 0
    private var revokeFirstAt = 0L

    private val ackPrefs = context.getSharedPreferences("player_sync", Context.MODE_PRIVATE)
    @Volatile private var pendingAck: String? = null

    private val wakeDownloads = Channel<Unit>(Channel.CONFLATED)
    private val wakeReport = Channel<Unit>(Channel.CONFLATED)
    private val wakeManifest = Channel<Unit>(Channel.CONFLATED)
    private val wakeUpdate = Channel<Unit>(Channel.CONFLATED)

    private fun applyRemoteSettings(m: Manifest?) {
        PlayerHub.remoteKeepOnTop = m?.keepOnTop
        PlayerHub.remoteComeBackSeconds = m?.comeBackSeconds
    }

    fun start() {
        applyRemoteSettings(pending ?: active)
        val cred = creds.load()
        val a = active
        when {
            a != null && cred != null -> PlayerHub.setMode(ScreenMode.Playing(a))
            cred != null -> PlayerHub.setMode(ScreenMode.Pairing(cred.pairingCode))
            else -> PlayerHub.setMode(ScreenMode.Starting)
        }
        publishStatus()
        scope.launch(Dispatchers.IO) { manifestLoop() }
        scope.launch(Dispatchers.IO) { downloadLoop() }
        scope.launch(Dispatchers.IO) { reportLoop() }
        scope.launch(Dispatchers.IO) { updateLoop() }
    }

    /** Status screen "Install app update". */
    fun installUpdateNow() {
        scope.launch(Dispatchers.IO) { creds.load()?.let { updater.installNow(it) } }
    }

    // ------------------------------------------------------------------ app updates

    private suspend fun updateLoop() {
        delay(60_000) // let the player settle after start / after an update
        while (scope.isActive) {
            try {
                val cred = creds.load()
                val m = pending ?: active
                if (cred != null && m != null) updater.tick(cred, m.autoUpdate, m.updateCommandId)
            } catch (t: Throwable) {
                AppLog.e("Update loop error", t)
            }
            withTimeoutOrNull(5 * 60_000L) { wakeUpdate.receive() }
        }
    }

    /** Status screen "Sync now". */
    fun syncNow() { wakeManifest.trySend(Unit); wakeReport.trySend(Unit); wakeDownloads.trySend(Unit) }

    /** Called by the screen when a stored file fails to play, so it is fetched again. */
    fun reportBrokenFile(c: Content) {
        media.invalidate(c)
        wakeDownloads.trySend(Unit)
    }

    /** Manual reset from the status screen: forget this TV's identity and show a new code. */
    fun resetIdentity() {
        scope.launch(Dispatchers.IO) { wipe("reset from the TV's status screen") }
    }

    // ------------------------------------------------------------------ manifest

    private suspend fun manifestLoop() {
        var failures = 0
        while (scope.isActive) {
            var waitSeconds: Int
            try {
                val cred = creds.load() ?: register()
                if (cred == null) {
                    failures++
                    waitSeconds = backoff(failures)
                } else {
                    val etag = if (active != null || pending != null) store.etag else null
                    when (val r = api.manifest(cred, etag)) {
                        is ApiResult.Ok -> { failures = 0; revokeCount = 0; waitSeconds = onManifest(cred, r) }
                        ApiResult.NotModified -> {
                            failures = 0; revokeCount = 0; lastManifestOkAt = System.currentTimeMillis()
                            waitSeconds = (pending ?: active)?.pollSeconds ?: 60
                        }
                        is ApiResult.Revoked -> { onRevoked(r.reason); waitSeconds = 30 }
                        is ApiResult.Failed -> {
                            failures++
                            if (failures == 1 || failures % 10 == 0) AppLog.w("Manifest poll failed: ${r.message}")
                            waitSeconds = backoff(failures)
                        }
                    }
                }
            } catch (t: Throwable) {
                AppLog.e("Manifest loop error", t)
                failures++
                waitSeconds = backoff(failures)
            }
            publishStatus()
            withTimeoutOrNull(waitSeconds * 1000L) { wakeManifest.receive() }
        }
    }

    private fun backoff(failures: Int) = (10 * failures).coerceIn(10, 60)

    private fun register(): Credential? {
        return when (val r = api.register(screenW, screenH)) {
            is ApiResult.Ok -> {
                val c = Credential(r.body.optString("deviceId"), r.body.optString("token"), r.body.optString("pairingCode"))
                if (!c.deviceId.matches(Regex("\\d{6}")) || !c.token.matches(Regex("[a-f0-9]{64}"))) {
                    AppLog.e("Register returned an invalid credential"); null
                } else {
                    creds.save(c) // written to disk before the code is ever shown
                    AppLog.i("Registered as display ${c.deviceId}")
                    if (active == null) PlayerHub.setMode(ScreenMode.Pairing(c.pairingCode))
                    c
                }
            }
            else -> { AppLog.w("Register failed: $r"); null }
        }
    }

    /** Returns seconds until the next poll. */
    private fun onManifest(cred: Credential, r: ApiResult.Ok): Int {
        lastManifestOkAt = System.currentTimeMillis()
        val body = r.body
        if (body.optString("state") == "PAIRING") {
            if (active == null) PlayerHub.setMode(ScreenMode.Pairing(body.optString("pairingCode", cred.pairingCode)))
            return body.optInt("pollSeconds", 5).coerceIn(3, 30)
        }
        val m = try { Manifest.parse(body.toString()) } catch (t: Throwable) {
            AppLog.e("Manifest could not be parsed", t); return 60
        }
        applyRemoteSettings(m) // behaviour settings apply immediately, content waits for downloads
        if (m.version.isNotBlank() && m.version == active?.version) {
            pending = null; store.clearPending()
        } else if (m.version != pending?.version) {
            pending = m
            pendingSince = SystemClock.elapsedRealtime()
            store.savePending(m)
            AppLog.i("New content from CMS (version ${m.version.take(8)}, ${m.contents.size} item(s))")
        }
        store.etag = r.etag
        handlePowerCommand(m)
        // "Install update now" from the CMS: the updater ignores ids it has already handled.
        if (m.updateCommandId.isNotBlank()) wakeUpdate.trySend(Unit)
        if (m.syncCommandId.isNotBlank() && m.syncCommandId != ackPrefs.getString("acked", "")) {
            pendingAck = m.syncCommandId
            wakeReport.trySend(Unit)
        }
        tryActivate()
        wakeDownloads.trySend(Unit)
        return m.pollSeconds
    }

    @Volatile private var pendingPowerAck: String? = null

    /** Runs a CMS "Turn screen on/off" exactly once (the id is remembered across restarts). */
    private fun handlePowerCommand(m: Manifest) = runPowerCommand(m.powerCommandId, m.powerAction)

    /** Same command can arrive twice (instant push + poll); the id makes it run once. */
    @Synchronized
    fun runPowerCommand(id: String, action: String) {
        val done = ackPrefs.getString("power_done", "") ?: ""
        if (id.isBlank() || action !in setOf("WAKE", "SLEEP") || id == done) return
        // Ids are send times: a late push of an older command must not undo a newer one.
        val idN = id.toLongOrNull(); val doneN = done.toLongOrNull()
        if (idN != null && doneN != null && idN < doneN) return
        ackPrefs.edit().putString("power_done", id).commit()
        val ok = android.os.Handler(android.os.Looper.getMainLooper()).post {
            when (action) {
                "WAKE" -> PowerControl.wake(context)
                "SLEEP" -> PowerControl.sleep(context)
            }
        }
        if (ok) { pendingPowerAck = id; wakeReport.trySend(Unit) }
    }

    private suspend fun onRevoked(reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (revokeCount == 0) revokeFirstAt = now
        revokeCount++
        AppLog.w("CMS rejected this display ($reason), strike $revokeCount")
        // Wipe only on a repeated, consistent answer: 3 strikes over at least 2 minutes.
        if (revokeCount >= 3 && now - revokeFirstAt >= 120_000) {
            wipe("display was removed in the CMS ($reason)")
        }
    }

    @Synchronized
    private fun wipeState() {
        creds.clear()
        store.clearAll()
        playLog.clear()
        active = null
        pending = null
        revokeCount = 0
        applyRemoteSettings(null)
        media.cleanup(emptySet(), null) // that business's media must not stay on the TV
    }

    private suspend fun wipe(why: String) {
        AppLog.w("Resetting identity: $why")
        wipeState()
        PlayerHub.setMode(ScreenMode.Starting)
        publishStatus()
        wakeManifest.trySend(Unit)
    }

    // ------------------------------------------------------------------ activation

    @Synchronized
    private fun tryActivate() {
        val p = pending ?: return
        if (!shouldActivate(p)) return
        active = p
        pending = null
        store.saveActive(p)
        store.clearPending()
        PlayerHub.setMode(ScreenMode.Playing(p))
        AppLog.i("Now playing manifest ${p.version.take(8)}")
        media.cleanup(keepKeys(), currentKey())
        publishStatus()
    }

    /**
     * Swap to the new manifest when it can play something, or when waiting no longer
     * helps: nothing is active, the active one can't play either, the new playlist is
     * empty on purpose, or downloads have been stuck for 30 minutes.
     */
    private fun shouldActivate(p: Manifest): Boolean {
        val a = active ?: return true
        if (playable(p)) return true
        if (!playable(a)) return true
        val items = p.playlist(ScheduleResolver.resolve(p))?.items.orEmpty()
        if (items.isEmpty()) return true
        return SystemClock.elapsedRealtime() - pendingSince > 30 * 60_000L
    }

    private fun playable(m: Manifest): Boolean {
        val online = isOnline()
        val ids = m.playlist(ScheduleResolver.resolve(m))?.items?.map { it.contentId }
            ?: m.playlists.flatMap { pl -> pl.items.map { it.contentId } }
        return ids.any { id ->
            val c = m.contents[id] ?: return@any false
            when {
                c.type.isFile -> media.isReady(c)
                c.type == ContentType.TEMPLATE -> c.pageContentJson != null
                else -> online
            }
        }
    }

    private fun keepKeys(): Set<String> =
        listOfNotNull(active, pending).flatMap { m -> m.contents.values.filter { it.type.isFile }.map(media::key) }.toSet()

    private fun currentKey(): String? = PlayerHub.nowPlayingFileKey.ifBlank { null }

    // ------------------------------------------------------------------ downloads

    private suspend fun downloadLoop() {
        while (scope.isActive) {
            val next = try { nextDownload() } catch (t: Throwable) { AppLog.e("Download planning failed", t); null }
            if (next == null) {
                withTimeoutOrNull(60_000) { wakeDownloads.receive() }
                continue
            }
            if (!isOnline()) {
                withTimeoutOrNull(20_000) { wakeDownloads.receive() }
                continue
            }
            val ok = media.download(next, keepKeys())
            if (ok) {
                PlayerHub.notifyMediaReady(next.id)
                tryActivate()
            }
            publishStatus()
        }
    }

    /** Current playlist of the newest manifest first, then everything else it references. */
    private fun nextDownload(): Content? {
        val target = pending ?: active ?: return null
        val first = target.playlist(ScheduleResolver.resolve(target))?.items?.mapNotNull { target.contents[it.contentId] }.orEmpty()
        val rest = target.playlists.flatMap { pl -> pl.items.mapNotNull { target.contents[it.contentId] } }
        val extra = if (pending != null) active?.playlists?.flatMap { pl -> pl.items.mapNotNull { active?.contents?.get(it.contentId) } }.orEmpty() else emptyList()
        return (first + rest + extra).distinctBy { it.id + it.revision }
            .firstOrNull { it.type.isFile && !media.isReady(it) && media.canAttempt(it) }
    }

    // ------------------------------------------------------------------ reports

    private suspend fun reportLoop() {
        delay(5_000)
        while (scope.isActive) {
            try { sendReports() } catch (t: Throwable) { AppLog.e("Report loop error", t) }
            publishStatus()
            withTimeoutOrNull(60_000) { wakeReport.receive() }
        }
    }

    private suspend fun sendReports() {
        val cred = creds.load() ?: return
        // Several batches per cycle so a TV that was offline for days catches up quickly.
        repeat(6) {
            val batch = if (active != null) playLog.nextBatch() else null
            val ack = pendingAck
            val (cloudFiles, cloudBytes) = media.cloudUsage()
            val body = JSONObject().put("status", statusJson())
            if (cloudFiles > 0 || cloudBytes > 0) {
                val tz = active?.timezone ?: "Asia/Kolkata"
                body.put("cloud", JSONObject().put("n", cloudFiles).put("b", cloudBytes)
                    .put("day", ScheduleResolver.localDay(tz, TrustedClock.now())))
            }
            if (batch != null) body.put("batchId", batch.batchId).put("plays", batch.plays)
            if (ack != null) body.put("syncAck", ack)
            val powerAck = pendingPowerAck
            if (powerAck != null) body.put("powerAck", powerAck)
            when (val r = api.report(cred, body)) {
                is ApiResult.Ok -> {
                    lastReportOkAt = System.currentTimeMillis()
                    revokeCount = 0
                    if (batch != null) playLog.confirm(batch.batchId)
                    if (cloudFiles > 0 || cloudBytes > 0) media.cloudReported(cloudFiles, cloudBytes)
                    if (ack != null) { ackPrefs.edit().putString("acked", ack).apply(); if (pendingAck == ack) pendingAck = null }
                    if (powerAck != null && pendingPowerAck == powerAck) pendingPowerAck = null
                    if (batch == null || batch.plays.length() < PlayLog.BATCH_SIZE) return
                }
                is ApiResult.Revoked -> { onRevoked(r.reason); return }
                else -> return
            }
        }
    }

    private fun statusJson(): JSONObject {
        val target = pending ?: active
        val items = JSONArray()
        var ready = 0; var downloading = 0; var failed = 0; var total = 0
        target?.contents?.values?.forEach { c ->
            val st = media.state(c)
            if (c.type.isFile) {
                total++
                when (st) {
                    AssetState.READY -> ready++
                    AssetState.DOWNLOADING -> downloading++
                    AssetState.FAILED -> failed++
                    else -> {}
                }
            }
            items.put(JSONObject().put("id", c.id).put("t", c.title.take(120)).put("ty", c.type.name.take(6))
                .put("s", c.sizeBytes).put("st", st.name).put("err", media.error(c)))
        }
        return updater.statusJson(JSONObject())
            .put("appVersion", Config.appVersion)
            .put("uptimeSec", Uptime.seconds())
            .put("manifestVersion", active?.version ?: "")
            .put("nowPlaying", PlayerHub.nowPlayingContentId)
            .put("playlistId", PlayerHub.nowPlayingPlaylistId)
            .put("offline", !isOnline())
            .put("lastError", AppLog.lastError)
            .put("clockSkewMs", TrustedClock.skewMs())
            .put("overlayAllowed", android.os.Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(context))
            .put("keepOnTop", Config.effectiveKeepOnTop(context))
            .put("screenOn", PowerControl.isScreenOn(context) && !PlayerHub.sleeping.value)
            .put("screenMode", PowerControl.screenMode(context))
            .put("adminAllowed", PowerControl.adminAllowed(context))
            .put("fcmToken", com.spaceq.player.push.Push.token)
            .put("comeBackSeconds", Config.effectiveComeBackSeconds(context))
            .put("cacheBytes", media.usedBytes())
            .put("limitBytes", media.limitBytes())
            .put("freeBytes", media.freeBytes())
            .put("totalBytes", media.totalBytes())
            .put("lastSyncAt", lastManifestOkAt)
            .put("net", networkType())
            .put("assetsTotal", total).put("assetsReady", ready)
            .put("assetsDownloading", downloading).put("assetsFailed", failed)
            .put("items", items)
    }

    // ------------------------------------------------------------------ helpers

    private fun publishStatus() {
        val target = pending ?: active
        val files = target?.contents?.values?.filter { it.type.isFile }.orEmpty()
        val cred = creds.load()
        PlayerHub.updateStatus {
            it.copy(
                online = isOnline() && System.currentTimeMillis() - lastManifestOkAt < 3 * 60_000,
                lastManifestAt = lastManifestOkAt,
                lastReportAt = lastReportOkAt,
                assetsTotal = files.size,
                assetsReady = files.count(media::isReady),
                assetsDownloading = files.count { media.state(it) == AssetState.DOWNLOADING },
                assetsFailed = files.count { media.state(it) == AssetState.FAILED },
                deviceId = cred?.deviceId ?: "",
                deviceName = active?.deviceName ?: "",
                manifestVersion = active?.version ?: "",
            )
        }
    }

    @Suppress("DEPRECATION")
    fun isOnline(): Boolean = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.activeNetworkInfo?.isConnected == true
    } catch (_: Throwable) { true }

    @Suppress("DEPRECATION")
    private fun networkType(): String = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val info = cm.activeNetworkInfo
        when {
            info == null || !info.isConnected -> "none"
            info.type == ConnectivityManager.TYPE_WIFI -> "wifi"
            info.type == ConnectivityManager.TYPE_ETHERNET -> "ethernet"
            info.type == ConnectivityManager.TYPE_MOBILE -> "cellular"
            else -> "other"
        }
    } catch (_: Throwable) { "other" }

    /** Re-evaluate activation periodically (schedules change the "current playlist" over the day). */
    fun tick() { tryActivate() }
}
