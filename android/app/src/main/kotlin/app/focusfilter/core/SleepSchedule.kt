package app.focusfilter.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Downtime schedules. Same string format as the browser extension, so the
 * two stay conceptually identical:
 *
 *   Recurring:  "R|<days>|<HH:MM start>|<HH:MM end>"   days: 0=Sunday .. 6=Saturday
 *               If end is earlier than start the window runs overnight and the
 *               listed days are the days it STARTS on.
 *   One-off:    "O|<start epoch ms>|<end epoch ms>"
 *
 * Local device time zone. Start inclusive, end exclusive.
 */
sealed class SleepEntry {
    abstract val raw: String

    data class Recurring(override val raw: String, val days: List<Int>, val startMin: Int, val endMin: Int) : SleepEntry()
    data class OneOff(override val raw: String, val startMs: Long, val endMs: Long) : SleepEntry()
}

data class SleepStatus(val active: Boolean, val until: Long?, val indefinite: Boolean, val nextStart: Long?)

object SleepSchedule {
    const val MAX_ENTRIES = 12
    const val MAX_ONE_OFF_MS = 24L * 60 * 60 * 1000
    const val HORIZON_DAYS = 8

    val DAY_NAMES = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
    val DISPLAY_ORDER = listOf(1, 2, 3, 4, 5, 6, 0)

    private fun pad2(n: Int) = if (n < 10) "0$n" else n.toString()

    fun isOneOff(raw: String) = raw.startsWith("O|")

    fun parseHM(str: String): Int? {
        val m = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(str.trim()) ?: return null
        val h = m.groupValues[1].toInt()
        val mi = m.groupValues[2].toInt()
        if (h > 23 || mi > 59) return null
        return h * 60 + mi
    }

    fun fmtHM(mins: Int) = pad2(mins / 60) + ":" + pad2(mins % 60)

    /** Null for anything malformed, so a corrupt entry is ignored rather than throwing. */
    fun parseEntry(raw: String): SleepEntry? {
        val parts = raw.split("|")
        if (parts[0] == "R" && parts.size == 4) {
            val tokens = parts[1].split(",").filter { it.isNotEmpty() }
            if (tokens.isEmpty() || tokens.any { !Regex("^[0-6]$").matches(it) }) return null
            val days = tokens.map { it.toInt() }.distinct().sorted()
            val s = parseHM(parts[2]) ?: return null
            val e = parseHM(parts[3]) ?: return null
            if (s == e) return null
            return SleepEntry.Recurring(raw, days, s, e)
        }
        if (parts[0] == "O" && parts.size == 3) {
            val digits = Regex("^\\d{10,15}$")
            if (!digits.matches(parts[1]) || !digits.matches(parts[2])) return null
            val s = parts[1].toLong()
            val e = parts[2].toLong()
            if (e <= s) return null
            return SleepEntry.OneOff(raw, s, e)
        }
        return null
    }

    fun makeRecurring(days: Collection<Int>, start: String, end: String): String? {
        val s = parseHM(start) ?: return null
        val e = parseHM(end) ?: return null
        if (s == e) return null
        val uniq = days.filter { it in 0..6 }.distinct().sorted()
        if (uniq.isEmpty()) return null
        val raw = "R|" + uniq.joinToString(",") + "|" + fmtHM(s) + "|" + fmtHM(e)
        return if (parseEntry(raw) != null) raw else null
    }

    fun makeOneOff(startMs: Long, durationMs: Long): String? {
        if (durationMs < 60_000L || durationMs > MAX_ONE_OFF_MS) return null
        val raw = "O|$startMs|${startMs + durationMs}"
        return if (parseEntry(raw) != null) raw else null
    }

    fun describeDays(days: List<Int>): String {
        if (days.size == 7) return "Every day"
        if (days == listOf(1, 2, 3, 4, 5)) return "Weekdays"
        if (days == listOf(0, 6)) return "Weekends"
        return DISPLAY_ORDER.filter { it in days }.joinToString(", ") { DAY_NAMES[it] }
    }

    private fun dayIndex(d: DayOfWeek) = d.value % 7 // Sunday=0

    fun formatClock(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val d = Instant.ofEpochMilli(ms).atZone(zone)
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val time = pad2(d.hour) + ":" + pad2(d.minute)
        val diff = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), d.toLocalDate())
        return when (diff) {
            0L -> time
            1L -> "tomorrow $time"
            else -> DAY_NAMES[dayIndex(d.dayOfWeek)] + " " + time
        }
    }

    fun describe(raw: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        return when (val e = parseEntry(raw)) {
            null -> raw
            is SleepEntry.Recurring -> {
                val overnight = e.endMin < e.startMin
                describeDays(e.days) + " · " + fmtHM(e.startMin) + " → " + fmtHM(e.endMin) + if (overnight) " (overnight)" else ""
            }
            is SleepEntry.OneOff -> "One-off · until " + formatClock(e.endMs, nowMs, zone)
        }
    }

    private fun at(day: LocalDate, minutes: Int, zone: ZoneId): Long =
        ZonedDateTime.of(day, LocalTime.of(minutes / 60, minutes % 60), zone).toInstant().toEpochMilli()

    /** Merged absolute [start, end) windows around "now". Local-date arithmetic keeps them right across DST. */
    internal fun buildIntervals(entries: List<SleepEntry>, nowMs: Long, horizonDays: Int, zone: ZoneId): List<LongArray> {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val out = ArrayList<LongArray>()
        for (e in entries) {
            when (e) {
                is SleepEntry.OneOff -> out.add(longArrayOf(e.startMs, e.endMs))
                is SleepEntry.Recurring -> {
                    val overnight = e.endMin < e.startMin
                    for (off in -1..horizonDays) {
                        val day = today.plusDays(off.toLong())
                        if (dayIndex(day.dayOfWeek) !in e.days) continue
                        val start = at(day, e.startMin, zone)
                        val end = at(if (overnight) day.plusDays(1) else day, e.endMin, zone)
                        out.add(longArrayOf(start, end))
                    }
                }
            }
        }
        out.sortBy { it[0] }
        val merged = ArrayList<LongArray>()
        for (iv in out) {
            val last = merged.lastOrNull()
            if (last != null && iv[0] <= last[1]) {
                if (iv[1] > last[1]) last[1] = iv[1]
            } else {
                merged.add(longArrayOf(iv[0], iv[1]))
            }
        }
        return merged
    }

    fun status(rawEntries: List<String>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): SleepStatus {
        val parsed = rawEntries.mapNotNull { parseEntry(it) }
        val merged = buildIntervals(parsed, nowMs, HORIZON_DAYS, zone)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val horizonEnd = at(today.plusDays(HORIZON_DAYS + 1L), 0, zone)
        var active: LongArray? = null
        var nextStart: Long? = null
        for (iv in merged) {
            if (iv[0] <= nowMs && nowMs < iv[1]) active = iv
            else if (iv[0] > nowMs && nextStart == null) nextStart = iv[0]
        }
        val a = active
        return SleepStatus(a != null, a?.get(1), a != null && a[1] >= horizonEnd, nextStart)
    }

    /** Milliseconds until the state next flips, or null if it never will. */
    fun msUntilNextChange(rawEntries: List<String>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val st = status(rawEntries, nowMs, zone)
        return if (st.active) (if (st.indefinite) null else st.until!! - nowMs) else st.nextStart?.let { it - nowMs }
    }

    /** One-offs whose time has fully passed are inert, so dropping them can never loosen anything. */
    fun dropExpiredOneOffs(rawEntries: List<String>, nowMs: Long): List<String> =
        rawEntries.filter { raw ->
            val e = parseEntry(raw)
            !(e is SleepEntry.OneOff && e.endMs <= nowMs)
        }

    fun formatDuration(ms: Long): String {
        val totalMin = Math.max(0L, (ms + 59_999L) / 60_000L)
        val h = totalMin / 60
        val m = (totalMin % 60).toInt()
        if (h >= 24) return "${h / 24}d ${h % 24}h"
        if (h > 0) return "${h}h ${pad2(m)}m"
        return "${m}m"
    }
}
