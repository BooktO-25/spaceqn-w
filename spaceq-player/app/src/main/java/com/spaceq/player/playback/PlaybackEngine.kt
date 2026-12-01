package com.spaceq.player.playback

import com.spaceq.player.model.Content
import com.spaceq.player.model.ContentType
import com.spaceq.player.model.Manifest
import com.spaceq.player.model.Playlist
import com.spaceq.player.model.PlaylistItem
import com.spaceq.player.schedule.ScheduleResolver

/** One thing to put on screen. [durationMs] null = play the video to its end. */
data class Slot(
    val playlistId: String,
    val item: PlaylistItem,
    val content: Content,
    val durationMs: Long?,
)

sealed class Next {
    data class Play(val slot: Slot) : Next()
    /** Non-looping playlist finished its pass: keep the current item on screen. */
    object Hold : Next()
    /** Nothing playable at all right now. */
    object Nothing : Next()
}

/**
 * Decides what plays next. Pure logic (no Android views), so it's unit-tested.
 * Rules: follow the scheduled playlist in order (or shuffled), skip anything not ready
 * or recently broken, and if the scheduled playlist has nothing playable fall back to
 * another assigned playlist rather than going dark.
 */
class PlaybackEngine(private val isPlayable: (Content) -> Boolean) {
    /** Position is kept per playlist, so falling back and returning doesn't restart a playlist. */
    private class Cursor(val key: String, var order: List<Int>, var pos: Int)
    private val cursors = HashMap<String, Cursor>()
    private val badUntil = HashMap<String, Long>()

    /** [nowMs] = trusted wall clock (schedules), [elapsedMs] = monotonic clock (bad-item timers). */
    fun next(m: Manifest, nowMs: Long, elapsedMs: Long, random: java.util.Random = java.util.Random()): Next {
        val scheduled = m.playlist(ScheduleResolver.resolve(m, nowMs))
        val candidates = listOfNotNull(scheduled) +
            (m.assignedPlaylistIds.mapNotNull { m.playlist(it) } + m.playlists).filter { it.id != scheduled?.id }.distinctBy { it.id }

        for ((index, pl) in candidates.withIndex()) {
            if (pl.items.isEmpty()) continue
            val result = nextIn(m, pl, elapsedMs, random)
            if (result is Next.Play || (result is Next.Hold && index == 0)) return result
        }
        return Next.Nothing
    }

    private fun nextIn(m: Manifest, pl: Playlist, elapsedMs: Long, random: java.util.Random): Next {
        // Edits to the playlist (items added, removed, reordered) restart it from the top.
        val key = pl.items.joinToString(",") { it.id + ":" + it.contentId } + "|" + pl.shuffle
        var c = cursors[pl.id]
        if (c == null || c.key != key) {
            c = Cursor(key, buildOrder(pl, random), -1)
            cursors[pl.id] = c
        }
        val n = c.order.size
        for (step in 1..n) {
            var pos = c.pos + 1
            if (pos >= n) {
                if (!pl.loop && c.pos >= 0) return Next.Hold
                c.order = buildOrder(pl, random)
                pos = 0
            }
            c.pos = pos
            val item = pl.items[c.order[pos]]
            val content = m.contents[item.contentId] ?: continue
            if ((badUntil[content.id] ?: 0L) > elapsedMs) continue
            if (!isPlayable(content)) continue
            return Next.Play(Slot(pl.id, item, content, durationFor(item, content)))
        }
        return Next.Nothing
    }

    fun markBad(contentId: String, elapsedMs: Long, forMs: Long = 10 * 60_000L) {
        badUntil[contentId] = elapsedMs + forMs
    }

    private fun buildOrder(pl: Playlist, random: java.util.Random): List<Int> {
        val idx = pl.items.indices.toMutableList()
        if (pl.shuffle) idx.shuffle(random)
        return idx
    }

    companion object {
        fun durationFor(item: PlaylistItem, c: Content): Long? {
            item.durationSeconds?.let { return (it * 1000).toLong().coerceAtLeast(1000) }
            if (c.durationSeconds > 0) return (c.durationSeconds * 1000).toLong().coerceAtLeast(1000)
            return if (c.type == ContentType.VIDEO) null else 10_000L
        }
    }
}
