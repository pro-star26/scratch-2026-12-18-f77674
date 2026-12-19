import XCTest
@testable import FocusLockCore

/// SUITE-SPEC.md §9: sessions in lock.json, `days` in the device file, sessions that start by themselves.
final class SuitePart2Tests: XCTestCase {
    private func ready() throws -> Rig {
        let r = try Rig(delay: 600)
        r.engine.resyncClock()
        r.engine.enableSync()
        return r
    }

    private func lockFile(_ r: Rig, id: String, minutes: Double, session: String) -> String {
        let until = SuiteTime.string(r.time.real.addingTimeInterval(minutes * 60))
        return #"{"format":"ffs-lock","version":1,"id":"\#(id)","from":"pixel-1","until":"\#(until)","reason":"","session":{"name":"\#(session)","minutes":50,"strict":true}}"#
    }

    func testAKnownSessionInLockJSONStartsHere() throws {
        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["session deep 50m strict block reddit.com"]))
        _ = r.engine.applyGist(["lock.json": lockFile(r, id: "s1", minutes: 50, session: "Deep")], deviceName: "Mac", protection: "ok")
        let status = r.engine.status()
        XCTAssertNotNil(status.focusSessions?.first { $0.name == "deep" }?.endsAt)
        XCTAssertFalse(status.isLocked)
    }

    func testAnUnknownSessionInLockJSONLocksInstead() throws {
        let r = try ready()
        _ = r.engine.applyGist(["lock.json": lockFile(r, id: "s2", minutes: 30, session: "Deep work")], deviceName: "Mac", protection: "ok")
        XCTAssertTrue(r.engine.status().isLocked)
        XCTAssertEqual(r.engine.status().mode, .fullLock)
    }

    func testLockJSONWithASessionRoundTripsAndOldFilesStillRead() throws {
        let record = LockRecord(id: "x", from: "mac-1", until: "2026-12-19T10:00:00Z", reason: "", session: LockSession(name: "deep", minutes: 50, strict: true))
        let data = try JSONEncoder().encode(record)
        XCTAssertEqual(try JSONDecoder().decode(LockRecord.self, from: data), record)
        let old = try JSONDecoder().decode(LockRecord.self, from: Data(#"{"format":"ffs-lock","version":1,"id":"o","from":"p","until":"2026-12-19T10:00:00Z","reason":"r"}"#.utf8))
        XCTAssertNil(old.session)
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(old), as: UTF8.self).contains("session"))
    }

    func testDeviceFileHasSevenDaysWithBlocksAndFocus() throws {
        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["session deep 30m"]))
        try r.engine.startFocusSession("deep")
        r.engine.recordBlockAttempt(name: "Steam")
        r.time.advance(31 * 60)
        let out = r.engine.applyGist([:], deviceName: "Studio", protection: "ok", force: true)
        let text = try XCTUnwrap(out.first { $0.key.hasPrefix("device-") }?.value)
        let record = try JSONDecoder().decode(DeviceRecord.self, from: Data(text.utf8))
        let days = try XCTUnwrap(record.days)
        XCTAssertEqual(days.count, 7)
        let total = days.values.reduce(DayStats(), +)
        XCTAssertEqual(total.blocked, 1)
        XCTAssertEqual(total.focusMinutes, 30)
    }

    func testThisWeekAcrossDevicesAddsUpOnlyTheLastSevenDays() {
        func device(_ id: String, _ days: [String: DayStats]) -> DeviceRecord {
            DeviceRecord(id: id, name: id, kind: "mac", app: "", at: "", locked: false, lockUntil: nil, reason: "",
                         downtime: false, protection: "ok", focusSession: nil, days: days)
        }
        let week = WeekAcrossDevices.build([
            device("a", ["2026-12-19": DayStats(focusMinutes: 50, blocked: 12, limitedMinutes: 34), "2026-12-01": DayStats(focusMinutes: 999)]),
            device("b", ["2026-12-13": DayStats(focusMinutes: 10, blocked: 1, limitedMinutes: 0), "2026-12-12": DayStats(blocked: 100)]),
        ], today: "2026-12-19")
        XCTAssertEqual(week.total, DayStats(focusMinutes: 60, blocked: 13, limitedMinutes: 34))
        XCTAssertEqual(week.rows.map { $0.total.focusMinutes }, [50, 10])
        XCTAssertEqual(WeekAcrossDevices.lastSevenDays(endingOn: "2026-01-02").first, "2025-12-27")
    }

    func testASessionWithAStartTimeStartsByItselfOncePerDay() throws {
        let r = try ready()
        let calendar = Calendar.current
        let parts = calendar.dateComponents([.hour, .minute], from: r.time.real)
        let start = ((parts.hour ?? 0) * 60 + (parts.minute ?? 0) + 2) % 1440
        _ = try r.engine.updateRules(RulesUpdate(add: ["session morning 30m start \(SuiteFormat.time(minuteOfDay: start)) daily"]))
        XCTAssertNil(r.engine.status().focusSessions?.first?.endsAt)
        r.time.advance(3 * 60)
        XCTAssertNotNil(r.engine.status().focusSessions?.first?.endsAt)
        r.time.advance(30 * 60)
        XCTAssertNil(r.engine.status().focusSessions?.first?.endsAt)       // over, and not started again today
    }

    func testSessionEverywhereStartsHereAndWritesTheSession() throws {
        let r = try ready()
        _ = try r.engine.updateRules(RulesUpdate(add: ["session deep 50m strict block reddit.com"]))
        let record = try r.engine.sessionEverywhere("deep")
        XCTAssertEqual(record.session, LockSession(name: "deep", minutes: 50, strict: true))
        XCTAssertNotNil(r.engine.status().focusSessions?.first { $0.name == "deep" }?.endsAt)
        XCTAssertFalse(r.engine.status().isLocked)
        // Our own file isn't applied again (no full lock on top).
        let json = String(decoding: try JSONEncoder().encode(record), as: UTF8.self)
        _ = r.engine.applyGist(["lock.json": json], deviceName: "Mac", protection: "ok")
        XCTAssertFalse(r.engine.status().isLocked)
        XCTAssertThrowsError(try r.engine.sessionEverywhere("nope"))
    }
}
