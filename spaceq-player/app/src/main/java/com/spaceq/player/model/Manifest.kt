package com.spaceq.player.model

import org.json.JSONArray
import org.json.JSONObject

/** Mirror of the JSON returned by GET /api/player/manifest (see ARCHITECTURE.md). */
data class Manifest(
    val version: String,
    val pollSeconds: Int,
    val timezone: String,
    val deviceId: String,
    val deviceName: String,
    val rotation: Int,
    val syncCommandId: String,
    /** CMS overrides for the come-back watchdog; null = not set in the CMS. */
    val keepOnTop: Boolean?,
    val comeBackSeconds: Int?,
    val autoUpdate: Boolean,
    /** Remote menus allowed until this server time (ms); 0 = locked. */
    val remoteUnlockUntil: Long,
    /** Sound from the CMS: muted unless soundOn; volume 0–100 (default 30). */
    val soundOn: Boolean = false,
    val volume: Int = 30,
    val updateCommandId: String,
    /** "Turn screen on/off" from the CMS; each command has a new id. */
    val powerCommandId: String,
    val powerAction: String,
    val defaultPlaylistId: String?,
    val assignedPlaylistIds: List<String>,
    val broadcast: Broadcast?,
    val playlists: List<Playlist>,
    val contents: Map<String, Content>,
    /** Feature Editor overlays as JSON for /player-overlay; hasOverlays = at least one is on. */
    val overlaysJson: String,
    val hasOverlays: Boolean,
    /** Split layouts: every region of the screen (empty = one full-screen pane). */
    val zones: List<Zone> = emptyList(),
    val raw: String,
) {
    fun playlist(id: String?): Playlist? = playlists.firstOrNull { it.id == id }

    /**
     * Split layouts: videos play only in the largest zone. Most TVs have one video decoder;
     * two videos at once makes both stutter and freeze. Other zones show images and pages.
     */
    val videoZoneIndex: Int get() = zones.maxByOrNull { it.w * it.h }?.index ?: 0

    /**
     * The manifest as one zone sees it: that zone's playlists only (so a zone never falls back
     * to another zone's content). A live broadcast applies to zone 1, the main zone.
     * Without zones the manifest is returned unchanged.
     */
    fun forZone(index: Int): Manifest {
        val z = zones.firstOrNull { it.index == index } ?: return this
        val ids = z.assignedPlaylistIds.toSet() + setOfNotNull(z.defaultPlaylistId) +
            (if (index == 0 && broadcast != null) setOf(broadcast.playlistId) else emptySet())
        return copy(
            defaultPlaylistId = z.defaultPlaylistId,
            assignedPlaylistIds = z.assignedPlaylistIds,
            broadcast = if (index == 0) broadcast else null,
            playlists = playlists.filter { it.id in ids },
        )
    }

    companion object {
        fun parse(raw: String): Manifest {
            val o = JSONObject(raw)
            val dev = o.optJSONObject("device") ?: JSONObject()
            val contents = o.optJSONArray("contents").objects().map(Content::parse).associateBy { it.id }
            return Manifest(
                version = o.optString("version"),
                pollSeconds = o.optInt("pollSeconds", 60).coerceIn(15, 600),
                timezone = o.optString("timezone", "Asia/Kolkata").ifBlank { "Asia/Kolkata" },
                deviceId = dev.optString("id"),
                deviceName = dev.optString("name"),
                rotation = dev.optInt("rotation", 0).let { if (it in setOf(0, 90, 180, 270)) it else 0 },
                syncCommandId = dev.optString("syncCommandId"),
                keepOnTop = if (dev.has("keepOnTop") && !dev.isNull("keepOnTop")) dev.optBoolean("keepOnTop") else null,
                comeBackSeconds = if (dev.has("comeBackSeconds") && !dev.isNull("comeBackSeconds")) dev.optInt("comeBackSeconds").coerceIn(5, 3600) else null,
                autoUpdate = dev.optBoolean("autoUpdate", true),
                remoteUnlockUntil = dev.optLong("remoteUnlockUntil", 0L),
                soundOn = dev.optBoolean("soundOn", false),
                volume = dev.optInt("volume", 30).coerceIn(0, 100),
                updateCommandId = dev.optString("updateCommandId"),
                powerCommandId = dev.optString("powerCommandId"),
                powerAction = dev.optString("powerAction"),
                defaultPlaylistId = o.optStringOrNull("defaultPlaylistId"),
                assignedPlaylistIds = o.optJSONArray("assignedPlaylistIds").strings(),
                broadcast = o.optJSONObject("broadcast")?.let {
                    Broadcast(it.optString("playlistId"), it.optStringOrNull("expiresAt"))
                },
                playlists = o.optJSONArray("playlists").objects().map(Playlist::parse),
                contents = contents,
                overlaysJson = o.optJSONObject("overlays")?.toString() ?: "{}",
                hasOverlays = o.optJSONObject("overlays")?.let { ov ->
                    // Any overlay the CMS sends (ticker, frame, cube, mascot, QR, footer band, future ones).
                    ov.keys().asSequence().any { k -> ov.optJSONObject(k) != null }
                } ?: false,
                zones = o.optJSONArray("zones").objects().mapNotNull(Zone::parse).sortedBy { it.index }.takeIf { it.size > 1 } ?: emptyList(),
                raw = raw,
            )
        }
    }
}

/** A screen region in fractions of the (rotated) screen, with its own playlists. */
data class Zone(
    val index: Int,
    val x: Float, val y: Float, val w: Float, val h: Float,
    val assignedPlaylistIds: List<String>,
    val defaultPlaylistId: String?,
) {
    companion object {
        fun parse(o: JSONObject): Zone? {
            val w = o.optDouble("w", 0.0).toFloat(); val h = o.optDouble("h", 0.0).toFloat()
            if (!(w > 0.01f && h > 0.01f)) return null
            return Zone(
                index = o.optInt("index", 0).coerceAtLeast(0),
                x = o.optDouble("x", 0.0).toFloat().coerceIn(0f, 1f), y = o.optDouble("y", 0.0).toFloat().coerceIn(0f, 1f),
                w = w.coerceAtMost(1f), h = h.coerceAtMost(1f),
                assignedPlaylistIds = o.optJSONArray("assignedPlaylistIds").strings(),
                defaultPlaylistId = o.optStringOrNull("defaultPlaylistId"),
            )
        }
    }
}

data class Broadcast(val playlistId: String, val expiresAt: String?)

data class Playlist(
    val id: String,
    val name: String,
    val loop: Boolean,
    val shuffle: Boolean,
    val schedules: List<ScheduleRule>,
    val items: List<PlaylistItem>,
) {
    companion object {
        fun parse(o: JSONObject) = Playlist(
            id = o.optString("id"),
            name = o.optString("name"),
            loop = o.optBoolean("loop", true),
            shuffle = o.optBoolean("shuffle", false),
            schedules = o.optJSONArray("schedules").objects().map(ScheduleRule::parse),
            items = o.optJSONArray("items").objects().map(PlaylistItem::parse),
        )
    }
}

data class ScheduleRule(
    val startTime: String,
    val endTime: String,
    val daysOfWeek: List<Int>,
    val startDate: String?,
    val endDate: String?,
    val priority: Double,
) {
    companion object {
        fun parse(o: JSONObject) = ScheduleRule(
            startTime = o.optString("startTime", "00:00"),
            endTime = o.optString("endTime", "00:00"),
            daysOfWeek = o.optJSONArray("daysOfWeek").ints(),
            startDate = o.optStringOrNull("startDate"),
            endDate = o.optStringOrNull("endDate"),
            priority = o.optDouble("priority", 0.0),
        )
    }
}

data class PlaylistItem(
    val id: String,
    val contentId: String,
    /** Per-item override; null means use the content's own duration. */
    val durationSeconds: Double?,
    val fitContain: Boolean,
    val zoom: Float,
    val rotation: Int,
) {
    companion object {
        fun parse(o: JSONObject) = PlaylistItem(
            id = o.optString("id"),
            contentId = o.optString("contentId"),
            durationSeconds = if (o.isNull("durationSeconds")) null else o.optDouble("durationSeconds").takeIf { it > 0 },
            fitContain = o.optString("fit") == "CONTAIN",
            zoom = o.optDouble("zoom", 1.0).toFloat().coerceIn(1f, 3f),
            rotation = o.optInt("rotation", 0),
        )
    }
}

enum class ContentType { IMAGE, VIDEO, TEMPLATE, WEBSITE, YOUTUBE, UNKNOWN;
    /** Downloaded to disk and played from the file. */
    val isFile: Boolean get() = this == IMAGE || this == VIDEO
}

data class Content(
    val id: String,
    val type: ContentType,
    val title: String,
    val url: String,
    val durationSeconds: Double,
    val revision: String,
    val sizeBytes: Long,
    val pageContentJson: String?,
) {
    companion object {
        fun parse(o: JSONObject) = Content(
            id = o.optString("id"),
            type = try { ContentType.valueOf(o.optString("type")) } catch (_: Exception) { ContentType.UNKNOWN },
            title = o.optString("title"),
            url = o.optString("url"),
            durationSeconds = o.optDouble("durationSeconds", 0.0).let { if (it.isNaN()) 0.0 else it },
            revision = o.optString("revision"),
            sizeBytes = o.optLong("sizeBytes", 0L),
            pageContentJson = o.optJSONObject("pageContent")?.toString(),
        )
    }
}

// ---- small org.json helpers ----
internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it, "").ifBlank { null } }

internal fun JSONArray?.ints(): List<Int> =
    if (this == null) emptyList() else (0 until length()).map { optInt(it, -1) }.filter { it in 0..6 }

internal fun JSONObject.optStringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).ifBlank { null }
