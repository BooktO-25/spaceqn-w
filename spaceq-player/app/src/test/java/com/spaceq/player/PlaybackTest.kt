package com.spaceq.player

import com.spaceq.player.model.Content
import com.spaceq.player.model.Manifest
import com.spaceq.player.playback.Next
import com.spaceq.player.playback.PlaybackEngine
import com.spaceq.player.schedule.ScheduleResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class PlaybackTest {

    private fun manifest(schedules: String = "[]", broadcast: String = "null", loop: Boolean = true) = Manifest.parse("""
    {
      "version": "v1", "pollSeconds": 60, "timezone": "Asia/Kolkata",
      "device": { "id": "123456", "name": "Lobby", "rotation": 90, "syncCommandId": "" },
      "defaultPlaylistId": "day",
      "assignedPlaylistIds": ["day", "night"],
      "broadcast": $broadcast,
      "playlists": [
        { "id": "day", "loop": $loop, "shuffle": false, "schedules": [], "items": [
          { "id": "i1", "contentId": "a", "durationSeconds": null },
          { "id": "i2", "contentId": "b", "durationSeconds": 5 },
          { "id": "i3", "contentId": "c", "durationSeconds": null }
        ]},
        { "id": "night", "loop": true, "shuffle": false, "schedules": $schedules, "items": [
          { "id": "n1", "contentId": "n", "durationSeconds": 8 }
        ]},
        { "id": "promo", "loop": true, "shuffle": false, "schedules": [], "items": [
          { "id": "p1", "contentId": "p", "durationSeconds": 4 }
        ]}
      ],
      "contents": [
        { "id": "a", "type": "IMAGE", "title": "A", "url": "https://x/a.jpg", "durationSeconds": 12, "revision": "1", "sizeBytes": 10 },
        { "id": "b", "type": "VIDEO", "title": "B", "url": "https://x/b.mp4", "durationSeconds": 0, "revision": "1", "sizeBytes": 10 },
        { "id": "c", "type": "VIDEO", "title": "C", "url": "https://x/c.mp4", "durationSeconds": 0, "revision": "1", "sizeBytes": 10 },
        { "id": "n", "type": "IMAGE", "title": "N", "url": "https://x/n.jpg", "durationSeconds": 10, "revision": "1", "sizeBytes": 10 },
        { "id": "p", "type": "IMAGE", "title": "P", "url": "https://x/p.jpg", "durationSeconds": 10, "revision": "1", "sizeBytes": 10 }
      ]
    }""".trimIndent())

    /** Epoch ms for a wall time in India. */
    private fun ist(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata")).apply { clear(); set(y, mo - 1, d, h, mi) }.timeInMillis

    private fun ids(e: PlaybackEngine, m: Manifest, n: Int, now: Long = ist(2026, 12, 1, 12, 0)) =
        (1..n).map { (e.next(m, now, 0) as Next.Play).slot.content.id }

    @Test fun parsesManifest() {
        val m = manifest()
        assertEquals(90, m.rotation)
        assertEquals(3, m.playlists.size)
        assertEquals(5, m.contents.size)
    }

    @Test fun playsInOrderAndLoops() {
        assertEquals(listOf("a", "b", "c", "a", "b"), ids(PlaybackEngine { true }, manifest(), 5))
    }

    @Test fun skipsItemsNotDownloaded() {
        assertEquals(listOf("a", "c", "a", "c"), ids(PlaybackEngine { it.id != "b" }, manifest(), 4))
    }

    @Test fun skipsBrokenItemsForTenMinutes() {
        val e = PlaybackEngine { true }
        e.markBad("a", elapsedMs = 0)
        val m = manifest()
        assertEquals("b", (e.next(m, ist(2026, 12, 1, 12, 0), 1_000) as Next.Play).slot.content.id)
        assertEquals("c", (e.next(m, ist(2026, 12, 1, 12, 0), 2_000) as Next.Play).slot.content.id)
        assertEquals("a", (e.next(m, ist(2026, 12, 1, 12, 0), 11 * 60_000) as Next.Play).slot.content.id)
    }

    @Test fun fallsBackInsteadOfGoingDark() {
        // Only the promo playlist's media is ready: play it rather than nothing.
        val e = PlaybackEngine { it.id == "p" }
        assertEquals(listOf("p", "p"), ids(e, manifest(), 2))
    }

    @Test fun nothingWhenNothingReady() {
        assertTrue(PlaybackEngine { false }.next(manifest(), ist(2026, 12, 1, 12, 0), 0) is Next.Nothing)
    }

    @Test fun nonLoopingPlaylistHoldsLastItem() {
        val e = PlaybackEngine { true }
        val m = manifest(loop = false)
        ids(e, m, 3)
        assertTrue(e.next(m, ist(2026, 12, 1, 12, 0), 0) is Next.Hold)
    }

    @Test fun durations() {
        val m = manifest()
        val a = m.playlists[0].items[0]; val b = m.playlists[0].items[1]; val c = m.playlists[0].items[2]
        assertEquals(12_000L, PlaybackEngine.durationFor(a, m.contents["a"]!!))       // content duration
        assertEquals(5_000L, PlaybackEngine.durationFor(b, m.contents["b"]!!))        // per-item override
        assertEquals(null, PlaybackEngine.durationFor(c, m.contents["c"]!!))          // video: play to end
    }

    @Test fun scheduleWinsInsideWindow() {
        val rule = """[{"startTime":"22:00","endTime":"02:00","daysOfWeek":[1],"priority":5}]""" // Monday night
        val m = manifest(schedules = rule)
        // 1 Dec 2026 is a Tuesday. Monday 30 Nov 23:00 and Tuesday 01:30 are inside; Tuesday 12:00 is not.
        assertEquals("night", ScheduleResolver.resolve(m, ist(2026, 11, 30, 23, 0)))
        assertEquals("night", ScheduleResolver.resolve(m, ist(2026, 12, 1, 1, 30)))
        assertEquals("day", ScheduleResolver.resolve(m, ist(2026, 12, 1, 12, 0)))
        assertEquals("day", ScheduleResolver.resolve(m, ist(2026, 12, 1, 2, 0)))
    }

    @Test fun broadcastOverridesUntilExpiry() {
        val m = manifest(broadcast = """{"playlistId":"promo","expiresAt":"2026-12-01T10:00:00.000Z"}""")
        assertEquals("promo", ScheduleResolver.resolve(m, ist(2026, 12, 1, 15, 0)))   // 09:30 UTC
        assertEquals("day", ScheduleResolver.resolve(m, ist(2026, 12, 1, 16, 0)))     // 10:30 UTC
        val forever = manifest(broadcast = """{"playlistId":"promo","expiresAt":null}""")
        assertEquals("promo", ScheduleResolver.resolve(forever, ist(2030, 1, 1, 0, 0)))
    }

    @Test fun localDayUsesBusinessTimezone() {
        // 20:00 UTC on 1 Dec is already 2 Dec in India.
        val ms = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(2026, 11, 1, 20, 0) }.timeInMillis
        assertEquals("2026-12-02", ScheduleResolver.localDay("Asia/Kolkata", ms))
    }

    @Test fun overlaysParsedFromManifest() {
        assertEquals(false, manifest().hasOverlays)
        val on = Manifest.parse("""{"device":{"id":"1"},"playlists":[],"contents":[],
          "overlays":{"scrolling":{"enabled":true,"message":"Hi"},"frame":null,"cube":null,"mascot":null,"qr":null,"qrUrl":""}}""")
        assertEquals(true, on.hasOverlays)
        assert(on.overlaysJson.contains("\"message\":\"Hi\""))
        val off = Manifest.parse("""{"device":{"id":"1"},"playlists":[],"contents":[],
          "overlays":{"scrolling":null,"frame":null,"cube":null,"mascot":null,"qr":null,"qrUrl":""}}""")
        assertEquals(false, off.hasOverlays)
        val footer = Manifest.parse("""{"device":{"id":"1"},"playlists":[],"contents":[],
          "overlays":{"scrolling":null,"footer":{"enabled":true},"qrUrl":""}}""")
        assertEquals(true, footer.hasOverlays)
    }

    @Test fun zonesKeepTheirOwnPlaylists() {
        val m = Manifest.parse("""{"device":{"id":"1"},"assignedPlaylistIds":["main"],"defaultPlaylistId":"main",
          "broadcast":{"playlistId":"main"},
          "playlists":[{"id":"main","items":[{"id":"a","contentId":"c1"}]},{"id":"strip","items":[{"id":"b","contentId":"c2"}]}],
          "contents":[{"id":"c1","type":"IMAGE","url":"u1"},{"id":"c2","type":"IMAGE","url":"u2"}],
          "zones":[{"index":0,"x":0,"y":0,"w":1,"h":0.8,"assignedPlaylistIds":["main"],"defaultPlaylistId":"main"},
                   {"index":1,"x":0,"y":0.8,"w":1,"h":0.2,"assignedPlaylistIds":["strip"],"defaultPlaylistId":"strip"}]}""")
        assertEquals(2, m.zones.size)
        val z0 = m.forZone(0); val z1 = m.forZone(1)
        assertEquals(listOf("main"), z0.playlists.map { it.id })
        assertEquals(listOf("strip"), z1.playlists.map { it.id })
        assertEquals(null, z1.broadcast)
        val e = com.spaceq.player.playback.PlaybackEngine { true }
        val next = e.next(z1, 0L, 0L)
        assert(next is com.spaceq.player.playback.Next.Play && next.slot.content.id == "c2")
        // No zones: unchanged.
        val single = Manifest.parse("""{"device":{"id":"1"},"playlists":[],"contents":[],"zones":[]}""")
        assertEquals(single, single.forZone(0))
    }
}
