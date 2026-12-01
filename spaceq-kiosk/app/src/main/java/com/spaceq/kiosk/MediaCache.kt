package com.spaceq.kiosk

import android.content.Context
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

    private class Entry(
        val key: String,
        var file: String,
        var size: Long,
        var rev: String?,
        var mime: String,
        var lastNeeded: Long,
        var absentSince: Long = 0L,
        var savedAt: Long = 0L
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private var assigned: Set<String>? = null
    private val inflight = HashSet<String>()
    private val worker = Executors.newSingleThreadExecutor()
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
        worker.execute { sweep() }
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
                    o.optLong("savedAt", o.optLong("lastNeeded", 0L))
                )
                entries[e.key] = e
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
                        .put("savedAt", e.savedAt)
                )
            }
            root.put("entries", arr)
            val tmp = File(dir, "index.json.tmp")
            tmp.writeText(root.toString())
            tmp.renameTo(indexFile)
        } catch (t: Throwable) {
            Log.w(TAG, "index save failed", t)
        }
    }

    private fun removeLocked(e: Entry) {
        File(dir, e.file).delete()
        entries.remove(e.key)
    }

    // ---- bridge entry points ----------------------------------------

    /** Make sure this media file is stored locally (download if new or changed). */
    fun request(url: String) {
        if (!started) return
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return
        val key = baseOf(url)
        val r = revOf(url)
        synchronized(lock) {
            val e = entries[key]
            if (e != null) {
                e.lastNeeded = System.currentTimeMillis()
                if (e.rev == null && r != null) e.rev = r
                if ((r == null || e.rev == r) && File(dir, e.file).exists()) return
            }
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

    /** Authoritative list of URLs currently assigned to this screen. */
    fun setAssigned(json: String?) {
        if (!started || json.isNullOrBlank()) return
        try {
            val arr = JSONArray(json)
            val set = HashSet<String>()
            for (i in 0 until arr.length()) {
                val u = arr.optString(i)
                if (u.startsWith("http")) set.add(baseOf(u))
            }
            if (set.isEmpty()) return
            synchronized(lock) {
                assigned = set
                for (e in entries.values) if (e.key in set) e.absentSince = 0L
                saveLocked()
            }
            set.forEach { request(it) }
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

    /** Run a sync pass now (called when internet comes back). */
    fun syncNow() {
        if (started) worker.execute { sweep() }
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

    private fun fetch(key: String, r: String?) {
        val tmp = File(dir, sha1(key) + ".part")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(key).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("Accept-Encoding", "identity")
            }
            if (conn.responseCode != 200) {
                Log.w(TAG, "HTTP ${conn.responseCode} for $key")
                return
            }
            val declared = conn.contentLengthLong
            val limit = limitBytes()
            if (declared > limit) {
                Log.w(TAG, "skip (bigger than cache limit): $key")
                return
            }
            if (declared > 0 && !makeRoom(declared, key)) {
                Log.w(TAG, "skip (no room): $key")
                return
            }
            val mime = (conn.contentType ?: "").substringBefore(';').trim()
                .ifEmpty { guessMime(key) }
            var total = 0L
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        if (total > limit) throw IOException("exceeds cache limit")
                    }
                }
            }
            if (declared > 0 && total != declared) throw IOException("incomplete download")
            if (declared <= 0 && !makeRoom(total, key)) return
            val name = sha1(key) + ".bin"
            val dest = File(dir, name)
            synchronized(lock) {
                if (!tmp.renameTo(dest)) throw IOException("rename failed")
                val e = entries[key]
                val now = System.currentTimeMillis()
                if (e == null) {
                    entries[key] = Entry(key, name, total, r, mime, now, 0L, now)
                } else {
                    e.file = name; e.size = total; e.rev = r; e.mime = mime; e.lastNeeded = now; e.savedAt = now
                }
                saveLocked()
            }
            Log.i(TAG, "cached ${total / 1024} KB: $key")
        } catch (t: Throwable) {
            Log.w(TAG, "download failed: $key", t)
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
                .filter { it.key != exceptKey && (a == null || it.key !in a) }
                .sortedBy { it.lastNeeded }
            for (v in victims) {
                if (fits()) break
                removeLocked(v)
                used -= v.size
            }
            saveLocked()
            return fits()
        }
    }

    // ---- 15-minute sync ---------------------------------------------

    private fun sweep() {
        if (!started) return
        val now = System.currentTimeMillis()
        val toFetch = ArrayList<String>()
        synchronized(lock) {
            val a = assigned
            val iter = entries.values.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                val f = File(dir, e.file)
                if (!f.exists() || f.length() != e.size) {
                    f.delete(); iter.remove(); continue
                }
                if (a != null) {
                    if (e.key in a) {
                        e.absentSince = 0L
                    } else if (e.absentSince == 0L) {
                        e.absentSince = now
                    } else if (now - e.absentSince > ABSENT_MS && now - e.lastNeeded > IDLE_MS) {
                        f.delete(); iter.remove()
                        Log.i(TAG, "deleted unassigned: ${e.key}")
                    }
                } else if (now - e.lastNeeded > UNANNOUNCED_MAX_AGE_MS) {
                    f.delete(); iter.remove()
                }
            }
            val known = entries.values.map { it.file }.toHashSet()
            dir.listFiles()?.forEach { f ->
                val stale = f.name.endsWith(".part") && now - f.lastModified() > 3_600_000L
                val orphan = f.name.endsWith(".bin") && f.name !in known
                if (stale || orphan) f.delete()
            }
            a?.forEach { k -> if (!entries.containsKey(k) && k !in inflight) toFetch.add(k) }
            saveLocked()
        }
        toFetch.forEach { request(it) }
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
            if (x.rev != null && r != null && x.rev != r) return null  // stale: use network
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
