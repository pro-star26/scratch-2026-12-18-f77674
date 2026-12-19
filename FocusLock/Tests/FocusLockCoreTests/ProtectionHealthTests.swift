import XCTest
@testable import FocusLockCore

final class ProtectionHealthTests: XCTestCase {
    func testUnreachableServiceIsTheOnlyRowAndIsAProblem() {
        let rows = HealthChecks.rows(status: nil, health: nil, accessibility: true)
        XCTAssertEqual(rows.count, 1)
        XCTAssertEqual(rows.first?.level, .problem)
    }

    func testHealthRoundTripsThroughJSON() throws {
        let health = ProtectionHealth(browsers: [BrowserHealth(name: "Zen", watched: false, secondsSinceCheckIn: nil)])
        let data = try JSONEncoder().encode(health)
        XCTAssertEqual(try JSONDecoder().decode(ProtectionHealth.self, from: data), health)
    }
}

final class StartWarningTests: XCTestCase {
    private var utc: Calendar { var c = Calendar(identifier: .gregorian); c.timeZone = TimeZone(identifier: "UTC")!; return c }
    private func date(_ hour: Int, _ minute: Int) -> Date {
        utc.date(from: DateComponents(year: 2026, month: 12, day: 15, hour: hour, minute: minute))!
    }

    func testLockRuleWarnsInTheRightBucket() {
        let lines = ["block everything when 22:00-07:00 daily"]
        let early = RuleWarnings.upcomingStarts(lines: lines, schedules: [], now: date(21, 47), leads: [15, 5, 1], calendar: utc)
        XCTAssertEqual(early.count, 1)
        XCTAssertTrue(early[0].key.hasSuffix(":15"))
        let late = RuleWarnings.upcomingStarts(lines: lines, schedules: [], now: date(21, 57), leads: [15, 5, 1], calendar: utc)
        XCTAssertTrue(late[0].key.hasSuffix(":5"))
        XCTAssertTrue(RuleWarnings.upcomingStarts(lines: lines, schedules: [], now: date(20, 0), leads: [15, 5, 1], calendar: utc).isEmpty)
        XCTAssertTrue(RuleWarnings.upcomingStarts(lines: lines, schedules: [], now: date(23, 0), leads: [15, 5, 1], calendar: utc).isEmpty)
    }

    func testTimedBlockAndScheduleWarn() {
        let blocks = RuleWarnings.upcomingStarts(lines: ["block reddit.com when 09:00-17:00 weekdays"], schedules: [],
                                                 now: date(8, 57), leads: [5], calendar: utc)
        XCTAssertEqual(blocks.count, 1)
        let schedule = Schedule(name: "Night", weekdays: Set(1...7), startMinute: 22 * 60, endMinute: 7 * 60, timeZoneID: "UTC")
        let starts = RuleWarnings.upcomingStarts(lines: [], schedules: [schedule], now: date(21, 52), leads: [15, 5, 1], calendar: utc)
        XCTAssertEqual(starts.count, 1)
        XCTAssertEqual(starts[0].title, "Downtime in 8 m")          // the spec's words (SUITE-SPEC.md §10)
        XCTAssertTrue(starts[0].message.hasPrefix("Night."))
    }

    func testNoLeadsMeansNoWarnings() {
        XCTAssertTrue(RuleWarnings.upcomingStarts(lines: ["block everything when 22:00-07:00 daily"], schedules: [], now: date(21, 58), leads: [], calendar: utc).isEmpty)
    }
}
