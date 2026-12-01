package com.spaceq.kiosk

import android.content.Context
import android.os.Process
import android.os.StatFs
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebResourceResponse
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Offline media store for the signage player.
 *
 * - The web player calls SpaceQNative.cacheMedia(url) for every image/video it will play
 *   and SpaceQNative.setAssignedMedia(json) with the full list currently assigned to this screen.
 * - Files are downloaded once into app storage (capped by Prefs.cacheLimitMb, default 1 GB)
 *   and served to the WebView from disk, so playback works offline and Cloudinary is hit
 *   only when something is new or changed.
 * - Every 15 minutes a sync pass verifies files, re-downloads anything missing, and deletes
 *   files that are no longer assigned.
 */
object MediaCache {
    private const val TAG = "MediaCache"
    private const val SYNC_MS = 15 * 60_000L
    private const val ABSENT_MS = 10 * 60_000L          // must be unassigned this long
    private const val IDLE_MS = 60 * 60_000L            // and not played this long
    private const val UNANNOUNCED_MAX_AGE_MS = 3 * 24 * 3_600_000L
    private const val MIN_FREE_BYTES = 200L * 1024 * 1024
    private const val VERIFY_MS = 24 * 3_600_000L        // re-hash every file about once a day
    private const val PLAYING_MS = 10 * 60_000L          // a file shown within this window is "playing"
    private const val MAX_EVENTS = 100

    private class Entry(
        val key: String,
        var file: String,
        var size: Long,
        var rev: String?,
        var mime: String,
        var lastNeeded: Long,
        var absentSince: Long = 0L,
        var savedAt: Long = 0L,
        var sha: String = "",           // SHA-256 recorded at download, re-checked daily
        var verifiedAt: Long = 0L,
        var status: String = "ok",      // ok | corrupted
        var mediaId: String = "",
        var title: String = ""
    )

    private class Fail(var count: Int, var error: String, var at: Long, var next: Long)
    private class Meta(val id: String, val title: String, val rev: String?)
    private class Ev(val type: String, val id: String, val title: String, val msg: String, val at: Long)

    /** One row of the on-TV / CMS inventory. `key` is internal and is never reported to the CMS. */
    class Item(
        val key: String, val id: String, val name: String, val type: String,
        val size: Long, val savedAt: Long, val verifiedAt: Long, val status: String,
        val error: String, val assigned: Boolean, val lastPlayed: Long
    )
    class EventRow(val type: String, val id: String, val title: String, val msg: String, val at: Long)

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private var assigned: Set<String>? = null
    private val inflight = HashSet<String>()
    private val fails = HashMap<String, Fail>()
    private val meta = HashMap<String, Meta>()           // id/title/revision of what is assigned
    private val events = ArrayList<Ev>()
    private val playing = HashMap<String, Long>()
    @Volatile private var lastSyncAt = 0L
    @Volatile private var evSeq = 0L
    private val worker = Executors.newSingleThreadExecutor()
    private val verifier = Executors.newSingleThreadExecutor()   // checksums never block downloads
    private val main = Handler(Looper.getMainLooper())
    private val rev = Regex("([?&])spaceq_v=([^&#]*)")

    private lateinit var app: Context
    private lateinit var dir: File
    private lateinit var indexFile: File
    @Volatile private var started = false

    private val syncTick = object : Runnable {
        override fun run() {
            worker.execute { sweep() }
            main.postDelayed(this, SYNC_MS)
        }
    }

    fun init(context: Context) {
        synchronized(lock) {
            if (started) return
            app = context.applicationContext
            dir = File(app.filesDir, "media").apply { mkdirs() }
            indexFile = File(dir, "index.json")
            load()
            started = true
        }
        // First pass: housekeeping only (no checksums) so start-up and page load stay light.
        worker.execute { sweep(skipHash = true) }
        main.postDelayed({ worker.execute { sweep() } }, 120_000L)
        main.postDelayed(syncTick, SYNC_MS)
    }

    // ---- URL helpers -------------------------------------------------

    /** URL without the spaceq_v revision token: the identity of the file. */
    fun baseOf(url: String): String {
        val m = rev.find(url) ?: return url
        var s = url.substring(0, m.range.first) + url.substring(m.range.last + 1)
        val i = m.range.first
        if (m.groupValues[1] == "?" && s.length > i && s[i] == '&') {
            s = s.substring(0, i) + "?" + s.substring(i + 1)
        }
        return s
    }

    private fun revOf(url: String): String? =
        rev.find(url)?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }

    /** Compare revisions by their letters and digits only, so URL-encoding differences (%3A, +, space) never matter. */
    private fun norm(r: String?): String? = r?.let {
        val d = try { URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
        d.filter { c -> c.isLetterOrDigit() }
    }

    private fun sameRev(a: String?, b: String?): Boolean = a == null || b == null || norm(a) == norm(b)

    private fun nameOf(key: String): String = key.substringBefore('?').substringAfterLast('/')

    private fun extOf(key: String): String =
        nameOf(key).substringAfterLast('.', "").uppercase().take(6)

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun guessMime(url: String): String =
        when (url.substringBefore('?').substringAfterLast('.').lowercase()) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            else -> "application/octet-stream"
        }

    private fun limitBytes(): Long =
        Prefs.cacheLimitMb(app).coerceAtLeast(64).toLong() * 1024L * 1024L

    // ---- index persistence ------------------------------------------

    private fun load() {
        try {
            if (!indexFile.exists()) return
            val root = JSONObject(indexFile.readText())
            root.optJSONArray("assigned")?.let { a ->
                val s = HashSet<String>()
                for (i in 0 until a.length()) s.add(a.getString(i))
                assigned = s
            }
            val arr = root.optJSONArray("entries") ?: return
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val e = Entry(
                    o.getString("key"), o.getString("file"), o.getLong("size"),
                    if (o.isNull("rev")) null else o.optString("rev"),
                    o.optString("mime", "application/octet-stream"),
                    o.optLong("lastNeeded", System.currentTimeMillis()),
                    o.optLong("absentSince", 0L),
                    o.optLong("savedAt", o.optLong("lastNeeded", 0L)),
                    o.optString("sha", ""), o.optLong("verifiedAt", 0L),
                    o.optString("status", "ok"), o.optString("mediaId", ""), o.optString("title", "")
                )
                entries[e.key] = e
            }
            lastSyncAt = root.optLong("lastSyncAt", 0L)
            evSeq = root.optLong("evSeq", 0L)
            root.optJSONArray("meta")?.let { a ->
                for (i in 0 until a.length()) {
                    val m = a.getJSONObject(i)
                    meta[m.getString("k")] = Meta(m.optString("id"), m.optString("t"), m.optString("v").ifEmpty { null })
                }
            }
            root.optJSONArray("events")?.let { a ->
                for (i in 0 until a.length()) {
                    val v = a.getJSONObject(i)
                    events.add(Ev(v.optString("ty"), v.optString("id"), v.optString("t"), v.optString("m"), v.optLong("at")))
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "index load failed", t)
        }
    }

    private fun saveLocked() {
        try {
            val root = JSONObject()
            assigned?.let { root.put("assigned", JSONArray(it.toList())) }
            val arr = JSONArray()
            for (e in entries.values) {
                arr.put(
                    JSONObject()
                        .put("key", e.key).put("file", e.file).put("size", e.size)
                        .put("rev", e.rev ?: JSONObject.NULL).put("mime", e.mime)
                        .put("lastNeeded", e.lastNeeded).put("absentSince", e.absentSince)
                        .put("savedAt", e.savedAt).put("sha", e.sha).put("verifiedAt", e.verifiedAt)
                        .put("status", e.status).put("mediaId", e.mediaId).put("title", e.title)
                )
            }
            root.put("entries", arr)
            root.put("lastSyncAt", lastSyncAt).put("evSeq", evSeq)
            val ma = JSONArray()
            meta.forEach { (k, m) -> ma.put(JSONObject().put("k", k).put("id", m.id).put("t", m.title).put("v", m.rev ?: "")) }
            root.put("meta", ma)
            val ea = JSONArray()
            events.forEach { ea.put(JSONObject().put("ty", it.type).put("id", it.id).put("t", it.title).put("m", it.msg).put("at", it.at)) }
            root.put("events", ea)
            val tmp = File(dir, "index.json.tmp")
            tmp.writeText(root.toString())
            tmp.renameTo(indexFile)
        } catch (t: Throwable) {
            Log.w(TAG, "index save failed", t)
        }
    }

    private fun removeLocked(e: Entry, reason: String = "removed") {
        File(dir, e.file).delete()
        entries.remove(e.key)
        eventLocked("file_deleted", e.key, reason)
    }

    /** Append to the persistent event log (the queue that is reported to the CMS). Caller holds lock. */
    private fun eventLocked(type: String, key: String, msg: String = "") {
        val m = meta[key]
        val e = entries[key]
        val id = m?.id?.ifEmpty { null } ?: e?.mediaId?.ifEmpty { null } ?: nameOf(key)
        val title = m?.title?.ifEmpty { null } ?: e?.title?.ifEmpty { null } ?: ""
        events.add(Ev(type, id, title, msg.take(160), System.currentTimeMillis()))
        while (events.size > MAX_EVENTS) events.removeAt(0)
        evSeq++
    }

    private fun isPlayingLocked(key: String): Boolean =
        (playing[key] ?: 0L).let { it > 0 && System.currentTimeMillis() - it < PLAYING_MS }

    /** The web player tells us which file is on screen so it is never deleted underneath it. */
    fun markPlaying(url: String?) {
        if (!started || url.isNullOrBlank()) return
        synchronized(lock) { playing[baseOf(url)] = System.currentTimeMillis() }
    }

    private fun failLocked(key: String, error: String, network: Boolean) {
        val f = fails.getOrPut(key) { Fail(0, "", 0L, 0L) }
        val changed = f.error != error
        f.count++
        f.error = error.take(120)
        f.at = System.currentTimeMillis()
        f.next = f.at + if (network) 60_000L else minOf(30 * 60_000L, 60_000L shl minOf(f.count - 1, 5))
        if (f.count == 1 || changed || f.count % 5 == 0) eventLocked("download_failed", key, error)
    }

    // ---- bridge entry points ----------------------------------------

    /** Make sure this media file is stored locally (download if new or changed). */
    fun request(url: String) {
        if (!started) return
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return
        requestKey(baseOf(url), revOf(url), false)
    }

    private fun requestKey(key: String, r: String?, force: Boolean) {
        if (!started) return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val e = entries[key]
            if (e != null) {
                e.lastNeeded = now
                if (e.rev == null && r != null) e.rev = r
                val fine = sameRev(e.rev, r) && e.status == "ok" && File(dir, e.file).exists()
                if (fine) return
            }
            val f = fails[key]
            if (!force && f != null && now < f.next) return
            if (!inflight.add(key)) return
        }
        worker.execute {
            try {
                fetch(key, r)
            } finally {
                synchronized(lock) { inflight.remove(key) }
            }
        }
    }

    /**
     * Authoritative list currently assigned to this screen. Each element is either a URL string
     * or an object {u: url, id: mediaId, t: title, v: revision}.
     */
    fun setAssigned(json: String?) {
        if (!started || json.isNullOrBlank()) return
        try {
            val arr = JSONArray(json)
            val set = HashSet<String>()
            val newMeta = HashMap<String, Meta>()
            for (i in 0 until arr.length()) {
                val o = arr.opt(i)
                val u: String
                var m: Meta? = null
                if (o is JSONObject) {
                    u = o.optString("u")
                    if (u.startsWith("http")) {
                        m = Meta(o.optString("id"), o.optString("t"), o.optString("v").ifEmpty { null })
                    }
                } else {
                    u = arr.optString(i)
                }
                if (!u.startsWith("http")) continue
                val k = baseOf(u)
                set.add(k)
                if (m != null) newMeta[k] = m
            }
            if (set.isEmpty()) return
            synchronized(lock) {
                assigned = set
                meta.clear()
                meta.putAll(newMeta)
                for (e in entries.values) {
                    if (e.key in set) e.absentSince = 0L
                    newMeta[e.key]?.let { e.mediaId = it.id; e.title = it.title }
                }
                saveLocked()
            }
            set.forEach { requestKey(it, newMeta[it]?.rev, false) }
        } catch (t: Throwable) {
            Log.w(TAG, "bad assigned list", t)
        }
    }

    class StoredFile(
        val url: String, val size: Long, val savedAt: Long,
        val lastPlayed: Long, val assigned: Boolean, val mime: String
    )

    /** Everything currently stored on this TV, newest download first. */
    fun listStored(): List<StoredFile> = synchronized(lock) {
        val a = assigned
        entries.values
            .map { StoredFile(it.key, it.size, it.savedAt, it.lastNeeded, a?.contains(it.key) ?: true, it.mime) }
            .sortedByDescending { it.savedAt }
    }

    fun limitMb(): Int = if (started) Prefs.cacheLimitMb(app).coerceAtLeast(64) else 1024

    /** Run a sync pass now (called when internet comes back). Clears retry back-off. */
    fun syncNow() {
        if (!started) return
        synchronized(lock) { fails.values.forEach { it.next = 0L } }
        worker.execute { sweep() }
    }

    /** Re-check every file on disk right now (existence, size, checksum). */
    fun refreshInventory() {
        if (started) worker.execute { sweep(full = true) }
    }

    /** Retry every failed or corrupted download immediately. */
    fun retryFailed() {
        if (!started) return
        val retry = ArrayList<String>()
        synchronized(lock) {
            fails.forEach { (k, f) -> f.next = 0L; retry.add(k) }
            entries.values.filter { it.status == "corrupted" }.forEach { retry.add(it.key) }
        }
        retry.distinct().forEach { k -> requestKey(k, meta[k]?.rev, true) }
    }

    /** Delete one stored file. Refused for a file that is on screen. Returns false if refused. */
    fun deleteStored(key: String): Boolean {
        if (!started) return false
        synchronized(lock) {
            if (isPlayingLocked(key)) return false
            val e = entries[key] ?: return true
            removeLocked(e, "deleted from TV")
            saveLocked()
        }
        return true
    }

    private fun summaryOf(items: List<Item>): JSONObject {
        fun n(vararg st: String) = items.count { it.assigned && it.status in st }
        return JSONObject()
            .put("assigned", items.count { it.assigned })
            .put("available", n("AVAILABLE"))
            .put("outdated", n("OUTDATED"))
            .put("downloading", n("DOWNLOADING"))
            .put("pending", n("PENDING"))
            .put("missing", n("MISSING"))
            .put("failed", n("FAILED"))
            .put("corrupted", n("CORRUPTED"))
    }

    /** Full snapshot for the app screen and the CMS report. Never includes storage URLs. */
    fun snapshot(maxItems: Int, maxEvents: Int): JSONObject {
        val items = inventory()
        val arr = JSONArray()
        items.take(maxItems).forEach {
            arr.put(
                JSONObject().put("id", it.id).put("t", it.name).put("ty", it.type).put("s", it.size)
                    .put("at", it.savedAt).put("vt", it.verifiedAt).put("st", it.status)
                    .put("err", it.error).put("a", it.assigned)
            )
        }
        val evs = JSONArray()
        recentEvents(maxEvents).forEach {
            evs.put(JSONObject().put("ty", it.type).put("id", it.id).put("t", it.title).put("m", it.msg).put("at", it.at))
        }
        val st = deviceStorage()
        return JSONObject()
            .put("usedBytes", usedBytes())
            .put("limitBytes", limitMb().toLong() * 1024L * 1024L)
            .put("deviceTotal", st.first).put("deviceFree", st.second)
            .put("app", appVersion()).put("net", networkType())
            .put("lastSyncAt", lastSyncAt).put("evSeq", evSeq)
            .put("summary", summaryOf(items))
            .put("items", arr).put("events", evs)
    }

    fun lastSync(): Long = lastSyncAt

    /** The stored file for preview, only if it exists and passed validation. */
    fun previewFile(key: String): Pair<File, String>? = synchronized(lock) {
        val e = entries[key] ?: return null
        if (e.status != "ok" || e.verifiedAt == 0L) return null
        val f = File(dir, e.file)
        if (!f.exists() || f.length() != e.size) return null
        playing[key] = System.currentTimeMillis() // protect it while being previewed
        Pair(f, e.mime)
    }

    fun appVersion(): String = try {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: ""
    } catch (_: Throwable) { "" }

    /** wifi | ethernet | cellular | none (validated internet only; no network names are reported). */
    fun networkType(): String = try {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val n = cm.activeNetwork
        val c = if (n == null) null else cm.getNetworkCapabilities(n)
        when {
            c == null || !c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "none"
            c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            else -> "other"
        }
    } catch (_: Throwable) { "none" }

    fun recentEvents(max: Int): List<EventRow> = synchronized(lock) {
        events.takeLast(max).reversed().map { EventRow(it.type, it.id, it.title, it.msg, it.at) }
    }

    /** (total, free) bytes of the TV's storage volume that holds our files. */
    fun deviceStorage(): Pair<Long, Long> = try {
        val sf = StatFs(dir.path)
        Pair(sf.blockCountLong * sf.blockSizeLong, sf.availableBlocksLong * sf.blockSizeLong)
    } catch (_: Throwable) { Pair(0L, 0L) }

    /**
     * What is assigned and what is stored, with a validated status for each. A file is only
     * AVAILABLE if it physically exists, matches its recorded size and has passed a checksum.
     */
    fun inventory(): List<Item> = synchronized(lock) {
        val a = assigned
        val keys = LinkedHashSet<String>()
        a?.let { keys.addAll(it) }
        keys.addAll(entries.keys)
        val out = ArrayList<Item>()
        for (k in keys) {
            val e = entries[k]
            val m = meta[k]
            val asg = a?.contains(k) ?: true
            val f = fails[k]
            val onDisk = e != null && File(dir, e.file).let { it.exists() && it.length() == e.size }
            val status = when {
                k in inflight -> "DOWNLOADING"
                e != null && !onDisk -> "MISSING"
                e != null && e.status == "corrupted" -> "CORRUPTED"
                e != null && m?.rev != null && e.rev != null && !sameRev(e.rev, m.rev) -> "OUTDATED"
                e != null && e.verifiedAt == 0L -> "PENDING"
                e != null -> if (asg) "AVAILABLE" else "EXTRA"
                f != null -> "FAILED"
                else -> "PENDING"
            }
            out.add(
                Item(
                    k,
                    m?.id?.ifEmpty { null } ?: e?.mediaId?.ifEmpty { null } ?: nameOf(k),
                    m?.title?.ifEmpty { null } ?: e?.title?.ifEmpty { null } ?: nameOf(k),
                    extOf(k), e?.size ?: 0L, e?.savedAt ?: 0L, e?.verifiedAt ?: 0L,
                    status, f?.error ?: "", asg, e?.lastNeeded ?: 0L
                )
            )
        }
        out
    }

    fun usedBytes(): Long = synchronized(lock) { entries.values.sumOf { it.size } }

    fun fileCount(): Int = synchronized(lock) { entries.size }

    fun clearAll() {
        if (!started) return
        synchronized(lock) {
            entries.values.forEach { File(dir, it.file).delete() }
            entries.clear()
            saveLocked()
        }
        worker.execute { sweep() }  // re-downloads whatever is still assigned
    }

    // ---- download ----------------------------------------------------

    private fun isNetworkError(t: Throwable) =
        t is java.net.UnknownHostException || t is java.net.SocketTimeoutException ||
            t is java.net.ConnectException || t is java.net.SocketException ||
            t is javax.net.ssl.SSLException

    private fun fetch(key: String, r: String?) {
        val tmp = File(dir, sha1(key) + ".part")
        var conn: HttpURLConnection? = null
        synchronized(lock) { eventLocked("download_started", key) }
        try {
            conn = (URL(key).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("Accept-Encoding", "identity")
            }
            if (conn.responseCode != 200) {
                Log.w(TAG, "HTTP ${conn.responseCode} for $key")
                synchronized(lock) { failLocked(key, "HTTP ${conn.responseCode}", false) }
                return
            }
            val declared = conn.contentLengthLong
            val limit = limitBytes()
            if (declared > limit) {
                Log.w(TAG, "skip (bigger than cache limit): $key")
                synchronized(lock) { failLocked(key, "larger than storage limit", false) }
                return
            }
            if (declared > 0 && !makeRoom(declared, key)) {
                Log.w(TAG, "skip (no room): $key")
                synchronized(lock) { failLocked(key, "not enough space", false) }
                return
            }
            val mime = (conn.contentType ?: "").substringBefore(';').trim()
                .ifEmpty { guessMime(key) }
            var total = 0L
            val digest = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        total += n
                        if (total > limit) throw IOException("exceeds cache limit")
                    }
                }
            }
            if (declared > 0 && total != declared) throw IOException("incomplete download")
            if (total <= 0L) throw IOException("empty file")
            if (declared <= 0 && !makeRoom(total, key)) {
                synchronized(lock) { failLocked(key, "not enough space", false) }
                return
            }
            // Validate what is on disk before it can ever be called available.
            if (tmp.length() != total) throw IOException("size check failed")
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val name = sha1(key) + ".bin"
            val dest = File(dir, name)
            synchronized(lock) {
                if (!tmp.renameTo(dest)) throw IOException("rename failed")
                val e = entries[key]
                val now = System.currentTimeMillis()
                val m = meta[key]
                if (e == null) {
                    entries[key] = Entry(
                        key, name, total, r, mime, now, 0L, now, hash, now, "ok",
                        m?.id ?: "", m?.title ?: ""
                    )
                } else {
                    e.file = name; e.size = total; e.rev = r; e.mime = mime; e.lastNeeded = now
                    e.savedAt = now; e.sha = hash; e.verifiedAt = now; e.status = "ok"
                    if (m != null) { e.mediaId = m.id; e.title = m.title }
                }
                fails.remove(key)
                eventLocked("download_completed", key, "${total / 1024} KB")
                saveLocked()
            }
            Log.i(TAG, "cached ${total / 1024} KB: $key")
        } catch (t: Throwable) {
            Log.w(TAG, "download failed: $key", t)
            synchronized(lock) {
                failLocked(key, t.message ?: t.javaClass.simpleName, isNetworkError(t))
            }
        } finally {
            conn?.disconnect()
            if (tmp.exists()) tmp.delete()
        }
    }

    /** Free space by deleting unassigned files, least recently used first. */
    private fun makeRoom(need: Long, exceptKey: String): Boolean {
        val limit = limitBytes()
        synchronized(lock) {
            var used = entries.values.filter { it.key != exceptKey }.sumOf { it.size }
            fun fits() = used + need <= limit && dir.usableSpace > need + MIN_FREE_BYTES
            if (fits()) return true
            val a = assigned
            val victims = entries.values
                .filter { it.key != exceptKey && !isPlayingLocked(it.key) && (a == null || it.key !in a) }
                .sortedBy { it.lastNeeded }
            for (v in victims) {
                if (fits()) break
                removeLocked(v, "removed to free space")
                used -= v.size
            }
            saveLocked()
            return fits()
        }
    }

    // ---- 15-minute sync ---------------------------------------------

    private fun sha256Of(f: File): String? = try {
        val d = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
            }
        }
        d.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Throwable) { null }

    private class Check(val key: String, val file: String, val savedAt: Long)

    private fun sweep(full: Boolean = false, skipHash: Boolean = false) {
        if (!started) return
        val now = System.currentTimeMillis()
        val toFetch = ArrayList<String>()
        val checks = ArrayList<Check>()
        var changes = 0
        synchronized(lock) {
            val a = assigned
            val iter = entries.values.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                val f = File(dir, e.file)
                if (!f.exists()) {
                    iter.remove(); changes++
                    eventLocked("file_missing", e.key, "file not found on disk")
                    continue
                }
                if (f.length() != e.size) {
                    // Keep the bytes (it may be on screen) but never report them as available.
                    if (e.status != "corrupted") {
                        e.status = "corrupted"; changes++
                        eventLocked("file_corrupted", e.key, "size mismatch")
                    }
                } else if (!skipHash && e.status == "ok" &&
                    (full || e.sha.isEmpty() || now - e.verifiedAt > VERIFY_MS)
                ) {
                    checks.add(Check(e.key, e.file, e.savedAt))
                }
                if (a != null) {
                    if (e.key in a) {
                        e.absentSince = 0L
                    } else if (e.absentSince == 0L) {
                        e.absentSince = now
                    } else if (now - e.absentSince > ABSENT_MS && now - e.lastNeeded > IDLE_MS &&
                        !isPlayingLocked(e.key)
                    ) {
                        f.delete(); iter.remove(); changes++
                        eventLocked("file_deleted", e.key, "no longer assigned")
                        Log.i(TAG, "deleted unassigned: ${e.key}")
                    }
                } else if (now - e.lastNeeded > UNANNOUNCED_MAX_AGE_MS && !isPlayingLocked(e.key)) {
                    f.delete(); iter.remove(); changes++
                    eventLocked("file_deleted", e.key, "unused for 3 days")
                }
            }
            val known = entries.values.map { it.file }.toHashSet()
            dir.listFiles()?.forEach { f ->
                val stale = f.name.endsWith(".part") && now - f.lastModified() > 3_600_000L
                val orphan = f.name.endsWith(".bin") && f.name !in known
                if (stale || orphan) f.delete()
            }
            a?.forEach { k ->
                val e = entries[k]
                if ((e == null || e.status == "corrupted") && k !in inflight) toFetch.add(k)
            }
            lastSyncAt = System.currentTimeMillis()
            if (changes > 0) eventLocked("sync_completed", "", "$changes change(s)")
            saveLocked()
        }
        toFetch.distinct().forEach { k ->
            val corrupted = synchronized(lock) { entries[k]?.status == "corrupted" }
            requestKey(k, meta[k]?.rev, corrupted)
        }
        // Checksums run on their own low-priority thread, so downloads and playback are never held up.
        if (checks.isNotEmpty()) verifier.execute { verify(checks, now) }
    }

    private fun verify(checks: List<Check>, now: Long) {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}
        for (c in checks) {
            val h = sha256Of(File(dir, c.file)) ?: continue
            var refetch = false
            synchronized(lock) {
                val e = entries[c.key] ?: return@synchronized
                if (e.file != c.file || e.savedAt != c.savedAt) return@synchronized // replaced meanwhile
                if (e.sha.isEmpty()) {
                    e.sha = h; e.verifiedAt = now
                } else if (e.sha == h) {
                    e.verifiedAt = now
                } else {
                    e.status = "corrupted"
                    eventLocked("file_corrupted", e.key, "checksum mismatch")
                    refetch = true
                }
                saveLocked()
            }
            if (refetch) requestKey(c.key, meta[c.key]?.rev, true)
        }
    }

    // ---- serving to the WebView -------------------------------------

    fun serve(url: String, method: String?, headers: Map<String, String>?): WebResourceResponse? {
        if (!started || method != "GET" || !url.startsWith("http")) return null
        val key = baseOf(url)
        val r = revOf(url)
        var fileName: String? = null
        var mime = "application/octet-stream"
        synchronized(lock) {
            val x = entries[key] ?: return null
            if (x.status != "ok") return null  // never play a file that failed validation
            if (x.rev != null && r != null && !sameRev(x.rev, r)) {
                requestKey(key, r, false)        // changed on the CMS: fetch the new one
                return null                       // stale: use network meanwhile
            }
            if (x.rev == null && r != null) x.rev = r
            x.lastNeeded = System.currentTimeMillis()
            fileName = x.file
            mime = x.mime
        }
        val f = File(dir, fileName ?: return null)
        if (!f.exists()) return null
        val total = f.length()
        val h = HashMap<String, String>()
        h["Accept-Ranges"] = "bytes"
        h["Access-Control-Allow-Origin"] = "*"
        try {
            val range = headers?.entries?.firstOrNull { it.key.equals("Range", true) }?.value
            if (range != null && range.startsWith("bytes=")) {
                val spec = range.removePrefix("bytes=").substringBefore(',').trim()
                val dash = spec.indexOf('-')
                if (dash >= 0) {
                    val s = spec.substring(0, dash)
                    val en = spec.substring(dash + 1)
                    val start: Long
                    val end: Long
                    if (s.isEmpty()) {
                        val n = en.toLongOrNull() ?: return null
                        start = (total - n).coerceAtLeast(0)
                        end = total - 1
                    } else {
                        start = s.toLongOrNull() ?: return null
                        end = if (en.isEmpty()) total - 1
                        else (en.toLongOrNull() ?: return null).coerceAtMost(total - 1)
                    }
                    if (start > end || start >= total) {
                        h["Content-Range"] = "bytes */$total"
                        return WebResourceResponse(
                            mime, null, 416, "Range Not Satisfiable", h,
                            ByteArrayInputStream(ByteArray(0))
                        )
                    }
                    val len = end - start + 1
                    val fis = FileInputStream(f)
                    fis.channel.position(start)
                    h["Content-Range"] = "bytes $start-$end/$total"
                    h["Content-Length"] = len.toString()
                    return WebResourceResponse(mime, null, 206, "Partial Content", h, LimitedStream(fis, len))
                }
            }
            h["Content-Length"] = total.toString()
            return WebResourceResponse(mime, null, 200, "OK", h, FileInputStream(f))
        } catch (t: Throwable) {
            Log.w(TAG, "serve failed: $url", t)
            return null
        }
    }

    private class LimitedStream(input: InputStream, private var remaining: Long) :
        FilterInputStream(input) {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val r = super.read()
            if (r >= 0) remaining--
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val r = super.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (r > 0) remaining -= r
            return r
        }

        override fun skip(n: Long): Long {
            val r = super.skip(minOf(n, remaining))
            remaining -= r
            return r
        }

        override fun available(): Int = minOf(super.available().toLong(), remaining).toInt()
    }
}
