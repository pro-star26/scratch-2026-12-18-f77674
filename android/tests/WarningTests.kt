import app.focusfilter.core.*

/** SUITE-SPEC §10: warnings at 10 m and 1 m, the same words everywhere. */
fun warningTests() {
    val utc = java.time.ZoneId.of("UTC")
    val t0 = java.time.ZonedDateTime.of(2026, 12, 19, 21, 50, 0, 0, utc).toInstant().toEpochMilli()
    val s = Defaults.settings().copy(rules = listOf("lock 22:00-07:00"))
    val ev = Warnings.events(s, t0, utc)
    check("warnings: a lock window starting in 10 m", ev.any { it.kind == Warnings.Kind.LOCK && it.start && it.at == t0 + 600_000L })
    val w10 = Warnings.due(ev, t0, emptySet())
    check("warnings: Locks in 10 m", w10.map { it.text } == listOf("Locks in 10 m"))
    check("warnings: posted once", Warnings.due(ev, t0 + 1000, w10.map { it.key }.toSet()).isEmpty())
    val w1 = Warnings.due(Warnings.events(s, t0 + 9 * 60_000L, utc), t0 + 9 * 60_000L, w10.map { it.key }.toSet())
    check("warnings: then Locks in 1 m", w1.map { it.text } == listOf("Locks in 1 m"))
    check("warnings: a missed step isn't posted late", Warnings.due(Warnings.events(s, t0 + 9 * 60_000L + 30_000, utc), t0 + 9 * 60_000L + 30_000, emptySet()).map { it.text } == listOf("Locks in 1 m"))
    check("warnings: Unlocks in 10 m", Warnings.due(Warnings.events(s, t0 + 9 * 3_600_000L, utc), t0 + 9 * 3_600_000L, emptySet()).map { it.text } == listOf("Unlocks in 10 m"))
    val down = Defaults.settings().copy(schedules = listOf(SleepSchedule.makeOneOff(t0 + 600_000L, 3_600_000L)!!))
    check("warnings: Downtime in 10 m", Warnings.due(Warnings.events(down, t0, utc), t0, emptySet()).map { it.text } == listOf("Downtime in 10 m"))
    check("warnings: Downtime ends in 1 m", Warnings.due(Warnings.events(down, t0 + 600_000L + 3_540_000L, utc), t0 + 600_000L + 3_540_000L, emptySet()).map { it.text } == listOf("Downtime ends in 1 m"))
    val sess = Defaults.settings().copy(sessions = mapOf("deep" to Session(t0 + 60_000L, true)))
    check("warnings: Session deep ends in 1 m", Warnings.due(Warnings.events(sess, t0, utc), t0, emptySet()).map { it.text } == listOf("Session deep ends in 1 m"))
    val auto = Defaults.settings().copy(rules = listOf("session morning 90m start 22:00 block com.instagram.android"))
    check("warnings: a recurring session: Session morning in 10 m", Warnings.due(Warnings.events(auto, t0, utc), t0, emptySet()).map { it.text } == listOf("Session morning in 10 m"))
    val lockAll = Defaults.settings().copy(sessions = mapOf(Change.LOCK_SESSION to Session(t0 + 600_000L, true)))
    check("warnings: lock everywhere: Unlocks in 10 m", Warnings.due(Warnings.events(lockAll, t0, utc), t0, emptySet()).map { it.text } == listOf("Unlocks in 10 m"))
    val lim = Warnings.limitEvents(mapOf("app:com.reddit.frontpage" to 30), mapOf("app:com.reddit.frontpage" to 29 * 60_000L), t0) { "reddit.com" }
    check("warnings: Limit for reddit.com reached in 1 m", Warnings.due(lim, t0, emptySet(), "2026-12-19").map { it.text } == listOf("Limit for reddit.com reached in 1 m"))
    check("warnings: a limit with plenty left says nothing", Warnings.limitEvents(mapOf("k" to 30), mapOf("k" to 0L), t0) { it }.isEmpty())
    check("warnings: a used-up limit says nothing", Warnings.limitEvents(mapOf("k" to 30), mapOf("k" to 31 * 60_000L), t0) { it }.isEmpty())
    check("warnings: a limit warns once a day per step", Warnings.due(lim, t0 + 5000, setOf("limit|reddit.com|2026-12-19|60000"), "2026-12-19").isEmpty())
    check("warnings: nothing far ahead", Warnings.events(s, t0 - 3_600_000L, utc).isEmpty())
    check("warnings: the words", Warnings.text(Warnings.Event(Warnings.Kind.DOWNTIME, true, 0), 600_000L) == "Downtime in 10 m" &&
        Warnings.text(Warnings.Event(Warnings.Kind.LIMIT, true, 0, "reddit.com"), 60_000L) == "Limit for reddit.com reached in 1 m")
}
