import XCTest
@testable import FocusLockCore

/// Per-item schedules. The fake machine's clock reads 08:00 UTC on a Friday when a test starts.
final class ItemScheduleTests: XCTestCase {
    private let app = BlockedApp(bundleID: "com.example.Game", displayName: "Game")
    private let site = "reddit.com"
    private let addon = ProtectedExtension(id: "focus@example.com", name: "Focus", source: "https://example.com/f.xpi")

    /// A window around 08:00 (open now) and one in the afternoon (closed now).
    private func window(_ kind: ItemKind, _ key: String, open: Bool, enabled: Bool = true) -> ItemWindow {
        let schedule = Schedule(
            name: open ? "Morning" : "Afternoon", weekdays: Set(1...7),
            startMinute: open ? 7 * 60 : 13 * 60, endMinute: open ? 9 * 60 : 14 * 60,
            timeZoneID: "UTC", enabled: enabled
        )
        return ItemWindow(kind: kind, key: key, schedule: schedule)
    }

    private func prepareRig(_ r: Rig) {
        r.engine.resyncClock()
        var config = r.engine.config()
        config.blockedApps = [app]
        config.blockedDomains = [site]
        config.protectedExtensions = [addon]
        r.engine.updateConfig(config)
    }

    // MARK: Enforcement

    func testNoWindowMeansBlockedOnlyDuringALock() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        var snap = r.engine.enforcementSnapshot()
        XCTAssertTrue(snap.appsNow.isEmpty)
        XCTAssertTrue(snap.domainsNow.isEmpty)
        XCTAssertEqual(snap.protectedExtensions.map { $0.id }, [addon.id])   // extensions are always protected

        try r.engine.startTimer(minutes: 30, mode: .blockList)
        snap = r.engine.enforcementSnapshot()
        XCTAssertEqual(snap.appsNow, [app])
        XCTAssertEqual(snap.domainsNow, [site])
    }

    func testAnOpenWindowBlocksWithoutALock() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        var config = r.engine.config()
        config.windows = [window(.app, app.scheduleKey, open: true), window(.website, site, open: false)]
        r.engine.updateConfig(config)

        let snap = r.engine.enforcementSnapshot()
        XCTAssertFalse(snap.status.isLocked)
        XCTAssertEqual(snap.appsNow, [app])        // its window is open
        XCTAssertTrue(snap.domainsNow.isEmpty)     // its window is closed
    }

    func testTheWindowOpensAndClosesAsTimePasses() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        var config = r.engine.config()
        config.windows = [window(.website, site, open: true)]      // 07:00-09:00
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.enforcementSnapshot().domainsNow, [site])
        r.time.advance(2 * 3600)                                   // 10:00
        r.engine.resyncClock()
        XCTAssertTrue(r.engine.enforcementSnapshot().domainsNow.isEmpty)
    }

    func testADisabledWindowDoesNothing() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        var config = r.engine.config()
        config.windows = [window(.app, app.scheduleKey, open: true, enabled: false)]
        r.engine.updateConfig(config)
        XCTAssertTrue(r.engine.enforcementSnapshot().appsNow.isEmpty)
    }

    func testAnExtensionWithWindowsIsProtectedOnlyInThem() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        var config = r.engine.config()
        config.windows = [window(.addon, addon.id, open: false)]    // closed now
        r.engine.updateConfig(config)
        XCTAssertTrue(r.engine.enforcementSnapshot().protectedExtensions.isEmpty)

        try r.engine.startTimer(minutes: 30, mode: .blockList)       // a running lock protects everything
        XCTAssertEqual(r.engine.enforcementSnapshot().protectedExtensions.map { $0.id }, [addon.id])
    }

    func testAnExtensionIsProtectedWhileItsWindowIsOpen() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        var config = r.engine.config()
        config.windows = [window(.addon, addon.id, open: true)]
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.enforcementSnapshot().protectedExtensions.map { $0.id }, [addon.id])
    }

    // MARK: Delay rules

    func testAddingAWindowToAnAppOrSiteIsInstant() throws {
        let r = try Rig()                       // every tab has a 30 minute delay
        prepareRig(r)
        var config = r.engine.config()
        config.windows = [window(.app, app.scheduleKey, open: true), window(.website, site, open: true)]
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().windows.count, 2)
        XCTAssertTrue(r.engine.status().pending.isEmpty)
    }

    func testRemovingAnAppWindowWaitsTheAppsDelay() throws {
        let r = try Rig()
        prepareRig(r)
        let w = window(.app, app.scheduleKey, open: true)
        var config = r.engine.config()
        config.windows = [w]
        r.engine.updateConfig(config)

        config.windows = []
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().windows, [w])             // still there
        XCTAssertEqual(r.engine.status().pending.count, 1)
        XCTAssertEqual(r.engine.status().pending.first?.action, PendingAction.removeItemWindow(w))

        r.time.advance(Rig.delay + 5)
        r.engine.resyncClock()
        XCTAssertTrue(r.engine.config().windows.isEmpty)
    }

    func testEachKindUsesItsOwnTabsDelay() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        try r.engine.setDelay(.websites, seconds: 900)
        let appWindow = window(.app, app.scheduleKey, open: true)
        let siteWindow = window(.website, site, open: true)
        var config = r.engine.config()
        config.windows = [appWindow, siteWindow]
        r.engine.updateConfig(config)

        config.windows = []
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().windows, [siteWindow])    // the app's window had no delay
        XCTAssertEqual(r.engine.status().pending.first?.remaining ?? 0, 900, accuracy: 2)
    }

    func testWidenedWindowIsInstantButShortenedOneWaits() throws {
        let r = try Rig()
        prepareRig(r)
        let w = window(.app, app.scheduleKey, open: true)             // 07:00-09:00
        var config = r.engine.config()
        config.windows = [w]
        r.engine.updateConfig(config)

        var wider = w
        wider.schedule.startMinute = 6 * 60
        config.windows = [wider]
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().windows, [wider])           // stricter: instant

        var shorter = wider
        shorter.schedule.endMinute = 7 * 60 + 30
        config.windows = [shorter]
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().windows, [wider])           // looser: old one stays
        XCTAssertEqual(r.engine.status().pending.first?.action, PendingAction.replaceItemWindow(shorter))
    }

    func testSwitchingAWindowOffWaitsButOnIsInstant() throws {
        let r = try Rig()
        prepareRig(r)
        let w = window(.website, site, open: true)
        var config = r.engine.config()
        config.windows = [w]
        r.engine.updateConfig(config)

        var off = w
        off.schedule.enabled = false
        config.windows = [off]
        r.engine.updateConfig(config)
        XCTAssertTrue(r.engine.config().windows[0].schedule.enabled)   // still on
        XCTAssertEqual(r.engine.status().pending.count, 1)
    }

    func testCancellingARemovalByPuttingTheWindowBack() throws {
        let r = try Rig()
        prepareRig(r)
        let w = window(.app, app.scheduleKey, open: true)
        var config = r.engine.config()
        config.windows = [w]
        r.engine.updateConfig(config)
        config.windows = []
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.status().pending.count, 1)

        config.windows = [w]
        r.engine.updateConfig(config)
        XCTAssertTrue(r.engine.status().pending.isEmpty)
    }

    // MARK: Extensions are the other way round

    func testTheFirstWindowOfAnExtensionNarrowsItSoItWaits() throws {
        let r = try Rig()
        prepareRig(r)
        let w = window(.addon, addon.id, open: false)
        var config = r.engine.config()
        config.windows = [w]
        r.engine.updateConfig(config)
        XCTAssertTrue(r.engine.config().windows.isEmpty)              // not yet: it is protected all the time now
        XCTAssertEqual(r.engine.status().pending.first?.action, PendingAction.addItemWindow(w))
        XCTAssertEqual(r.engine.enforcementSnapshot().protectedExtensions.map { $0.id }, [addon.id])

        r.time.advance(Rig.delay + 5)
        r.engine.resyncClock()
        XCTAssertEqual(r.engine.config().windows, [w])
        XCTAssertTrue(r.engine.enforcementSnapshot().protectedExtensions.isEmpty)
    }

    func testASecondWindowOfAnExtensionIsInstantAndTheLastRemovalToo() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        let first = window(.addon, addon.id, open: false)
        var config = r.engine.config()
        config.windows = [first]
        r.engine.updateConfig(config)                                  // no delay, so it lands at once
        try r.engine.setDelay(.extensions, seconds: 1200)

        var second = window(.addon, addon.id, open: true)
        second.schedule.id = UUID()
        config = r.engine.config()
        config.windows = [first, second]
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().windows.count, 2)             // more protection: instant

        config.windows = [first]                                       // drop one of two: looser, waits
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().windows.count, 2)
        XCTAssertEqual(r.engine.status().pending.count, 1)

        config = r.engine.config()
        config.windows = []                                            // none left: always protected again
        r.engine.updateConfig(config)
        XCTAssertTrue(r.engine.config().windows.isEmpty)
        XCTAssertEqual(r.engine.enforcementSnapshot().protectedExtensions.map { $0.id }, [addon.id])
    }

    // MARK: Housekeeping

    func testWindowsStayWhileAnItemIsPausedAndGoWhenItIsDeleted() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        let w = window(.website, site, open: true)
        var config = r.engine.config()
        config.windows = [w]
        r.engine.updateConfig(config)

        config = r.engine.config()
        config.blockedDomains = []                                      // no delay: moves to Paused
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().pausedDomains, [site])
        XCTAssertEqual(r.engine.config().windows, [w])
        XCTAssertTrue(r.engine.enforcementSnapshot().domainsNow.isEmpty)   // paused means not enforced

        config = r.engine.config()
        config.blockedDomains = [site]                                  // restore brings the schedule back
        config.pausedDomains = []
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.enforcementSnapshot().domainsNow, [site])

        config = r.engine.config()
        config.blockedDomains = []
        r.engine.updateConfig(config)
        config = r.engine.config()
        config.pausedDomains = []                                       // delete for good
        r.engine.updateConfig(config)
        XCTAssertTrue(r.engine.config().windows.isEmpty)
    }

    func testAWindowForAnItemThatIsNotListedIsDropped() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        var config = r.engine.config()
        config.windows = [window(.app, "com.nobody.here", open: true)]
        r.engine.updateConfig(config)
        XCTAssertTrue(r.engine.config().windows.isEmpty)
    }

    func testSiteKeysAreNormalised() throws {
        let r = try Rig(delay: 0)
        prepareRig(r)
        var config = r.engine.config()
        config.windows = [window(.website, "WWW.Reddit.com", open: true)]
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().windows.first?.key, site)
        XCTAssertEqual(r.engine.enforcementSnapshot().domainsNow, [site])
    }

    func testOldSavedFilesWithoutWindowsStillLoad() throws {
        let json = #"{"schedules":[],"blockedApps":[],"blockedDomains":[]}"#
        let config = try JSONDecoder().decode(Config.self, from: Data(json.utf8))
        XCTAssertTrue(config.windows.isEmpty)
    }

    func testAppKeysCoverBundleIDsAndNameRules() {
        XCTAssertEqual(BlockedApp(bundleID: "Com.Example.Game", displayName: "G").scheduleKey, "com.example.game")
        XCTAssertEqual(BlockedApp(nameContains: "Steam", displayName: "Steam").scheduleKey, "name:steam")
    }

    func testAScriptRuleCanHaveItsOwnSchedule() throws {
        let r = try Rig(delay: 0)
        r.engine.resyncClock()
        let script = BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp (command)")
        var config = r.engine.config()
        config.blockedApps = [script]
        config.windows = [window(.app, script.scheduleKey, open: true)]
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().windows.first?.key, "script:yt-dlp")
        XCTAssertEqual(r.engine.enforcementSnapshot().appsNow, [script])
    }
}
