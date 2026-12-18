package app.focusfilter.core

/** One-time rewrite of rules saved before the shared rule language (`lang` 2), keeping what they did. */
object RuleMigrate {
    const val LANG = 2
    private val tail = Regex("^(.*?)((?:\\s+delay\\s+\\S+|\\s+priority\\s+\\S+|\\s+trial\\s+until\\s+\\S+|\\s+trial\\s+\\S+)*)(\\s*(?:#.*)?)$")

    /** `block everything when downtime` used to block the allowed apps too: that is `… strict` now. */
    fun keepStrict(line: String, defs: Map<String, List<RuleText.Cond>>): String {
        val r = (RuleText.parseLine(line, defs) as? RuleText.Parsed.RuleLine)?.rule ?: return line
        if (!RuleText.sparesAllowed(r)) return line
        val m = tail.matchEntire(line) ?: return line
        return m.groupValues[1] + " strict" + m.groupValues[2] + m.groupValues[3]
    }

    /** A `downtime` line used to pause apps by itself: write the block line that does it now. */
    fun migrate(lines: List<String>): List<String> {
        val defs = RuleText.buildDefs(lines)
        val out = lines.map { keepStrict(it, defs) }
        val downtimes = out.mapNotNull { (RuleText.parseLine(it, defs) as? RuleText.Parsed.RuleLine)?.rule }.filter { it.action == "downtime" }
        if (downtimes.isEmpty() || out.size >= RuleText.MAX_LINES) return out
        val delay = downtimes.mapNotNull { it.delayMin }.maxOrNull()
        return out + ("block everything when downtime" + (if (delay != null) " delay ${delay}m" else ""))
    }
}
