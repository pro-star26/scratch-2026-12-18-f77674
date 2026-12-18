package app.focusfilter.core

/**
 * What is already on its way that would let an app in: shown on the block screen, so "blocked" doesn't hide
 * "this will be allowed in 40 minutes". Only changes that wait out a delay are listed.
 */
object PendingNote {
    fun forPackage(s: Settings, pkg: String, now: Long, name: (String) -> String = { it }): List<String> {
        val out = ArrayList<String>()
        for (p in s.pending) {
            val c = p.change
            val due = Engine.dueAt(s, p)
            val left = ((due - now) / 1000).coerceAtLeast(0)
            val when_ = "in " + Engine.formatSeconds(left) + " (at " + SleepSchedule.formatClock(due, now) + ")"
            val what: String? = when (c.kind) {
                Change.ALLOW_ADD, Change.ALLOW_NOW_ADD -> if (c.value == pkg) name(pkg) + " will be allowed during downtime" else null
                Change.USER_UNBLOCK, Change.AI_ALLOW, Change.AI_CLEAR -> if (c.value == pkg || c.value.startsWith("$pkg|")) name(pkg) + " will be unblocked" else null
                Change.SCHED_REMOVE -> "A downtime schedule will be removed"
                Change.TOGGLE -> if (c.value == "false" && Features.label(c.key).contains("downtime", true)) "Downtime will be switched off" else null
                Change.RULE_REMOVE, Change.RULE_PAUSE -> ruleLine(c.value, pkg)?.let { (if (c.kind == Change.RULE_PAUSE) "A rule will be paused: " else "A rule will be removed: ") + it }
                Change.RULE_ADD -> ruleLine(c.value, pkg, loosening = true)?.let { "A new rule will let it in: $it" }
                else -> null
            }
            if (what != null) out.add("$what $when_.")
        }
        return out
    }

    /** The line, if it names [pkg] and is the kind that blocks (or, for [loosening], the kind that allows). */
    private fun ruleLine(line: String, pkg: String, loosening: Boolean = false): String? {
        val r = (RuleText.parseLine(line) as? RuleText.Parsed.RuleLine)?.rule ?: return null
        val names = r.targets?.any { it.pkg == pkg } == true || r.limitTarget?.pkg == pkg
        if (!names) return null
        val blocks = r.action in setOf("block", "limit", "check", "pause", "intent", "require") || r.limitTarget != null
        val allows = r.action == "allow" || r.action == "unblock"
        return if ((loosening && allows) || (!loosening && blocks)) line.trim() else null
    }
}
