import app.focusfilter.core.*

/** SUITE-SPEC §10: calendar sessions and breaks that come by themselves. */
fun sessionTests() {
    val now = 1_766_100_000_000L
    fun p(l: String) = RuleText.parseLine(l)
    check("calendar session: parses with no length", (p("session study when calendar \"Study\"") as? RuleText.Parsed.RuleLine)?.rule?.let { it.calendar && it.calendarWord == "Study" && it.minutes == 1440 && it.name == "study" } == true)
    check("calendar session: with a length, strict and blocks", (p("session study 2h strict block instagram when calendar \"Study\"") as? RuleText.Parsed.RuleLine)?.rule?.let { it.calendar && it.minutes == 120 && it.strict && it.synth.isNotEmpty() } == true)
    check("calendar session: any calendar event", (p("session meet when calendar") as? RuleText.Parsed.RuleLine)?.rule?.let { it.calendar && it.calendarWord == null } == true)
    check("calendar session: other conditions are still refused", p("session study 45m when weekdays") is RuleText.Parsed.Error && p("session study 45m when calendar and weekdays") is RuleText.Parsed.Error)
    check("calendar session: not with start too", p("session study 45m start 09:00 when calendar \"Study\"") is RuleText.Parsed.Error)
    check("calendar session: a plain session still needs a length", p("session study") is RuleText.Parsed.Error && p("session study strict") is RuleText.Parsed.Error)

    run {
        val brk = "session deep 60m break 50 every 10"
        val running = Defaults.settings().copy(sessions = mapOf("deep" to Session(now + 3_600_000L, true)))
        check("bypass: a break line for a running session waits", Engine.isLoosening(running, Change.addRule(brk)))
        val locked = Defaults.settings().copy(sessions = mapOf(Change.LOCK_SESSION to Session(now + 3_600_000L, true)))
        check("bypass: a break line can't touch the lock everywhere", Engine.isLoosening(locked, Change.addRule("session lock-everywhere 60m break 50 every 10")))
        check("bypass: a new session with breaks is still instant", !Engine.isLoosening(Defaults.settings(), Change.addRule(brk)))
    }

    val rule = "session study strict block instagram when calendar \"Study\""
    val s0 = Defaults.settings().copy(rules = listOf(rule))
    try {
        Env.reset()
        Env.events = setOf("study group"); Env.eventEnds = mapOf("study group" to now + 3_600_000L); Env.observe(now, 0L)
        val s1 = Engine.sweep(s0, now)
        check("calendar session: starts while the event runs, until it ends", s1.sessions["study"]?.let { it.endAt == now + 3_600_000L && it.strict } == true)
        check("calendar session: its blocks apply", Policy.forPackage(Packages.INSTAGRAM, s1, now, false) !is Verdict.Allow)
        Env.eventEnds = mapOf("study group" to now + 7_200_000L)
        check("calendar session: a longer event makes it longer", Engine.sweep(s1, now + 1000).sessions["study"]?.endAt == now + 7_200_000L)
        // The event is deleted: with a commands delay, the session keeps going until that delay has passed.
        Env.events = emptySet(); Env.eventEnds = emptyMap(); Env.observe(now + 2000, 600_000L)
        check("calendar session: deleting the event doesn't end it at once", Engine.sweep(s1, now + 2000).sessions["study"] != null)
        Env.observe(now + 2000 + 600_000L, 600_000L)
        val s3 = Engine.sweep(s1, now + 2000 + 600_000L)
        check("calendar session: ...but does after the delay (ending the event ends it)", s3.sessions["study"] == null && Engine.calendarKey("study") !in s3.autoDays)
        Env.reset()
        Env.events = setOf("study group"); Env.eventEnds = mapOf("study group" to now + 3_600_000L); Env.observe(now, 0L)
        val stopped = s1.copy(sessions = emptyMap())
        check("calendar session: stopped during the event, it doesn't start again", Engine.sweep(stopped, now + 5000).sessions["study"] == null)
        Env.reset()
        check("calendar session: no event, no session", Engine.sweep(s0, now).sessions.isEmpty())
        Env.events = setOf("lunch"); Env.eventEnds = mapOf("lunch" to now + 3_600_000L); Env.observe(now, 0L)
        check("calendar session: an event that doesn't match does nothing", Engine.sweep(s0, now).sessions.isEmpty())
    } finally { Env.reset() }

    // Breaks that come by themselves.
    check("breaks: break 5m every 25m parses", (p("session deep 50m strict break 5m every 25m") as? RuleText.Parsed.RuleLine)?.rule?.let { it.breakMin == 5 && it.breakEvery == 25 } == true)
    check("breaks: every works without strict too", p("session deep 50m break 5m every 25m") !is RuleText.Parsed.Error)
    check("breaks: a plain break still needs strict", p("session deep 50m break 5m") is RuleText.Parsed.Error)
    check("breaks: every needs a length", p("session deep 50m strict break 5m every") is RuleText.Parsed.Error && p("session deep 50m strict break 5m every 4m") is RuleText.Parsed.Error)
    check("breaks: the Mac's limits load here (every 5m, breaks up to 60m)", p("session deep 50m break 5m every 5m") is RuleText.Parsed.RuleLine && p("session deep 3h break 30m every 60m block reddit.com") is RuleText.Parsed.RuleLine)
    check("breaks: a break by hand stays at most 15m", p("session deep 50m strict break 30m") is RuleText.Parsed.Error && p("session deep 50m break 61m every 60m") is RuleText.Parsed.Error)
    val br = Defaults.settings().copy(rules = listOf("session deep 50m strict break 5m every 25m block instagram"), sessions = mapOf("deep" to Session(now + 50 * 60_000L, true)))
    check("breaks: none before 25 m", Engine.sweep(br, now + 24 * 60_000L).sessions["deep"]?.breakUntil == 0L)
    val b1 = Engine.sweep(br, now + 25 * 60_000L)
    check("breaks: at 25 m a 5 m break starts", b1.sessions["deep"]?.breakUntil == now + 30 * 60_000L)
    check("breaks: the blocks pause during it", Policy.forPackage(Packages.INSTAGRAM, b1, now + 26 * 60_000L, false) is Verdict.Allow)
    check("breaks: the strict lock stays on during it", Engine.request(b1, Change.toggle(Features.IG_REELS, false).let { it }, now + 26 * 60_000L).let { it is Outcome.Rejected || it is Outcome.Unchanged })
    check("breaks: blocks are back after it", Policy.forPackage(Packages.INSTAGRAM, Engine.sweep(b1, now + 31 * 60_000L), now + 31 * 60_000L, false) !is Verdict.Allow)
    check("breaks: the next one 25 m after the last ended", Engine.sweep(b1, now + 49 * 60_000L).sessions["deep"]?.breakUntil == now + 30 * 60_000L &&
        Engine.sweep(b1.copy(sessions = mapOf("deep" to Session(now + 90 * 60_000L, true, now + 30 * 60_000L))), now + 55 * 60_000L).sessions["deep"]?.breakUntil == now + 60 * 60_000L)
}

/** SUITE-SPEC §10: the clean-day month grid in History. */
fun monthGridTests() {
    val first = java.time.LocalDate.of(2026, 12, 3).toEpochDay()
    val today = java.time.LocalDate.of(2026, 12, 19).toEpochDay()
    val loose = setOf(java.time.LocalDate.of(2026, 12, 10).toEpochDay())
    val g = Streaks.month(loose, first, today, 2026, 12)
    check("month grid: weeks of seven, Monday first (1 Dec 2026 is a Tuesday)", g.all { it.size == 7 } && g[0][0] == null && g[0][1]?.day == 1)
    val cells = g.flatten().filterNotNull()
    check("month grid: every day of the month once", cells.map { it.day } == (1..31).toList())
    check("month grid: before tracking and the future are muted", cells.first { it.day == 2 }.state == Streaks.Day.NONE && cells.first { it.day == 20 }.state == Streaks.Day.NONE)
    check("month grid: a loosened day isn't clean", cells.first { it.day == 10 }.state == Streaks.Day.LOOSENED)
    check("month grid: quiet days are clean, today included", cells.first { it.day == 11 }.state == Streaks.Day.CLEAN && cells.first { it.day == 19 }.let { it.today && it.state == Streaks.Day.CLEAN })
    check("month grid: only today is outlined", cells.count { it.today } == 1)
    check("month grid: what a screen reader says", Streaks.monthSummary(g, "December 2026") == "December 2026: 16 clean days of 17")
}

/** SUITE-SPEC §10: the five setup steps, the same everywhere. */
fun setupTests() {
    check("setup: five steps in the spec's order", GuidedSetup.Step.values().map { it.title } == listOf("Name this device", "Protection checks", "Sync", "First rule", "Partner"))
    check("setup: Sync and Partner are optional", GuidedSetup.Step.values().filter { it.optional }.map { it.name } == listOf("SYNC", "PARTNER"))
    val none = GuidedSetup.Facts(false, false, false, false, false)
    check("setup: nothing done starts at the name", GuidedSetup.next(none) == GuidedSetup.Step.NAME && GuidedSetup.progress(none) == (0 to 5))
    val most = GuidedSetup.Facts(true, true, false, true, false)
    check("setup: optional steps can be skipped", GuidedSetup.next(most.copy(skipped = setOf("SYNC", "PARTNER"))) == null)
    check("setup: required steps can't be skipped", GuidedSetup.next(none.copy(skipped = setOf("NAME", "CHECKS", "RULE"))) == GuidedSetup.Step.NAME)
    check("setup: progress counts skipped as done", GuidedSetup.progress(most.copy(skipped = setOf("SYNC"))) == (4 to 5))
}
