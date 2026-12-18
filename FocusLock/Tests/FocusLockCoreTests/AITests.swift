import XCTest
@testable import FocusLockCore

final class FakeAI: AIService {
    var down = false
    var rejectKey = false
    var blockedKeys: Set<String> = []
    private(set) var calls: [String] = []
    private(set) var criteriaSeen: [String] = []

    func classify(app: InstalledApp, criteria: String, apiKey: String) -> Result<(blocked: Bool, reason: String), AIError> {
        if down { return .failure(.unreachable("offline")) }
        if rejectKey { return .failure(.rejectedKey) }
        calls.append(app.key)
        criteriaSeen.append(criteria)
        return .success((blockedKeys.contains(app.key), "because"))
    }
}

final class AITests: XCTestCase {
    private let game = InstalledApp(bundleID: "com.game.x", name: "Game X", path: "/Applications/Game X.app")
    private let notes = InstalledApp(bundleID: "com.notes.y", name: "Notes Y", path: "/Applications/Notes Y.app")
    private let system = InstalledApp(bundleID: "com.apple.something", name: "Sys", path: "/System/Applications/Sys.app", isSystem: true)
    private let keyText = String(repeating: "k", count: 30)

    private func setUp(delay: TimeInterval = 0, apps: [InstalledApp]? = nil) throws -> (Rig, FakeAI, AIRunner) {
        let r = try Rig(delay: delay)
        r.engine.resyncClock()
        try r.engine.aiSetAPIKey(keyText)
        try r.engine.aiConfigure(enabled: true, criteria: "Block games")
        r.engine.aiRegister(apps ?? [game, notes, system])
        let fake = FakeAI()
        fake.blockedKeys = [game.key]
        return (r, fake, AIRunner(engine: r.engine, service: fake, now: { r.time.real }))
    }

    private func blockedIDs(_ r: Rig) -> [String] {
        r.engine.enforcementSnapshot().aiBlockedApps.compactMap { $0.bundleID }
    }

    // MARK: - Turning it on

    func testItNeedsAKeyBeforeItCanBeTurnedOn() throws {
        let r = try Rig(delay: 0)
        XCTAssertThrowsError(try r.engine.aiConfigure(enabled: true, criteria: "x")) {
            XCTAssertEqual($0 as? EngineError, .aiNeedsKey)
        }
    }

    func testNothingIsTrackedOrBlockedWhileOff() throws {
        let r = try Rig(delay: 0)
        r.engine.aiRegister([game])
        r.time.advance(500)
        XCTAssertTrue(blockedIDs(r).isEmpty)
        XCTAssertEqual(r.engine.status().aiTotal, 0)
    }

    func testBadKeysAreRefused() throws {
        let r = try Rig(delay: 0)
        XCTAssertThrowsError(try r.engine.aiSetAPIKey("short")) { XCTAssertEqual($0 as? EngineError, .invalidKey) }
        XCTAssertFalse(r.engine.status().aiHasKey)
    }

    // MARK: - Judging

    func testNewAppsAreLeftAloneForTheGraceWindowThenBlocked() throws {
        let (r, _, _) = try setUp()
        XCTAssertTrue(blockedIDs(r).isEmpty)                      // still being checked
        r.time.advance(LockEngine.aiGraceSeconds + 1)
        XCTAssertEqual(Set(blockedIDs(r)), [game.bundleID, notes.bundleID])   // not judged: blocked
        XCTAssertFalse(blockedIDs(r).contains(system.bundleID))              // system apps are never blocked unjudged
    }

    func testVerdictsBlockOrAllow() throws {
        let (r, _, runner) = try setUp()
        XCTAssertEqual(runner.runOnce(), .progress(3))
        XCTAssertEqual(blockedIDs(r), [game.bundleID])
        let s = r.engine.status()
        XCTAssertEqual(s.aiJudged, 3)
        XCTAssertEqual(s.aiBlockedCount, 1)
        let views = r.engine.aiAppViews()
        XCTAssertEqual(views.first?.status, .blocked)
        XCTAssertEqual(views.first?.reason, "because")
        r.time.advance(LockEngine.aiGraceSeconds + 1)
        XCTAssertEqual(blockedIDs(r), [game.bundleID])             // judged apps don't fall back to "unchecked"
    }

    func testUnreachableAIBlocksUnjudgedAppsAndThenReEvaluates() throws {
        let (r, fake, runner) = try setUp()
        fake.down = true
        XCTAssertEqual(runner.runOnce(), .unreachable("Can't reach the AI (offline)."))
        XCTAssertNotNil(r.engine.status().aiProblem)
        r.time.advance(LockEngine.aiGraceSeconds + 1)
        XCTAssertEqual(Set(blockedIDs(r)), [game.bundleID, notes.bundleID])

        fake.down = false                                           // the AI is back
        runner.runOnce()
        XCTAssertEqual(blockedIDs(r), [game.bundleID])             // notes is now cleared
        XCTAssertNil(r.engine.status().aiProblem)
    }

    func testRejectedKeyIsReported() throws {
        let (r, fake, runner) = try setUp()
        fake.rejectKey = true
        XCTAssertEqual(runner.runOnce(), .failed("The API key was rejected."))
        XCTAssertEqual(r.engine.status().aiProblem, "The API key was rejected.")
    }

    func testAppsThatDisappearStopBeingBlocked() throws {
        let (r, _, runner) = try setUp()
        runner.runOnce()
        r.engine.aiRegister([notes, system])                        // game was uninstalled
        XCTAssertTrue(blockedIDs(r).isEmpty)
    }

    func testTurningItOnStartsAFreshGraceWindow() throws {
        let r = try Rig(delay: 0)
        r.engine.resyncClock()
        try r.engine.aiSetAPIKey(keyText)
        try r.engine.aiConfigure(enabled: true, criteria: "x")
        r.engine.aiRegister([notes])
        r.time.advance(1000)
        XCTAssertFalse(blockedIDs(r).isEmpty)                      // unjudged for ages: blocked
        try r.engine.aiConfigure(enabled: false, criteria: "x")    // no delay: off at once
        try r.engine.aiConfigure(enabled: true, criteria: "x")
        XCTAssertTrue(blockedIDs(r).isEmpty)                       // grace starts over
    }

    // MARK: - Allowing is looser

    func testAllowingABlockedAppWaitsTheAIDelayAndBlockingAgainIsInstant() throws {
        let (r, _, runner) = try setUp()
        try r.engine.setDelay(.ai, seconds: 300)
        runner.runOnce()

        let waiting = try r.engine.aiApprove(key: game.key)
        XCTAssertEqual(waiting.pending.count, 1)
        XCTAssertEqual(waiting.pending[0].remaining, 300, accuracy: 0.5)
        XCTAssertEqual(blockedIDs(r), [game.bundleID])
        XCTAssertTrue(r.engine.aiAppViews().first { $0.key == game.key }?.approvalWaiting ?? false)

        r.time.advance(301)
        XCTAssertTrue(blockedIDs(r).isEmpty)
        XCTAssertEqual(r.engine.aiAppViews().first { $0.key == game.key }?.status, .approved)

        try r.engine.aiUnapprove(key: game.key)
        XCTAssertEqual(blockedIDs(r), [game.bundleID])
    }

    func testAnApprovalCanBeCancelledWhileWaiting() throws {
        let (r, _, runner) = try setUp()
        try r.engine.setDelay(.ai, seconds: 300)
        runner.runOnce()
        try r.engine.aiApprove(key: game.key)
        try r.engine.aiUnapprove(key: game.key)
        XCTAssertTrue(r.engine.status().pending.isEmpty)
        r.time.advance(400)
        XCTAssertEqual(blockedIDs(r), [game.bundleID])
    }

    // MARK: - Criteria, switch and key rules

    func testAddingToTheCriteriaIsInstantAndRewritingWaits() throws {
        let (r, fake, runner) = try setUp()
        try r.engine.setDelay(.ai, seconds: 600)
        runner.runOnce()
        XCTAssertEqual(fake.calls.count, 3)

        let more = try r.engine.aiConfigure(enabled: true, criteria: "Block games. Also block chat apps.")
        XCTAssertEqual(more.ai.criteria, "Block games. Also block chat apps.")
        XCTAssertTrue(more.pending.isEmpty)
        runner.runOnce()                                           // every app is judged again
        XCTAssertEqual(fake.calls.count, 6)
        XCTAssertEqual(fake.criteriaSeen.last, "Block games. Also block chat apps.")

        let rewrite = try r.engine.aiConfigure(enabled: true, criteria: "Block nothing")
        XCTAssertEqual(rewrite.ai.criteria, "Block games. Also block chat apps.")   // not yet
        XCTAssertEqual(rewrite.pending.count, 1)
        r.time.advance(601)
        XCTAssertEqual(r.engine.status().ai.criteria, "Block nothing")
    }

    func testTurningItOffWaitsAndSwitchingBackOnCancels() throws {
        let (r, _, runner) = try setUp()
        try r.engine.setDelay(.ai, seconds: 300)
        runner.runOnce()
        let off = try r.engine.aiConfigure(enabled: false, criteria: "Block games")
        XCTAssertTrue(off.ai.enabled)
        XCTAssertEqual(off.pending.count, 1)
        XCTAssertEqual(blockedIDs(r), [game.bundleID])

        let back = try r.engine.aiConfigure(enabled: true, criteria: "Block games")
        XCTAssertTrue(back.pending.isEmpty)

        try r.engine.aiConfigure(enabled: false, criteria: "Block games")
        r.time.advance(301)
        XCTAssertFalse(r.engine.status().ai.enabled)
        XCTAssertTrue(blockedIDs(r).isEmpty)
    }

    func testRemovingTheKeyWaitsAndThenTurnsTheFilterOff() throws {
        let (r, _, _) = try setUp()
        try r.engine.setDelay(.ai, seconds: 300)
        let asked = try r.engine.aiSetAPIKey("")
        XCTAssertTrue(asked.aiHasKey)
        XCTAssertEqual(asked.pending.count, 1)
        r.time.advance(301)
        let after = r.engine.status()
        XCTAssertFalse(after.aiHasKey)
        XCTAssertFalse(after.ai.enabled)
        // saving a key again before it happens would have cancelled the removal
    }

    func testSavingAKeyCancelsAWaitingRemoval() throws {
        let (r, _, _) = try setUp()
        try r.engine.setDelay(.ai, seconds: 300)
        try r.engine.aiSetAPIKey("")
        try r.engine.aiSetAPIKey(String(repeating: "z", count: 30))
        XCTAssertTrue(r.engine.status().pending.isEmpty)
        r.time.advance(400)
        XCTAssertTrue(r.engine.status().aiHasKey)
    }

    func testTheKeyNeverAppearsInStatusOrEvents() throws {
        let (r, _, _) = try setUp()
        let status = String(data: try JSONEncoder().encode(r.engine.status()), encoding: .utf8) ?? ""
        let events = String(data: try JSONEncoder().encode(r.engine.recentEvents()), encoding: .utf8) ?? ""
        XCTAssertFalse(status.contains(keyText))
        XCTAssertFalse(events.contains(keyText))
    }

    func testUninstallWaitsTheLongestDelayIncludingTheAIOne() throws {
        let r = try Rig(delay: 0)
        try r.engine.setDelay(.ai, seconds: 1500)
        XCTAssertEqual(try r.engine.requestUninstall().pendingUninstall?.remaining ?? -1, 1500, accuracy: 0.5)
    }

    func testTheDevResetSwitchesTheFilterOffSoYouCantGetStuck() throws {
        let (r, _, _) = try setUp()
        r.time.advance(200)
        XCTAssertFalse(blockedIDs(r).isEmpty)
        r.engine.devReset()
        XCTAssertTrue(blockedIDs(r).isEmpty)
    }
}

final class AIPlumbingTests: XCTestCase {
    func testParsingTheModelsReply() {
        XCTAssertEqual(AIPrompt.parse(#"{"blocked": true, "reason": "It is a game"}"#)?.blocked, true)
        XCTAssertEqual(AIPrompt.parse("Sure!\n{\"blocked\": false, \"reason\": \"Notes app\"}\nDone")?.reason, "Notes app")
        XCTAssertNil(AIPrompt.parse("I cannot tell"))
        XCTAssertNil(AIPrompt.parse(#"{"reason": "no verdict"}"#))
    }

    func testThePromptHasTheRulesAndTheApp() {
        let app = InstalledApp(bundleID: "com.x.y", name: "Foo", path: "/Applications/Foo.app", category: "public.app-category.games")
        let text = AIPrompt.build(app: app, criteria: "No games please")
        XCTAssertTrue(text.contains("No games please"))
        XCTAssertTrue(text.contains("Foo"))
        XCTAssertTrue(text.contains("com.x.y"))
        XCTAssertTrue(text.contains("public.app-category.games"))
    }

    func testFingerprintIsStableAndSensitive() {
        XCTAssertEqual(AIPrompt.fingerprint("abc"), AIPrompt.fingerprint("abc"))
        XCTAssertNotEqual(AIPrompt.fingerprint("abc"), AIPrompt.fingerprint("abd"))
    }

    func testScanningFindsAppsAndSkipsProtectedOnes() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("focuslock-apps-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }

        func makeApp(_ relative: String, _ plist: [String: Any]) throws {
            let contents = root.appendingPathComponent(relative).appendingPathComponent("Contents")
            try FileManager.default.createDirectory(at: contents, withIntermediateDirectories: true)
            let data = try PropertyListSerialization.data(fromPropertyList: plist, format: .xml, options: 0)
            try data.write(to: contents.appendingPathComponent("Info.plist"))
        }
        try makeApp("Foo.app", ["CFBundleIdentifier": "com.x.Foo", "CFBundleName": "Foo", "LSApplicationCategoryType": "public.app-category.games"])
        try makeApp("Utilities/Bar.app", ["CFBundleIdentifier": "com.x.Bar", "CFBundleDisplayName": "Bar Pro", "CFBundleName": "Bar"])
        try makeApp("Finder.app", ["CFBundleIdentifier": "com.apple.finder"])
        try makeApp("NoID.app", ["CFBundleName": "NoID"])

        let apps = AppInventory.scan(roots: [root.path])
        XCTAssertEqual(apps.map { $0.bundleID }.sorted(), ["com.x.Bar", "com.x.Foo"])
        XCTAssertEqual(apps.first { $0.bundleID == "com.x.Bar" }?.name, "Bar Pro")
        XCTAssertEqual(apps.first { $0.bundleID == "com.x.Foo" }?.category, "public.app-category.games")
        XCTAssertEqual(apps.first { $0.bundleID == "com.x.Foo" }?.key, "com.x.foo")
        XCTAssertFalse(apps.contains { $0.isSystem })
    }
}
