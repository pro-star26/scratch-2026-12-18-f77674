import XCTest
@testable import FocusLockCore

/// The fake machine's clock reads 08:00 UTC when a test starts (a Friday).
final class RulesTests: XCTestCase {
    private let keyText = String(repeating: "k", count: 30)

    private func rule(_ text: String, defs: RuleDefs = [:]) -> ParsedRule? {
        if case .rule(let rule) = RuleParser.parseLine(text, defs: defs) { return rule }
        return nil
    }

    private func error(_ text: String) -> String? {
        if case .error(let message) = RuleParser.parseLine(text) { return message }
        return nil
    }

    /// Refused, or kept as "not on this device" (correct for another device, so never refused): either way the Mac
    /// doesn't run it (SUITE-SPEC.md §9).
    private func notRun(_ text: String) -> Bool {
        switch RuleParser.parseLine(text) {
        case .error, .elsewhere: return true
        default: return false
        }
    }

    private func ctx(_ target: RuleTarget, hour: Int = 12, minute: Int = 0, weekday: Int = 5, downtime: Bool = false,
                     usage: Double = 0) -> RuleContext {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        // 2027-01-10 is a Sunday; weekday 0 = Sunday, so day N is 2027-01-(10 + N).
        var parts = DateComponents()
        parts.year = 2027; parts.month = 1; parts.day = 10 + weekday; parts.hour = hour; parts.minute = minute
        return RuleContext(target: target, now: calendar.date(from: parts)!, calendar: calendar,
                           downtimeActive: downtime, usageMinutes: { _ in usage })
    }

    private func outcome(_ lines: [String], _ context: RuleContext) -> RuleOutcome {
        RuleEngine.evaluate(RuleParser.parsedRules(lines), context)
    }

    // MARK: - Parsing

    func testBlockAppsAndSitesAreRead() {
        let r = rule("block app:Steam, \"app:Visual Studio Code\", https://www.Reddit.com/ when 09:00-17:00 weekdays")
        XCTAssertEqual(r?.action, .block)
        XCTAssertEqual(r?.targets, [.app("Steam"), .app("Visual Studio Code"), .site("reddit.com")])
        XCTAssertNotNil(r?.when)
        XCTAssertEqual(rule("block app \"Visual Studio Code\"")?.targets, [.app("Visual Studio Code")])
    }

    func testCommentsBlanksAndDelayAreHandled() {
        XCTAssertEqual(RuleParser.parseLine("   "), .blank)
        XCTAssertEqual(RuleParser.parseLine("# note"), .comment)
        let r = rule("unblock reddit.com when weekends delay 2h # because")
        XCTAssertEqual(r?.delayMinutes, 120)
        XCTAssertEqual(r?.action, .unblock)
        XCTAssertNotNil(error("block reddit.com delay"))
        XCTAssertNotNil(error("block delay 2h reddit.com"))
    }

    func testALimitIsABlockOnceTheTimeIsUsed() {
        let r = rule("limit app:Steam 1h30m")
        XCTAssertEqual(r?.isLimit, true)
        XCTAssertEqual(r?.limitMinutes, 90)
        XCTAssertEqual(r?.action, .block)
        XCTAssertEqual(r?.when, .usage(app: "Steam", overMinutes: 90))
        let conditional = rule("limit app:Steam 30m when weekdays")
        XCTAssertEqual(conditional?.when, .all([.time(from: nil, to: nil, days: [1, 2, 3, 4, 5]), .usage(app: "Steam", overMinutes: 30)]))
    }

    func testThingsThatDontMakeSenseOnAMacAreExplained() {
        XCTAssertTrue(notRun("block reddit.com/r/all"))          // paths: the extension does them
        XCTAssertTrue(notRun("limit reddit.com 30m"))            // websites can't be timed
        XCTAssertTrue(notRun("hide shorts"))                     // browser feature
        XCTAssertNil(error("check gaming"))                       // no app named = every installed app
        XCTAssertTrue(notRun("check gaming on reddit.com"))      // AI judges apps
        XCTAssertTrue(notRun("block everything"))
        XCTAssertNotNil(error("fly app:Steam"))
        XCTAssertNotNil(error("block app:Steam when 25:00-26:00"))
        XCTAssertTrue(notRun("block app:Steam when usage reddit.com over 20m"))
        XCTAssertNotNil(error("define when = 09:00-17:00"))
    }

    func testDefinesAndDowntimeConditions() {
        let lines = ["define work = 09:00-17:00 weekdays", "block app:Discord when work"]
        let rules = RuleParser.parsedRules(lines)
        XCTAssertEqual(rules.count, 1)
        XCTAssertEqual(rules[0].when, .all([.time(from: 540, to: 1020, days: nil), .time(from: nil, to: nil, days: [1, 2, 3, 4, 5])]))
        let lunch = rule("downtime 23:00-07:00 daily")
        XCTAssertEqual(lunch?.action, .downtime)
        XCTAssertEqual(RuleParser.parseDuration("1h30m"), 90)
        XCTAssertEqual(RuleParser.parseDuration("45"), 45)
        XCTAssertNil(RuleParser.parseDuration("soon"))
        XCTAssertEqual(RuleParser.formatDuration(90), "1h30m")
    }

    // MARK: - Evaluating

    func testBlockWhenItsTimeAndNotOtherwise() {
        let lines = ["block app:Steam when 09:00-17:00 weekdays"]
        XCTAssertEqual(outcome(lines, ctx(.app("steam"), hour: 10)).decision, .block)       // Friday 10:00
        XCTAssertNil(outcome(lines, ctx(.app("Steam"), hour: 18)).decision)
        XCTAssertNil(outcome(lines, ctx(.app("Steam"), hour: 10, weekday: 0)).decision)      // Sunday
        XCTAssertNil(outcome(lines, ctx(.app("Other"), hour: 10)).decision)
    }

    func testOvernightWindows() {
        let lines = ["block app:Steam when 22:00-06:00"]
        XCTAssertEqual(outcome(lines, ctx(.app("Steam"), hour: 23)).decision, .block)
        XCTAssertEqual(outcome(lines, ctx(.app("Steam"), hour: 5)).decision, .block)
        XCTAssertNil(outcome(lines, ctx(.app("Steam"), hour: 12)).decision)
    }

    func testTheMostSpecificSiteWinsAndBlockBeatsAllowAtTheSameLevel() {
        let lines = ["block reddit.com", "allow old.reddit.com"]
        XCTAssertEqual(outcome(lines, ctx(.site("old.reddit.com"))).decision, .allow)
        XCTAssertEqual(outcome(lines, ctx(.site("reddit.com"))).decision, .block)
        XCTAssertEqual(outcome(["block app:Steam", "allow app:Steam"], ctx(.app("Steam"))).decision, .block)
    }

    func testUnblockCancelsABlockOfTheSameScope() {
        let lines = ["block reddit.com", "unblock reddit.com when weekends"]
        XCTAssertNil(outcome(lines, ctx(.site("reddit.com"), weekday: 0)).decision)
        XCTAssertEqual(outcome(lines, ctx(.site("reddit.com"), weekday: 3)).decision, .block)
    }

    func testUsageConditionsAndLimits() {
        let lines = ["limit app:Steam 30m"]
        XCTAssertNil(outcome(lines, ctx(.app("Steam"), usage: 29)).decision)
        XCTAssertEqual(outcome(lines, ctx(.app("Steam"), usage: 31)).decision, .block)
    }

    func testDowntimeFromScheduleOrFromARule() {
        let lines = ["block app:Steam when downtime"]
        XCTAssertEqual(outcome(lines, ctx(.app("Steam"), downtime: true)).decision, .block)
        XCTAssertNil(outcome(lines, ctx(.app("Steam"), downtime: false)).decision)
        let own = lines + ["downtime 22:00-06:00 daily"]
        XCTAssertEqual(outcome(own, ctx(.app("Steam"), hour: 23)).decision, .block)
        XCTAssertNil(outcome(own, ctx(.app("Steam"), hour: 12)).decision)
    }

    func testChecksAndExceptions() {
        let lines = ["check gaming, \"celebrity gossip\" on app:Steam"]
        XCTAssertEqual(outcome(lines, ctx(.app("Steam"))).checks, ["gaming", "celebrity gossip"])
        XCTAssertEqual(outcome(lines + ["uncheck gaming on app:Steam"], ctx(.app("Steam"))).checks, ["celebrity gossip"])
        XCTAssertEqual(outcome(lines + ["unblock app:Steam"], ctx(.app("Steam"))).checks, ["gaming", "celebrity gossip"])   // unblock isn't uncheck
        XCTAssertEqual(outcome(lines + ["allow app:Steam"], ctx(.app("Steam"))).checks, [])
    }

    func testPlainLanguage() {
        XCTAssertEqual(RuleText.describe(rule("block app:Steam when weekdays")!), "Block Steam when on weekdays")
        XCTAssertTrue(RuleText.describe(rule("limit app:Steam 1h")!).contains("1h of use a day"))
        XCTAssertEqual(RuleText.limitLine(app: "Visual Studio Code", minutes: 45), "limit app:\"Visual Studio Code\" 45m")
    }

    // MARK: - Which edits wait

    func testLooseningLinesWaitToBeAddedAndRestrictingOnesWaitToBeRemoved() {
        XCTAssertFalse(RuleChange.addWaits("block app:Steam", existing: []))
        XCTAssertFalse(RuleChange.addWaits("limit app:Steam 30m", existing: []))
        XCTAssertTrue(RuleChange.addWaits("unblock reddit.com", existing: []))
        XCTAssertTrue(RuleChange.addWaits("allow reddit.com", existing: []))
        XCTAssertTrue(RuleChange.addWaits("uncheck gaming", existing: []))
        XCTAssertFalse(RuleChange.addWaits("define work = 09:00-17:00", existing: []))
        XCTAssertTrue(RuleChange.addWaits("define work = 10:00-11:00", existing: ["define work = 09:00-17:00"]))
        XCTAssertTrue(RuleChange.removeWaits("block app:Steam", existing: ["block app:Steam"]))
        XCTAssertFalse(RuleChange.removeWaits("unblock reddit.com", existing: ["unblock reddit.com"]))
        XCTAssertFalse(RuleChange.addWaits("# note", existing: []))
        XCTAssertEqual(RuleChange.ownDelay("block app:Steam delay 2h", existing: []), 7200)
    }

    // MARK: - The engine

    private func ready(delay: TimeInterval = 600) throws -> Rig {
        let r = try Rig(delay: delay)
        r.engine.resyncClock()
        return r
    }

    func testRestrictingRulesAreInstantAndLooseningOnesWait() throws {
        let r = try ready()
        var s = try r.engine.updateRules(RulesUpdate(add: ["block app:Steam", "unblock app:Steam when weekends"]))
        XCTAssertEqual(s.rules.lines, ["block app:Steam"])
        XCTAssertEqual(s.pending.count, 1)
        XCTAssertEqual(s.pending[0].remaining, 600, accuracy: 2)
        r.time.advance(601)
        r.engine.resyncClock()
        s = r.engine.status()
        XCTAssertEqual(s.rules.lines, ["block app:Steam", "unblock app:Steam when weekends"])
    }

    func testALinesOwnDelayCanOnlyLengthenTheWait() throws {
        let r = try ready(delay: 60)
        let s = try r.engine.updateRules(RulesUpdate(add: ["unblock reddit.com delay 1h", "allow docs.python.org delay 0"]))
        let waits = s.pending.map { $0.remaining }.sorted()
        XCTAssertEqual(waits[0], 60, accuracy: 2)       // delay 0 can't shorten it
        XCTAssertEqual(waits[1], 3600, accuracy: 2)
    }

    func testRemovingARestrictingRuleLeavesAGhostThatCanComeBackAtOnce() throws {
        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["limit app:Steam 30m"]))
        var s = try r.engine.updateRules(RulesUpdate(remove: ["limit app:Steam 30m"]))
        XCTAssertEqual(s.rules.lines, ["limit app:Steam 30m"])           // still enforced while waiting
        XCTAssertEqual(s.pending.count, 1)
        r.time.advance(601)
        r.engine.resyncClock()
        s = r.engine.status()
        XCTAssertEqual(s.rules.lines, [])
        XCTAssertEqual(s.rules.ghosts, ["limit app:Steam 30m"])
        s = try r.engine.updateRules(RulesUpdate(add: ["limit app:Steam 30m"]))     // switch it back on
        XCTAssertEqual(s.rules.lines, ["limit app:Steam 30m"])
        XCTAssertEqual(s.rules.ghosts, [])
        s = try r.engine.updateRules(RulesUpdate(remove: ["limit app:Steam 30m"]))
        r.time.advance(601)
        r.engine.resyncClock()
        s = try r.engine.updateRules(RulesUpdate(deleteGhosts: ["limit app:Steam 30m"]))
        XCTAssertEqual(s.rules.ghosts, [])
    }

    func testRemovingALooseningRuleIsInstantAndPuttingARuleBackCancelsItsRemoval() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block reddit.com", "unblock reddit.com when weekends"]))
        var s = try r.engine.updateRules(RulesUpdate(remove: ["unblock reddit.com when weekends"]))
        XCTAssertEqual(s.rules.lines, ["block reddit.com"])
        let slow = try ready()
        _ = try slow.engine.updateRules(RulesUpdate(add: ["block reddit.com"]))
        s = try slow.engine.updateRules(RulesUpdate(remove: ["block reddit.com"]))
        XCTAssertEqual(s.pending.count, 1)
        s = try slow.engine.updateRules(RulesUpdate(add: ["block reddit.com"]))
        XCTAssertTrue(s.pending.isEmpty)
    }

    func testChangingALimitLowersAtOnceAndRaisesAfterTheDelay() throws {
        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["limit app:Steam 30m"]))
        // Raise to 60: the new line is added now, the old one is removed after the delay, so 30 still rules.
        var s = try r.engine.updateRules(RulesUpdate(add: ["limit app:Steam 1h"], remove: ["limit app:Steam 30m"]))
        XCTAssertEqual(Set(s.rules.lines), ["limit app:Steam 30m", "limit app:Steam 1h"])
        for _ in 0..<31 { r.engine.recordUsage(bundleID: "com.valve.steam", name: "Steam", seconds: 60) }
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Steam"])
        r.time.advance(601)
        r.engine.resyncClock()
        s = r.engine.status()
        XCTAssertEqual(s.rules.lines, ["limit app:Steam 1h"])
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)     // 31 min used, limit now 60
    }

    func testBadRulesAreRefused() throws {
        let r = try ready(delay: 0)
        XCTAssertThrowsError(try r.engine.updateRules(RulesUpdate(add: ["blok reddit.com"]))) {
            guard case .badRule? = $0 as? EngineError else { return XCTFail("expected badRule") }
        }
    }

    // MARK: - Enforcement

    func testLimitsBlockOnceUsedUpAndStartAgainTomorrow() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["limit app:Steam 2m"]))
        r.engine.recordUsage(bundleID: "com.valve.steam", name: "Steam", seconds: 60)
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)
        r.engine.recordUsage(bundleID: "com.valve.steam", name: "Steam", seconds: 60)
        r.engine.recordUsage(bundleID: "com.valve.steam", name: "Steam", seconds: 5)
        let snapshot = r.engine.enforcementSnapshot()
        XCTAssertEqual(snapshot.ruleBlockedApps.map { $0.displayName }, ["Steam"])
        XCTAssertEqual(r.engine.status().ruleBlocked, ["Steam"])
        XCTAssertEqual(r.engine.status().usageToday.first?.name, "Steam")

        r.time.advance(25 * 3600)
        r.engine.resyncClock()
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)
        XCTAssertTrue(r.engine.status().usageToday.isEmpty)
    }

    func testOneReportCannotClaimMoreThanAMinute() throws {
        let r = try ready(delay: 0)
        r.engine.recordUsage(bundleID: nil, name: "Steam", seconds: 5000)
        XCTAssertEqual(r.engine.status().usageToday.first?.minutes ?? 0, 1, accuracy: 0.01)
    }

    func testSitesGoToTheHostsFileList() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block reddit.com"]))
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedDomains, ["reddit.com"])
        _ = try r.engine.updateRules(RulesUpdate(add: ["block youtube.com when downtime"]))
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedDomains, ["reddit.com"])    // no downtime now
    }

    func testCheckRulesAskTheAIAndBlockOnAMatchOrAfterTheGrace() throws {
        let r = try ready(delay: 0)
        try r.engine.aiSetAPIKey(keyText)
        _ = try r.engine.updateRules(RulesUpdate(add: ["check gaming on app:Steam"]))
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)               // not asked yet
        var jobs = r.engine.ruleCheckJobs(limit: 5)
        XCTAssertEqual(jobs.count, 1)
        XCTAssertTrue(jobs[0].criteria.contains("gaming"))
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)               // still inside the grace window

        r.engine.ruleRecord(key: jobs[0].key, blocked: false, reason: "a store")
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)
        XCTAssertTrue(r.engine.ruleCheckJobs(limit: 5).isEmpty)                            // answered: nothing to ask

        r.engine.ruleRecord(key: jobs[0].key, blocked: true, reason: "a game launcher")
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Steam"])

        // A different category list means a new question; if the AI never answers, the app is blocked after the grace.
        _ = try r.engine.updateRules(RulesUpdate(add: ["check news on app:Discord"]))
        jobs = r.engine.ruleCheckJobs(limit: 5)
        XCTAssertEqual(jobs.count, 1)
        r.time.advance(LockEngine.ruleCheckGraceSeconds + 5)
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.contains { $0.displayName == "Discord" })
    }

    func testChecksNeedAnAPIKeyToAsk() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["check gaming on app:Steam"]))
        XCTAssertTrue(r.engine.ruleCheckJobs(limit: 5).isEmpty)
    }

    func testACheckWithNoAppCoversEveryInstalledAppExceptWhatIsExcluded() throws {
        let r = try ready(delay: 0)
        try r.engine.aiSetAPIKey(keyText)
        r.engine.ruleRegisterInstalled([
            InstalledApp(bundleID: "com.google.Chrome", name: "Google Chrome", path: "/Applications/Google Chrome.app"),
            InstalledApp(bundleID: "app.zen-browser.zen", name: "Zen", path: "/Applications/Zen.app"),
            InstalledApp(bundleID: "com.apple.finder", name: "Finder", path: "/System/Library/CoreServices/Finder.app", isSystem: true)
        ])
        _ = try r.engine.updateRules(RulesUpdate(add: ["check browsers", "uncheck browsers on app:Zen"]))
        XCTAssertTrue(r.engine.ruleWantsInventory())
        let jobs = r.engine.ruleCheckJobs(limit: 10)
        XCTAssertEqual(Set(jobs.map { $0.spec.lowercased() }), ["com.google.chrome", "com.apple.finder"])   // Zen is excused
        let chrome = jobs.first { $0.spec.lowercased() == "com.google.chrome" }!
        r.engine.ruleRecord(key: chrome.key, blocked: true, reason: "a web browser")
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["com.google.Chrome"])
        r.time.advance(LockEngine.ruleCheckGraceSeconds + 5)       // an app the AI never answered about is not blocked by a wide check
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["com.google.Chrome"])
    }

    func testDownloadRulesFeedTheDownloadGuard() throws {
        let r = try ready(delay: 0)
        XCTAssertNil(r.engine.downloadGuardJob())
        _ = try r.engine.updateRules(RulesUpdate(add: ["check gaming, \"celebrity gossip\" on downloads"]))
        XCTAssertEqual(r.engine.downloadGuardJob()?.rules, ["gaming", "celebrity gossip"])
        XCTAssertTrue(r.engine.ruleCheckJobs(limit: 5).isEmpty)                 // it is not an app rule
        _ = try r.engine.updateRules(RulesUpdate(add: ["uncheck gaming on downloads"]))
        XCTAssertEqual(r.engine.downloadGuardJob()?.rules, ["celebrity gossip"])
    }

    func testCoverLinesParseAndRoundTrip() throws {
        let line = "cover app:Obsidian label \"Web viewer\" element \"AXWebArea|Browse|\" region 0.300,0.100,0.700,0.800 when weekdays"
        let parsed = try XCTUnwrap(rule(line))
        XCTAssertEqual(parsed.cover?.label, "Web viewer")
        XCTAssertEqual(parsed.cover?.role, "AXWebArea")
        XCTAssertEqual(parsed.cover?.title, "Browse")
        XCTAssertNil(parsed.cover?.identifier)
        XCTAssertEqual(parsed.cover?.region ?? [], [0.3, 0.1, 0.7, 0.8])
        let written = CoverSpec.line(app: "Obsidian", parsed.cover!, when: "weekdays")
        XCTAssertEqual(rule(written)?.cover, parsed.cover)
        XCTAssertNotNil(error("cover app:Obsidian"))                                  // which part?
        XCTAssertNotNil(error("cover reddit.com region 0,0,1,1"))                     // apps only
        XCTAssertNotNil(error("cover app:Obsidian region 0.6,0.1,0.7,0.8"))           // runs off the window
        XCTAssertFalse(RuleChange.addWaits(line, existing: []))                       // covering is stricter
        XCTAssertTrue(RuleChange.removeWaits(line, existing: [line]))                 // removing one waits
    }

    func testCoversAreActiveOnlyWhenTheirConditionHolds() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: [
            "cover app:Obsidian label \"Web viewer\" region 0.3,0.1,0.7,0.8",
            "cover app:Slack region 0,0,0.3,1 when downtime"
        ]))
        let covers = r.engine.status().covers ?? []
        XCTAssertEqual(covers.map { $0.app }, ["Obsidian"])                           // no downtime now
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)         // a cover never blocks the whole app
    }

    func testLockedConditionFollowsAnyLock() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block app:Steam when locked"]))
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)       // nothing locked yet
        _ = try r.engine.startTimer(minutes: 10, mode: .fullLock)
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Steam"])
    }

    func testLockRulesAreSchedulesWrittenAsRules() throws {
        let line = "block everything when 22:00-07:00 daily"
        XCTAssertTrue(try XCTUnwrap(rule(line)).isLock)
        XCTAssertFalse(RuleChange.addWaits(line, existing: []))                // locking is stricter
        XCTAssertTrue(RuleChange.removeWaits(line, existing: [line]))          // removing one waits
        XCTAssertTrue(notRun("block everything when usage app:Steam over 1h")) // clock and downtime only
        XCTAssertTrue(notRun("block everything"))
        XCTAssertNotNil(error("lock"))
        XCTAssertTrue(notRun("lock daily"))                                   // would never open again
        let freeze = try XCTUnwrap(rule("lock 22:00-07:00"))
        XCTAssertFalse(freeze.isLock)
        XCTAssertEqual(freeze.quiet, QuietSpec(blocksLoosening: true, pausesDelays: false))
        XCTAssertEqual(try XCTUnwrap(rule("lock when downtime")).quiet?.blocksLoosening, true)
        XCTAssertEqual(RuleParser.upgradeLine("lock 22:00-07:00 daily delay 2h"), "block everything when 22:00-07:00 daily delay 2h")
        XCTAssertEqual(RuleParser.upgradeLine("# lock when weekdays"), "# block everything when weekdays")
        XCTAssertEqual(RuleParser.upgradeLine("block reddit.com"), "block reddit.com")
        let r = try ready(delay: 0)
        XCTAssertFalse(r.engine.status().isLocked)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block everything when daily"]))         // every day, all day
        let s = r.engine.status()
        XCTAssertTrue(s.isLocked)
        XCTAssertNil(s.timerRemaining)
        XCTAssertNotNil(s.scheduleEndsIn)                                      // so the lock screen offers "end early"
        let ended = try r.engine.requestEndDowntime()                          // delay is 0 here, so it applies at once
        XCTAssertFalse(ended.isLocked)
    }

    func testFrictionIsAModifierOnAnyLine() {
        func rule(_ line: String) -> ParsedRule? {
            if case .rule(let r) = RuleParser.parseLine(line, defs: [:]) { return r }
            return nil
        }
        XCTAssertEqual(rule("block app:Steam friction")?.friction, true)
        XCTAssertEqual(rule("block app:Steam friction delay 2h")?.friction, true)
        XCTAssertEqual(rule("block app:Steam friction delay 2h")?.delayMinutes, 120)
        XCTAssertEqual(rule("block app:Steam delay 2h friction")?.friction, true)
        XCTAssertEqual(rule("block app:Steam delay 2h friction")?.delayMinutes, 120)
        XCTAssertEqual(rule("unblock app:Steam when 09:00-17:00 friction")?.friction, true)
        XCTAssertEqual(rule("block app:Steam")?.friction, false)
    }

    func testFrictionNeedsAReasonThenAWaitThenASecondAsk() throws {
        let r = try ready(delay: 10)
        let line = "block app:Steam friction"
        let good = "I need Steam for a group project"
        _ = try r.engine.updateRules(RulesUpdate(add: [line]))                    // adding a block is still instant
        XCTAssertThrowsError(try r.engine.updateRules(RulesUpdate(remove: [line])))
        XCTAssertThrowsError(try r.engine.updateRules(RulesUpdate(remove: [line], reasons: [line: "too short"])))
        // first ask: only starts the 60 second cool-off
        XCTAssertThrowsError(try r.engine.updateRules(RulesUpdate(remove: [line], reasons: [line: good]))) { error in
            XCTAssertEqual(error as? EngineError, .frictionWait(60))
        }
        r.time.advance(30)
        r.engine.resyncClock()
        XCTAssertThrowsError(try r.engine.updateRules(RulesUpdate(remove: [line], reasons: [line: good])))   // too soon
        r.time.advance(31)
        r.engine.resyncClock()
        let s = try r.engine.updateRules(RulesUpdate(remove: [line], reasons: [line: good]))                // second ask
        XCTAssertEqual(s.pending.count, 1)                                          // and then the usual delay applies
        let report = r.engine.weeklyReport()
        XCTAssertEqual(report.reasons.count, 1)
        XCTAssertEqual(report.requests.count, 1)
    }

    func testAFrictionAskGoesStaleAfterTenMinutes() throws {
        let r = try ready(delay: 10)
        let line = "block app:Steam friction"
        let good = "I need Steam for a group project"
        _ = try r.engine.updateRules(RulesUpdate(add: [line]))
        XCTAssertThrowsError(try r.engine.updateRules(RulesUpdate(remove: [line], reasons: [line: good])))
        r.time.advance(11 * 60)
        r.engine.resyncClock()
        XCTAssertThrowsError(try r.engine.updateRules(RulesUpdate(remove: [line], reasons: [line: good]))) { error in
            XCTAssertEqual(error as? EngineError, .frictionWait(60))               // starts over
        }
    }

    func testLinesWithoutFrictionNeedNoReason() throws {
        let r = try ready(delay: 10)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block app:Steam"]))
        XCTAssertNoThrow(try r.engine.updateRules(RulesUpdate(remove: ["block app:Steam"])))
    }

    func testWeeklyReportAddsUpDaysAndEvents() {
        let cal = Calendar.current
        let now = Date()
        let yesterday = WeeklyReport.dayKey(cal.date(byAdding: .day, value: -1, to: now)!)
        let lastWeek = WeeklyReport.dayKey(cal.date(byAdding: .day, value: -8, to: now)!)
        let report = WeeklyReport.build(
            now: now,
            usageToday: ["com.apple.safari": UsageEntry(name: "Safari", seconds: 600)],
            history: [yesterday: ["com.apple.safari": UsageEntry(name: "Safari", seconds: 1800),
                                  "com.focuslock.app": UsageEntry(name: "FocusLock", seconds: 5000)],
                      lastWeek: ["com.apple.safari": UsageEntry(name: "Safari", seconds: 3600)]],
            events: [TamperEvent(at: now, kind: "requested", detail: "x"),
                     TamperEvent(at: now, kind: "reason", detail: "because"),
                     TamperEvent(at: now.addingTimeInterval(-10 * 86_400), kind: "requested", detail: "old")])
        XCTAssertEqual(report.totalMinutes, 40, accuracy: 0.01)                    // FocusLock's own time doesn't count
        XCTAssertEqual(report.previousMinutes, 60, accuracy: 0.01)
        XCTAssertEqual(report.apps.first?.name, "Safari")
        XCTAssertEqual(report.days.count, 7)
        XCTAssertEqual(report.requests.count, 1)                                    // the 10-day-old one is out of the week
        XCTAssertEqual(report.reasons.count, 1)
        XCTAssertEqual(report.trackedDays, 2)
        XCTAssertTrue(report.text().contains("Safari"))
    }

    func testASharedLimitCountsTheGroupTogether() {
        let lines = ["group games = app:Steam, app:Discord", "limit group:games 1h"]
        var c = ctx(.app("Discord"))
        c.usageMinutes = { $0 == "Steam" ? 40 : 25 }
        XCTAssertEqual(outcome(lines, c).decision, .block)                         // 65 minutes between them
        c.usageMinutes = { $0 == "Steam" ? 40 : 10 }
        XCTAssertNil(outcome(lines, c).decision)                                   // 50 minutes
        XCTAssertTrue(notRun("limit app:Steam, reddit.com 1h"))                   // websites can't be timed
    }

    func testWifiAndPlaceConditions() {
        let c = ctx(.app("Steam"))
        let wifi = ["block app:Steam when wifi \"Home Net\""]
        XCTAssertNil(outcome(wifi, c).decision)                                    // unknown counts as not matching
        var home = c
        home.wifi = "home net"
        XCTAssertEqual(outcome(wifi, home).decision, .block)
        var here = ctx(.app("Steam"))
        here.coordinate = (51.5072, -0.1276)
        XCTAssertEqual(outcome(["block app:Steam when near 51.5075 -0.1270 200m"], here).decision, .block)
        XCTAssertNil(outcome(["block app:Steam when near 51.6 -0.2 200m"], here).decision)
        XCTAssertNotNil(error("block app:Steam when near 51.5 200m"))
        XCTAssertNotNil(error("block app:Steam when near 95 0 200m"))
    }

    func testGoalsAreInstantAndShowInTheReport() throws {
        XCTAssertEqual(rule("goal app:Steam, app:Discord under 5h")?.goalMinutes, 300)
        XCTAssertNotNil(error("goal app:Steam"))
        XCTAssertNotNil(error("goal reddit.com under 1h"))
        XCTAssertNil(outcome(["goal app:Steam under 1m"], ctx(.app("Steam"), usage: 500)).decision)   // a goal blocks nothing
        let r = try ready(delay: 600)
        _ = try r.engine.updateRules(RulesUpdate(add: ["goal app:Steam under 5h"]))
        let s = try r.engine.updateRules(RulesUpdate(remove: ["goal app:Steam under 5h"]))
        XCTAssertTrue(s.pending.isEmpty)                                           // removing one is instant too
        let report = WeeklyReport.build(
            now: Date(), usageToday: ["com.valve.steam": UsageEntry(name: "Steam", seconds: 6 * 3600)], history: [:], events: [],
            goals: [WeeklyReport.GoalSpec(label: "Steam", apps: ["Steam"], minutes: 300)])
        XCTAssertEqual(report.goals.first?.met, false)
        XCTAssertTrue(report.text().contains("missed"))
    }

    func testWarningsAppearBeforeALimitOrALock() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        var parts = DateComponents()
        parts.year = 2027; parts.month = 1; parts.day = 15; parts.hour = 21; parts.minute = 57
        let now = calendar.date(from: parts)!
        let lines = ["block everything when 22:00-07:00 daily", "limit app:Steam 1h"]
        // SUITE-SPEC.md §10: a limit warns in `upcoming`, a lock starting in `upcomingStarts`, in the spec's words.
        let soon = RuleWarnings.upcoming(lines: lines, usage: { _ in 57 }, now: now, downtimeActive: false, lockActive: false, calendar: calendar)
            + RuleWarnings.upcomingStarts(lines: lines, schedules: [], now: now, calendar: calendar)
        XCTAssertEqual(soon.count, 2)
        XCTAssertTrue(soon.contains { $0.title == "Limit for Steam reached in 3 m" })
        XCTAssertTrue(soon.contains { $0.title == "Locks in 3 m" }, "\(soon.map { $0.title })")
        let quiet = RuleWarnings.upcoming(lines: lines, usage: { _ in 10 }, now: now.addingTimeInterval(-3600), downtimeActive: false, lockActive: false, calendar: calendar)
            + RuleWarnings.upcomingStarts(lines: lines, schedules: [], now: now.addingTimeInterval(-3600), calendar: calendar)
        XCTAssertTrue(quiet.isEmpty)
    }

    func testOldAppEntriesBecomeRules() {
        let app = BlockedApp(bundleID: "com.valve.steam", displayName: "Steam")
        let window = Schedule(name: "Evenings", weekdays: [2, 3], startMinute: 19 * 60, endMinute: 22 * 60)
        let lines = RuleText.lines(for: app, windows: [window])
        XCTAssertEqual(lines, ["block app:com.valve.steam when locked", "block app:com.valve.steam when 19:00-22:00 mon,tue"])
        for line in lines { XCTAssertNotNil(rule(line)) }
        XCTAssertEqual(RuleText.lines(for: BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp"), windows: []),
                       ["block script:yt-dlp when locked"])
    }

    func testGroupsExpandIntoRules() throws {
        let lines = ["group games = app:Steam, app:Discord", "block group:games when weekdays"]
        let rules = RuleParser.parsedRules(lines)
        XCTAssertEqual(rules.count, 1)
        XCTAssertEqual(rules[0].targets, [.app("Steam"), .app("Discord")])
        XCTAssertFalse(RuleChange.addWaits("block group:games", existing: ["group games = app:Steam"]))   // stricter
        XCTAssertTrue(RuleChange.removeWaits("block group:games", existing: lines))                      // removing waits
        XCTAssertTrue(RuleChange.removeWaits("group games = app:Steam, app:Discord", existing: lines))    // so does changing the group
        XCTAssertNotNil(error("block group:nothing"))
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: lines))
        XCTAssertEqual(Set(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }), ["Steam", "Discord"])
    }

    func testTimedBlocksRemoveThemselves() throws {
        let r = try ready(delay: 0)
        let end = r.time.wallNow().addingTimeInterval(30 * 60)
        let line = "block app:Steam when until " + RuleParser.untilFormatter.string(from: end)
        _ = try r.engine.updateRules(RulesUpdate(add: [line]))
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Steam"])
        r.time.advance(31 * 60)
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)
        XCTAssertTrue(r.engine.status().rules.lines.isEmpty)                    // the spent line is gone, no ghost
        XCTAssertTrue(r.engine.status().rules.ghosts.isEmpty)
    }

    func testScriptTargetsBlockCommands() throws {
        XCTAssertEqual(rule("block script:yt-dlp when weekdays")?.targets, [.script("yt-dlp")])
        XCTAssertNotNil(error("block script:yt"))                                  // too short to be safe
        XCTAssertNotNil(error("block script:focuslockd"))
        XCTAssertFalse(RuleChange.addWaits("block script:yt-dlp", existing: []))
        XCTAssertTrue(RuleChange.removeWaits("block script:yt-dlp", existing: ["block script:yt-dlp"]))
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["group tools = script:yt-dlp, script:ffmpeg", "block group:tools"]))
        let blocked = r.engine.enforcementSnapshot().ruleBlockedApps
        XCTAssertEqual(Set(blocked.compactMap { $0.scriptContains }), ["yt-dlp", "ffmpeg"])
    }

    // MARK: - priority, trial, strikes, intent, protect, the block log

    func testTrailingClausesComeInAnyOrder() {
        let r = rule("block app:Steam priority 5 trial 7d friction delay 2h")
        XCTAssertEqual(r?.priority, 5)
        XCTAssertEqual(r?.trialMinutes, 7 * 24 * 60)
        XCTAssertEqual(r?.friction, true)
        XCTAssertEqual(r?.delayMinutes, 120)
        XCTAssertEqual(rule("allow app:Steam delay 1h priority -2")?.priority, -2)
        XCTAssertEqual(rule("block app:Steam trial 12h")?.trialMinutes, 720)
        XCTAssertEqual(rule("block app:Steam trial 1d12h")?.trialMinutes, 36 * 60)
        XCTAssertEqual(rule("block app:Steam")?.priority, 0)
        XCTAssertNotNil(error("block app:Steam priority fast"))
        XCTAssertNotNil(error("block app:Steam trial 0"))
        XCTAssertNotNil(error("block app:Steam trial 200d"))
        XCTAssertNotNil(error("block app:Steam priority 5 when weekdays"))         // it goes at the very end
        XCTAssertNotNil(error("block app:Steam priority 1 priority 2"))
        XCTAssertEqual(RuleParser.trialMinutes(ofLine: "block app:Steam trial 3d"), 3 * 24 * 60)
        XCTAssertNil(RuleParser.trialMinutes(ofLine: "block app:Steam"))
    }

    func testPriorityDecidesBeforeSpecificityAndBlockBeatsAllow() {
        let c = ctx(.app("Steam"))
        XCTAssertEqual(outcome(["block app:Steam", "allow app:Steam"], c).decision, .block)
        XCTAssertEqual(outcome(["block app:Steam", "allow app:Steam priority 5"], c).decision, .allow)
        XCTAssertEqual(outcome(["allow app:Steam", "block app:Steam priority 1"], c).decision, .block)
        XCTAssertEqual(outcome(["block app:Steam priority 2", "allow app:Steam priority 2"], c).decision, .block)
        // a high priority on a site-wide allow still beats a more specific block without priority
        XCTAssertEqual(outcome(["block reddit.com", "allow reddit.com priority 3"], ctx(.site("reddit.com"))).decision, .allow)
        // allowing with a priority is still a loosening, so it waits
        XCTAssertTrue(RuleChange.addWaits("allow app:Steam priority 5", existing: ["block app:Steam"]))
        XCTAssertFalse(RuleChange.addWaits("block app:Steam priority 5", existing: []))
    }

    func testATrialEndsByItselfAndStaysAsAPausedRule() throws {
        let r = try ready(delay: 0)
        let line = "block app:Steam trial 2d"
        _ = try r.engine.updateRules(RulesUpdate(add: [line]))
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Steam"])   // the trial starts here
        r.time.advance(47 * 3600)
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Steam"])   // 47 hours in
        r.time.advance(2 * 3600)
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)                              // 49 hours: over
        XCTAssertTrue(r.engine.status().rules.lines.isEmpty)
        XCTAssertEqual(r.engine.status().rules.ghosts, [line])                                             // paused, not lost
        _ = try r.engine.updateRules(RulesUpdate(add: [line]))                                             // back on, instantly
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Steam"])
    }

    func testStrikesBlockAfterRepeatedAttemptsAndAgeOut() throws {
        XCTAssertEqual(rule("block app:Steam when strikes 3 in 1h")?.when, .strikes(count: 3, withinMinutes: 60))
        XCTAssertEqual(rule("block app:Steam when strikes 2")?.when, .strikes(count: 2, withinMinutes: 60))
        XCTAssertNotNil(error("block app:Steam when strikes"))
        XCTAssertNotNil(error("block app:Steam when strikes 3 in"))
        XCTAssertNotNil(error("lock strikes 3"))                                    // not places or strikes

        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block app:Steam when strikes 3 in 1h"]))
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)
        for _ in 0..<3 {
            r.time.advance(25)                                                       // attempts less than 20 s apart are one
            r.engine.recordBlockAttempt(name: "Steam")
        }
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Steam"])
        r.time.advance(25)
        r.engine.recordBlockAttempt(name: "Steam")                                   // made by the strikes rule: not a new strike
        let log = r.engine.blockLogView()
        XCTAssertEqual(log.recent.first?.countsAsStrike, false)
        XCTAssertTrue(log.recent.first?.rule?.contains("strikes") ?? false)
        r.time.advance(61 * 60)
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)        // the three have aged out
    }

    func testIntentAsksFirstThenOpensASessionThatEnds() throws {
        XCTAssertEqual(rule("intent app:Discord")?.isIntent, true)
        XCTAssertTrue(notRun("intent reddit.com"))
        XCTAssertNotNil(error("intent"))
        XCTAssertFalse(RuleChange.addWaits("intent app:Discord", existing: []))      // stricter, so instant
        XCTAssertTrue(RuleChange.removeWaits("intent app:Discord", existing: ["intent app:Discord"]))

        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["intent app:Discord"]))
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Discord"])
        r.engine.recordBlockAttempt(name: "Discord")
        var view = r.engine.intentView()
        XCTAssertEqual(view.prompts.map { $0.spec }, ["Discord"])
        XCTAssertEqual(view.prompts.first?.expired, false)

        XCTAssertThrowsError(try r.engine.startIntent(spec: "Slack", purpose: "A specific task", minutes: 10))   // no rule for it
        XCTAssertThrowsError(try r.engine.startIntent(spec: "Discord", purpose: "A specific task", minutes: 0))
        try r.engine.startIntent(spec: "Discord", purpose: "Look something up", minutes: 10)
        XCTAssertTrue(r.engine.enforcementSnapshot().ruleBlockedApps.isEmpty)        // let in for ten minutes
        XCTAssertThrowsError(try r.engine.startIntent(spec: "Discord", purpose: "Look something up", minutes: 30))   // nobody asked
        view = r.engine.intentView()
        XCTAssertTrue(view.prompts.isEmpty)
        XCTAssertEqual(view.sessions.map { $0.spec }, ["Discord"])

        let report = r.engine.weeklyReport()
        XCTAssertEqual(report.intents.first?.app, "Discord")
        XCTAssertEqual(report.intents.first?.minutes, 10)
        XCTAssertEqual(report.intents.first?.purposes["Look something up"], 1)
        XCTAssertTrue(report.text().contains("intent sessions"))

        r.time.advance(11 * 60)
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Discord"])      // time is up
        r.engine.recordBlockAttempt(name: "Discord")
        XCTAssertEqual(r.engine.intentView().prompts.first?.expired, true)
    }

    func testAPlainBlockBeatsAnIntentPrompt() {
        let c = ctx(.app("Discord"))
        XCTAssertEqual(outcome(["intent app:Discord"], c).intent, true)
        XCTAssertEqual(outcome(["intent app:Discord", "block app:Discord"], c).intent, false)
        var open = c
        open.intentOpen = true
        XCTAssertNil(outcome(["intent app:Discord"], open).decision)
        XCTAssertEqual(outcome(["intent app:Discord", "block app:Discord"], open).decision, .block)
    }

    func testProtectLinesNameAppsAndBlockNothing() throws {
        XCTAssertEqual(rule("protect app:Firefox")?.isProtect, true)
        XCTAssertTrue(notRun("protect reddit.com"))
        XCTAssertTrue(notRun("protect app:FocusLock"))
        XCTAssertNotNil(error("protect app:Firefox when weekdays"))
        XCTAssertNotNil(error("protect"))
        XCTAssertNil(outcome(["protect app:Firefox"], ctx(.app("Firefox"))).decision)
        XCTAssertFalse(RuleChange.addWaits("protect app:Firefox", existing: []))
        XCTAssertTrue(RuleChange.removeWaits("protect app:Firefox", existing: ["protect app:Firefox"]))

        let r = try ready(delay: 600)
        _ = try r.engine.updateRules(RulesUpdate(add: ["protect app:Firefox"]))
        var snapshot = r.engine.enforcementSnapshot()
        XCTAssertEqual(snapshot.protectedSpecs, ["Firefox"])
        XCTAssertTrue(snapshot.ruleBlockedApps.isEmpty)
        r.engine.recordProtectedPaths(["/Applications/Firefox.app"])
        snapshot = r.engine.enforcementSnapshot()
        XCTAssertEqual(snapshot.protectedPaths, ["/Applications/Firefox.app"])
        let s = try r.engine.updateRules(RulesUpdate(remove: ["protect app:Firefox"]))
        XCTAssertEqual(s.pending.count, 1)                                          // taking it off waits the Rules delay
        XCTAssertEqual(r.engine.enforcementSnapshot().protectedSpecs, ["Firefox"])
    }

    func testTheAppLocatorFindsABundleByNameOrBundleID() throws {
        let root = NSTemporaryDirectory() + "focuslock-apps-" + UUID().uuidString
        let bundle = root + "/Some Browser.app"
        try FileManager.default.createDirectory(atPath: bundle + "/Contents", withIntermediateDirectories: true)
        let plist: [String: Any] = ["CFBundleIdentifier": "org.example.somebrowser"]
        _ = (plist as NSDictionary).write(toFile: bundle + "/Contents/Info.plist", atomically: true)
        defer { try? FileManager.default.removeItem(atPath: root) }
        XCTAssertEqual(AppLocator.find("some browser", roots: [root]), bundle)
        XCTAssertEqual(AppLocator.find("Some Browser.app", roots: [root]), bundle)
        XCTAssertEqual(AppLocator.find("org.example.somebrowser", roots: [root]), bundle)
        XCTAssertNil(AppLocator.find("some", roots: [root]))                        // nothing is guessed
        XCTAssertNil(AppLocator.find("Other", roots: [root]))
    }

    func testTheBlockLogSaysWhy() throws {
        let r = try ready(delay: 0)
        try r.startLockedTimer()
        _ = try r.engine.updateRules(RulesUpdate(add: ["block app:Steam when locked"]))
        XCTAssertEqual(r.engine.enforcementSnapshot().ruleBlockedApps.map { $0.displayName }, ["Steam"])
        r.engine.recordBlockAttempt(name: "Steam")
        let log = r.engine.blockLogView()
        XCTAssertEqual(log.recent.count, 1)
        XCTAssertEqual(log.recent.first?.name, "Steam")
        XCTAssertTrue(log.recent.first?.why.contains("Block Steam") ?? false)
        XCTAssertEqual(log.recent.first?.rule, "block app:Steam when locked")
        XCTAssertTrue(log.now.contains { $0.name == "Steam" && $0.rule == "block app:Steam when locked" })
        r.time.advance(5)
        r.engine.recordBlockAttempt(name: "Steam")                                   // too soon after: not written twice
        XCTAssertEqual(r.engine.blockLogView().recent.count, 1)
        XCTAssertTrue(log.text().contains("Blocked right now"))
    }

    func testTheTimeZoneOnlyChangesAfterADay() throws {
        let saved = NSTimeZone.default
        defer { NSTimeZone.default = saved }
        let r = try ready(delay: 0)
        var zone = "Europe/London"
        r.engine.systemZoneID = { zone }
        r.engine.applyPinnedTimeZone()
        XCTAssertEqual(r.engine.pinnedTimeZoneID(), "Europe/London")
        zone = "Pacific/Auckland"                                   // the Mac is moved to another zone
        r.engine.applyPinnedTimeZone()
        r.time.advance(3600)
        r.engine.applyPinnedTimeZone()
        XCTAssertEqual(r.engine.pinnedTimeZoneID(), "Europe/London")  // an hour later: still the old zone
        r.time.advance(24 * 3600)
        r.engine.applyPinnedTimeZone()
        XCTAssertEqual(r.engine.pinnedTimeZoneID(), "Pacific/Auckland")
    }

    func testTheAppHasToKeepSayingItIsAlive() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["limit app:Steam 1h"]))
        XCTAssertTrue(r.engine.enforcementSnapshot().usageReporterAlive)
        r.time.advance(120)
        r.engine.resyncClock()
        XCTAssertFalse(r.engine.enforcementSnapshot().usageReporterAlive)
        r.engine.recordUsage(bundleID: "", name: "", seconds: 0)
        XCTAssertTrue(r.engine.enforcementSnapshot().usageReporterAlive)
    }

    func testHostsLinesCoverCommonSubdomains() {
        let text = HostsFile.render(existing: "", domains: ["reddit.com"])
        for host in ["reddit.com", "www.reddit.com", "m.reddit.com", "old.reddit.com"] {
            XCTAssertTrue(text.contains(host), host)
        }
    }

    func testTheHistoryRecordsChangesAndUndoPutsThemBack() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block app:Steam", "block reddit.com"]))
        _ = try r.engine.updateRules(RulesUpdate(remove: ["block reddit.com"]))
        let history = r.engine.ruleHistory()
        XCTAssertEqual(history.count, 2)
        XCTAssertEqual(history[0].removed, ["block reddit.com"])         // newest first
        XCTAssertEqual(history[1].added, ["block app:Steam", "block reddit.com"])
        _ = try r.engine.undoRuleChange(id: history[0].id)               // putting a block back is stricter, so instant
        XCTAssertTrue(r.engine.status().rules.lines.contains("block reddit.com"))
        XCTAssertThrowsError(try r.engine.undoRuleChange(id: history[0].id))     // only once
        XCTAssertThrowsError(try r.engine.undoRuleChange(id: UUID()))
    }

    func testUndoingAnAdditionOfABlockWaitsTheDelay() throws {
        let r = try ready(delay: 600)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block app:Steam"]))
        let entry = r.engine.ruleHistory()[0]
        let status = try r.engine.undoRuleChange(id: entry.id)
        XCTAssertTrue(status.rules.lines.contains("block app:Steam"))    // removing a block is looser: it waits
        XCTAssertEqual(status.pending.count, 1)
    }

    func testAPartnerPasswordGuardsEveryLoosening() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block app:Steam"]))
        try r.engine.setPartnerPassword("secret", email: "friend@example.com", current: "")
        XCTAssertThrowsError(try r.engine.setPartnerPassword("other", email: nil, current: "wrong"))
        XCTAssertThrowsError(try r.engine.setPartnerPassword("abc", email: nil, current: "secret"))      // too short
        let status = try r.engine.updateRules(RulesUpdate(remove: ["block app:Steam"]))
        XCTAssertTrue(status.rules.lines.contains("block app:Steam"))    // the delay is 0, but the partner hasn't said yes
        let waiting = r.engine.partnerInfo().waitingForPartner
        XCTAssertEqual(waiting.count, 1)
        XCTAssertThrowsError(try r.engine.approvePending(id: waiting[0].id, password: "nope"))
        try r.engine.approvePending(id: waiting[0].id, password: "secret")
        XCTAssertFalse(r.engine.status().rules.lines.contains("block app:Steam"))
        XCTAssertThrowsError(try r.engine.removePartnerPassword(current: "nope"))
        try r.engine.removePartnerPassword(current: "secret")
        XCTAssertFalse(r.engine.partnerInfo().isSet)
    }

    func testForgettingThePartnerPasswordTakesAWeek() throws {
        let r = try ready(delay: 0)
        try r.engine.setPartnerPassword("secret", email: nil, current: "")
        try r.engine.forgotPartnerPassword()
        r.time.advance(6 * 86_400)
        r.engine.resyncClock()
        _ = r.engine.status()
        XCTAssertTrue(r.engine.partnerInfo().isSet)
        r.time.advance(2 * 86_400)
        r.engine.resyncClock()
        _ = r.engine.status()
        XCTAssertFalse(r.engine.partnerInfo().isSet)
    }

    func testTheLocalModelStandsInForAnAPIKey() throws {
        let local = LocalModel(host: "http://localhost:11434", model: "llama3.2")
        XCTAssertEqual(LocalModel(credential: local.credential), local)
        XCTAssertNil(LocalModel(credential: "sk-ant-not-local"))
        let spare = LocalModel(host: "http://localhost:11434", model: "llama3.2", fallbackKey: "sk-ant-x")
        XCTAssertEqual(LocalModel(credential: spare.credential), spare)
        let first = LocalModel(host: "http://localhost:11434", model: "llama3.2", first: true)
        XCTAssertEqual(LocalModel(credential: first.credential), first)
        let r = try ready(delay: 600)
        XCTAssertFalse(r.engine.status().aiHasKey)
        XCTAssertThrowsError(try r.engine.configureLocalAI(enabled: true, host: "not a url", model: "llama3.2"))
        XCTAssertThrowsError(try r.engine.configureLocalAI(enabled: true, host: "http://localhost:11434", model: ""))
        try r.engine.configureLocalAI(enabled: true, host: "http://localhost:11434/", model: "llama3.2")
        XCTAssertTrue(r.engine.status().aiHasKey)
        XCTAssertEqual(r.engine.localAISettings().host, "http://localhost:11434")
        try r.engine.configureLocalAI(enabled: false, host: "http://localhost:11434", model: "llama3.2")
        XCTAssertTrue(r.engine.status().aiHasKey)                         // switching it off waits the AI delay
        XCTAssertEqual(r.engine.status().pending.count, 1)
    }

    func testImportingFromTheExtensionGivesPlainRuleLines() {
        let json = """
        {"blockedSites": ["reddit.com", "https://www.youtube.com/watch?v=1", "*.tiktok.com"],
         "apiKey": "sk-ant-should-never-be-read", "rules": "block app:Steam\\nbogus nonsense line"}
        """
        let result = ExtensionImport.parse(json)
        XCTAssertTrue(result.lines.contains("block reddit.com"))
        XCTAssertTrue(result.lines.contains("block youtube.com"))
        XCTAssertTrue(result.lines.contains("block tiktok.com"))
        XCTAssertTrue(result.lines.contains("block app:Steam"))
        XCTAssertEqual(result.skipped.count, 1)
        XCTAssertFalse(result.lines.joined().contains("sk-ant"))

        let text = ExtensionImport.parse("# my list\nfacebook.com\nreddit.com // time sink\n", existing: ["block reddit.com"])
        XCTAssertEqual(text.lines, ["block facebook.com"])               // already there is left out
    }

    private func sharedFile(version: Int = 1, at: String = "2026-12-15T13:30:00.000Z", sites: [String] = ["reddit.com"]) -> Data {
        let blocks = sites.map { "{\"site\": \"\($0)\"}" }.joined(separator: ",")
        let json = """
        {"format":"focus-rules","version":\(version),"generatedAt":"\(at)","block":[\(blocks),{"site":"instagram.com","path":"/reels"},{"nonsense":1}],
         "limit":[{"site":"youtube.com","minutes":60,"per":"day"}],
         "downtime":[{"from":"23:00","to":"07:00"},{"from":"25:00","to":"07:00"}],
         "apps":{"android":[{"package":"com.instagram.android","action":"block"}],"mac":[{"bundleId":"com.apple.Safari","action":"block"},{"bundleId":"nodots","action":"block"}]}}
        """
        return Data(json.utf8)
    }

    func testTheSharedFileIsReadAndEveryEntryChecked() throws {
        let parsed = try FocusRulesFile.parse(sharedFile())
        XCTAssertEqual(parsed.lines, ["block reddit.com", "block everything when 23:00-07:00 daily", "block app:com.apple.Safari"])
        XCTAssertGreaterThanOrEqual(parsed.skipped.count, 5)      // the path rule, the limit, the odd entry, bad time, bad bundle id
        XCTAssertThrowsError(try FocusRulesFile.parse(sharedFile(version: 2)))
        XCTAssertThrowsError(try FocusRulesFile.parse(Data("{\"format\":\"other\",\"version\":1}".utf8)))
        XCTAssertThrowsError(try FocusRulesFile.parse(Data("not json".utf8)))
    }

    func testAFileOnlyTakesOutWhatItBroughtAndTakingItOutWaits() throws {
        let r = try ready(delay: 600)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block app:com.apple.Safari"]))      // mine, not the file's
        var outcome = try r.engine.importSharedRules(sharedFile())
        XCTAssertEqual(outcome.added, ["block reddit.com", "block everything when 23:00-07:00 daily"])
        XCTAssertTrue(r.engine.status().rules.lines.contains("block reddit.com"))

        outcome = try r.engine.importSharedRules(sharedFile(at: "2026-12-16T09:00:00.000Z", sites: ["tiktok.com"]))
        XCTAssertEqual(outcome.added, ["block tiktok.com"])
        XCTAssertEqual(outcome.waiting, ["block reddit.com"])
        var status = r.engine.status()
        XCTAssertTrue(status.rules.lines.contains("block reddit.com"))        // still blocked while it waits
        XCTAssertEqual(status.pending.count, 1)
        XCTAssertTrue(status.rules.lines.contains("block app:com.apple.Safari"))
        r.time.advance(601)
        r.engine.resyncClock()
        status = r.engine.status()
        XCTAssertFalse(status.rules.lines.contains("block reddit.com"))
        XCTAssertTrue(status.rules.lines.contains("block app:com.apple.Safari"))      // never the file's to remove
        XCTAssertThrowsError(try r.engine.importSharedRules(sharedFile(at: "2026-12-01T00:00:00.000Z")))   // older file
    }

    func testExportKeepsOtherProgramsEntriesAndAddsOurs() throws {
        let existing = """
        {"format":"focus-rules","version":1,"generatedAt":"2026-12-01T00:00:00.000Z","generatedBy":"focus-filter-suite",
         "block":[{"site":"instagram.com","path":"/reels"}],"limit":[{"site":"youtube.com","minutes":60,"per":"day"}],
         "downtime":[],"apps":{"android":[{"package":"com.instagram.android","action":"block"}]},"skipped":3}
        """
        let data = FocusRulesFile.export(lines: ["block reddit.com", "block app:com.apple.Safari", "block everything when 23:00-07:00 daily", "limit app:Steam 1h"],
                                         merging: Data(existing.utf8), now: Date())
        let object = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        XCTAssertEqual(object["format"] as? String, "focus-rules")
        let blocks = try XCTUnwrap(object["block"] as? [[String: Any]])
        XCTAssertEqual(blocks.compactMap { $0["site"] as? String }, ["instagram.com", "reddit.com"])
        XCTAssertEqual((object["limit"] as? [Any])?.count, 1)
        XCTAssertEqual((object["downtime"] as? [[String: Any]])?.first?["from"] as? String, "23:00")
        let apps = try XCTUnwrap(object["apps"] as? [String: Any])
        XCTAssertEqual((apps["android"] as? [Any])?.count, 1)
        XCTAssertEqual((apps["mac"] as? [[String: Any]])?.first?["bundleId"] as? String, "com.apple.Safari")
        XCTAssertNotEqual(object["generatedAt"] as? String, "2026-12-01T00:00:00.000Z")
        // What we write we can read back.
        XCTAssertTrue(try FocusRulesFile.parse(data).lines.contains("block reddit.com"))
    }
}

extension RulesTests {
    func testQuietLinesParseAndAreRestricting() {
        guard case .rule(let rule) = RuleParser.parseLine("quiet 23:00-07:00 daily") else { return XCTFail("did not parse") }
        XCTAssertEqual(rule.quiet, QuietSpec(blocksLoosening: true, pausesDelays: true))
        guard case .rule(let lockOnly) = RuleParser.parseLine("quiet 23:00-07:00 daily nopause") else { return XCTFail() }
        XCTAssertEqual(lockOnly.quiet, QuietSpec(blocksLoosening: true, pausesDelays: false))
        XCTAssertFalse(RuleChange.addWaits("quiet 23:00-07:00 daily", existing: []))
        XCTAssertTrue(RuleChange.removeWaits("quiet 23:00-07:00 daily", existing: ["quiet 23:00-07:00 daily"]))
        if case .error = RuleParser.parseLine("quiet") {} else { XCTFail("needs times") }
        if case .error = RuleParser.parseLine("quiet 23:00-07:00 nolock nopause") {} else { XCTFail("does nothing") }
        if case .error = RuleParser.parseLine("quiet when usage app:Steam over 1h") {} else { XCTFail("clock only") }
    }

    func testNothingLoosensAndWaitsPauseInsideQuietHours() throws {
        // The fake clock starts at 08:00 UTC on a Friday.
        let r = try ready(delay: 600)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block reddit.com", "quiet 09:00-10:00 daily"]))
        r.time.advance(58 * 60)                                                      // 08:58, not quiet yet
        _ = r.engine.status()
        _ = try r.engine.updateRules(RulesUpdate(remove: ["block reddit.com"]))      // queued, due in 10 minutes
        XCTAssertEqual(r.engine.status().pending.count, 1)

        r.time.advance(180)                                                          // 09:01, quiet hours
        let during = try XCTUnwrap(r.engine.status().pending.first)
        XCTAssertEqual(during.remaining, 600, accuracy: 2)                           // the wait stood still
        XCTAssertThrowsError(try r.engine.updateRules(RulesUpdate(remove: ["quiet 09:00-10:00 daily"])))
        XCTAssertThrowsError(try r.engine.updateRules(RulesUpdate(add: ["unblock reddit.com when weekends"])))
        _ = try r.engine.updateRules(RulesUpdate(add: ["block app:Steam"]))          // stricter still works
        XCTAssertTrue(r.engine.status().curfew.enabled)
        XCTAssertNotNil(r.engine.status().curfewEndsIn)

        r.time.advance(3000)                                                         // 09:51, still quiet
        XCTAssertEqual(try XCTUnwrap(r.engine.status().pending.first).remaining, 600, accuracy: 2)
        r.time.advance(600)                                                          // 10:01, quiet is over: the wait counts again
        _ = r.engine.status()
    }
}
