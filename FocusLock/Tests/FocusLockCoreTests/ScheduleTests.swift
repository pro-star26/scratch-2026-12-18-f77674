import XCTest
@testable import FocusLockCore

final class ScheduleTests: XCTestCase {
    // 2026-10-07 is a Wednesday (Calendar weekday 4).
    private let wednesday = 4

    func testSameDayWindow() {
        let s = Schedule(name: "Work", weekdays: [2, 3, 4, 5, 6], startMinute: 9 * 60, endMinute: 17 * 60, timeZoneID: "UTC")
        XCTAssertTrue(s.isActive(at: date(2026, 10, 7, 12, 0)))
        XCTAssertFalse(s.isActive(at: date(2026, 10, 7, 8, 59)))
        XCTAssertFalse(s.isActive(at: date(2026, 10, 7, 17, 0)))      // end is exclusive
        XCTAssertFalse(s.isActive(at: date(2026, 10, 10, 12, 0)))     // Saturday
        XCTAssertEqual(s.secondsUntilEnd(at: date(2026, 10, 7, 16, 30)) ?? -1, 1800, accuracy: 0.5)
    }

    func testOvernightWindowBelongsToTheDayItStarts() {
        let s = Schedule(name: "Night", weekdays: [wednesday], startMinute: 22 * 60, endMinute: 7 * 60, timeZoneID: "UTC")
        XCTAssertEqual(s.secondsUntilEnd(at: date(2026, 10, 7, 23, 30)) ?? -1, 7.5 * 3600, accuracy: 0.5)   // Wed evening
        XCTAssertEqual(s.secondsUntilEnd(at: date(2026, 10, 8, 3, 0)) ?? -1, 4 * 3600, accuracy: 0.5)      // Thu early morning
        XCTAssertNil(s.secondsUntilEnd(at: date(2026, 10, 8, 23, 30)))                                    // Thu evening: not selected
        XCTAssertNil(s.secondsUntilEnd(at: date(2026, 10, 7, 6, 59)))                                     // Wed morning belongs to Tue
        XCTAssertNil(s.secondsUntilEnd(at: date(2026, 10, 8, 7, 0)))                                      // end is exclusive
    }

    func testWindowIsEvaluatedInItsOwnTimeZone() {
        // 23:30 UTC is 19:30 in New York (EDT), so a 22:00-07:00 New York window is not active yet.
        let ny = Schedule(name: "NY night", weekdays: Set(1...7), startMinute: 22 * 60, endMinute: 7 * 60, timeZoneID: "America/New_York")
        let utc = Schedule(name: "UTC night", weekdays: Set(1...7), startMinute: 22 * 60, endMinute: 7 * 60, timeZoneID: "UTC")
        let instant = date(2026, 10, 7, 23, 30)
        XCTAssertFalse(ny.isActive(at: instant))
        XCTAssertTrue(utc.isActive(at: instant))
    }

    func testDisabledOrEmptyWindowsNeverLock() {
        var s = Schedule(name: "Off", weekdays: Set(1...7), startMinute: 0, endMinute: 12 * 60, timeZoneID: "UTC")
        s.enabled = false
        XCTAssertFalse(s.isActive(at: date(2026, 10, 7, 6, 0)))

        let empty = Schedule(name: "Empty", weekdays: Set(1...7), startMinute: 600, endMinute: 600, timeZoneID: "UTC")
        XCTAssertFalse(empty.isActive(at: date(2026, 10, 7, 10, 0)))

        let badZone = Schedule(name: "Bad", weekdays: Set(1...7), startMinute: 0, endMinute: 600, timeZoneID: "Not/AZone")
        XCTAssertFalse(badZone.isActive(at: date(2026, 10, 7, 1, 0)))
    }

    func testCodableRoundTrip() throws {
        let s = Schedule(name: "Evenings", weekdays: [2, 3], startMinute: 1200, endMinute: 1380, mode: .fullLock, timeZoneID: "Europe/London")
        let data = try JSONEncoder().encode(s)
        XCTAssertEqual(try JSONDecoder().decode(Schedule.self, from: data), s)
    }
}
