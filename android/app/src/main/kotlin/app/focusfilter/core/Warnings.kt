package app.focusfilter.core

import java.time.Instant
import java.time.ZoneId

/**
 * Warnings before things start or end (SUITE-SPEC §10), the same timing and words on every device: at 10 m and at 1 m
 * before a lock, limit, downtime or session starts or ends. "Locks in 10 m", "Unlocks in 1 m", "Downtime in 10 m",
 * "Downtime ends in 1 m", "Session deep in 10 m", "Session deep ends in 1 m", "Limit for Instagram reached in 1 m".
 * Pure: the Android layer asks [due] every few seconds and posts what it returns.
 */
object Warnings {
    /** How far ahead each warning comes, largest first. */
    val AHEAD_MS = listOf(10 * 60_000L, 60_000L)

    enum class Kind(val starts: String, val ends: String) {
        LOCK("Locks in", "Unlocks in"), DOWNTIME("Downtime in", "Downtime ends in"),
        SESSION("Session %s in", "Session %s ends in"), LIMIT("Limit for %s reached in", "")
    }

    /** Something that starts ([start] true) or ends at [at]. [name] is the session or the limited app. */
    data class Event(val kind: Kind, val start: Boolean, val at: Long, val name: String = "")

    data class Warn(val key: String, val text: String)

    fun text(e: Event, aheadMs: Long): String =
        (if (e.start) e.kind.starts else e.kind.ends).replace("%s", e.name) + " " + Durations.format(aheadMs)

    /** Clock-time events in the next 10 minutes or so: downtime, lock windows, a strict lock ending, sessions. */
    fun events(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Event> {
        val out = ArrayList<Event>()
        val horizon = now + AHEAD_MS.first() + 60_000L
        try {
            val st = SleepSchedule.status(s.schedules, now, zone)
            if (st.active && !st.indefinite && st.until != null) out.add(Event(Kind.DOWNTIME, false, st.until))
            if (!st.active && st.nextStart != null) out.add(Event(Kind.DOWNTIME, true, st.nextStart))
        } catch (e: Throwable) { }
        // `lock 22:00-07:00` windows: the next start and end of each, today or tomorrow.
        val rules = if (s.rules.isEmpty()) emptyList() else try { RuleEffects.rulesOf(s.rules) } catch (e: Throwable) { emptyList() }
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        fun at(d: java.time.LocalDate, min: Int) = d.atStartOfDay(zone).plusMinutes(min.toLong()).toInstant().toEpochMilli()
        for (r in rules.filter { it.action == "lock" && it.lockStart >= 0 }) for (d in listOf(day.minusDays(1), day, day.plusDays(1))) {
            out.add(Event(Kind.LOCK, true, at(d, r.lockStart)))
            out.add(Event(Kind.LOCK, false, at(if (r.lockEnd <= r.lockStart) d.plusDays(1) else d, r.lockEnd)))
        }
        // Lock everywhere (a strict lock until a time).
        s.sessions[Change.LOCK_SESSION]?.let { if (it.endAt > now) out.add(Event(Kind.LOCK, false, it.endAt)) }
        // Running sessions end; recurring ones start.
        for ((name, run) in s.sessions) if (name != Change.LOCK_SESSION && run.endAt > now) out.add(Event(Kind.SESSION, false, run.endAt, name))
        for (r in rules.filter { it.action == "session" && it.startMin >= 0 && !it.name.isNullOrEmpty() }) {
            if (s.sessions[r.name]?.let { it.endAt > now } == true) continue
            for (d in listOf(day, day.plusDays(1))) {
                if ((r.startDays shr (d.dayOfWeek.value - 1)) and 1 == 0) continue
                out.add(Event(Kind.SESSION, true, at(d, r.startMin), r.name!!))
            }
        }
        return out.filter { it.at in (now + 1)..horizon }
    }

    /**
     * Limits reached soon: [usage] is today's use per limit key, [limits] the minutes allowed (both as the engine keeps them),
     * [label] names a key. A limit is "reached at" now plus what is left, as long as the app stays in use.
     */
    fun limitEvents(limits: Map<String, Int>, usage: Map<String, Long>, now: Long, label: (String) -> String): List<Event> =
        limits.filter { it.value in 1 until 100_000 }.mapNotNull { (k, m) ->
            val left = m * 60_000L - (usage[k] ?: 0L)
            if (left <= 0L || left > AHEAD_MS.first()) null else Event(Kind.LIMIT, true, now + left, label(k))
        }

    /**
     * The warnings to post now, and the keys to remember so each is posted once. For each event, the nearest step it is
     * inside (10 m, then 1 m); a step that was missed (the phone was asleep) is skipped, not posted late. A limit's time
     * moves while the app is used, so its key is the day and the step, not the time.
     */
    fun due(events: List<Event>, now: Long, fired: Set<String>, today: String = ""): List<Warn> {
        val out = ArrayList<Warn>()
        for (e in events) {
            val left = e.at - now
            if (left <= 0L) continue
            val step = AHEAD_MS.lastOrNull { left <= it } ?: continue
            val key = if (e.kind == Kind.LIMIT) "limit|${e.name}|$today|$step" else "${e.kind}|${e.start}|${e.name}|${e.at}|$step"
            if (key in fired) continue
            out.add(Warn(key, text(e, step)))
        }
        return out.distinctBy { it.key }
    }
}
