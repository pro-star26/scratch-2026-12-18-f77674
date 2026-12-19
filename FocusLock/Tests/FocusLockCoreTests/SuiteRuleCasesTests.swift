import XCTest
@testable import FocusLockCore

/// SUITE-SPEC.md §9: every tool runs every file in `suite-tests/rules/`. `ok: true` means the line is correct suite
/// language, so the Mac must keep it (as a rule, or as "not on this device"); `ok: false` means it must be refused.
final class SuiteRuleCasesTests: XCTestCase {
    struct Case: Decodable { var line: String; var ok: Bool; var means: String }

    static var folder: URL {
        URL(fileURLWithPath: #filePath).resolvingSymlinksInPath()        // FocusLock/Tests/FocusLockCoreTests/this file
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("suite-tests/rules")
    }

    func testEveryCaseFileInTheSharedFolder() throws {
        let files = try FileManager.default.contentsOfDirectory(at: Self.folder, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "json" }.sorted { $0.lastPathComponent < $1.lastPathComponent }
        XCTAssertTrue(files.contains { $0.lastPathComponent == "mac.json" }, "mac.json is missing from \(Self.folder.path)")
        var count = 0
        for file in files {
            let cases = try JSONDecoder().decode([Case].self, from: Data(contentsOf: file))
            // Read like a rules file: a `define` on one line is known to the others.
            let all = RuleParser.parseAll(cases.map { $0.line })
            for (item, parsed) in zip(cases, all) {
                count += 1
                var refused = false
                if case .error = parsed { refused = true }
                XCTAssertEqual(!refused, item.ok, "\(file.lastPathComponent): \"\(item.line)\" (\(item.means)) -> \(parsed)")
            }
        }
        XCTAssertGreaterThan(count, 0)
    }

    /// Every example in the Pixel app's manual is kept, none refused.
    func testThePixelManualExamplesAllLoad() throws {
        let manual = Self.folder.deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("android/app/src/main/kotlin/app/focusfilter/core/RuleManual.kt")
        guard let text = try? String(contentsOf: manual, encoding: .utf8),
              let start = text.range(of: "listOf("), let end = text.range(of: "val text") else { return }
        let block = text[start.upperBound..<end.lowerBound]
        var lines: [String] = []
        for raw in block.split(separator: "\n") {
            var t = raw.trimmingCharacters(in: .whitespaces)
            guard t.hasPrefix("\"") else { continue }
            if t.hasSuffix(",") { t.removeLast() }
            guard t.hasSuffix("\""), t.count >= 2 else { continue }
            lines.append(String(t.dropFirst().dropLast()).replacingOccurrences(of: "\\\"", with: "\""))
        }
        XCTAssertGreaterThan(lines.count, 40)
        for (line, parsed) in zip(lines, RuleParser.parseAll(lines)) {
            if case .error(let message) = parsed { XCTFail("\"\(line)\" was refused: \(message)") }
        }
    }

    func testKeptLinesWaitLikeTheyWouldOnTheirOwnDevice() {
        let existing = ["mute com.instagram.android when driving", "allow \"Subway Surfers\" when weekends priority 10"]
        // Removing a restricting line written for another device waits; adding a loosening one waits.
        XCTAssertTrue(RuleChange.removeWaits(existing[0], existing: existing))
        XCTAssertTrue(RuleChange.addWaits("unhide public-stories", existing: []))
        XCTAssertFalse(RuleChange.addWaits("hide public-stories", existing: []))
        XCTAssertFalse(RuleChange.removeWaits(existing[1], existing: existing))
        // The extension's own forms wait the same way.
        let web = ["block youtube.com except khanacademy.org", "ask reddit.com pause 10s every 30m", "block search football", "hide shorts"]
        for line in web { XCTAssertTrue(RuleChange.removeWaits(line, existing: web), line) }
        XCTAssertTrue(RuleChange.addWaits("allow reddit.com/r/learnmath", existing: []))
        XCTAssertTrue(RuleChange.addWaits("unhide shorts", existing: []))
        // Kept lines block nothing here.
        XCTAssertTrue(RuleParser.parsedRules(existing).isEmpty)
        if case .elsewhere(let other) = RuleParser.parseLine(existing[0]) {
            XCTAssertTrue(other.label.hasPrefix("Not on this device."))
        } else { XCTFail("not kept") }
    }

    func testSessionStartAndBreakAreUnderstood() throws {
        guard case .rule(let rule) = RuleParser.parseLine("session morning 90m start 09:00 weekdays block reddit.com") else { return XCTFail("refused") }
        XCTAssertEqual(rule.session?.start, 9 * 60)
        XCTAssertEqual(rule.session?.startDays, [1, 2, 3, 4, 5])
        guard case .rule(let other) = RuleParser.parseLine("session deep 50m strict break 5m block reddit.com") else { return XCTFail("refused") }
        XCTAssertEqual(other.session?.breakMinutes, 5)
        XCTAssertEqual(other.session?.strict, true)
    }
}
