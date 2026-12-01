package com.spaceq.player.report

import android.content.Context
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.AtomicFiles
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** One proof-of-play row: what played, from which playlist, when, and for how long. */
data class PlayEvent(
    val contentId: String,
    val playlistId: String,
    val title: String,
    val type: String,
    val startedAt: Long,
    val durationMs: Long,
    val day: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("c", contentId).put("p", playlistId).put("t", title.take(120)).put("ty", type)
        .put("s", startedAt).put("d", durationMs).put("day", day)
}

/** A batch waiting for upload. Its id never changes, so a retried upload is recognised as a duplicate. */
data class PlayBatch(val batchId: String, val plays: JSONArray)

/**
 * Durable play queue. Each play is appended and fsync'd as one JSON line the moment
 * it ends, so counts survive power cuts and days without internet. Uploading moves up
 * to [BATCH_SIZE] lines into a fixed batch file first, which is only deleted after the
 * CMS confirms it.
 */
class PlayLog(context: Context) {
    private val dir = File(context.filesDir, "plays").apply { mkdirs() }
    private val queue = File(dir, "queue.jsonl")
    private val pending = File(dir, "pending-batch.json")

    companion object {
        const val BATCH_SIZE = 500
        /** Hard cap (~30 days of a 10-second loop) so a TV offline for months can't fill its storage. */
        private const val MAX_QUEUED = 260_000
    }

    @Synchronized
    fun record(e: PlayEvent) {
        try {
            FileOutputStream(queue, true).use { out ->
                out.write((e.toJson().toString() + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
        } catch (t: Throwable) {
            AppLog.e("Recording play failed", t)
        }
    }

    /** The batch to send next (the same one again if the last upload wasn't confirmed). */
    @Synchronized
    fun nextBatch(): PlayBatch? {
        readPending()?.let { return it }
        val lines = readQueueLines()
        if (lines.isEmpty()) return null
        val take = lines.take(BATCH_SIZE)
        val plays = JSONArray()
        take.forEach { line -> try { plays.put(JSONObject(line)) } catch (_: Throwable) {} }
        val batch = PlayBatch(UUID.randomUUID().toString(), plays)
        try {
            AtomicFiles.writeText(pending, JSONObject().put("batchId", batch.batchId).put("plays", plays).toString())
            // Keep the most recent rows if the queue ever exceeds the cap.
            val rest = lines.drop(take.size).takeLast(MAX_QUEUED)
            AtomicFiles.writeText(queue, if (rest.isEmpty()) "" else rest.joinToString("\n", postfix = "\n"))
        } catch (t: Throwable) {
            AppLog.e("Preparing play batch failed", t)
            return null
        }
        return if (plays.length() == 0) { pending.delete(); null } else batch
    }

    @Synchronized
    fun confirm(batchId: String) {
        if (readPending()?.batchId == batchId) pending.delete()
    }

    @Synchronized
    fun queuedCount(): Int = readQueueLines().size + (readPending()?.plays?.length() ?: 0)

    @Synchronized
    fun clear() { queue.delete(); pending.delete() }

    private fun readPending(): PlayBatch? = try {
        AtomicFiles.readText(pending)?.let { JSONObject(it) }?.let {
            PlayBatch(it.getString("batchId"), it.optJSONArray("plays") ?: JSONArray())
        }
    } catch (_: Throwable) { pending.delete(); null }

    private fun readQueueLines(): List<String> = try {
        if (queue.exists()) queue.readLines(Charsets.UTF_8).filter { it.isNotBlank() } else emptyList()
    } catch (_: Throwable) { emptyList() }
}
