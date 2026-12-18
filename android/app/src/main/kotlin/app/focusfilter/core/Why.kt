package app.focusfilter.core

import java.time.ZoneId

/** Names the exact cause of a block, so "why was this blocked?" can say which command, schedule or switch did it. */
object Why {
    /** What made a section (Reels, Shorts, Spotlight …) blocked: a command line, a blocking schedule, or the switch itself. */
    fun section(s: Settings, pkg: String, feature: String, now: Long, zone: ZoneId = ZoneId.systemDefault(), usage: Map<String, Long> = emptyMap()): String {
        val label = Features.label(feature).removePrefix("Block ")
        if (s.rules.isNotEmpty()) {
            val r = RuleText.evaluate(RuleEffects.rulesOf(s.rules), RuleEffects.ctx(s, pkg, feature, now, zone, usage))
            r.decision?.takeIf { it.type == "block" }?.let { return "Blocked by your rule:\n${it.rule}" }
            if (feature in r.hides) return "Hidden by one of your rules (a hide line for $label)."
        }
        val sched = s.blockSchedules.mapNotNull { BlockSchedule.parse(it) }
            .filter { it.target == feature && SleepSchedule.status(listOf(it.rule), now, zone).active }
        if (sched.isNotEmpty()) return "A blocking schedule covers it:\n" + sched.joinToString("\n") { BlockSchedule.describe(it.raw) { f -> Features.label(f).removePrefix("Block ") } }
        if (s.isOn(feature)) return "You switched on \"$label\" in Focus Filter Suite."
        return "Blocked by Focus Filter Suite ($label)."
    }

    /** What started downtime: each active schedule and each `downtime` command that is true now. */
    fun downtime(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault(), usage: Map<String, Long> = emptyMap()): String {
        val parts = ArrayList<String>()
        for (raw in s.schedules) {
            if (!SleepSchedule.status(listOf(raw), now, zone).active) continue
            parts.add((if (SleepSchedule.isOneOff(raw)) "One-off downtime" else "Downtime schedule") + ": " + SleepSchedule.describe(raw, now, zone))
        }
        if (s.rules.isNotEmpty()) {
            val rules = RuleEffects.rulesOf(s.rules)
            val ctx = RuleEffects.ctx(s, null, null, now, zone, usage)
            for (r in rules) if (r.action == "downtime" && r.whenC != null && RuleText.downtimeActive(listOf(r), ctx)) parts.add("Rule: " + r.text)
            // A running focus session that blocks everything except a few apps works like downtime.
            for ((n, run) in s.sessions) if (run.endAt > now && rules.any { it.action == "session" && it.name == n && it.synth.any { x -> x.action == "allow" } }) parts.add("Focus session \"$n\" (only allowed apps open)")
        }
        return parts.joinToString("\n")
    }

    /** A blocking schedule that covers [pkg] now. */
    fun scheduled(s: Settings, pkg: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        s.blockSchedules.mapNotNull { BlockSchedule.parse(it) }
            .filter { it.target == pkg && SleepSchedule.status(listOf(it.rule), now, zone).active }
            .joinToString("\n") { "Blocking schedule: " + BlockSchedule.describe(it.raw) { p -> p } }
}
