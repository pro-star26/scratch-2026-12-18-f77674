package app.focusfilter.core

import java.time.Instant
import java.time.ZoneId

/**
 * The loosening lock: between two times of day, nothing that would LOOSEN a setting can even be requested
 * (so the delay timer can't be started at night). Tightening still works, and so does changing the lock itself,
 * which has its own delay and is never blocked by the window.
 *
 * Stored as "HH:MM|HH:MM" (start|end, local time, daily). End earlier than start means it runs overnight.
 */
object Freeze {
    const val DEFAULT = "22:00|07:00"
    private const val DAY = 1440

    data class Window(val startMin: Int, val endMin: Int)

    fun parse(raw: String): Window? {
        val p = raw.split("|")
        if (p.size != 2) return null
        val s = SleepSchedule.parseHM(p[0]) ?: return null
        val e = SleepSchedule.parseHM(p[1]) ?: return null
        if (s == e) return null
        return Window(s, e)
    }

    fun make(start: String, end: String): String? {
        val s = SleepSchedule.parseHM(start) ?: return null
        val e = SleepSchedule.parseHM(end) ?: return null
        return if (s == e) null else SleepSchedule.fmtHM(s) + "|" + SleepSchedule.fmtHM(e)
    }

    fun contains(w: Window, minuteOfDay: Int): Boolean =
        if (w.startMin < w.endMin) minuteOfDay >= w.startMin && minuteOfDay < w.endMin
        else minuteOfDay >= w.startMin || minuteOfDay < w.endMin

    private fun minuteOfDay(now: Long, zone: ZoneId): Int {
        val t = Instant.ofEpochMilli(now).atZone(zone)
        return t.hour * 60 + t.minute
    }

    private data class Cfg(val w: Window, val lock: Boolean, val pause: Boolean)

    /** The lock as written: a `lock 22:00-07:00 [pause]` command. (Saves from before it was a command are turned into one when loaded.) */
    private fun cfg(s: Settings): Cfg? {
        val lines = if (s.rules.isEmpty()) emptyList() else RuleEffects.rulesOf(s.rules).filter { it.action == "lock" && it.lockStart >= 0 }
        // The line that pauses timers is the one whose window matters for waiting changes.
        val r = lines.firstOrNull { it.lockPause } ?: lines.firstOrNull()
        if (r != null) return Cfg(Window(r.lockStart, r.lockEnd), true, r.lockPause)
        val w = parse(s.freezeWindow) ?: return null
        val lock = s.isOn(Features.FREEZE); val pause = s.isOn(Features.FREEZE_PAUSE)
        return if (lock || pause) Cfg(w, lock, pause) else null
    }

    fun active(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (conditionLock(s, now, zone)) return true
        if (s.rules.isNotEmpty() && RuleEffects.rulesOf(s.rules).any { it.action == "lock" && it.lockStart >= 0 && contains(Window(it.lockStart, it.lockEnd), minuteOfDay(now, zone)) }) return true
        val c = cfg(s) ?: return false
        return c.lock && contains(c.w, minuteOfDay(now, zone))
    }

    /** True while a `lock when …` or `lock until …` line holds. */
    private fun conditionLock(s: Settings, now: Long, zone: ZoneId): Boolean {
        if (s.rules.isEmpty()) return false
        val rules = RuleEffects.rulesOf(s.rules)
        val conditions = rules.filter { it.action == "lock" && it.lockStart < 0 }.mapNotNull { it.whenC }
        if (conditions.isEmpty()) return false
        val c = RuleEffects.ctx(s, null, null, now, zone, emptyMap())
        return conditions.any { RuleText.holds(it, rules, c) }
    }

    /** True when timers stop counting inside the window. */
    fun pausing(s: Settings): Boolean = cfg(s)?.pause == true

    /** The window in which waiting changes are paused, or null if they never are. */
    fun pauseWindow(s: Settings): Window? = cfg(s)?.takeIf { it.pause }?.w

    /** True right now if waiting changes are paused (pause on, and inside the window). */
    fun pausedNow(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val c = cfg(s) ?: return false
        return c.pause && contains(c.w, minuteOfDay(now, zone))
    }

    /** Is a lock on at all (at any hour)? */
    fun configured(s: Settings): Boolean = cfg(s)?.lock == true || (s.rules.isNotEmpty() && RuleEffects.rulesOf(s.rules).any { it.action == "lock" })

    private fun atMinute(date: java.time.LocalDate, min: Int, zone: ZoneId): Long =
        date.atTime(min / 60, min % 60).atZone(zone).toInstant().toEpochMilli()

    /** Start of the next window strictly after [t]. */
    private fun nextStart(w: Window, t: Long, zone: ZoneId): Long {
        val d = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        val today = atMinute(d, w.startMin, zone)
        return if (today > t) today else atMinute(d.plusDays(1), w.startMin, zone)
    }

    /** End of the window that contains [t]. */
    private fun currentEnd(w: Window, t: Long, zone: ZoneId): Long {
        val d = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        val today = atMinute(d, w.endMin, zone)
        return if (today > t) today else atMinute(d.plusDays(1), w.endMin, zone)
    }

    /**
     * When [activeMs] of time outside the window has gone by, counting from [from]. Time inside the window
     * does not count, so a wait that spans a night is stretched by the length of that night.
     */
    fun advance(w: Window, from: Long, activeMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        var cursor = from
        var remaining = activeMs
        var guard = 0
        while (guard++ < 20_000) {
            if (contains(w, minuteOfDay(cursor, zone))) { cursor = currentEnd(w, cursor, zone); continue }
            val ns = nextStart(w, cursor, zone)
            val free = ns - cursor
            if (remaining <= free) return cursor + remaining
            remaining -= free
            cursor = ns
        }
        return cursor + remaining
    }

    /** Clock time (HH:MM) when the current window ends. */
    fun endLabel(s: Settings): String = cfg(s)?.let { SleepSchedule.fmtHM(it.w.endMin) } ?: "the lock line stops applying"

    /** True when every minute of [oldRaw] is also inside [newRaw], i.e. the change can only lengthen the lock. */
    fun covers(newRaw: String, oldRaw: String): Boolean {
        val n = parse(newRaw) ?: return false
        val o = parse(oldRaw) ?: return true
        for (m in 0 until DAY) if (contains(o, m) && !contains(n, m)) return false
        return true
    }

    fun describe(raw: String): String = parse(raw)?.let { SleepSchedule.fmtHM(it.startMin) + " → " + SleepSchedule.fmtHM(it.endMin) } ?: raw
}
