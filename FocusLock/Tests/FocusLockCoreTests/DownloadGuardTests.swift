import XCTest
@testable import FocusLockCore

private final class StubFetcher: VideoInfoFetching {
    var infos: [String: VideoInfo] = [:]
    private(set) var calls = 0
    func fetch(url: String) -> VideoInfo? { calls += 1; return infos[url] }
}

private final class StubJudge: VideoJudge {
    var blockedTitles: Set<String> = []
    var failure: AIError?
    private(set) var calls = 0
    func classify(video: VideoInfo, rules: [String], apiKey: String) -> Result<(blocked: Bool, reason: String), AIError> {
        calls += 1
        if let failure = failure { return .failure(failure) }
        return .success((blockedTitles.contains(video.title ?? ""), "matches a category"))
    }
}

/// The fake machine's clock reads 08:00 UTC when a test starts.
final class DownloadGuardTests: XCTestCase {
    private let keyText = String(repeating: "k", count: 30)
    private func window(_ start: Int, _ end: Int) -> Schedule {
        Schedule(name: "w", weekdays: Set(1...7), startMinute: start, endMinute: end,
                 mode: .fullLock, timeZoneID: "UTC", enabled: true)
    }

    // MARK: - Rules and windows

    func testNormalizeTrimsDedupesAndCaps() {
        let rules = DownloadGuardRules.normalize([" Gaming ", "gaming", "", "Gossip"])
        XCTAssertEqual(rules, ["Gaming", "Gossip"])
        let many = (0..<50).map { "r\($0)" }
        XCTAssertEqual(DownloadGuardRules.normalize(many).count, DownloadGuardSettings.maxRules)
    }

    func testNoWindowMeansAlwaysAndIsTheStrictest() {
        XCTAssertTrue(DownloadGuardRules.windowsAtLeastAsStrict([], than: [window(60, 120)]))
        XCTAssertFalse(DownloadGuardRules.windowsAtLeastAsStrict([window(60, 120)], than: []))
        XCTAssertTrue(DownloadGuardRules.windowsAtLeastAsStrict([window(0, 600)], than: [window(60, 120)]))
        XCTAssertFalse(DownloadGuardRules.windowsAtLeastAsStrict([window(90, 100)], than: [window(60, 120)]))
    }

    func testIsActiveNeedsEnabledRulesAndTheRightTime() {
        let at8 = Date(timeIntervalSince1970: 1_800_000_000)
        var s = DownloadGuardSettings(enabled: true, rules: ["x"], windows: [])
        XCTAssertTrue(DownloadGuardRules.isActive(s, locked: false, at: at8))
        s.windows = [window(13 * 60, 14 * 60)]
        XCTAssertFalse(DownloadGuardRules.isActive(s, locked: false, at: at8))
        XCTAssertTrue(DownloadGuardRules.isActive(s, locked: true, at: at8))     // a lock always applies it
        s.windows = [window(7 * 60, 9 * 60)]
        XCTAssertTrue(DownloadGuardRules.isActive(s, locked: false, at: at8))
        s.rules = []
        XCTAssertFalse(DownloadGuardRules.isActive(s, locked: true, at: at8))
        s.rules = ["x"]; s.enabled = false
        XCTAssertFalse(DownloadGuardRules.isActive(s, locked: true, at: at8))
    }

    // MARK: - Command lines

    func testTargetsFindUrlsAndSkipFlagValues() {
        let args = ["yt-dlp", "-f", "best", "-o", "%(title)s.%(ext)s", "https://youtu.be/abc"]
        XCTAssertEqual(YtDlpCommand.targets(from: args), .urls(["https://youtu.be/abc"]))
        XCTAssertEqual(YtDlpCommand.targets(from: ["yt-dlp", "--version"]), .none)
        XCTAssertEqual(YtDlpCommand.targets(from: ["yt-dlp", "-a", "list.txt"]), .batchFile)
        XCTAssertEqual(YtDlpCommand.targets(from: ["yt-dlp", "ytsearch5:cats"]), .search)
        XCTAssertEqual(YtDlpCommand.targets(from: ["yt-dlp", "dQw4w9WgXc_"]),
                       .urls(["https://www.youtube.com/watch?v=dQw4w9WgXc_"]))
    }

    func testIsDownloaderSeesDirectAndInterpretedRuns() {
        XCTAssertTrue(YtDlpCommand.isDownloader(RunningProcess(pid: 1, executablePath: "/opt/homebrew/bin/yt-dlp", arguments: ["yt-dlp", "https://x"])))
        XCTAssertTrue(YtDlpCommand.isDownloader(RunningProcess(pid: 2, executablePath: "/usr/bin/python3", arguments: ["python3", "/usr/local/bin/yt-dlp", "https://x"])))
        XCTAssertFalse(YtDlpCommand.isDownloader(RunningProcess(pid: 3, executablePath: "/bin/ls", arguments: ["ls"])))
    }

    // MARK: - Reading video pages

    func testOEmbedAndHTMLParsing() {
        let json = Data(#"{"title":"Big Game","author_name":"Chan"}"#.utf8)
        let info = VideoInfoParser.parseOEmbed(json, url: "u")
        XCTAssertEqual(info?.title, "Big Game")
        XCTAssertEqual(info?.channel, "Chan")
        XCTAssertNil(VideoInfoParser.parseOEmbed(Data("nope".utf8), url: "u"))

        let html = #"<html><head><meta property="og:title" content="A &amp; B"><meta name="description" content="About things"></head></html>"#
        let parsed = VideoInfoParser.parseHTML(html, url: "u")
        XCTAssertEqual(parsed.title, "A & B")
        XCTAssertEqual(parsed.description, "About things")
    }

    // MARK: - The runner

    private func runner(_ f: StubFetcher, _ j: StubJudge, now: @escaping () -> Date = Date.init) -> DownloadGuardRunner {
        DownloadGuardRunner(fetcher: f, judge: j, now: now)
    }
    private let url = "https://www.youtube.com/watch?v=abcdefghijk"

    func testBlockedAndAllowedVideos() {
        let f = StubFetcher(), j = StubJudge()
        f.infos[url] = VideoInfo(url: url, title: "Bad")
        f.infos["https://y.com/ok"] = VideoInfo(url: "https://y.com/ok", title: "Good")
        j.blockedTitles = ["Bad"]
        let r = runner(f, j)
        XCTAssertFalse(r.decide(arguments: ["yt-dlp", url], rules: ["x"], apiKey: keyText).allow)
        XCTAssertTrue(r.decide(arguments: ["yt-dlp", "https://y.com/ok"], rules: ["x"], apiKey: keyText).allow)
    }

    func testAnythingUncheckableIsBlocked() {
        let f = StubFetcher(), j = StubJudge()
        let r = runner(f, j)
        XCTAssertFalse(r.decide(arguments: ["yt-dlp", url], rules: ["x"], apiKey: nil).allow)          // no key
        XCTAssertFalse(r.decide(arguments: ["yt-dlp", url], rules: ["x"], apiKey: keyText).allow)      // can't read page
        f.infos[url] = VideoInfo(url: url, title: "T")
        j.failure = .unreachable("offline")
        XCTAssertFalse(r.decide(arguments: ["yt-dlp", url], rules: ["x"], apiKey: keyText).allow)      // AI down
        XCTAssertFalse(r.decide(arguments: ["yt-dlp", "-a", "f.txt"], rules: ["x"], apiKey: keyText).allow)
        XCTAssertTrue(r.decide(arguments: ["yt-dlp", "--version"], rules: ["x"], apiKey: nil).allow)
    }

    func testAnswersAreCachedButFailuresAreNot() {
        let f = StubFetcher(), j = StubJudge()
        f.infos[url] = VideoInfo(url: url, title: "T")
        var clock = Date(timeIntervalSince1970: 1_800_000_000)
        let r = runner(f, j, now: { clock })
        _ = r.decide(arguments: ["yt-dlp", url], rules: ["x"], apiKey: keyText)
        _ = r.decide(arguments: ["yt-dlp", url], rules: ["x"], apiKey: keyText)
        XCTAssertEqual(j.calls, 1)
        clock = clock.addingTimeInterval(DownloadGuardRunner.cacheSeconds + 1)
        _ = r.decide(arguments: ["yt-dlp", url], rules: ["x"], apiKey: keyText)
        XCTAssertEqual(j.calls, 2)

        j.failure = .rejectedKey
        _ = r.decide(arguments: ["yt-dlp", "https://y.com/other"], rules: ["x"], apiKey: keyText)
        f.infos["https://y.com/other"] = VideoInfo(url: "https://y.com/other", title: "O")
        j.failure = .rateLimited
        let before = j.calls
        _ = r.decide(arguments: ["yt-dlp", "https://y.com/other"], rules: ["x"], apiKey: keyText)
        _ = r.decide(arguments: ["yt-dlp", "https://y.com/other"], rules: ["x"], apiKey: keyText)
        XCTAssertEqual(j.calls, before + 2)
    }

    // MARK: - The engine

    private func ready(delay: TimeInterval = 600) throws -> Rig {
        let r = try Rig(delay: delay)
        r.engine.resyncClock()
        try r.engine.aiSetAPIKey(keyText)
        return r
    }

    func testItNeedsAKeyToTurnOn() throws {
        let r = try Rig(delay: 0)
        XCTAssertThrowsError(try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["x"]))) {
            XCTAssertEqual($0 as? EngineError, .aiNeedsKey)
        }
    }

    func testAddingIsInstantAndRemovingWaitsTheAIDelay() throws {
        let r = try ready()
        var s = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["gaming", "gossip"]))
        XCTAssertEqual(s.downloadGuard.rules, ["gaming", "gossip"])
        XCTAssertTrue(s.pending.isEmpty)

        s = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["gaming"]))
        XCTAssertEqual(s.downloadGuard.rules, ["gaming", "gossip"])
        XCTAssertEqual(s.pending.count, 1)
        XCTAssertEqual(s.pending[0].remaining, 600, accuracy: 2)

        r.time.advance(601)
        r.engine.resyncClock()
        XCTAssertEqual(r.engine.status().downloadGuard.rules, ["gaming"])
    }

    func testPuttingACategoryBackCancelsItsRemoval() throws {
        let r = try ready()
        _ = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["gaming"]))
        var s = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: []))
        XCTAssertEqual(s.pending.count, 1)
        s = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["gaming"]))
        XCTAssertTrue(s.pending.isEmpty)
    }

    func testTurningOffWaits() throws {
        let r = try ready()
        _ = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["gaming"]))
        var s = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: false, rules: ["gaming"]))
        XCTAssertTrue(s.downloadGuard.enabled)
        XCTAssertEqual(s.pending.count, 1)
        r.time.advance(601)
        r.engine.resyncClock()
        s = r.engine.status()
        XCTAssertFalse(s.downloadGuard.enabled)
    }

    func testNarrowingTheScheduleWaitsAndWideningIsInstant() throws {
        let r = try ready()
        // A first window narrows "always", so it waits; let it through.
        _ = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["x"], windows: [window(60, 600)]))
        r.time.advance(601)
        r.engine.resyncClock()
        // Wider: instant.
        var s = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["x"], windows: [window(0, 700)]))
        XCTAssertEqual(s.downloadGuard.windows.first?.endMinute, 700)
        XCTAssertTrue(s.pending.isEmpty)
        // Narrower: waits.
        s = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["x"], windows: [window(100, 200)]))
        XCTAssertEqual(s.downloadGuard.windows.first?.endMinute, 700)
        XCTAssertEqual(s.pending.count, 1)
        r.time.advance(601)
        r.engine.resyncClock()
        XCTAssertEqual(r.engine.status().downloadGuard.windows.first?.endMinute, 200)
    }

    func testItUsesItsOwnDelayNotTheAIDelay() throws {
        let r = try ready(delay: 100)                       // every tab starts at 100 s
        try r.engine.setDelay(.ai, seconds: 1200)           // raising is instant; downloads stays 100
        _ = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["a", "b"]))
        var s = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["a"]))
        XCTAssertEqual(s.pending.count, 1)
        XCTAssertEqual(s.pending[0].remaining, 100, accuracy: 2)
        r.time.advance(101)
        r.engine.resyncClock()
        s = r.engine.status()
        XCTAssertEqual(s.downloadGuard.rules, ["a"])
        XCTAssertEqual(s.delays[LockArea.ai.rawValue] ?? 0, 1200, accuracy: 0.5)
    }

    func testNoDownloadsDelayMeansLoosenInstantly() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["a", "b"]))
        let s = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["a"]))
        XCTAssertTrue(s.pending.isEmpty)
        XCTAssertEqual(s.downloadGuard.rules, ["a"])
    }

    // MARK: - Ghost categories

    func testDeactivatingWaitsThenLeavesAGreyedOutGhost() throws {
        let r = try ready()
        _ = try r.engine.updateDownloadGuard(DownloadGuardUpdate(addRules: ["gaming", "gossip"]))
        var s = try r.engine.updateDownloadGuard(DownloadGuardUpdate(deactivateRules: ["Gaming"]))
        XCTAssertEqual(s.downloadGuard.rules, ["gaming", "gossip"])           // still checked while waiting
        XCTAssertEqual(s.pending.count, 1)
        r.time.advance(601)
        r.engine.resyncClock()
        s = r.engine.status()
        XCTAssertEqual(s.downloadGuard.rules, ["gossip"])
        XCTAssertEqual(s.downloadGuard.ghosts, ["gaming"])                    // still listed
    }

    func testABringingAGhostBackIsInstantAndDeletingOneIsInstant() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateDownloadGuard(DownloadGuardUpdate(addRules: ["a", "b"]))
        var s = try r.engine.updateDownloadGuard(DownloadGuardUpdate(deactivateRules: ["a", "b"]))
        XCTAssertEqual(s.downloadGuard.rules, [])
        XCTAssertEqual(Set(s.downloadGuard.ghosts), ["a", "b"])
        s = try r.engine.updateDownloadGuard(DownloadGuardUpdate(addRules: ["A"]))
        XCTAssertEqual(s.downloadGuard.rules, ["A"])
        XCTAssertEqual(s.downloadGuard.ghosts, ["b"])
        s = try r.engine.updateDownloadGuard(DownloadGuardUpdate(deleteGhosts: ["B"]))
        XCTAssertEqual(s.downloadGuard.ghosts, [])
        XCTAssertEqual(s.downloadGuard.rules, ["A"])                          // an active one is never deleted this way
        s = try r.engine.updateDownloadGuard(DownloadGuardUpdate(deleteGhosts: ["a"]))
        XCTAssertEqual(s.downloadGuard.rules, ["A"])
    }

    func testAGhostIsNotChecked() throws {
        let r = try ready(delay: 0)
        _ = try r.engine.updateDownloadGuard(DownloadGuardUpdate(enabled: true, addRules: ["a"]))
        XCTAssertEqual(r.engine.downloadGuardJob()?.rules, ["a"])
        _ = try r.engine.updateDownloadGuard(DownloadGuardUpdate(deactivateRules: ["a"]))
        XCTAssertNil(r.engine.downloadGuardJob())                             // no active category, nothing to check
    }

    func testChangingOnePartLeavesAWaitingChangeInAnotherPartAlone() throws {
        let r = try ready()
        _ = try r.engine.updateDownloadGuard(DownloadGuardUpdate(enabled: true, addRules: ["a"]))
        var s = try r.engine.updateDownloadGuard(DownloadGuardUpdate(deactivateRules: ["a"]))
        let waiting = s.pending[0]
        r.time.advance(100)
        s = try r.engine.updateDownloadGuard(DownloadGuardUpdate(addRules: ["b"]))      // adds another; leaves a's countdown
        XCTAssertEqual(s.pending.count, 1)
        XCTAssertEqual(s.pending[0].id, waiting.id)
        XCTAssertLessThan(s.pending[0].remaining, 600 - 90)
        s = try r.engine.updateDownloadGuard(DownloadGuardUpdate(addRules: ["a"]))      // putting it back cancels the wait
        XCTAssertTrue(s.pending.isEmpty)
    }

    func testOldSavedSettingsWithoutGhostsStillLoad() throws {
        let json = Data(#"{"enabled":true,"rules":["x"],"windows":[]}"#.utf8)
        let loaded = try JSONDecoder().decode(DownloadGuardSettings.self, from: json)
        XCTAssertEqual(loaded.rules, ["x"])
        XCTAssertEqual(loaded.ghosts, [])
    }

    func testTheJobOnlyExistsWhenTheGuardApplies() throws {
        let r = try ready(delay: 0)
        XCTAssertNil(r.engine.downloadGuardJob())
        _ = try r.engine.updateDownloadGuard(DownloadGuardSettings(enabled: true, rules: ["x"], windows: [window(13 * 60, 14 * 60)]))
        XCTAssertNil(r.engine.downloadGuardJob())                       // 08:00, outside the window
        r.time.advance(5.5 * 3600)                                      // 13:30, inside the window
        r.engine.resyncClock()
        XCTAssertEqual(r.engine.downloadGuardJob()?.rules, ["x"])
    }
}
