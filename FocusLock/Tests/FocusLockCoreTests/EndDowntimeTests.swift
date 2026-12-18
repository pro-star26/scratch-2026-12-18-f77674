import XCTest
@testable import FocusLockCore

/// The fake clock reads 08:00 UTC when a test starts.
final class EndDowntimeTests: XCTestCase {
    private func downtime(_ r: Rig) {
        var config = r.engine.config()
        config.schedules = [Schedule(name: "Morning", weekdays: Set(1...7), startMinute: 7 * 60, endMinute: 10 * 60,
                                     mode: .fullLock, timeZoneID: "UTC", enabled: true)]
        r.engine.updateConfig(config)
    }

    func testEndingDowntimeWaitsTheSchedulesDelayThenPausesItUntilTheWindowEnds() throws {
        let r = try Rig(delay: 0)
        r.engine.resyncClock()
        try r.engine.setDelay(.schedules, seconds: 600)
        downtime(r)
        XCTAssertTrue(r.engine.status().isLocked)

        var s = try r.engine.requestEndDowntime()
        XCTAssertTrue(s.isLocked)
        XCTAssertEqual(s.pending.count, 1)
        XCTAssertEqual(s.pending[0].remaining, 600, accuracy: 2)

        r.time.advance(601)
        r.engine.resyncClock()
        s = r.engine.status()
        XCTAssertFalse(s.isLocked)                                  // downtime over, 08:10 now
        XCTAssertTrue(s.pending.isEmpty)
        XCTAssertGreaterThan(s.bypassRemaining, 0)

        r.time.advance(3 * 3600)                                    // past the window, then next day's starts normally
        r.engine.resyncClock()
        XCTAssertEqual(r.engine.status().bypassRemaining, 0)
    }

    func testNoDelayEndsItAtOnce() throws {
        let r = try Rig(delay: 0)
        r.engine.resyncClock()
        downtime(r)
        let s = try r.engine.requestEndDowntime()
        XCTAssertFalse(s.isLocked)
    }

    func testCancellingTheRequestKeepsTheDowntime() throws {
        let r = try Rig(delay: 0)
        r.engine.resyncClock()
        try r.engine.setDelay(.schedules, seconds: 600)
        downtime(r)
        let s = try r.engine.requestEndDowntime()
        try r.engine.cancelPending(id: s.pending[0].id)
        r.time.advance(700)
        r.engine.resyncClock()
        XCTAssertTrue(r.engine.status().isLocked)
    }

    func testATimerLockCantBeEndedThisWay() throws {
        let r = try Rig(delay: 0)
        r.engine.resyncClock()
        downtime(r)
        try r.engine.startTimer(minutes: 60, mode: .fullLock)
        XCTAssertThrowsError(try r.engine.requestEndDowntime()) { XCTAssertEqual($0 as? EngineError, .noDowntime) }
    }

    func testNothingToEndOutsideDowntimeAndNoDoubleRequest() throws {
        let r = try Rig(delay: 0)
        r.engine.resyncClock()
        XCTAssertThrowsError(try r.engine.requestEndDowntime()) { XCTAssertEqual($0 as? EngineError, .noDowntime) }
        try r.engine.setDelay(.schedules, seconds: 600)
        downtime(r)
        _ = try r.engine.requestEndDowntime()
        XCTAssertThrowsError(try r.engine.requestEndDowntime()) { XCTAssertEqual($0 as? EngineError, .alreadyPending) }
    }
}
