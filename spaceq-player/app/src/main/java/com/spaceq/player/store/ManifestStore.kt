package com.spaceq.player.store

import android.content.Context
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.AtomicFiles
import com.spaceq.player.model.Manifest
import java.io.File

/**
 * Keeps the last manifest that was actually playing ("active") on disk, so a TV that
 * boots without internet resumes the same playlists immediately. A newer manifest
 * whose media is still downloading is kept separately as "pending".
 */
class ManifestStore(context: Context) {
    private val dir = File(context.filesDir, "manifest").apply { mkdirs() }
    private val activeFile = File(dir, "active.json")
    private val pendingFile = File(dir, "pending.json")
    private val etagFile = File(dir, "etag.txt")

    fun loadActive(): Manifest? = load(activeFile)
    fun loadPending(): Manifest? = load(pendingFile)

    fun saveActive(m: Manifest) = save(activeFile, m)
    fun savePending(m: Manifest) = save(pendingFile, m)
    fun clearPending() { pendingFile.delete() }

    var etag: String?
        get() = AtomicFiles.readText(etagFile)?.trim()?.ifBlank { null }
        set(v) {
            if (v.isNullOrBlank()) etagFile.delete() else try { AtomicFiles.writeText(etagFile, v) } catch (_: Throwable) {}
        }

    fun clearAll() {
        activeFile.delete(); pendingFile.delete(); etagFile.delete()
    }

    private fun load(f: File): Manifest? = try {
        AtomicFiles.readText(f)?.let(Manifest::parse)
    } catch (t: Throwable) {
        AppLog.w("Stored manifest ${f.name} unreadable, ignoring", t)
        null
    }

    private fun save(f: File, m: Manifest) {
        try { AtomicFiles.writeText(f, m.raw) } catch (t: Throwable) { AppLog.e("Saving manifest failed", t) }
    }
}
