import XCTest
@testable import FocusLockCore

private enum History { static let d2h3: TimeInterval = 183_600 }

final class SuiteFormatTests: XCTestCase {
    func testDurationsUseTheLargestTwoUnits() {
        XCTAssertEqual(SuiteFormat.duration(45), "45 s")
        XCTAssertEqual(SuiteFormat.duration(12 * 60), "12 m")
        XCTAssertEqual(SuiteFormat.duration(3900), "1 h 5 m")
        XCTAssertEqual(SuiteFormat.duration(History.d2h3), "2 d 3 h")
        XCTAssertEqual(SuiteFormat.duration(History.d2h3 + 3540), "2 d 3 h")       // 59 m more: still two units
        XCTAssertEqual(SuiteFormat.duration(History.d2h3 + 3599), "2 d 4 h")       // the last minute rounds up
        XCTAssertEqual(SuiteFormat.duration(725), "13 m")              // a part minute rounds up, as on Pixel and in the extension
        XCTAssertEqual(SuiteFormat.duration(59), "59 s")
        XCTAssertEqual(SuiteFormat.duration(61), "2 m")
        XCTAssertEqual(SuiteFormat.duration(3601), "1 h 1 m")
        XCTAssertEqual(SuiteFormat.duration(3600), "1 h")
        XCTAssertEqual(SuiteFormat.duration(86_400), "1 d")
        XCTAssertEqual(SuiteFormat.duration(0), "0 s")
        XCTAssertEqual(SuiteFormat.duration(-5), "0 s")
    }

    func testCountdownsRoundUp() {
        XCTAssertEqual(SuiteFormat.duration(0.2), "1 s")
        XCTAssertEqual(SuiteFormat.duration(59.5), "1 m")
    }

    func testMinutesAndClockTimes() {
        XCTAssertEqual(SuiteFormat.minutes(90), "1 h 30 m")
        XCTAssertEqual(SuiteFormat.time(minuteOfDay: 21 * 60 + 30), "21:30")
        XCTAssertEqual(SuiteFormat.time(minuteOfDay: 9 * 60 + 5), "09:05")
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        XCTAssertEqual(SuiteFormat.time(Date(timeIntervalSince1970: 21 * 3600 + 30 * 60), calendar: calendar), "21:30")
        XCTAssertEqual(SuiteFormat.time(Date(timeIntervalSince1970: 0), calendar: calendar), "00:00")
    }

    func testWaitingRowWords() {
        XCTAssertEqual(SuiteFormat.appliesIn(12 * 60), "Applies in 12 m")
        XCTAssertEqual(SuiteFormat.waitingForPartner, "Waiting for partner")
    }
}
