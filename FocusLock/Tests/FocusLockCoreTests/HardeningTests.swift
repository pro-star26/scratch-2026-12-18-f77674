import XCTest
@testable import FocusLockCore

// MARK: - Engine: protection flag and event log

final class ProtectionFlagTests: XCTestCase {

    func testProtectionIsOnByDefaultAndStaysOnAfterALock() throws {
        let r = try Rig()
        try r.prepare()
        XCTAssertTrue(r.engine.status().protectionOn)
        XCTAssertTrue(r.engine.enforcementSnapshot().protectionWanted)

        try r.engine.startTimer(minutes: 10, mode: .blockList)
        XCTAssertTrue(r.engine.enforcementSnapshot().protectionWanted)
        r.time.advance(10 * 60 + 1)
        XCTAssertTrue(r.engine.enforcementSnapshot().protectionWanted)
    }

    func testTurningProtectionOffWaitsTheLongestDelayAndTurningItOnIsInstant() throws {
        let r = try Rig(delay: 0)
        try r.prepare()
        try r.engine.setDelay(.apps, seconds: 600)
        try r.engine.setDelay(.ai, seconds: 1800)           // the longest one decides

        var s = try r.engine.setProtection(false)
        XCTAssertTrue(s.protectionOn)                        // still on, waiting
        XCTAssertEqual(s.pending.first?.action, PendingAction.disableProtection)
        XCTAssertEqual(s.pending.first?.remaining ?? 0, 1800, accuracy: 2)
        XCTAssertTrue(r.engine.enforcementSnapshot().protectionWanted)

        s = try r.engine.setProtection(true)                 // changing your mind is instant
        XCTAssertTrue(s.pending.isEmpty)

        _ = try r.engine.setProtection(false)
        r.time.advance(1805)
        r.engine.resyncClock()
        XCTAssertFalse(r.engine.status().protectionOn)
        XCTAssertFalse(r.engine.enforcementSnapshot().protectionWanted)

        s = try r.engine.setProtection(true)
        XCTAssertTrue(s.protectionOn)
        XCTAssertTrue(r.engine.enforcementSnapshot().protectionWanted)
    }

    func testAnyLockForcesProtectionEvenWhileItIsOff() throws {
        let r = try Rig(delay: 0)
        try r.prepare()
        try r.engine.setProtection(false)                    // no delay: off at once
        XCTAssertFalse(r.engine.enforcementSnapshot().protectionWanted)
        try r.engine.startTimer(minutes: 10, mode: .blockList)
        XCTAssertTrue(r.engine.enforcementSnapshot().protectionWanted)
    }

    func testRecordedEventsAreKeptInOrder() throws {
        let r = try Rig()
        r.engine.recordEvent("fileRestored", "focuslockd was missing")
        r.engine.recordEvent("serviceRevived", "watchdog was unloaded")
        let kinds = r.engine.recentEvents().map { $0.kind }
        XCTAssertEqual(Array(kinds.suffix(2)), ["fileRestored", "serviceRevived"])
    }

    func testRequestedAndLoosenedChangesAreLogged() throws {
        let r = try Rig()
        r.engine.updateConfig(Config(blockedDomains: ["a.com"]))
        r.engine.updateConfig(Config())
        r.time.advance(Rig.delay + 1)
        _ = r.engine.status()
        let kinds = r.engine.recentEvents().map { $0.kind }
        XCTAssertTrue(kinds.contains("requested"))
        XCTAssertTrue(kinds.contains("loosened"))
    }
}

// MARK: - Guard kit: markers, logs, backups, repair

private final class FakeLaunchControl: LaunchControl {
    var states: [String: LaunchJobState] = [:]
    var calls: [String] = []

    func state(of label: String) -> LaunchJobState { states[label] ?? .notLoaded }
    func enable(label: String) { calls.append("enable \(label)") }
    func bootstrap(plist: String) { calls.append("bootstrap") }
    func kickstart(label: String) { calls.append("kickstart \(label)") }
}

final class GuardKitTests: XCTestCase {
    private var root = ""

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("focuslock-test-\(UUID().uuidString)").path
        try FileManager.default.createDirectory(atPath: root, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(atPath: root)
    }

    private func write(_ path: String, _ text: String) throws {
        let folder = (path as NSString).deletingLastPathComponent
        try FileManager.default.createDirectory(atPath: folder, withIntermediateDirectories: true)
        try text.write(toFile: path, atomically: true, encoding: .utf8)
    }

    private func read(_ path: String) -> String? {
        try? String(contentsOfFile: path, encoding: .utf8)
    }

    private func exists(_ path: String) -> Bool {
        FileManager.default.fileExists(atPath: path)
    }

    /// A fake install under the temp folder, with backups taken.
    private func installed() throws -> (GuardLayout, GuardKit, FakeLaunchControl) {
        let layout = GuardLayout(root: root)
        try write(layout.daemonBinary, "daemon-binary-v1")
        try write(layout.watchdogBinary, "watchdog-binary-v1")
        try write(layout.ctlBinary, "ctl-binary-v1")
        try write(layout.daemonPlist, "daemon-plist")
        try write(layout.watchdogPlist, "watchdog-plist")
        try write(layout.appAgentPlist, "agent-plist")
        try write(layout.appExecutable, "app-executable-v1")
        let fake = FakeLaunchControl()
        let kit = GuardKit(layout: layout, control: fake)
        XCTAssertEqual(kit.refreshBackups(), 7)
        return (layout, kit, fake)
    }

    // MARK: marker

    func testMarkerIsActiveWhenFreshAndExpiresAfterTwoMinutes() throws {
        let path = root + "/marker"
        let base = Date(timeIntervalSince1970: 1_800_000_000)
        XCTAssertFalse(UninstallMarker.isActive(at: path, now: base))
        XCTAssertTrue(UninstallMarker.write(at: path, now: base))
        XCTAssertTrue(UninstallMarker.isActive(at: path, now: base.addingTimeInterval(60)))
        XCTAssertFalse(UninstallMarker.isActive(at: path, now: base.addingTimeInterval(121)))
        UninstallMarker.clear(at: path)
        XCTAssertFalse(UninstallMarker.isActive(at: path, now: base))
    }

    func testAMarkerDatedInTheFutureIsIgnored() throws {
        let path = root + "/marker"
        let base = Date(timeIntervalSince1970: 1_800_000_000)
        XCTAssertTrue(UninstallMarker.write(at: path, now: base.addingTimeInterval(86_400)))
        XCTAssertFalse(UninstallMarker.isActive(at: path, now: base))
    }

    // MARK: log

    func testGuardLogRoundTripsAndStripsSeparators() throws {
        let path = root + "/log/guard-events.log"
        let t = Date(timeIntervalSince1970: 1_800_000_000)
        GuardLog.append(path: path, kind: "fileRestored", detail: "line one\nline\ttwo", now: t)
        GuardLog.append(path: path, kind: "serviceRevived", detail: "watchdog", now: t.addingTimeInterval(5))
        let events = GuardLog.read(path: path)
        XCTAssertEqual(events.map { $0.kind }, ["fileRestored", "serviceRevived"])
        XCTAssertEqual(events[0].detail, "line one line two")
        XCTAssertEqual(events[1].at.timeIntervalSince1970, 1_800_000_005, accuracy: 0.5)
        XCTAssertTrue(GuardLog.read(path: root + "/nothing").isEmpty)
    }

    func testJobStateParsing() {
        XCTAssertEqual(LaunchJobState.parse(printOutput: "x = 1\n\tstate = running\n"), .running)
        XCTAssertEqual(LaunchJobState.parse(printOutput: "x = 1\n\tstate = not running\n"), .stopped)
    }

    // MARK: backups

    func testBackupsAreNeverOverwritten() throws {
        let (layout, kit, _) = try installed()
        try write(layout.daemonBinary, "a different binary")
        XCTAssertEqual(kit.refreshBackups(), 0)
        let backup = layout.guardDir + "/focuslockd"
        XCTAssertEqual(read(backup), "daemon-binary-v1")
    }

    // MARK: repair

    func testAHealthyInstallNeedsNoRepairs() throws {
        let (_, kit, fake) = try installed()
        fake.states["com.focuslock.daemon"] = .running
        XCTAssertTrue(kit.reconcile(.daemon).isEmpty)
        XCTAssertTrue(fake.calls.isEmpty)
    }

    func testDeletedDaemonFilesAreRestoredAndTheServiceReloaded() throws {
        let (layout, kit, fake) = try installed()
        try FileManager.default.removeItem(atPath: layout.daemonBinary)
        try FileManager.default.removeItem(atPath: layout.daemonPlist)

        let actions = kit.reconcile(.daemon)

        XCTAssertEqual(read(layout.daemonBinary), "daemon-binary-v1")
        XCTAssertEqual(read(layout.daemonPlist), "daemon-plist")
        XCTAssertEqual(actions.filter { $0.kind == "fileRestored" }.count, 2)
        XCTAssertTrue(actions.contains { $0.kind == "serviceRevived" })
        XCTAssertEqual(fake.calls, ["enable com.focuslock.daemon", "bootstrap", "kickstart com.focuslock.daemon"])
    }

    func testLoadedButStoppedServiceIsKickstarted() throws {
        let (_, kit, fake) = try installed()
        fake.states["com.focuslock.watchdog"] = .stopped
        let actions = kit.reconcile(.watchdog)
        XCTAssertEqual(actions.map { $0.kind }, ["serviceRestarted"])
        XCTAssertEqual(fake.calls, ["kickstart com.focuslock.watchdog"])
    }

    func testAReplacedBinaryIsPutBack() throws {
        let (layout, kit, fake) = try installed()
        fake.states["com.focuslock.daemon"] = .running
        try write(layout.daemonBinary, "#!/bin/sh\nexit 0\n")      // a different size
        let actions = kit.reconcile(.daemon)
        XCTAssertEqual(read(layout.daemonBinary), "daemon-binary-v1")
        XCTAssertEqual(actions.map { $0.kind }, ["fileRestored"])
    }

    func testADeletedAppBundleIsRestored() throws {
        let (layout, kit, fake) = try installed()
        fake.states["com.focuslock.daemon"] = .running
        try FileManager.default.removeItem(atPath: layout.appBundle)
        _ = kit.reconcile(.daemon)
        XCTAssertEqual(read(layout.appExecutable), "app-executable-v1")
    }

    func testWatchdogGuardOnlyTouchesTheWatchdogsFiles() throws {
        let (layout, kit, fake) = try installed()
        fake.states["com.focuslock.watchdog"] = .running
        try FileManager.default.removeItem(atPath: layout.daemonBinary)
        try FileManager.default.removeItem(atPath: layout.watchdogBinary)
        _ = kit.reconcile(.watchdog)
        XCTAssertTrue(exists(layout.watchdogBinary))
        XCTAssertFalse(exists(layout.daemonBinary))
    }

    func testNothingIsRepairedWhileTheStandDownMarkerIsFresh() throws {
        let (layout, kit, fake) = try installed()
        try FileManager.default.removeItem(atPath: layout.daemonBinary)
        XCTAssertTrue(UninstallMarker.write(at: layout.markerPath))
        XCTAssertTrue(kit.isStandingDown)
        XCTAssertTrue(kit.reconcile(.daemon).isEmpty)
        XCTAssertFalse(exists(layout.daemonBinary))
        XCTAssertTrue(fake.calls.isEmpty)
    }

    func testMissingBackupsMeanNothingCanBeRestored() throws {
        let layout = GuardLayout(root: root)
        let fake = FakeLaunchControl()
        let kit = GuardKit(layout: layout, control: fake)
        fake.states["com.focuslock.daemon"] = .running
        XCTAssertTrue(kit.reconcile(.daemon).isEmpty)
    }

    // MARK: uninstall script

    func testUninstallScriptStopsServicesUnflagsAndRemovesEverything() {
        let layout = GuardLayout(root: "", supportDir: "/var/db/focuslock")
        let script = UninstallScript.render(layout: layout, consoleUID: 501, scriptPath: "/var/db/focuslock-uninstall.sh")
        XCTAssertTrue(script.hasPrefix("#!/bin/sh"))
        XCTAssertTrue(script.contains("bootout system/com.focuslock.watchdog"))
        XCTAssertTrue(script.contains("bootout system/com.focuslock.daemon"))
        XCTAssertTrue(script.contains("bootout gui/501/com.focuslock.app"))
        XCTAssertTrue(script.contains("chflags -R noschg '/Applications/FocusLock.app'"))
        XCTAssertTrue(script.contains("sed -i '' '/# >>> FOCUSLOCK BEGIN/,/# <<< FOCUSLOCK END/d'"))
        XCTAssertTrue(script.contains("rm -rf '/Applications/FocusLock.app'"))
        XCTAssertTrue(script.contains("rm -rf '/var/db/focuslock'"))
        XCTAssertTrue(script.contains("launchctl remove com.focuslock.uninstall"))
        // The watchdog must be stopped before the daemon, otherwise it would revive it.
        let watchdogAt = script.range(of: "bootout system/com.focuslock.watchdog")!.lowerBound
        let daemonAt = script.range(of: "bootout system/com.focuslock.daemon")!.lowerBound
        XCTAssertLessThan(watchdogAt, daemonAt)
    }

    func testUninstallScriptQuotesPathsSafely() {
        let layout = GuardLayout(root: "/tmp/it's here", supportDir: "/var/db/focuslock")
        let script = UninstallScript.render(layout: layout, consoleUID: nil, scriptPath: "/tmp/x.sh")
        XCTAssertTrue(script.contains("'/tmp/it'\\''s here/Applications/FocusLock.app'"))
        XCTAssertFalse(script.contains("gui/"))
    }
}

final class ServiceGapTests: XCTestCase {
    private let t0 = Date(timeIntervalSince1970: 1_800_000_000)
    private func stamp(boot: String = "A", up: TimeInterval = 1000, locked: Bool = false) -> AliveStamp {
        AliveStamp(bootID: boot, uptime: up, wall: t0, lockActive: locked)
    }

    func testNoPreviousStampMeansNothingToSay() {
        XCTAssertEqual(ServiceGap.evaluate(previous: nil, bootID: "A", uptime: 5, bootsSincePrevious: nil), .none)
    }

    func testAShortRestartIsFineButALongGapWhileAwakeIsNot() {
        XCTAssertEqual(ServiceGap.evaluate(previous: stamp(), bootID: "A", uptime: 1015, bootsSincePrevious: nil), .none)
        XCTAssertEqual(ServiceGap.evaluate(previous: stamp(), bootID: "A", uptime: 1300, bootsSincePrevious: nil), .stopped(seconds: 300))
    }

    func testRebootsAreNotedAndExtraBootsAreSuspicious() {
        XCTAssertEqual(ServiceGap.evaluate(previous: stamp(locked: true), bootID: "B", uptime: 20, bootsSincePrevious: 1), .restarted(whileLocked: true))
        XCTAssertEqual(ServiceGap.evaluate(previous: stamp(), bootID: "B", uptime: 20, bootsSincePrevious: nil), .restarted(whileLocked: false))
        XCTAssertEqual(ServiceGap.evaluate(previous: stamp(), bootID: "C", uptime: 20, bootsSincePrevious: 2), .unseenBoots(count: 1))
    }

    func testLastRebootLinesAreCountedAndUnreadableOutputIsIgnored() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        let now = calendar.date(from: DateComponents(year: 2027, month: 1, day: 15, hour: 12))!
        let since = calendar.date(from: DateComponents(year: 2027, month: 1, day: 15, hour: 8, minute: 30))!
        let output = """
        reboot    ~                         Fri Jan 15 11:50
        reboot    ~                         Fri Jan 15 09:10
        reboot    ~                         Fri Jan 15 07:00

        wtmp begins Mon Dec 14 10:00
        """
        XCTAssertEqual(LastReboot.count(output: output, since: since, now: now, calendar: calendar), 2)
        XCTAssertNil(LastReboot.count(output: "nothing useful", since: since, now: now, calendar: calendar))
    }

    func testTheSentinelIsAThirdGuardedServiceThatIsNotKickstarted() {
        let layout = GuardLayout(root: "/tmp/x")
        XCTAssertEqual(layout.guardedItems(for: .sentinel).count, 1)
        XCTAssertEqual(GuardedService.sentinel.label, "com.focuslock.sentinel")
        XCTAssertFalse(GuardedService.sentinel.staysRunning)
        XCTAssertTrue(GuardedService.daemon.staysRunning)
    }
}
