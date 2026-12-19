import XCTest
@testable import FocusLockCore

/// SUITE-SPEC.md §8: help is one sentence (at most 140 characters) plus "More". This reads the Mac app's sources and
/// fails on any long text that isn't shown with More, and on help whose first sentence is too long.
final class HelpTextTests: XCTestCase {
    static var appSources: URL {
        URL(fileURLWithPath: #filePath).resolvingSymlinksInPath()
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Sources/FocusLockApp")
    }

    func testTheRuleItself() {
        XCTAssertNil(HelpRule.problem("Short. " + String(repeating: "Rest of it. ", count: 40)))
        XCTAssertNotNil(HelpRule.problem(String(repeating: "word ", count: 40) + "end."))
        XCTAssertEqual(HelpRule.split("Use e.g. this. Then more.").0, "Use e.g. this.")
    }

    /// Long strings may only appear as help (shown with More) or as text in a dialog or a report.
    func testLongHelpInTheAppHasMore() throws {
        let files = try FileManager.default.contentsOfDirectory(at: Self.appSources, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "swift" && $0.lastPathComponent != "Dialogs.swift" }   // dialogs aren't help
        XCTAssertFalse(files.isEmpty)
        let literal = try NSRegularExpression(pattern: #""((?:[^"\\\n]|\\.)*)""#)
        var problems: [String] = []
        for file in files {
            let source = try String(contentsOf: file, encoding: .utf8)
            let ns = source as NSString
            for match in literal.matches(in: source, range: NSRange(location: 0, length: ns.length)) {
                let text = ns.substring(with: match.range(at: 1))
                guard text.count > HelpRule.maxFirstSentence else { continue }
                let start = max(0, match.range.location - 220)
                let before = ns.substring(with: NSRange(location: start, length: match.range.location - start))
                let lastLine = before.components(separatedBy: "\n").suffix(2).joined(separator: "\n")
                let where_ = "\(file.lastPathComponent): \"\(text.prefix(50))...\""
                if lastLine.contains("HelpText(") || lastLine.contains("help: ") || lastLine.contains("? ") && before.contains("HelpText(") {
                    if let problem = HelpRule.problem(text) { problems.append("\(where_) \(problem)") }
                } else if ["message:", "Dialogs.", "presentText", "Notifier", "notify(", "warning", "throw", "Error("].contains(where: { lastLine.contains($0) }) {
                    continue      // a dialog, notification or error, not help on a page
                } else {
                    problems.append("\(where_) is \(text.count) characters with no More (use HelpText)")
                }
            }
        }
        XCTAssertTrue(problems.isEmpty, "\n" + problems.joined(separator: "\n"))
    }
}
