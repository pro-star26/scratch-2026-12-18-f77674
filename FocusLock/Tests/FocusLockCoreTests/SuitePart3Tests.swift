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
}
