import XCTest
@testable import FocusLockCore

/// SUITE-SPEC.md §10 (part 3).
final class SuitePart3Tests: XCTestCase {
    func testADefineFromAnotherDeviceKeepsItsWhenLines() {
        let lines = ["define onpower = charging", "block reddit.com when onpower", "define plugged = onpower and weekdays",
                     "allow youtube.com when plugged", "block x.com when weekdays"]
        let parsed = RuleParser.parseAll(lines)
        for (line, p) in zip(lines.prefix(4), parsed) {
            guard case .elsewhere(let other) = p else { return XCTFail("\(line) -> \(p)") }
            XCTAssertTrue(other.label.hasPrefix("Not on this device."))
        }
        if case .elsewhere(let other) = parsed[1] { XCTAssertTrue(other.why.contains("onpower"), other.why) }
        // Only the Mac's own line runs.
        XCTAssertEqual(RuleParser.parsedRules(lines).map { $0.text }, ["block x.com when weekdays"])
        // They still wait like their action: removing the block waits, adding the allow waits.
        XCTAssertTrue(RuleChange.removeWaits(lines[1], existing: lines))
        XCTAssertTrue(RuleChange.addWaits("allow reddit.com when onpower", existing: Array(lines.prefix(1))))
        // A name defined nowhere is still an error.
        if case .error = RuleParser.parseLine("block reddit.com when unplugged") {} else { XCTFail("not refused") }
    }

    // MARK: Browsers

    func testEachChromiumBrowserHasItsOwnFamilyAndSecret() {
        XCTAssertEqual(ChromiumPolicy.browser(forApp: "Google Chrome")?.family, .chrome)
        XCTAssertEqual(ChromiumPolicy.browser(forApp: "Microsoft Edge")?.family, .edge)
        XCTAssertEqual(ChromiumPolicy.browser(forApp: "Brave Browser")?.family, .otherChromium)
        // Chrome keeps the old raw value, so its saved state and learned flag carry over.
        XCTAssertEqual(HeartbeatFamily.chrome.rawValue, "chromium")
        let secrets: [HeartbeatFamily: String] = [.firefox: "f", .zen: "z", .chrome: "c", .edge: "e", .otherChromium: "o"]
        let edgeBeat = LocalAPI.parse(Data("POST /beat?s=e HTTP/1.1\r\nContent-Length: 0\r\n\r\n".utf8))!
        XCTAssertEqual(LocalAPI.family(of: edgeBeat, secrets: secrets), .edge)
    }

    func testABrowserIsProtectedOnlyWhileItsExtensionAnswers() throws {
        func b(_ watched: Bool, _ ago: Double?, running: Bool, set: Bool = true, installed: Bool = true) -> BrowserHealth {
            BrowserHealth(name: "Chrome", watched: watched, secondsSinceCheckIn: ago, family: .chrome, installed: installed, running: running, extensionSet: set)
        }
        XCTAssertEqual(b(true, 20, running: true).state, .protected)
        XCTAssertEqual(b(true, nil, running: false).state, .guarded)
        XCTAssertEqual(b(true, 200, running: true).state, .notAnswering)
        XCTAssertEqual(b(false, nil, running: true).state, .notWatchedYet)
        XCTAssertEqual(b(false, nil, running: true, set: false).state, .noExtension)
        XCTAssertEqual(b(false, nil, running: false, installed: false).state, .notInstalled)
        // Edge answering doesn't make a Chrome without the extension fine: each has its own beat.
        let edge = BrowserHealth(name: "Edge", watched: true, secondsSinceCheckIn: 5, family: .edge, installed: true, running: true, extensionSet: true)
        XCTAssertEqual(BrowserCheck.level([edge, b(true, nil, running: true)]), "warn")
        XCTAssertEqual(BrowserCheck.level([edge, b(true, nil, running: false)]), "ok")
        // An open browser that isn't protected yet is a warning on the device file too.
        XCTAssertEqual(BrowserCheck.level([b(false, nil, running: true)]), "warn")
        // The health panel shows a row for each installed one.
        let status = try Rig().engine.status()
        let rows = HealthChecks.rows(status: status, health: ProtectionHealth(browsers: [edge, b(true, 200, running: true)]), accessibility: true)
        XCTAssertEqual(rows.first { $0.id == "browser-Chrome" }?.level, .problem)
        XCTAssertEqual(rows.first { $0.id == "browser-Edge" }?.level, .good)
    }

    // MARK: Icons

    func testTheGeneratedIconsMatchDesignIcons() throws {
        let folder = SuiteRuleCasesTests.folder.deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("design/icons")
        let files = try FileManager.default.contentsOfDirectory(atPath: folder.path).filter { $0.hasSuffix(".svg") }
        XCTAssertEqual(Set(files.map { String($0.dropLast(4)) }), Set(SuiteIconData.svg.keys), "run swift scripts/make-icons.swift")
        for file in files {
            let text = try String(contentsOf: folder.appendingPathComponent(file), encoding: .utf8)
            let stored = SuiteIconData.svg[String(file.dropLast(4))] ?? ""
            XCTAssertEqual(stored.trimmingCharacters(in: .whitespacesAndNewlines), text.trimmingCharacters(in: .whitespacesAndNewlines), "\(file) changed: run swift scripts/make-icons.swift")
        }
        for (name, text) in SuiteIconData.svg {
            guard let icon = SuiteIcon.read(svg: text) else { XCTFail("\(name) can't be read"); continue }
            for d in icon.paths { XCTAssertNotNil(SVGPath.parse(d), "\(name): \(d)") }
        }
        // Every tab, rule kind and device kind the Mac draws has a file.
        let used = ["Today", "Rules", "Protection", "History", "Settings"].map(SuiteIconName.tab)
            + ["Block", "Allow", "Limit", "Downtime", "Lock", "Ask why first", "No loosening", "session"].map(SuiteIconName.ruleKind)
            + ["mac", "android", "chrome", "edge", "firefox", "zen"].map(SuiteIconName.device)
        for name in used { XCTAssertNotNil(SuiteIconData.svg[name], name) }
    }

    func testSVGArcsAndRelativeSteps() throws {
        // A half circle from (3,12) to (21,12) ends where it should; relative h and v add up.
        let segments = try XCTUnwrap(SVGPath.parse("M3,12a9,9 0 1,0 18,0h-2v3z"))
        guard case .move(let start) = segments.first else { return XCTFail() }
        XCTAssertEqual(start, SVGPath.Point(3, 12))
        let arcEnd = segments.compactMap { if case .cubic(_, _, let p) = $0 { return p }; return nil }.last!
        XCTAssertEqual(arcEnd.x, 21, accuracy: 1e-9); XCTAssertEqual(arcEnd.y, 12, accuracy: 1e-9)
        XCTAssertTrue(segments.contains(.line(SVGPath.Point(19, 12))))
        XCTAssertTrue(segments.contains(.line(SVGPath.Point(19, 15))))
        XCTAssertEqual(segments.last, .close)
        // Sweep 0 from (3,12) to (21,12) goes below the line in SVG's y-down space: the middle point is at y = 21.
        let mids = segments.compactMap { if case .cubic(_, _, let p) = $0 { return p }; return nil }
        XCTAssertTrue(mids.contains { abs($0.y - 21) < 1e-6 && abs($0.x - 12) < 1e-6 }, "\(mids)")
        XCTAssertNil(SVGPath.parse("M3,12 q"))
    }

    // MARK: Sessions: breaks and calendar

    private func ready() throws -> Rig {
        let r = try Rig(delay: 600)
        r.engine.resyncClock()
        return r
    }

    func testBreakEveryParsesAndPausesTheSessionsBlocks() throws {
        guard case .rule(let rule) = RuleParser.parseLine("session deep 50m break 5m every 20m block reddit.com") else { return XCTFail("refused") }
        XCTAssertEqual(rule.session?.breakMinutes, 5)
        XCTAssertEqual(rule.session?.breakEvery, 20)
        XCTAssertEqual(rule.session?.strict, false)
        if case .error = RuleParser.parseLine("session deep 50m break 90m every 20m") {} else { XCTFail("a 90 m break") }
        if case .error = RuleParser.parseLine("session deep 50m break 5m every 2m") {} else { XCTFail("every 2 m") }
        if case .error = RuleParser.parseLine("session deep 50m break 5m") {} else { XCTFail("the one break a day still needs strict") }

        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["session deep 50m strict break 5m every 20m block reddit.com"]))
        try r.engine.startFocusSession("deep")
        XCTAssertEqual(Set(r.engine.activeSessionsLocked().keys), ["deep"])
        r.time.advance(21 * 60)
        // On a break: its blocks pause, the session still runs, and the strict lock still refuses loosening.
        XCTAssertTrue(r.engine.activeSessionsLocked().isEmpty)
        let view = try XCTUnwrap(r.engine.status().focusSessions?.first)
        XCTAssertNotNil(view.endsAt)
        XCTAssertNotNil(view.breakUntil)
        XCTAssertThrowsError(try r.engine.endFocusSession("deep"))
        XCTAssertNotNil(r.engine.strictSessionEndsLocked())
        r.time.advance(5 * 60)
        XCTAssertEqual(Set(r.engine.activeSessionsLocked().keys), ["deep"])
    }

    func testACalendarSessionRunsWithItsEvent() throws {
        if case .rule(let rule) = RuleParser.parseLine("session study when calendar \"Study\" block reddit.com") {
            XCTAssertEqual(rule.session?.calendar, CalendarMatch(word: "Study"))
            XCTAssertEqual(rule.session?.lengthGiven, false)
        } else { XCTFail("refused") }
        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["session study when calendar \"Study\" block reddit.com"]))
        let now = r.engine.status().now ?? r.time.real
        let event = CalendarEventInfo(title: "Maths study group", start: now.addingTimeInterval(-60), end: now.addingTimeInterval(3600))
        r.engine.reportEnvironment(EnvironmentReport(events: [event, CalendarEventInfo(title: "Lunch", start: now, end: now.addingTimeInterval(600))]))
        var view = try XCTUnwrap(r.engine.status().focusSessions?.first)
        XCTAssertEqual(view.fromCalendar, true)
        XCTAssertEqual(view.endsAt.map { Int($0.timeIntervalSince(now)) }, 3600)
        // The event is cut short: the session ends with it.
        r.time.advance(600)
        r.engine.reportEnvironment(EnvironmentReport(events: []))
        view = try XCTUnwrap(r.engine.status().focusSessions?.first)
        XCTAssertNil(view.endsAt)
        // It doesn't start again for the same event, and can't be started by hand without a length.
        r.engine.reportEnvironment(EnvironmentReport(events: [event]))
        XCTAssertNil(r.engine.status().focusSessions?.first?.endsAt)
        XCTAssertThrowsError(try r.engine.startFocusSession("study"))
    }

    func testACalendarEventNeverShortensASessionStartedByHand() throws {
        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["session deep 50m when calendar block reddit.com"]))
        let now = r.engine.status().now ?? r.time.real
        r.engine.reportEnvironment(EnvironmentReport(events: [CalendarEventInfo(title: "Anything", start: now, end: now.addingTimeInterval(1200))]))
        XCTAssertEqual(r.engine.status().focusSessions?.first?.endsAt.map { Int($0.timeIntervalSince(now)) }, 1200)  // event shorter than 50 m
        try r.engine.startFocusSession("deep")                     // by hand: the full 50 m, kept even if the event ends
        r.engine.reportEnvironment(EnvironmentReport(events: []))
        XCTAssertEqual(r.engine.status().focusSessions?.first?.endsAt.map { Int($0.timeIntervalSince(now)) }, 3000)
        // No calendar report (no access): a running session keeps its end.
        r.engine.reportEnvironment(EnvironmentReport(events: nil))
        XCTAssertNotNil(r.engine.status().focusSessions?.first?.endsAt)
    }

    func testDeletingTheEventDoesNotEndAStrictCalendarSession() throws {
        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["session exam 2h strict when calendar \"Exam\" block reddit.com"]))
        let now = r.engine.status().now ?? r.time.real
        r.engine.reportEnvironment(EnvironmentReport(events: [CalendarEventInfo(title: "Exam revision", start: now, end: now.addingTimeInterval(3600))]))
        XCTAssertEqual(r.engine.status().focusSessions?.first?.endsAt.map { Int($0.timeIntervalSince(now)) }, 3600)
        r.time.advance(60)
        r.engine.reportEnvironment(EnvironmentReport(events: []))   // the event is deleted
        XCTAssertEqual(r.engine.status().focusSessions?.first?.endsAt.map { Int($0.timeIntervalSince(now)) }, 3600)
    }

    // MARK: Warnings

    func testWarningsUseTheSpecsTimingAndWords() {
        var utc = Calendar(identifier: .gregorian); utc.timeZone = TimeZone(identifier: "UTC")!
        func at(_ h: Int, _ m: Int) -> Date { utc.date(from: DateComponents(year: 2026, month: 12, day: 19, hour: h, minute: m))! }
        XCTAssertEqual(RuleWarnings.leads, [10, 1])
        // Ten minutes and one minute before; nothing at 11.
        let lock = ["block everything when 22:00-23:00 daily"]
        XCTAssertEqual(RuleWarnings.upcomingStarts(lines: ["lock 22:00-23:00"], schedules: [], now: at(21, 50), calendar: utc).map { $0.title }, ["No loosening in 10 m"])
        XCTAssertEqual(RuleWarnings.upcomingStarts(lines: lock, schedules: [], now: at(21, 50), calendar: utc).map { $0.title }, ["Locks in 10 m"])
        XCTAssertEqual(RuleWarnings.upcomingStarts(lines: lock, schedules: [], now: at(21, 59), calendar: utc).map { $0.title }, ["Locks in 1 m"])
        XCTAssertTrue(RuleWarnings.upcomingStarts(lines: lock, schedules: [], now: at(21, 49), calendar: utc).isEmpty)
        XCTAssertEqual(RuleWarnings.upcomingStarts(lines: lock, schedules: [], now: at(22, 59), calendar: utc).map { $0.title }, ["Unlocks in 1 m"])
        // Downtime starts and ends.
        let down = ["downtime 22:00-07:00 daily"]
        XCTAssertEqual(RuleWarnings.upcomingStarts(lines: down, schedules: [], now: at(21, 59), calendar: utc).map { $0.title }, ["Downtime in 1 m"])
        XCTAssertEqual(RuleWarnings.upcomingStarts(lines: down, schedules: [], now: at(6, 50), calendar: utc).map { $0.title }, ["Downtime ends in 10 m"])
        // A limit.
        let limit = RuleWarnings.upcoming(lines: ["limit app:reddit.com 30m"], usage: { _ in 29.5 }, now: at(12, 0), downtimeActive: false, lockActive: false, calendar: utc)
        XCTAssertEqual(limit.map { $0.title }, ["Limit for reddit.com reached in 1 m"])
        XCTAssertTrue(limit[0].key.hasSuffix(":1"))
        // The 10 m and 1 m warnings have different keys, so each shows once.
        let ten = RuleWarnings.upcoming(lines: ["limit app:Steam 30m"], usage: { _ in 22 }, now: at(12, 0), downtimeActive: false, lockActive: false, calendar: utc)
        XCTAssertEqual(ten.first?.title, "Limit for Steam reached in 8 m")
        XCTAssertNotEqual(ten.first?.key, RuleWarnings.upcoming(lines: ["limit app:Steam 30m"], usage: { _ in 29.2 }, now: at(12, 0), downtimeActive: false, lockActive: false, calendar: utc).first?.key)
        // Sessions: one that starts by itself, and a running one ending.
        let sessions = ["session morning 90m start 09:00 daily block reddit.com", "session deep 50m"]
        let running = ["deep": (started: at(8, 10), ends: at(9, 0))]
        let titles = RuleWarnings.sessions(lines: sessions, running: running, now: at(8, 50), calendar: utc).map { $0.title }.sorted()
        XCTAssertEqual(titles, ["Session deep ends in 10 m", "Session morning starts in 10 m"])
        // A lock on a timer.
        XCTAssertEqual(RuleWarnings.upcomingStarts(lines: [], schedules: [], now: at(12, 0), lockEndsAt: at(12, 1), calendar: utc).map { $0.title }, ["Unlocks in 1 m"])
    }

    // MARK: Partner approval from any device

    func testPartnerCodesMatchRFC6238AndThePixelsProof() throws {
        let secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"                  // "12345678901234567890"
        XCTAssertEqual(PartnerTOTP.decode(secret).map { String(decoding: $0, as: UTF8.self) }, "12345678901234567890")
        XCTAssertEqual(PartnerTOTP.base32(Array("12345678901234567890".utf8)), secret)
        XCTAssertEqual(PartnerTOTP.code(key: PartnerTOTP.decode(secret)!, counter: 1, digits: 8), "94287082")     // RFC 6238, T = 59 s
        // Worked out separately (Python hmac), in the Pixel's format.
        XCTAssertEqual(PartnerTOTP.code(key: PartnerTOTP.decode(secret)!, counter: 59_000_000), "561009")
        XCTAssertEqual(PartnerApprovals.proof(secret: secret, id: "android-1a2b3c4d:p12", step: 59_000_000),
                       "83b69f8b68e20864ddbc92dd8662d5bdb025eaab14297e78b6765a74baabc187")
        // A code is accepted once: the same step again is refused.
        let now = Date(timeIntervalSince1970: 1_766_000_000)
        let code = try XCTUnwrap(PartnerTOTP.code(secret: secret, at: now))
        let step = try XCTUnwrap(PartnerTOTP.acceptStep(secret: secret, entered: code, now: now, lastStep: 0))
        XCTAssertNil(PartnerTOTP.acceptStep(secret: secret, entered: code, now: now, lastStep: step))
        XCTAssertNil(PartnerTOTP.acceptStep(secret: secret, entered: code, now: now.addingTimeInterval(600), lastStep: 0))
    }

    private func partnerRig(key: String) throws -> Rig {
        let r = try Rig(delay: 600)
        r.engine.resyncClock()
        r.engine.enableSync()
        try r.engine.setPartnerPassword("hunter22", email: nil, current: "")
        _ = try r.engine.setPartnerCodeKey(key, password: "hunter22")
        return r
    }

    func testAnApprovalTypedOnAnotherDeviceLetsTheChangeThroughOnceAndCantBeForged() throws {
        let key = PartnerTOTP.newSecret()
        let asker = try partnerRig(key: key), helper = try partnerRig(key: key)
        _ = try asker.engine.updateRules(RulesUpdate(add: ["block reddit.com"]))
        _ = try asker.engine.updateRules(RulesUpdate(remove: ["block reddit.com"]))       // loosening: waits, then the partner
        asker.time.advance(601); _ = asker.engine.status()
        let waiting = try XCTUnwrap(asker.engine.partnerInfo().waitingForPartner.first)
        XCTAssertTrue(asker.engine.status().rules.lines.contains("block reddit.com"))

        // The Mac that asked writes requests.json; the code is never in it.
        var gist = asker.engine.applyGist([:], deviceName: "Asker", protection: "ok", force: true)
        let requests = try XCTUnwrap(gist[PartnerApprovals.requestsFile])
        XCTAssertEqual(PartnerApprovals.parseRequests(requests).count, 1)

        // The other device sees it; a code typed there approves it.
        _ = helper.engine.applyGist([PartnerApprovals.requestsFile: requests], deviceName: "Helper", protection: "ok")
        let request = try XCTUnwrap(helper.engine.partnerInfo().otherRequests?.first)
        let helperNow = try XCTUnwrap(helper.engine.status().now)
        XCTAssertThrowsError(try helper.engine.approveRemoteRequest(request.id, code: "000000"))
        try helper.engine.approveRemoteRequest(request.id, code: try XCTUnwrap(PartnerTOTP.code(secret: key, at: helperNow)))
        let written = helper.engine.applyGist([PartnerApprovals.requestsFile: requests], deviceName: "Helper", protection: "ok")
        let approvals = try XCTUnwrap(written[PartnerApprovals.approvalsFile])
        XCTAssertFalse(approvals.contains(try XCTUnwrap(PartnerTOTP.code(secret: key, at: helperNow))), "a code was written in clear")

        // A forged approval (right id and a fresh step, made-up proof) is refused.
        var forged = try XCTUnwrap(PartnerApprovals.parseApprovals(approvals).first)
        forged.proof = String(repeating: "a", count: 64)
        forged.step += 1
        gist = [PartnerApprovals.requestsFile: requests, PartnerApprovals.approvalsFile: PartnerApprovals.encode([forged])]
        _ = asker.engine.applyGist(gist, deviceName: "Asker", protection: "ok")
        XCTAssertTrue(asker.engine.status().rules.lines.contains("block reddit.com"))
        // An approval made with a different key is refused too.
        var otherKey = forged
        otherKey.proof = try XCTUnwrap(PartnerApprovals.proof(secret: PartnerTOTP.newSecret(), id: request.id, step: forged.step))
        _ = asker.engine.applyGist([PartnerApprovals.approvalsFile: PartnerApprovals.encode([otherKey])], deviceName: "Asker", protection: "ok")
        XCTAssertTrue(asker.engine.status().rules.lines.contains("block reddit.com"))

        // The real one lets it through.
        _ = asker.engine.applyGist([PartnerApprovals.requestsFile: requests, PartnerApprovals.approvalsFile: approvals], deviceName: "Asker", protection: "ok")
        XCTAssertFalse(asker.engine.status().rules.lines.contains("block reddit.com"))
        XCTAssertTrue(asker.engine.partnerInfo().waitingForPartner.isEmpty)

        // Replayed for a new waiting change (same approval file again): refused, the step is used up and the id differs.
        _ = try asker.engine.updateRules(RulesUpdate(add: ["block x.com"]))
        _ = try asker.engine.updateRules(RulesUpdate(remove: ["block x.com"]))
        asker.time.advance(601); _ = asker.engine.status()
        XCTAssertNotEqual(asker.engine.partnerInfo().waitingForPartner.first?.id, waiting.id)
        _ = asker.engine.applyGist([PartnerApprovals.approvalsFile: approvals], deviceName: "Asker", protection: "ok")
        XCTAssertTrue(asker.engine.status().rules.lines.contains("block x.com"))
        // Even re-labelled with the new request's id, the proof no longer matches.
        var relabelled = try XCTUnwrap(PartnerApprovals.parseApprovals(approvals).first)
        relabelled.id = PartnerApprovals.requestID(device: String(relabelled.id.split(separator: ":")[0]), pending: try XCTUnwrap(asker.engine.partnerInfo().waitingForPartner.first?.id))
        relabelled.step += 1
        _ = asker.engine.applyGist([PartnerApprovals.approvalsFile: PartnerApprovals.encode([relabelled])], deviceName: "Asker", protection: "ok")
        XCTAssertTrue(asker.engine.status().rules.lines.contains("block x.com"))
    }

    func testACodeTypedHereApprovesALocalChangeOnce() throws {
        let key = PartnerTOTP.newSecret()
        let r = try partnerRig(key: key)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block reddit.com", "block x.com"]))
        _ = try r.engine.updateRules(RulesUpdate(remove: ["block reddit.com", "block x.com"]))
        r.time.advance(601); _ = r.engine.status()
        let waiting = r.engine.partnerInfo().waitingForPartner
        XCTAssertEqual(waiting.count, 2)
        let code = try XCTUnwrap(PartnerTOTP.code(secret: key, at: try XCTUnwrap(r.engine.status().now)))
        try r.engine.approvePending(id: waiting[0].id, code: code)
        XCTAssertThrowsError(try r.engine.approvePending(id: waiting[1].id, code: code))       // the same code twice
        XCTAssertEqual(r.engine.partnerInfo().waitingForPartner.count, 1)
        // The key never comes back to the app.
        let info = String(decoding: try JSONEncoder().encode(r.engine.partnerInfo()), as: UTF8.self)
        XCTAssertFalse(info.contains(key))
    }

    // MARK: Guided setup and device health

    func testGuidedSetupHasTheSpecsFiveSteps() throws {
        let steps = GuidedSetup.steps(named: true, checksPass: true, syncOn: false, hasRule: true, partnerSet: false)
        XCTAssertEqual(steps.map { $0.title }, ["Name this device", "Protection checks", "Sync (optional)", "First rule", "Partner (optional)"])
        XCTAssertTrue(GuidedSetup.finished(steps))           // the optional ones can wait
        XCTAssertFalse(GuidedSetup.finished(GuidedSetup.steps(named: false, checksPass: true, syncOn: true, hasRule: true, partnerSet: true)))
        XCTAssertFalse(GuidedSetup.checksPass([HealthRow(id: "x", title: "x", detail: "", level: .problem)]))
        XCTAssertTrue(GuidedSetup.checksPass([HealthRow(id: "x", title: "x", detail: "", level: .warning)]))
        XCTAssertEqual(DeviceHealth.label("warn"), "Protection needs a look")
        // The chosen name goes into the device file.
        let r = try Rig(delay: 600)
        r.engine.resyncClock()
        r.engine.enableSync()
        XCTAssertThrowsError(try r.engine.setDeviceName("  "))
        try r.engine.setDeviceName("Study Mac")
        XCTAssertEqual(r.engine.chosenDeviceName, "Study Mac")
        XCTAssertEqual(r.engine.syncInfo(hasCredentials: true, gistID: "g").deviceName, "Study Mac")
    }

    // MARK: Clean-day calendar

    func testTheMonthGridStartsOnMondayAndMarksDays() {
        // December 2026 starts on a Tuesday.
        let weeks = CleanDayCalendar.month(year: 2026, month: 12, loosened: ["2026-12-03"], since: "2026-12-02", today: "2026-12-19")
        XCTAssertNil(weeks[0][0])
        XCTAssertEqual(weeks[0][1]?.number, 1)
        XCTAssertEqual(weeks.flatMap { $0 }.compactMap { $0 }.count, 31)
        func day(_ n: Int) -> CleanDayCalendar.Day? { weeks.flatMap { $0 }.compactMap { $0 }.first { $0.number == n } }
        XCTAssertEqual(day(1)?.kind, .notCounted)            // before streaks started
        XCTAssertEqual(day(2)?.kind, .clean)
        XCTAssertEqual(day(3)?.kind, .loosened)
        XCTAssertEqual(day(19)?.isToday, true)
        XCTAssertEqual(day(19)?.kind, .clean)
        XCTAssertEqual(day(20)?.kind, .notCounted)           // the future
        XCTAssertTrue(weeks.allSatisfy { $0.count == 7 })
        XCTAssertEqual(CleanDayCalendar.title(year: 2026, month: 12), "December 2026")
    }

    // MARK: - focusfiltersuite:// links

    func testLinksOnlyStartSessionsOrOpenTabs() {
        func parse(_ text: String) -> SuiteURL? { URL(string: text).flatMap(SuiteURL.parse) }
        XCTAssertEqual(parse("focusfiltersuite://session?name=deep"), .startSession("deep"))
        XCTAssertEqual(parse("FocusFilterSuite://session?name=Deep"), .startSession("deep"))
        XCTAssertEqual(parse("focusfiltersuite:session?name=deep-work"), .startSession("deep-work"))
        XCTAssertEqual(parse("focusfiltersuite://today"), .open("today"))
        // Nothing that could loosen: no end, stop, unlock, pause, approve, rules; nothing extra riding along.
        for bad in ["focusfiltersuite://session/end?name=deep", "focusfiltersuite://end?name=deep",
                    "focusfiltersuite://unlock", "focusfiltersuite://stop?name=deep", "focusfiltersuite://pause",
                    "focusfiltersuite://approve?id=x&code=123456", "focusfiltersuite://rules?add=allow%20everything",
                    "focusfiltersuite://session?name=deep&minutes=0", "focusfiltersuite://session?name=deep&name=x",
                    "focusfiltersuite://session?name=", "focusfiltersuite://session", "focusfiltersuite://session?name=a%20b",
                    "focusfiltersuite://session?name=" + String(repeating: "a", count: 41),
                    "focusfiltersuite://today?x=1", "https://session?name=deep", "focuslock://session?name=deep"] {
            XCTAssertNil(parse(bad), bad)
        }
    }

    func testStartingFromALinkIsTighteningOnly() throws {
        let r = try ready()
        let engine = r.engine
        _ = try engine.updateRules(RulesUpdate(add: ["session deep 50m block reddit.com"]))
        guard case .startSession(let name)? = URL(string: "focusfiltersuite://session?name=deep").flatMap(SuiteURL.parse) else {
            return XCTFail("did not parse")
        }
        let status = try engine.startFocusSession(name)
        XCTAssertNotNil(status.focusSessions?.first?.endsAt)
        XCTAssertEqual(status.focusSessions?.first?.fromCalendar, false)
        XCTAssertThrowsError(try engine.startFocusSession("missing"))
    }

    func testADefineForANameInUseWaitsOnEitherDevice() {
        let foreignFirst = ["define night = charging", "allow reddit.com when night"]
        XCTAssertTrue(RuleChange.addWaits("define night = 22:00-07:00", existing: foreignFirst))
        let macFirst = ["define night = 22:00-07:00", "allow reddit.com when night"]
        XCTAssertTrue(RuleChange.addWaits("define night = charging", existing: macFirst))
        XCTAssertFalse(RuleChange.addWaits("define commute = charging", existing: macFirst))   // a new name widens nothing
        XCTAssertTrue(RuleChange.removeWaits("define night = charging", existing: foreignFirst))
    }
}
