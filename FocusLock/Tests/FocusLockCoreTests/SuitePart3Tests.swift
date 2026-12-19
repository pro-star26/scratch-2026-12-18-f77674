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

    // MARK: Browsers

    func testEachChromiumBrowserHasItsOwnFamilyAndSecret() {
        XCTAssertEqual(ChromiumPolicy.browser(forApp: "Google Chrome")?.family, .chrome)
        XCTAssertEqual(ChromiumPolicy.browser(forApp: "Microsoft Edge")?.family, .edge)
        XCTAssertEqual(ChromiumPolicy.browser(forApp: "Brave Browser")?.family, .otherChromium)
        // Chrome keeps the old raw value, so its saved state and learned flag carry over.
        XCTAssertEqual(HeartbeatFamily.chrome.rawValue, "chromium")
        let secrets: [HeartbeatFamily: String] = [.firefox: "f", .zen: "z", .chrome: "c", .edge: "e", .otherChromium: "o"]
        let edgeBeat = LocalAPI.parse(Data("POST /beat?s=e HTTP/1.1\r\nContent-Length: 0\r\n\r\n".utf8))!
        XCTAssertEqual(LocalAPI.family(of: edgeBeat, secrets: secrets), .edge)
    }

    func testABrowserIsProtectedOnlyWhileItsExtensionAnswers() throws {
        func b(_ watched: Bool, _ ago: Double?, running: Bool, set: Bool = true, installed: Bool = true) -> BrowserHealth {
            BrowserHealth(name: "Chrome", watched: watched, secondsSinceCheckIn: ago, family: .chrome, installed: installed, running: running, extensionSet: set)
        }
        XCTAssertEqual(b(true, 20, running: true).state, .protected)
        XCTAssertEqual(b(true, nil, running: false).state, .guarded)
        XCTAssertEqual(b(true, 200, running: true).state, .notAnswering)
        XCTAssertEqual(b(false, nil, running: true).state, .notWatchedYet)
        XCTAssertEqual(b(false, nil, running: true, set: false).state, .noExtension)
        XCTAssertEqual(b(false, nil, running: false, installed: false).state, .notInstalled)
        // Edge answering doesn't make a Chrome without the extension fine: each has its own beat.
        let edge = BrowserHealth(name: "Edge", watched: true, secondsSinceCheckIn: 5, family: .edge, installed: true, running: true, extensionSet: true)
        XCTAssertEqual(BrowserCheck.level([edge, b(true, nil, running: true)]), "warn")
        XCTAssertEqual(BrowserCheck.level([edge, b(true, nil, running: false)]), "ok")
        // An open browser that isn't protected yet is a warning on the device file too.
        XCTAssertEqual(BrowserCheck.level([b(false, nil, running: true)]), "warn")
        // The health panel shows a row for each installed one.
        let status = try Rig().engine.status()
        let rows = HealthChecks.rows(status: status, health: ProtectionHealth(browsers: [edge, b(true, 200, running: true)]), accessibility: true)
        XCTAssertEqual(rows.first { $0.id == "browser-Chrome" }?.level, .problem)
        XCTAssertEqual(rows.first { $0.id == "browser-Edge" }?.level, .good)
    }

    // MARK: Icons

    func testTheGeneratedIconsMatchDesignIcons() throws {
        let folder = SuiteRuleCasesTests.folder.deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("design/icons")
        let files = try FileManager.default.contentsOfDirectory(atPath: folder.path).filter { $0.hasSuffix(".svg") }
        XCTAssertEqual(Set(files.map { String($0.dropLast(4)) }), Set(SuiteIconData.svg.keys), "run swift scripts/make-icons.swift")
        for file in files {
            let text = try String(contentsOf: folder.appendingPathComponent(file), encoding: .utf8)
            let stored = SuiteIconData.svg[String(file.dropLast(4))] ?? ""
            XCTAssertEqual(stored.trimmingCharacters(in: .whitespacesAndNewlines), text.trimmingCharacters(in: .whitespacesAndNewlines), "\(file) changed: run swift scripts/make-icons.swift")
        }
        for (name, text) in SuiteIconData.svg {
            guard let icon = SuiteIcon.read(svg: text) else { XCTFail("\(name) can't be read"); continue }
            for d in icon.paths { XCTAssertNotNil(SVGPath.parse(d), "\(name): \(d)") }
        }
        // Every tab, rule kind and device kind the Mac draws has a file.
        let used = ["Today", "Rules", "Protection", "History", "Settings"].map(SuiteIconName.tab)
            + ["Block", "Allow", "Limit", "Downtime", "Lock", "Ask why first", "No loosening", "session"].map(SuiteIconName.ruleKind)
            + ["mac", "android", "chrome", "edge", "firefox", "zen"].map(SuiteIconName.device)
        for name in used { XCTAssertNotNil(SuiteIconData.svg[name], name) }
    }

    func testSVGArcsAndRelativeSteps() throws {
        // A half circle from (3,12) to (21,12) ends where it should; relative h and v add up.
        let segments = try XCTUnwrap(SVGPath.parse("M3,12a9,9 0 1,0 18,0h-2v3z"))
        guard case .move(let start) = segments.first else { return XCTFail() }
        XCTAssertEqual(start, SVGPath.Point(3, 12))
        let arcEnd = segments.compactMap { if case .cubic(_, _, let p) = $0 { return p }; return nil }.last!
        XCTAssertEqual(arcEnd.x, 21, accuracy: 1e-9); XCTAssertEqual(arcEnd.y, 12, accuracy: 1e-9)
        XCTAssertTrue(segments.contains(.line(SVGPath.Point(19, 12))))
        XCTAssertTrue(segments.contains(.line(SVGPath.Point(19, 15))))
        XCTAssertEqual(segments.last, .close)
        // Sweep 0 from (3,12) to (21,12) goes below the line in SVG's y-down space: the middle point is at y = 21.
        let mids = segments.compactMap { if case .cubic(_, _, let p) = $0 { return p }; return nil }
        XCTAssertTrue(mids.contains { abs($0.y - 21) < 1e-6 && abs($0.x - 12) < 1e-6 }, "\(mids)")
        XCTAssertNil(SVGPath.parse("M3,12 q"))
    }
}
