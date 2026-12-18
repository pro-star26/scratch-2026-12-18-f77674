import XCTest
@testable import FocusLockCore

final class ScheduleTextTests: XCTestCase {

    func testDaySummaries() {
        XCTAssertEqual(ScheduleText.days(Set(1...7)), "Every day")
        XCTAssertEqual(ScheduleText.days(Set([2, 3, 4, 5, 6])), "Weekdays")
        XCTAssertEqual(ScheduleText.days(Set([1, 7])), "Weekends")
        XCTAssertEqual(ScheduleText.days(Set()), "No days")
    }

    func testOtherDaysListMondayFirst() {
        XCTAssertEqual(ScheduleText.days(Set([1, 2, 4])), "Mon Wed Sun")
        XCTAssertEqual(ScheduleText.days(Set([7])), "Sat")
    }

    func testTimeAndWindowFormatting() {
        XCTAssertEqual(ScheduleText.time(0), "00:00")
        XCTAssertEqual(ScheduleText.time(7 * 60 + 5), "07:05")
        XCTAssertEqual(ScheduleText.time(22 * 60), "22:00")
        XCTAssertEqual(ScheduleText.time(5000), "23:59")   // clamped
        XCTAssertEqual(ScheduleText.window(start: 9 * 60, end: 17 * 60), "09:00 - 17:00")
        XCTAssertEqual(ScheduleText.window(start: 22 * 60, end: 7 * 60), "22:00 - 07:00 (next day)")
    }

    func testDurationFormatting() {
        XCTAssertEqual(ScheduleText.duration(minutes: 20), "20 min")
        XCTAssertEqual(ScheduleText.duration(minutes: 60), "1 h")
        XCTAssertEqual(ScheduleText.duration(minutes: 90), "1 h 30 min")
        XCTAssertEqual(ScheduleText.duration(minutes: 120), "2 h")
    }
}
