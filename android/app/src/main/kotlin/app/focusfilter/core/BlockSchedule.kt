package app.focusfilter.core

import java.time.ZoneId

/**
 * Blocking schedules: a section of Instagram or Snapchat (or a whole app) that is blocked between certain times on
 * certain days. Stored as "B|<target>|<days>|<HH:MM start>|<HH:MM end>", where the target is a block switch key
 * (see [Features.blocks]) or an app's package name, and the rest is a repeating window as in [SleepSchedule].
 * While a window is open the section behaves exactly as if its switch were on; outside it, the switch decides.
 */
object BlockSchedule {
    const val MAX_ENTRIES = 20

    data class Entry(val raw: String, val target: String, val rule: String)

    fun isFeature(target: String) = target in Features.blocks

    fun parse(raw: String): Entry? {
        val p = raw.split("|")
        if (p.size != 5 || p[0] != "B") return null
        val target = p[1]
        if (!isFeature(target) && !SettingsCodec.validPackage(target)) return null
        val rule = "R|${p[2]}|${p[3]}|${p[4]}"
        if (SleepSchedule.parseEntry(rule) !is SleepEntry.Recurring) return null
        return Entry(raw, target, rule)
    }

    fun make(target: String, days: Collection<Int>, start: String, end: String): String? {
        val rule = SleepSchedule.makeRecurring(days, start, end) ?: return null
        val raw = "B|$target|" + rule.removePrefix("R|")
        return if (parse(raw) != null) raw else null
    }

    private fun entries(s: Settings) = s.blockSchedules.mapNotNull { parse(it) }

    /** Targets (switch keys and package names) whose window is open now. */
    fun activeTargets(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault()): Set<String> =
        entries(s).filter { SleepSchedule.status(listOf(it.rule), now, zone).active }.map { it.target }.toSet()

    /** [s] as it should be enforced right now: every section whose window is open has its switch on. */
    fun effective(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault()): Settings {
        if (s.blockSchedules.isEmpty()) return s
        val on = activeTargets(s, now, zone).filter { isFeature(it) && !s.isOn(it) }
        return if (on.isEmpty()) s else s.copy(toggles = s.toggles + on.associateWith { true })
    }

    /** When an app's window ends, if one is open now (the later end if several overlap). */
    fun activeUntil(s: Settings, target: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? =
        entries(s).filter { it.target == target }.mapNotNull { e ->
            val st = SleepSchedule.status(listOf(e.rule), now, zone)
            if (st.active) st.until else null
        }.maxOrNull()

    /** Milliseconds until any window opens or closes, or null if there are none. */
    fun msUntilNextChange(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? =
        entries(s).mapNotNull { SleepSchedule.msUntilNextChange(listOf(it.rule), now, zone) }.minOrNull()

    fun describe(raw: String, label: (String) -> String): String {
        val e = parse(raw) ?: return raw
        val r = SleepSchedule.parseEntry(e.rule) as SleepEntry.Recurring
        val overnight = r.endMin < r.startMin
        return label(e.target) + " · " + SleepSchedule.describeDays(r.days) + " · " + SleepSchedule.fmtHM(r.startMin) + " → " + SleepSchedule.fmtHM(r.endMin) + if (overnight) " (overnight)" else ""
    }
}
