package com.spaceq.player.schedule

import com.spaceq.player.core.TrustedClock
import com.spaceq.player.model.Manifest
import com.spaceq.player.model.ScheduleRule
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Which playlist plays right now. Same rules as the CMS web player
 * (spaceq-display/src/lib/scheduling.ts), so a TV and the dashboard preview agree:
 *   1. a live broadcast override wins,
 *   2. else the highest-priority schedule rule active now (across assigned playlists),
 *   3. else the default playlist, else the first assigned one.
 * Time is the CMS server's clock in the business timezone, not the TV's own clock.
 */
object ScheduleResolver {

    fun resolve(m: Manifest, nowMs: Long = TrustedClock.now()): String? {
        val b = m.broadcast
        if (b != null && b.playlistId.isNotBlank()) {
            val exp = TrustedClock.parseIso(b.expiresAt)
            if (b.expiresAt == null || (exp != null && exp > nowMs)) return b.playlistId
        }
        val cal = Calendar.getInstance(TimeZone.getTimeZone(m.timezone), Locale.US).apply { timeInMillis = nowMs }
        var best: String? = null
        var bestPriority = Double.NEGATIVE_INFINITY
        for (p in m.playlists) {
            if (p.id !in m.assignedPlaylistIds) continue
            for (r in p.schedules) {
                if (isActive(r, cal) && r.priority > bestPriority) {
                    bestPriority = r.priority
                    best = p.id
                }
            }
        }
        return best ?: m.defaultPlaylistId ?: m.assignedPlaylistIds.firstOrNull()
    }

    fun isActive(rule: ScheduleRule, cal: Calendar): Boolean {
        val date = String.format(Locale.US, "%04d-%02d-%02d",
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
        if (rule.startDate != null && date < rule.startDate) return false
        if (rule.endDate != null && date > rule.endDate) return false

        val day = cal.get(Calendar.DAY_OF_WEEK) - 1 // 0 = Sunday, as in the CMS
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val start = minutes(rule.startTime)
        val end = minutes(rule.endTime)
        if (start <= end) {
            return day in rule.daysOfWeek && nowMin >= start && nowMin < end
        }
        // Overnight window, e.g. 22:00 -> 02:00.
        val prevDay = (day + 6) % 7
        return (day in rule.daysOfWeek && nowMin >= start) || (prevDay in rule.daysOfWeek && nowMin < end)
    }

    private fun minutes(t: String): Int {
        val parts = t.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return h * 60 + m
    }

    /** Local calendar day ("2026-12-01") in the business timezone, used to bucket play counts. */
    fun localDay(timezone: String, ms: Long): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone(timezone), Locale.US).apply { timeInMillis = ms }
        return String.format(Locale.US, "%04d-%02d-%02d",
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
    }
}
