package com.spaceq.player.media

import android.content.Context
import android.graphics.BitmapFactory
import android.os.StatFs
import android.os.SystemClock
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.AtomicFiles
import com.spaceq.player.core.Config
import com.spaceq.player.model.Content
import com.spaceq.player.model.ContentType
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

enum class AssetState { READY, DOWNLOADING, PENDING, FAILED, ONLINE_ONLY }

/**
 * Local copies of every image and video the TV needs.
 *  - A file is "ready" only once fully downloaded, size-checked and (for images) decodable.
 *    Partial downloads live in *.part and resume after a power cut or network drop.
 *  - The file name includes a hash of url + revision, so a replaced asset is downloaded
 *    as a new file while the old one keeps playing until the switch.
 *  - Files no longer referenced are removed only after the new manifest is active.
 */
class MediaRepository(context: Context, private val http: OkHttpClient) {
    /** Cloudinary requests made by this TV, kept until the next report confirms them. */
    private val cloudPrefs = context.getSharedPreferences("player_cloud_usage", Context.MODE_PRIVATE)

    @Synchronized
    private fun countCloud(files: Int, bytes: Long, url: String) {
        if (!url.contains("cloudinary.com")) return
        cloudPrefs.edit()
            .putInt("n", cloudPrefs.getInt("n", 0) + files)
            .putLong("b", cloudPrefs.getLong("b", 0L) + bytes)
            .apply()
    }

    /** Unreported totals: (files downloaded, bytes transferred). */
    @Synchronized
    fun cloudUsage(): Pair<Int, Long> = cloudPrefs.getInt("n", 0) to cloudPrefs.getLong("b", 0L)

    /** Subtracts what the CMS has stored. */
    @Synchronized
    fun cloudReported(files: Int, bytes: Long) {
        cloudPrefs.edit()
            .putInt("n", (cloudPrefs.getInt("n", 0) - files).coerceAtLeast(0))
            .putLong("b", (cloudPrefs.getLong("b", 0L) - bytes).coerceAtLeast(0L))
            .apply()
    }

    private val dir = File(context.filesDir, "media").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    /** key -> verified byte size */
    private val index = ConcurrentHashMap<String, Long>()
    private val states = ConcurrentHashMap<String, AssetState>()
    private val errors = ConcurrentHashMap<String, String>()
    private val nextAttemptAt = ConcurrentHashMap<String, Long>()
    private val failCount = ConcurrentHashMap<String, Int>()

    init {
        try {
            AtomicFiles.readText(indexFile)?.let { JSONObject(it) }?.let { o ->
                o.keys().forEach { k -> index[k] = o.optLong(k) }
            }
        } catch (t: Throwable) {
            AppLog.w("Media index unreadable, files will be re-verified", t)
        }
    }

    fun key(c: Content): String {
        val md = MessageDigest.getInstance("SHA-1").digest("${c.url}|${c.revision}".toByteArray())
        val hash = md.joinToString("") { "%02x".format(it) }.take(12)
        val safeId = c.id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
        return "${safeId}_$hash.${extension(c)}"
    }

    private fun extension(c: Content): String {
        val path = c.url.substringBefore('?').substringAfterLast('/', "")
        val ext = path.substringAfterLast('.', "").lowercase()
        val known = setOf("mp4", "m4v", "mov", "webm", "mkv", "3gp", "jpg", "jpeg", "png", "webp", "gif", "bmp")
        return if (ext in known) ext else if (c.type == ContentType.VIDEO) "mp4" else "jpg"
    }

    /** The playable local file, or null if this asset isn't fully downloaded. */
    fun fileFor(c: Content): File? {
        if (!c.type.isFile) return null
        val k = key(c)
        val f = File(dir, k)
        val size = index[k] ?: return null
        return if (size > 0 && f.length() == size) f else null
    }

    fun isReady(c: Content): Boolean = !c.type.isFile || fileFor(c) != null

    fun state(c: Content): AssetState = when {
        !c.type.isFile -> AssetState.ONLINE_ONLY
        fileFor(c) != null -> AssetState.READY
        else -> states[key(c)] ?: AssetState.PENDING
    }

    fun error(c: Content): String = errors[key(c)] ?: ""

    /** Whether a failed download is allowed to retry now (exponential backoff, max 10 min). */
    fun canAttempt(c: Content): Boolean = SystemClock.elapsedRealtime() >= (nextAttemptAt[key(c)] ?: 0L)

    /** Downloads one asset. Returns true when the file is ready. Safe to call repeatedly. */
    fun download(c: Content, keepKeys: Set<String>): Boolean {
        if (!c.type.isFile || c.url.isBlank()) return true
        if (fileFor(c) != null) return true
        val k = key(c)
        val target = File(dir, k)
        val part = File(dir, "$k.part")
        states[k] = AssetState.DOWNLOADING
        try {
            val existing = if (part.exists()) part.length() else 0L
            val req = Request.Builder().url(c.url)
                .apply { if (existing > 0) header("Range", "bytes=$existing-") }
                .build()
            http.newCall(req).execute().use { res ->
                if (res.code == 416) { part.delete(); throw DownloadError("range rejected, restarting") }
                if (!res.isSuccessful) throw DownloadError("HTTP ${res.code}")
                val body = res.body ?: throw DownloadError("empty body")
                val append = res.code == 206 && existing > 0
                val remaining = body.contentLength()
                val expectedTotal = if (remaining >= 0) (if (append) existing + remaining else remaining) else -1L
                ensureSpace(if (expectedTotal > 0) expectedTotal else c.sizeBytes, keepKeys)

                var transferred = 0L
                try {
                    FileOutputStream(part, append).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                transferred += n
                            }
                        }
                        out.flush()
                        out.fd.sync()
                    }
                } finally {
                    countCloud(0, transferred, c.url) // bytes count even if the download broke off
                }
                val got = part.length()
                if (expectedTotal >= 0 && got != expectedTotal) throw DownloadError("incomplete: $got of $expectedTotal bytes")
                if (got <= 0) throw DownloadError("empty file")
            }
            if (c.type == ContentType.IMAGE && !decodable(part)) {
                part.delete()
                throw DownloadError("image is not decodable")
            }
            target.delete()
            if (!part.renameTo(target)) throw DownloadError("could not finalise file")
            index[k] = target.length()
            saveIndex()
            countCloud(1, 0, c.url)
            states[k] = AssetState.READY
            errors.remove(k); failCount.remove(k); nextAttemptAt.remove(k)
            AppLog.i("Downloaded ${c.title.ifBlank { c.id }} (${target.length() / 1024} KB)")
            return true
        } catch (t: Throwable) {
            val n = (failCount[k] ?: 0) + 1
            failCount[k] = n
            val backoff = (15_000L shl (n - 1).coerceAtMost(6)).coerceAtMost(600_000L)
            nextAttemptAt[k] = SystemClock.elapsedRealtime() + backoff
            states[k] = AssetState.FAILED
            errors[k] = (t.message ?: t.javaClass.simpleName).take(120)
            AppLog.w("Download failed for ${c.title.ifBlank { c.id }} (attempt $n): ${t.message}")
            return false
        }
    }

    /** Called when a file fails to play: drop it so it's downloaded again. */
    fun invalidate(c: Content) {
        val k = key(c)
        index.remove(k)
        File(dir, k).delete()
        saveIndex()
        states[k] = AssetState.PENDING
    }

    /** Deletes every stored file not in [keepKeys]. Never touches [protectKey] (what's on screen). */
    fun cleanup(keepKeys: Set<String>, protectKey: String?) {
        var removed = 0
        dir.listFiles()?.forEach { f ->
            if (f.name == indexFile.name || f.name.endsWith(".tmp")) return@forEach
            val k = f.name.removeSuffix(".part")
            if (k in keepKeys || k == protectKey) return@forEach
            if (f.delete()) removed++
            index.remove(k)
        }
        if (removed > 0) {
            saveIndex()
            AppLog.i("Removed $removed unassigned media file(s)")
        }
    }

    fun usedBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    fun freeBytes(): Long = try { StatFs(dir.path).let { it.availableBlocksLong * it.blockSizeLong } } catch (_: Throwable) { 0L }

    fun totalBytes(): Long = try { StatFs(dir.path).let { it.blockCountLong * it.blockSizeLong } } catch (_: Throwable) { 0L }

    fun limitBytes(): Long = Config.DEFAULT_MEDIA_LIMIT_BYTES

    private fun ensureSpace(needed: Long, keepKeys: Set<String>) {
        if (needed <= 0) return
        if (usedBytes() + needed > limitBytes() || freeBytes() - needed < Config.SYSTEM_RESERVE_BYTES) {
            cleanup(keepKeys, null)
        }
        if (usedBytes() + needed > limitBytes()) throw DownloadError("media limit reached")
        if (freeBytes() - needed < Config.SYSTEM_RESERVE_BYTES) throw DownloadError("not enough storage on the TV")
    }

    private fun decodable(f: File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        return o.outWidth > 0 && o.outHeight > 0
    }

    @Synchronized
    private fun saveIndex() {
        try {
            val o = JSONObject()
            index.forEach { (k, v) -> o.put(k, v) }
            AtomicFiles.writeText(indexFile, o.toString())
        } catch (t: Throwable) {
            AppLog.w("Saving media index failed", t)
        }
    }

    private class DownloadError(msg: String) : Exception(msg)
}
