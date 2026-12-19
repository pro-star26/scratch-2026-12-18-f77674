package app.focusfilter.core

/**
 * One plain-English sentence for a command line, shown under it in the rule list and the builder.
 * It restates what the line already says (it never decides anything), so the command stays the source of truth.
 */
object Plain {
    private fun count(n: Int, unit: String) = "$n $unit" + (if (n == 1) "" else "s")

    /** A length of time in words: "1 day", "2 hours", "1 hour 30 minutes". */
    private fun time(m: Int): String = when {
        m > 0 && m % 1440 == 0 -> count(m / 1440, "day")
        m >= 60 -> count(m / 60, "hour") + (if (m % 60 > 0) " " + count(m % 60, "minute") else "")
        else -> count(m, "minute")
    }

    private fun condition(c: String): String {
        val x = c.trim()
        val window = Regex("^(\\d{1,2}:\\d{2})-(\\d{1,2}:\\d{2})$").find(x)
        return when {
            window != null -> "from " + window.groupValues[1] + " to " + window.groupValues[2]
            x.equals("weekdays", true) -> "on weekdays"
            x.equals("weekends", true) -> "at weekends"
            x.equals("daily", true) -> "every day"
            x.equals("downtime", true) -> "during downtime"
            x.equals("focus", true) -> "during a focus session"
            x.equals("driving", true) -> "while you are driving"
            x.equals("charging", true) -> "while charging"
            else -> "when $x"
        }
    }

    /** [name] turns a package name into an app's name. Returns null for a line that doesn't parse as a rule. */
    fun describe(line: String, name: (String) -> String = { it }): String? {
        val p = RuleText.parseLine(line) as? RuleText.Parsed.RuleLine ?: return null
        val r = p.rule
        val raw = line.trim()
        fun part(f: String?): String? = when (f) {
            Features.IG_REELS -> "Instagram Reels"
            Features.IG_EXPLORE -> "Instagram search and Explore"
            Features.IG_STORIES -> "Instagram Stories"
            Features.IG_HOME -> "the Instagram home feed"
            Features.SC_STORIES -> "Snapchat Stories"
            Features.SC_PUBLIC -> "public Snapchat stories"
            Features.SC_SPOTLIGHT -> "Snapchat Spotlight"
            else -> null
        }
        fun app(pkg: String): String = when (val n = name(pkg)) {
            Packages.INSTAGRAM, "instagram" -> "Instagram"
            Packages.SNAPCHAT, "snapchat" -> "Snapchat"
            else -> n
        }
        fun tl(t: RuleText.Target): String = when {
            t.category != null -> t.label() + " apps"
            t.section != null -> part(t.section) ?: (t.label().substringAfter('/') + " in " + app(t.pkg))
            else -> app(t.pkg)
        }
        val who = r.targets?.joinToString(" and ") { tl(it) }.orEmpty()
        val all = raw.split(Regex("\\s+"))
        val head: String = when {
            r.limitTarget != null -> tl(r.limitTarget) + ": " + time(r.minutes) + " a " + (if (Regex("\\bper\\s+week\\b", RegexOption.IGNORE_CASE).containsMatchIn(raw)) "week" else "day") + ", then blocked"
            else -> when (r.action) {
                "block" -> "Blocks " + (if (r.blanket) "every app" else who)
                "allow" -> "Allows $who"
                "unblock" -> "Cancels the block on $who"
                "unallow" -> "Cancels the allow for $who"
                "check" -> "Blocks apps the AI sorts as " + r.cats.joinToString(" or ") { "\"$it\"" }
                "uncheck" -> "Stops the AI blocking " + r.cats.joinToString(" or ") { "\"$it\"" } + " apps"
                "hide" -> "Blocks " + (part(r.section) ?: "one section")
                "unhide" -> "Cancels the block on " + (part(r.section) ?: "one section")
                "downtime" -> "Sets downtime to " + all.drop(1).takeWhile { it.lowercase() != "when" && it.lowercase() != "delay" }.joinToString(" ") + ". Blocks nothing by itself"
                "intent" -> "Asks what you are there for before $who opens"
                "session" -> "Focus session \"${r.name}\": " + (if (r.calendar) "while " + (if (r.calendarWord != null) "a \"${r.calendarWord}\" calendar event" else "a calendar event") + " runs" + (if (r.minutes < 1440) ", at most ${time(r.minutes)}" else "") else time(r.minutes)) +
                    (if (r.strict) ", can't be ended early" else "") + (if (r.startMin >= 0) ", starts by itself at " + SleepSchedule.fmtHM(r.startMin) else "") +
                    (if (r.breakEvery > 0) ", a break of ${time(r.breakMin)} every ${time(r.breakEvery)}" else "")
                "pause" -> "Makes you wait ${r.seconds} seconds before $who opens" + (if (r.minutes > 0) ", then leaves it open for ${time(r.minutes)}" else "")
                "mute" -> "Silences notifications from $who"
                "require" -> if (r.browserOnly) "Only $who can open web pages, with your extension running" else "$who is blocked unless your extension is running in it"
                "open" -> "Opens " + all.drop(1).takeWhile { it.lowercase() != "when" }.joinToString(" ") { if (it.equals("instagram", true)) "Instagram" else if (it.equals("messages", true)) "on Messages" else it }
                "lock" -> if (r.lockStart < 0) "Nothing can be loosened while this is true: " + all.drop(1).filter { it.lowercase() != "when" }.joinToString(" ") else "Nothing can be loosened from " + SleepSchedule.fmtHM(r.lockStart) + " to " + SleepSchedule.fmtHM(r.lockEnd)
                "protect" -> "Stops $who being uninstalled"
                "keepalive" -> "Stops Android closing or suspending $who (needs device owner)"
                else -> return null
            }
        }
        val cond = Regex("\\swhen\\s+(.+?)(?:\\s+delay\\s+\\S+)?$", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)
        val looser = r.action in setOf("allow", "unblock", "uncheck", "unhide")
        val delay = r.delayMin?.takeIf { it > 0 }?.let { (if (looser) ". Adding this takes " else ". Removing this takes ") + time(it) }.orEmpty()
        return head + (if (cond != null && r.action != "downtime" && !r.calendar) " " + condition(cond) else "") + delay
    }
}
