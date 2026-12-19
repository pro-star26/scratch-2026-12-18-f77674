import app.focusfilter.core.*

/** SUITE-SPEC §9: two-way rules.txt and settings.json, lock.json `session`, the device file's `days`. */
fun syncTests() {
    val M = RulesMerge
    // ---- rules.txt three-way merge
    val base = listOf("block instagram", "block snapchat")
    var r = M.merge(base, listOf("block instagram", "block snapchat", "block tiktok"), base)
    check("rules merge: a line added here goes to the gist", r.lines.contains("block tiktok") && r.fromLocal == 1)
    r = M.merge(base, base, listOf("block instagram"))
    check("rules merge: a line removed on another device goes", r.lines == listOf("block instagram"))
    r = M.merge(base, listOf("block instagram"), base)
    check("rules merge: a line removed here goes from the gist", r.lines == listOf("block instagram") && r.fromLocal == 0)
    r = M.merge(null, listOf("block instagram"), listOf("block snapchat"))
    check("rules merge: first sync keeps both sides", r.lines.toSet() == setOf("block instagram", "block snapchat"))
    r = M.merge(base, listOf("block instagram", "block snapchat", "limit instagram 30m"), listOf("block instagram", "block snapchat", "limit instagram 10m"))
    check("rules merge: two limits on one app keep the smaller", r.lines.contains("limit instagram 10m") && !r.lines.contains("limit instagram 30m") && r.notes.size == 1)
    r = M.merge(base, listOf("block instagram", "block snapchat"), listOf("block instagram", "block snapchat when weekdays"))
    check("rules merge: an edit on one side wins over the unchanged line", r.lines.contains("block snapchat when weekdays") && !r.lines.contains("block snapchat"))
    r = M.merge(base, listOf("block instagram", "block snapchat when weekends"), listOf("block instagram", "block snapchat when weekdays"))
    check("rules merge: both sides edited the same line: both edits kept (stricter)", r.lines.contains("block snapchat when weekends") && r.lines.contains("block snapchat when weekdays"))

    // ---- what this phone does with the merged lines
    val p = M.plan(listOf("block instagram", "block snapchat"), listOf("block instagram", "block tiktok", "[exams] block youtube.com", "block com.zhiliaoapp.musically", "nonsense words here"))
    check("rules plan: a new Pixel line is asked for", p.adds == listOf("block com.zhiliaoapp.musically"))
    check("rules plan: a line gone from the gist is asked to go (it waits like any removal)", p.removes == listOf("block snapchat"))
    check("rules plan: lines this phone can't run are kept as not on this device", p.foreign == listOf("block tiktok", "[exams] block youtube.com"))
    check("rules plan: a line that isn't the rule language is neither run nor kept", "nonsense words here" !in p.adds && "nonsense words here" !in p.foreign)
    check("rules kind: Pixel line / website / not a rule", M.kind("block instagram") == RulesMerge.Kind.HERE && M.kind("block tiktok") == RulesMerge.Kind.FOREIGN && M.kind("hello") == RulesMerge.Kind.BAD)
    check("rules kind: a grouped extension line is kept", M.kind("[exams] block youtube.com") == RulesMerge.Kind.FOREIGN)
    val now0 = 1_766_000_000_000L
    val pend = listOf(
        Pending("1", Change.addRule("block tiktok"), now0, now0 + 1000), Pending("2", Change.removeRule("block snapchat"), now0, now0 + 1000),
        Pending("3", Change.pauseRule("block instagram"), now0, now0 + 1000)
    )
    check("rules effective: waiting adds, removes and pauses count", M.effective(listOf("block instagram", "block snapchat"), pend) == listOf("# block instagram", "block tiktok"))
    check("rules text round trip", M.lines(M.text(listOf("block a.com", "block b.com"))) == listOf("block a.com", "block b.com"))

    // ---- settings.json delays
    val S = SettingsMerge
    check("delays merge: only the gist changed: the gist's", S.mergeDelays(mapOf("rules" to 60.0), mapOf("rules" to 60.0), mapOf("rules" to 10.0))["rules"] == 10.0)
    check("delays merge: only this phone changed: this phone's", S.mergeDelays(mapOf("rules" to 60.0), mapOf("rules" to 30.0), mapOf("rules" to 60.0))["rules"] == 30.0)
    check("delays merge: both changed: the larger", S.mergeDelays(mapOf("rules" to 60.0), mapOf("rules" to 30.0), mapOf("rules" to 90.0))["rules"] == 90.0)
    check("delays merge: no base: the larger", S.mergeDelays(null, mapOf("rules" to 30.0), mapOf("rules" to 20.0))["rules"] == 30.0)
    check("delays merge: groups this phone doesn't have are kept", S.mergeDelays(null, mapOf("rules" to 30.0), mapOf("websites" to 20.0))["websites"] == 20.0)
    val f = S.parse(S.write(mapOf("rules" to 90.0, "websites" to 1.5), mapOf("theme" to "dark", "toolbar" to true), now0))!!
    check("settings file round trip keeps unknown keys", f.delays["rules"] == 90.0 && f.delays["websites"] == 1.5 && f.settings["toolbar"] == true && f.settings["theme"] == "dark")
    check("settings file: newer version and junk are refused", S.parse("{\"format\":\"ffs-settings\",\"version\":2}") == null && S.parse("nope") == null)
    check("settings file: negative and huge delays", S.parse("{\"format\":\"ffs-settings\",\"version\":1,\"delays\":{\"rules\":-5,\"apps\":99999999}}")!!.delays.let { it["rules"] == null && it["apps"] == Engine.MAX_DELAY_SECONDS / 60.0 })
    val st = Defaults.settings()
    val one = Defaults.settings().let { s0 -> s0.copy(delays = s0.delays + (Groups.RULES to 3600L)) }
    val ch = S.delayChanges(one, mapOf("rules" to 10.0))
    check("delay changes: a shorter delay from the gist is asked for (the engine makes it wait)", ch == listOf(Change.delay(Groups.RULES, 600L)))
    check("delay changes: the same value asks nothing", S.delayChanges(one, mapOf("rules" to 60.0)).isEmpty())
    val waiting = one.copy(pending = listOf(Pending("x", Change.delay(Groups.RULES, 600L), now0, now0 + 3600_000L)))
    check("delay changes: one already waiting isn't asked again", S.delayChanges(waiting, mapOf("rules" to 10.0)).isEmpty())
    check("delay willBe: a waiting change counts", S.willBe(waiting, Groups.RULES) == 600L)
    check("local delays: schedules and curfew both from downtime", S.localDelays { if (it == Groups.SLEEP) 1800L else 0L }.let { it["schedules"] == 30.0 && it["curfew"] == 30.0 })
    check("delay changes: two suite groups on one phone group take the larger", S.delayChanges(st, mapOf("schedules" to 5.0, "curfew" to 50.0)).contains(Change.delay(Groups.SLEEP, 3000L)))

    // ---- settings keys (cosmetic)
    check("settings merge: first sync takes the gist's", S.mergeSettings(null, mapOf("theme" to "light"), mapOf("theme" to "dark"))["theme"] == "dark")
    check("settings merge: changed here only", S.mergeSettings(mapOf("theme" to "dark"), mapOf("theme" to "light"), mapOf("theme" to "dark"))["theme"] == "light")
    check("settings merge: changed there only", S.mergeSettings(mapOf("theme" to "dark"), mapOf("theme" to "dark"), mapOf("theme" to "light"))["theme"] == "light")
    check("settings merge: other keys kept", S.mergeSettings(null, mapOf("theme" to "light"), mapOf("notify" to mapOf("on" to true)))["notify"] != null)
    check("theme names", S.themeName(S.themeIndex("dark")) == "dark" && S.themeIndex("weird") == 0)

    // ---- lock.json session
    val lk = SuiteSync.Lock("id1", "mac-1", now0 + 3600_000L, "Deep work", SuiteSync.LockSession("Deep work", 50, true))
    val back = SuiteSync.parseLock(SuiteSync.lockJson(lk))
    check("lock session round trip", back?.session == lk.session)
    check("lock without a session still reads", SuiteSync.parseLock(SuiteSync.lockJson(lk.copy(session = null)))?.session == null)
    check("lock session: bad minutes dropped, long names cut", SuiteSync.parseLock("{\"format\":\"ffs-lock\",\"id\":\"a\",\"until\":\"2026-12-19T10:00:00Z\",\"session\":{\"name\":\"" + "x".repeat(60) + "\",\"minutes\":5000}}")?.session.let { it != null && it.minutes == null && it.name.length == 40 })
    check("lock session: a known name is found (case and spaces ignored)", SuiteSync.knownSession(lk, listOf("reading", "deep-work")) == "deep-work")
    check("lock session: an unknown name isn't", SuiteSync.knownSession(lk, listOf("reading")) == null)

    // ---- device days
    val days = mapOf("2026-12-18" to SuiteSync.Day(50, 12, 34), "2026-12-19" to SuiteSync.Day(10, 1, 0), "2026-12-01" to SuiteSync.Day(500, 500, 500))
    val dev = SuiteSync.Device("pixel-1234", "Pixel", "android", "x", now0, false, null, "", false, "ok", null, days)
    val dback = SuiteSync.parseDevice(SuiteSync.deviceJson(dev))
    check("device days round trip", dback?.days == days)
    check("device days: junk dropped and clamped", SuiteSync.parseDays(mapOf("nope" to mapOf("blocked" to 3), "2026-12-19" to mapOf("focusMinutes" to -4, "blocked" to 7.9, "limitedMinutes" to 99999))) == mapOf("2026-12-19" to SuiteSync.Day(0, 7, 1440)))
    check("device days: a device without them reads as none", SuiteSync.parseDevice(SuiteSync.deviceJson(dev.copy(days = emptyMap())))?.days?.isEmpty() == true)
    check("week: only the 7 days ending today", SuiteSync.weekOf(dev, "2026-12-19") == SuiteSync.Day(60, 13, 34))
    check("last week: 7 dates oldest first", SuiteSync.lastWeek("2026-12-19").let { it.size == 7 && it.first() == "2026-12-13" && it.last() == "2026-12-19" })
    val other = dev.copy(id = "mac-1", days = mapOf("2026-12-19" to SuiteSync.Day(5, 5, 5)))
    val (total, rows) = SuiteSync.week(listOf(dev, other, dev.copy(id = "old", days = emptyMap())), "2026-12-19")
    check("week: adds every device that sends days", total == SuiteSync.Day(65, 18, 39) && rows.size == 2)
}
