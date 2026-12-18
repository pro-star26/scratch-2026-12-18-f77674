import XCTest
@testable import FocusLockCore

/// Focus sessions, streaks and gist sync (SUITE-SPEC §5-7), plus the SNTP reply check and the hosts.orig contents.
final class SuiteTests: XCTestCase {

    private func ready(delay: TimeInterval = 600) throws -> Rig {
        let r = try Rig(delay: delay)
        r.engine.resyncClock()
        return r
    }

    private func session(_ line: String) -> SessionSpec? {
        guard case .rule(let rule) = RuleParser.parseLine(line, defs: [:]) else { return nil }
        return rule.session
    }

    // MARK: - Session lines

    func testSessionLinesParse() {
        XCTAssertEqual(session("session deep 50m"), SessionSpec(name: "deep", minutes: 50, strict: false))
        XCTAssertEqual(session("session exam 2h strict block app:Steam"), SessionSpec(name: "exam", minutes: 120, strict: true))
        XCTAssertEqual(session("session deep 24h")?.minutes, 1440)
        XCTAssertNil(session("session deep 25h"))                 // longer than 24 hours, like the Pixel app
        XCTAssertNil(session("session deep 0m"))
        XCTAssertNil(session("session deep 50m only app:Xcode"))  // Pixel-only forms are refused on the Mac
    }

    func testStartingASessionIsInstantAndItsBlockAppliesWhileItRuns() throws {
        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["session deep 30m block app:Steam"]))
        XCTAssertTrue(r.engine.status().focusSessions?.first?.endsAt == nil)
        let s = try r.engine.startFocusSession("Deep")
        XCTAssertEqual(s.focusSessions?.first?.name, "deep")
        XCTAssertNotNil(s.focusSessions?.first?.endsAt)
        r.time.advance(31 * 60)
        XCTAssertNil(r.engine.status().focusSessions?.first?.endsAt)   // over by itself
        XCTAssertEqual(r.engine.status().streak?.sessionsThisWeek, 1)
    }

    func testStartingAgainNeverShortensASession() throws {
        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["session deep 30m"]))
        let first = try r.engine.startFocusSession("deep").focusSessions?.first?.endsAt
        r.time.advance(60)
        let again = try r.engine.startFocusSession("deep").focusSessions?.first?.endsAt
        XCTAssertEqual(again!.timeIntervalSince(first!), 60, accuracy: 1)
    }

    func testEndingEarlyWaitsTheRulesDelayAndStrictCannotEnd() throws {
        let r = try ready(delay: 600)
        _ = try r.engine.updateRules(RulesUpdate(add: ["session deep 2h", "session exam 2h strict"]))
        try r.engine.startFocusSession("deep")
        let s = try r.engine.endFocusSession("deep")
        XCTAssertEqual(s.pending.count, 1)
        XCTAssertNotNil(s.focusSessions?.first { $0.name == "deep" }?.endsAt)   // still running while it waits
        r.time.advance(601)
        XCTAssertNil(r.engine.status().focusSessions?.first { $0.name == "deep" }?.endsAt)
        try r.engine.startFocusSession("exam")
        XCTAssertThrowsError(try r.engine.endFocusSession("exam"))
    }

    func testAStrictSessionBlocksLooseningLikeCurfew() throws {
        let r = try ready(delay: 600)
        _ = try r.engine.updateRules(RulesUpdate(add: ["session exam 1h strict", "block app:Steam"]))
        try r.engine.startFocusSession("exam")
        XCTAssertThrowsError(try r.engine.updateRules(RulesUpdate(remove: ["block app:Steam"])))
    }

    // MARK: - Streaks

    func testStreaksMatchTheAndroidRules() {
        // Days 0...9, loosened on day 3 and day 7.
        let r = Streaks.compute(loosened: [3, 7], first: 0, today: 9)
        XCTAssertEqual(r.current, 2)
        XCTAssertEqual(r.best, 3)
        XCTAssertEqual(r.clean, 8)
        XCTAssertEqual(r.total, 10)
        XCTAssertEqual(Streaks.compute(loosened: [9], first: 0, today: 9).current, 0)
        XCTAssertEqual(Streaks.compute(loosened: [], first: 5, today: 4).total, 0)
        XCTAssertEqual(Streaks.dayNumber("1970-01-02"), 1)
        XCTAssertNil(Streaks.dayNumber("yesterday"))
    }

    func testALooseningThatGoesThroughBreaksTodaysStreak() throws {
        let r = try ready(delay: 600)
        _ = try r.engine.updateRules(RulesUpdate(add: ["block app:Steam"]))
        XCTAssertEqual(r.engine.status().streak?.current, 1)
        _ = try r.engine.updateRules(RulesUpdate(remove: ["block app:Steam"]))
        r.time.advance(601)
        XCTAssertEqual(r.engine.status().streak?.current, 0)
        r.time.advance(86_400)
        XCTAssertEqual(r.engine.status().streak?.current, 1)
    }

    // MARK: - Gist sync

    func testGistMergeHelpers() {
        XCTAssertEqual(GistMerge.changedDelays(gist: ["rules": 60, "apps": 10, "nonsense": 5, "ai": -1], seen: ["apps": 10]), ["rules": 60])
        XCTAssertEqual(GistMerge.normaliseGistID("https://gist.github.com/someone/0123456789abcdef0123"), "0123456789abcdef0123")
        XCTAssertNil(GistMerge.normaliseGistID("short"))
        XCTAssertFalse(GistMerge.validToken("has a space in it, so no thanks"))
        XCTAssertNil(GistMerge.parseSettings(#"{"format":"something-else","delays":{}}"#))

        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let lock = LockRecord(id: "a", from: "pixel-1", until: SuiteTime.string(now.addingTimeInterval(1800)), reason: "")
        XCTAssertEqual(GistMerge.lockMinutes(lock, now: now, applied: []), 30)
        XCTAssertNil(GistMerge.lockMinutes(lock, now: now, applied: ["a"]))
        XCTAssertNil(GistMerge.lockMinutes(lock, now: now.addingTimeInterval(3600), applied: []))
    }

    func testSettingsFileKeepsOtherKeysAndRoundTrips() {
        let existing = GistMerge.parseSettings(#"{"format":"ffs-settings","version":1,"delays":{"apps":5,"protection":30},"settings":{"theme":"dark"}}"#)!
        let text = GistMerge.settingsFile(existing: existing.root, delays: ["apps": 20], now: Date())
        let back = GistMerge.parseSettings(text)!
        XCTAssertEqual(back.delays, ["apps": 20, "protection": 30])
        XCTAssertEqual((back.root["settings"] as? [String: Any])?["theme"] as? String, "dark")
    }

    private func settings(_ delays: [String: Int]) -> String {
        GistMerge.settingsFile(existing: nil, delays: delays, now: Date())
    }

    func testNothingIsReadOrWrittenWhileSyncIsOff() throws {
        let r = try ready()
        XCTAssertEqual(r.engine.applyGist(["settings.json": settings(["apps": 0])], deviceName: "Mac", protection: "ok"), [:])
    }

    func testSyncedDelaysAreStricterWins() throws {
        let r = try ready(delay: 600)
        r.engine.enableSync()
        // Longer from the gist: at once.
        _ = r.engine.applyGist(["settings.json": settings(["apps": 60])], deviceName: "Mac", protection: "ok")
        XCTAssertEqual(r.engine.status().delay(for: .apps), 3600)
        // Shorter from the gist: waits the current delay, like a shorter delay set here.
        _ = r.engine.applyGist(["settings.json": settings(["apps": 0])], deviceName: "Mac", protection: "ok")
        XCTAssertEqual(r.engine.status().delay(for: .apps), 3600)
        XCTAssertEqual(r.engine.status().pending.count, 1)
        // The same file again is not news: no second request.
        _ = r.engine.applyGist(["settings.json": settings(["apps": 0])], deviceName: "Mac", protection: "ok")
        XCTAssertEqual(r.engine.status().pending.count, 1)
    }

    func testTheMacWritesItsDeviceFileAndChangedDelays() throws {
        let r = try ready(delay: 600)
        r.engine.enableSync()
        var out = r.engine.applyGist([:], deviceName: "Studio", protection: "ok")
        let id = r.engine.syncDeviceID()
        XCTAssertTrue(id.hasPrefix("mac-"))
        let record = try JSONDecoder().decode(DeviceRecord.self, from: Data(out[DeviceRecord.fileName(id)]!.utf8))
        XCTAssertEqual(record.format, "ffs-device")
        XCTAssertEqual(record.kind, "mac")
        XCTAssertEqual(record.name, "Studio")
        XCTAssertEqual(GistMerge.parseSettings(out["settings.json"]!)?.delays["apps"], 10)
        // Nothing changed a minute later: nothing to write.
        r.time.advance(60)
        out = r.engine.applyGist([:], deviceName: "Studio", protection: "ok")
        XCTAssertTrue(out.isEmpty)
        // A state change (a lock) is written at once; and after 5 minutes it is written anyway.
        try r.engine.startTimer(minutes: 20, mode: .blockList)
        XCTAssertNotNil(r.engine.applyGist([:], deviceName: "Studio", protection: "ok")[DeviceRecord.fileName(id)])
        r.time.advance(301)
        XCTAssertNotNil(r.engine.applyGist([:], deviceName: "Studio", protection: "ok")[DeviceRecord.fileName(id)])
    }

    func testLockJSONLocksOnceThroughTheNormalLockPath() throws {
        let r = try ready()
        r.engine.enableSync()
        let until = SuiteTime.string(r.time.real.addingTimeInterval(45 * 60))
        let lock = #"{"format":"ffs-lock","version":1,"id":"l1","from":"pixel-1","until":"\#(until)","reason":"exam"}"#
        _ = r.engine.applyGist(["lock.json": lock], deviceName: "Mac", protection: "ok")
        let status = r.engine.status()
        XCTAssertTrue(status.isLocked)
        XCTAssertEqual(status.mode, .fullLock)
        // Applied once: when it ends, the same file does not lock again.
        r.time.advance(46 * 60)
        _ = r.engine.applyGist(["lock.json": lock], deviceName: "Mac", protection: "ok")
        XCTAssertFalse(r.engine.status().isLocked)
    }

    func testLockEverywhereLocksHereAndIsNotAppliedTwice() throws {
        let r = try ready()
        r.engine.enableSync()
        let record = try r.engine.lockEverywhere(minutes: 30, reason: "deep work")
        XCTAssertTrue(r.engine.status().isLocked)
        XCTAssertEqual(record.format, "ffs-lock")
        XCTAssertEqual(record.from, r.engine.syncDeviceID())
        XCTAssertThrowsError(try r.engine.lockEverywhere(minutes: 0, reason: ""))
    }

    func testOtherDevicesAreListedAndTurningSyncOffWaits() throws {
        let r = try ready(delay: 600)
        r.engine.enableSync()
        let pixel = #"{"format":"ffs-device","version":1,"id":"pixel-1","name":"Pixel","kind":"android","app":"x","at":"2027-01-15T08:00:00Z","locked":true}"#
        _ = r.engine.applyGist(["device-pixel-1.json": pixel], deviceName: "Mac", protection: "ok")
        let devices = r.engine.syncInfo(hasCredentials: true, gistID: "g").devices
        XCTAssertEqual(devices.count, 2)
        XCTAssertTrue(devices.contains { $0.id == "pixel-1" && $0.locked })
        let s = try r.engine.requestDisableSync()
        XCTAssertEqual(s.pending.count, 1)
        XCTAssertTrue(r.engine.syncEnabled)
        r.time.advance(601)
        _ = r.engine.status()
        XCTAssertFalse(r.engine.syncEnabled)
    }

    // MARK: - Known issues

    #if canImport(Darwin)
    func testSNTPRepliesMustEchoTheRequest() {
        let nonce: [UInt8] = [1, 2, 3, 4, 5, 6, 7, 8]
        var reply = [UInt8](repeating: 0, count: 48)
        reply[0] = 0x24          // LI 0, version 4, mode 4 (server)
        reply[1] = 2             // stratum
        reply.replaceSubrange(24..<32, with: nonce)
        // 2027-01-15 08:00:00 UTC in NTP seconds.
        let ntp = UInt32(1_800_000_000 + 2_208_988_800)
        reply[40] = UInt8(ntp >> 24); reply[41] = UInt8((ntp >> 16) & 0xFF); reply[42] = UInt8((ntp >> 8) & 0xFF); reply[43] = UInt8(ntp & 0xFF)
        XCTAssertNotNil(SNTPTimeProvider.parseReply(reply, nonce: nonce))
        XCTAssertNil(SNTPTimeProvider.parseReply(reply, nonce: [8, 7, 6, 5, 4, 3, 2, 1]))   // someone else's answer
        var kissOfDeath = reply; kissOfDeath[1] = 0
        XCTAssertNil(SNTPTimeProvider.parseReply(kissOfDeath, nonce: nonce))
    }
    #endif

    func testHostsBackupNeverHoldsTheManagedBlock() {
        let hosts = """
        127.0.0.1 localhost
        \(HostsFile.beginMarker)
        0.0.0.0 example.com
        \(HostsFile.endMarker)
        10.0.0.2 nas.local
        """
        let kept = HostsFile.userEntries(hosts)
        XCTAssertTrue(kept.contains("localhost"))
        XCTAssertTrue(kept.contains("nas.local"))
        XCTAssertFalse(kept.contains("example.com"))
        XCTAssertFalse(kept.contains("FOCUSLOCK"))
    }

    func testTheAIUsesClaudeHaiku55() {
        XCTAssertEqual(AIPrompt.model, "claude-haiku-5-5")
    }
}
