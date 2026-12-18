import XCTest
@testable import FocusLockCore

final class LockEngineTests: XCTestCase {

    // MARK: - Clock tampering

    func testTimerIgnoresWallClockChanges() throws {
        let r = try Rig()
        try r.startLockedTimer(minutes: 20)

        r.time.wallOffset = 3 * 3600          // user sets the clock 3 hours ahead
        r.time.advance(300)
        XCTAssertEqual(r.engine.status().timerRemaining ?? -1, 900, accuracy: 0.5)

        r.time.wallOffset = -86_400           // ...then a day behind
        r.time.advance(300)
        XCTAssertEqual(r.engine.status().timerRemaining ?? -1, 600, accuracy: 0.5)
        XCTAssertTrue(r.engine.status().isLocked)
    }

    func testTimerExpiresAfterRealTimePasses() throws {
        let r = try Rig()
        try r.startLockedTimer(minutes: 20)
        r.time.advance(20 * 60 + 1)           // includes any time spent asleep
        XCTAssertFalse(r.engine.status().isLocked)
    }

    func testTamperIsDetectedWhenClockMovesAndVerified() throws {
        let r = try Rig()
        try r.startLockedTimer()
        r.time.wallOffset = 4 * 3600
        let snapshot = r.engine.enforcementSnapshot()
        XCTAssertTrue(snapshot.status.tamperSuspected)
        XCTAssertTrue(snapshot.status.isLocked)
    }

    func testDaemonRestartInSameBootLosesNoTime() throws {
        let r = try Rig()
        try r.startLockedTimer(minutes: 20)
        r.time.advance(120)
        try r.restart()                       // crash + relaunch, same boot
        r.time.advance(60)
        XCTAssertEqual(r.engine.status().timerRemaining ?? -1, 1200 - 180, accuracy: 0.5)
    }

    // MARK: - Reboots

    func testRebootOnlineCreditsTimeSpentOff() throws {
        let r = try Rig()
        try r.startLockedTimer(minutes: 20)
        r.time.advance(300)
        r.engine.enforcementSnapshot()        // persists a checkpoint (>15s since last save)

        r.time.reboot(downtime: 600)          // off for 10 min, then 5s of uptime
        try r.restart()
        XCTAssertEqual(r.engine.status().timerRemaining ?? -1, 1200 - 300 - 5, accuracy: 1)

        r.engine.resyncClock()                // network confirms the 10 minutes off
        XCTAssertEqual(r.engine.status().timerRemaining ?? -1, 1200 - 300 - 605, accuracy: 1)
    }

    func testRebootOfflineDoesNotShortenTheLockUntilNetworkConfirms() throws {
        let r = try Rig()
        try r.startLockedTimer(minutes: 20)
        r.time.advance(300)
        r.engine.enforcementSnapshot()

        r.net.online = false
        r.time.reboot(downtime: 600)
        try r.restart()
        r.engine.resyncClock()                // offline: nothing credited
        XCTAssertEqual(r.engine.status().timerRemaining ?? -1, 895, accuracy: 1)

        r.net.online = true
        r.engine.resyncClock()
        XCTAssertEqual(r.engine.status().timerRemaining ?? -1, 295, accuracy: 1)
    }

    func testMovingTheWallClockBeforeRebootGivesNoExtraCredit() throws {
        for offset in [-7200.0, 7200.0] {
            let r = try Rig()
            try r.startLockedTimer(minutes: 20)
            r.time.advance(300)
            r.engine.enforcementSnapshot()

            r.time.wallOffset = offset
            r.time.reboot(downtime: 600)
            try r.restart()
            r.engine.resyncClock()
            XCTAssertEqual(r.engine.status().timerRemaining ?? -1, 295, accuracy: 1, "offset \(offset)")
        }
    }

    func testUnverifiedCheckpointGetsNoDowntimeCredit() throws {
        let r = try Rig(online: false)        // never reached the network before the reboot
        try r.startLockedTimer(minutes: 20)
        r.time.advance(300)
        r.engine.enforcementSnapshot()

        r.time.reboot(downtime: 600)
        r.net.online = true
        try r.restart()
        r.engine.resyncClock()
        XCTAssertEqual(r.engine.status().timerRemaining ?? -1, 895, accuracy: 1)
    }

    // MARK: - Starting and extending (stricter, so instant)

    func testStartingATimerIsInstant() throws {
        let r = try Rig()
        try r.prepare()
        let status = try r.engine.startTimer(minutes: 20, mode: .blockList)
        XCTAssertTrue(status.isLocked)
    }

    func testRunningTimerCanBeExtendedButNotShortened() throws {
        let r = try Rig()
        try r.startLockedTimer(minutes: 60)
        XCTAssertThrowsError(try r.engine.startTimer(minutes: 20, mode: .blockList)) {
            XCTAssertEqual($0 as? EngineError, .alreadyLocked)
        }
        try r.engine.startTimer(minutes: 90, mode: .blockList)
        XCTAssertEqual(r.engine.status().timerRemaining ?? -1, 5400, accuracy: 0.5)
    }

    func testFullLockCannotBeDowngraded() throws {
        let r = try Rig()
        try r.startLockedTimer(minutes: 30, mode: .fullLock)
        XCTAssertThrowsError(try r.engine.startTimer(minutes: 60, mode: .blockList)) {
            XCTAssertEqual($0 as? EngineError, .alreadyLocked)
        }
    }

    func testInvalidDurations() throws {
        let r = try Rig()
        try r.prepare()
        XCTAssertThrowsError(try r.engine.startTimer(minutes: 0, mode: .blockList))
        XCTAssertThrowsError(try r.engine.startTimer(minutes: LockEngine.maxTimerMinutes + 1, mode: .blockList))
    }

    // MARK: - A running lock can't be ended early

    func testWaitingChangesCanBeCancelledInstantly() throws {
        let r = try Rig(delay: 600)
        var config = r.engine.config()
        config.blockedDomains = ["a.com"]
        r.engine.updateConfig(config)
        config.blockedDomains = []
        r.engine.updateConfig(config)
        let id = try XCTUnwrap(r.engine.status().pending.first?.id)
        let after = try r.engine.cancelPending(id: id)
        XCTAssertTrue(after.pending.isEmpty)
        r.time.advance(700)
        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com"])
        XCTAssertThrowsError(try r.engine.cancelPending(id: id))
    }

    func testOldSavedUnlockRequestsAreDroppedOnLoad() throws {
        let r = try Rig(delay: 0)
        try r.startLockedTimer(minutes: 120)
        var state = r.store.state ?? PersistedState()
        state.queued = [
            PendingChange(action: .unlock(minutes: 15), summary: "Unlock", remaining: 1),
            PendingChange(action: .setDelay(area: .lock, seconds: 5), summary: "old", remaining: 1),
        ]
        r.store.state = state
        try r.restart()
        r.time.advance(10)
        XCTAssertTrue(r.engine.status().isLocked)               // the old unlock did not happen
        XCTAssertTrue(r.engine.status().pending.isEmpty)
    }

    func testLockTabHasNoDelay() throws {
        let r = try Rig(delay: 0)
        XCTAssertThrowsError(try r.engine.setDelay(.lock, seconds: 60)) {
            XCTAssertEqual($0 as? EngineError, .invalidDelay)
        }
    }

    // MARK: - The delay itself

    func testEverythingIsInstantByDefault() throws {
        let r = try Rig(delay: 0)
        XCTAssertEqual(r.engine.status().longestDelay, 0)

        var config = r.engine.config()
        config.blockedDomains = ["a.com"]
        r.engine.updateConfig(config)
        config.blockedDomains = []
        r.engine.updateConfig(config)                           // no Websites delay: removed at once
        XCTAssertTrue(r.engine.config().blockedDomains.isEmpty)
        XCTAssertTrue(r.engine.status().pending.isEmpty)
    }

    func testEachTabHasItsOwnDelay() throws {
        let r = try Rig(delay: 0)
        try r.engine.setDelay(.websites, seconds: 600)          // longer = instant
        var config = r.engine.config()
        config.blockedDomains = ["a.com"]
        config.blockedApps = [BlockedApp(bundleID: "com.x.y", displayName: "XY")]
        r.engine.updateConfig(config)

        config.blockedDomains = []
        config.blockedApps = []
        r.engine.updateConfig(config)
        XCTAssertTrue(r.engine.config().blockedApps.isEmpty)    // Apps tab has no delay
        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com"])   // Websites tab waits
        let pending = r.engine.status().pending
        XCTAssertEqual(pending.count, 1)
        XCTAssertEqual(pending[0].remaining, 600, accuracy: 0.5)

        r.time.advance(601)
        XCTAssertTrue(r.engine.config().blockedDomains.isEmpty)
    }

    func testLongerDelayIsInstantShorterDelayWaitsThatTabsCurrentDelay() throws {
        let r = try Rig(delay: 0)
        XCTAssertEqual(try r.engine.setDelay(.apps, seconds: 7200).delay(for: .apps), 7200, accuracy: 0.5)

        let shorter = try r.engine.setDelay(.apps, seconds: 600)
        XCTAssertEqual(shorter.delay(for: .apps), 7200, accuracy: 0.5)       // not yet
        XCTAssertEqual(shorter.pending.count, 1)
        XCTAssertEqual(shorter.pending[0].remaining, 7200, accuracy: 0.5)    // waits the CURRENT delay
        XCTAssertEqual(shorter.delay(for: .websites), 0)                     // other tabs untouched

        r.time.advance(7201)
        XCTAssertEqual(r.engine.status().delay(for: .apps), 600, accuracy: 0.5)
    }

    func testRemovingADelayEntirelyAlsoWaits() throws {
        let r = try Rig(delay: 0)
        try r.engine.setDelay(.apps, seconds: 300)
        let status = try r.engine.setDelay(.apps, seconds: 0)
        XCTAssertEqual(status.delay(for: .apps), 300, accuracy: 0.5)
        r.time.advance(301)
        XCTAssertEqual(r.engine.status().delay(for: .apps), 0)
    }

    func testRaisingTheDelayDropsAWaitingShortening() throws {
        let r = try Rig(delay: 0)
        try r.engine.setDelay(.schedules, seconds: 1000)
        try r.engine.setDelay(.schedules, seconds: 100)
        XCTAssertEqual(r.engine.status().pending.count, 1)
        try r.engine.setDelay(.schedules, seconds: 5000)
        XCTAssertTrue(r.engine.status().pending.isEmpty)
        r.time.advance(2000)
        XCTAssertEqual(r.engine.status().delay(for: .schedules), 5000, accuracy: 0.5)
    }

    func testInvalidDelayIsRefused() throws {
        let r = try Rig(delay: 0)
        XCTAssertThrowsError(try r.engine.setDelay(.apps, seconds: -1)) {
            XCTAssertEqual($0 as? EngineError, .invalidDelay)
        }
        XCTAssertThrowsError(try r.engine.setDelay(.apps, seconds: LockEngine.maxDelaySeconds + 1)) {
            XCTAssertEqual($0 as? EngineError, .invalidDelay)
        }
    }

    func testNewRequestsUseTheTabsDelayInForceAtThatMoment() throws {
        let r = try Rig(delay: 0)
        try r.engine.setDelay(.websites, seconds: 5400)
        var config = r.engine.config()
        config.blockedDomains = ["a.com"]
        r.engine.updateConfig(config)
        config.blockedDomains = []
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.status().pending.first?.remaining ?? -1, 5400, accuracy: 0.5)
    }

    func testUninstallUsesTheLongestDelay() throws {
        let r = try Rig(delay: 0)
        try r.engine.setDelay(.extensions, seconds: 900)
        try r.engine.setDelay(.apps, seconds: 120)
        let status = try r.engine.requestUninstall()
        XCTAssertEqual(status.pendingUninstall?.remaining ?? -1, 900, accuracy: 0.5)
    }

    func testDelaysSurviveARestart() throws {
        let r = try Rig(delay: 0)
        try r.engine.setDelay(.websites, seconds: 777)
        try r.restart()
        XCTAssertEqual(r.engine.status().delay(for: .websites), 777, accuracy: 0.5)
        XCTAssertEqual(r.engine.status().delay(for: .apps), 0)
    }

    // MARK: - Settings: stricter now, looser later

    func testAddingToTheBlockListIsInstant() throws {
        let r = try Rig()
        r.engine.updateConfig(Config(blockedDomains: ["a.com"]))
        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com"])
        r.engine.updateConfig(Config(blockedDomains: ["a.com", "https://www.B.com/x", "bad domain"]))
        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com", "b.com"])
        XCTAssertTrue(r.engine.status().pending.isEmpty)
    }

    func testRemovingFromTheBlockListWaitsForTheDelay() throws {
        let r = try Rig()
        r.engine.updateConfig(Config(blockedDomains: ["a.com", "b.com"]))
        r.engine.updateConfig(Config(blockedDomains: ["a.com"]))

        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com", "b.com"])   // still blocked
        XCTAssertEqual(r.engine.status().pending.count, 1)
        XCTAssertEqual(r.engine.status().pending[0].summary, "Stop blocking b.com")

        r.time.advance(Rig.delay - 1)
        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com", "b.com"])
        r.time.advance(2)
        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com"])
        XCTAssertTrue(r.engine.status().pending.isEmpty)
    }

    func testPuttingAnItemBackCancelsItsRemoval() throws {
        let r = try Rig()
        r.engine.updateConfig(Config(blockedDomains: ["a.com", "b.com"]))
        r.engine.updateConfig(Config(blockedDomains: ["a.com"]))
        XCTAssertEqual(r.engine.status().pending.count, 1)
        r.engine.updateConfig(Config(blockedDomains: ["a.com", "b.com"]))
        XCTAssertTrue(r.engine.status().pending.isEmpty)
        r.time.advance(Rig.delay + 10)
        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com", "b.com"])
    }

    func testSavingTheSameRemovalTwiceKeepsTheFirstCountdown() throws {
        let r = try Rig()
        r.engine.updateConfig(Config(blockedDomains: ["a.com", "b.com"]))
        r.engine.updateConfig(Config(blockedDomains: ["a.com"]))
        r.time.advance(600)
        r.engine.updateConfig(Config(blockedDomains: ["a.com"]))
        let pending = r.engine.status().pending
        XCTAssertEqual(pending.count, 1)
        XCTAssertEqual(pending[0].remaining, Rig.delay - 600, accuracy: 0.5)
    }

    func testRemovingAppsAndExtensionsWaitsToo() throws {
        let r = try Rig()
        let app = BlockedApp(bundleID: "com.example.app", displayName: "Example")
        let ext = ProtectedExtension(id: "a@b.com", name: "A", source: "https://x/a.xpi")
        r.engine.updateConfig(Config(blockedApps: [app], protectedExtensions: [ext]))
        r.engine.updateConfig(Config())
        XCTAssertEqual(r.engine.config().blockedApps, [app])
        XCTAssertEqual(r.engine.config().protectedExtensions, [ext])
        XCTAssertEqual(r.engine.enforcementSnapshot().protectedExtensions, [ext])
        r.time.advance(Rig.delay + 1)
        XCTAssertTrue(r.engine.config().blockedApps.isEmpty)
        XCTAssertTrue(r.engine.config().protectedExtensions.isEmpty)
    }

    func testScheduleEditsStricterIsInstantLooserWaits() throws {
        let r = try Rig()
        let night = Schedule(name: "Night", weekdays: Set(2...6), startMinute: 22 * 60, endMinute: 6 * 60, timeZoneID: "UTC")
        r.engine.updateConfig(Config(schedules: [night]))

        var longer = night
        longer.weekdays = Set(1...7)
        longer.startMinute = 21 * 60
        r.engine.updateConfig(Config(schedules: [longer]))
        XCTAssertEqual(r.engine.config().schedules, [longer])             // stricter: instant
        XCTAssertTrue(r.engine.status().pending.isEmpty)

        var shorter = longer
        shorter.startMinute = 23 * 60
        r.engine.updateConfig(Config(schedules: [shorter]))
        XCTAssertEqual(r.engine.config().schedules, [longer])             // looser: old one stays
        XCTAssertEqual(r.engine.status().pending.count, 1)

        r.time.advance(Rig.delay + 1)
        XCTAssertEqual(r.engine.config().schedules, [shorter])
    }

    func testDisablingOrRemovingAScheduleWaits() throws {
        let r = try Rig()
        let night = Schedule(name: "Night", weekdays: Set(1...7), startMinute: 0, endMinute: 12 * 60, timeZoneID: "UTC")
        r.engine.resyncClock()
        r.engine.updateConfig(Config(schedules: [night]))
        XCTAssertTrue(r.engine.status().isLocked)                         // 08:00 is inside 00:00-12:00

        var off = night
        off.enabled = false
        r.engine.updateConfig(Config(schedules: [off]))
        XCTAssertTrue(r.engine.status().isLocked)                         // still on until the delay passes

        r.engine.updateConfig(Config())
        XCTAssertTrue(r.engine.status().isLocked)
        r.time.advance(Rig.delay + 1)
        XCTAssertFalse(r.engine.status().isLocked)
        XCTAssertTrue(r.engine.config().schedules.isEmpty)
    }

    func testScheduleLocksInsideItsWindow() throws {
        let r = try Rig()
        r.engine.resyncClock()
        // 08:00 UTC on the fake machine; this window is 00:00-12:00 UTC every day.
        let morning = Schedule(name: "Morning", weekdays: Set(1...7), startMinute: 0, endMinute: 12 * 60, timeZoneID: "UTC")
        r.engine.updateConfig(Config(schedules: [morning]))

        var status = r.engine.status()
        XCTAssertTrue(status.isLocked)
        XCTAssertEqual(status.reason, "schedule: Morning")
        XCTAssertEqual(status.scheduleEndsIn ?? -1, 4 * 3600, accuracy: 1)

        r.time.advance(5 * 3600)
        status = r.engine.status()
        XCTAssertFalse(status.isLocked)                                   // window is over
    }

    func testScheduleIgnoresWallClockChanges() throws {
        let r = try Rig()
        r.engine.resyncClock()
        let evening = Schedule(name: "Evening", weekdays: Set(1...7), startMinute: 20 * 60, endMinute: 23 * 60, timeZoneID: "UTC")
        r.engine.updateConfig(Config(schedules: [evening]))

        XCTAssertFalse(r.engine.status().isLocked)      // it is 08:00
        r.time.advance(12 * 3600 + 60)                  // 20:01 for real
        r.time.wallOffset = -6 * 3600                   // user winds the clock back to 14:01
        XCTAssertTrue(r.engine.status().isLocked)
    }

    // MARK: - Uninstall is looser too

    func testUninstallIsRefusedWhileLocked() throws {
        let r = try Rig()
        try r.startLockedTimer(minutes: 20)
        XCTAssertThrowsError(try r.engine.requestUninstall()) {
            XCTAssertEqual($0 as? EngineError, .lockActive)
        }
    }

    func testUninstallIsApprovedOnlyAfterTheDelay() throws {
        let r = try Rig()
        try r.prepare()
        let status = try r.engine.requestUninstall()
        XCTAssertNotNil(status.pendingUninstall)
        XCTAssertFalse(r.engine.enforcementSnapshot().uninstallApproved)

        r.time.advance(Rig.delay - 1)
        XCTAssertFalse(r.engine.enforcementSnapshot().uninstallApproved)
        r.time.advance(2)
        XCTAssertTrue(r.engine.enforcementSnapshot().uninstallApproved)

        r.engine.consumeUninstallApproval()
        XCTAssertFalse(r.engine.enforcementSnapshot().uninstallApproved)
    }

    func testUninstallRequestCanBeCancelledAndOnlyOneAtATime() throws {
        let r = try Rig()
        try r.prepare()
        let id = try XCTUnwrap(try r.engine.requestUninstall().pendingUninstall?.id)
        XCTAssertThrowsError(try r.engine.requestUninstall()) {
            XCTAssertEqual($0 as? EngineError, .alreadyPending)
        }
        try r.engine.cancelPending(id: id)
        r.time.advance(Rig.delay + 10)
        XCTAssertFalse(r.engine.enforcementSnapshot().uninstallApproved)
    }

    func testUninstallIsDroppedIfALockIsRunningWhenItsDelayEnds() throws {
        let r = try Rig()
        try r.prepare()
        try r.engine.requestUninstall()
        r.time.advance(Rig.delay - 60)
        try r.engine.startTimer(minutes: 60, mode: .blockList)       // stricter: instant
        r.time.advance(120)
        XCTAssertFalse(r.engine.enforcementSnapshot().uninstallApproved)
        XCTAssertTrue(r.engine.recentEvents().contains { $0.kind == "uninstallDeferred" })
    }

    // MARK: - Persistence

    func testStateSurvivesRestart() throws {
        let r = try Rig()
        try r.startLockedTimer(minutes: 600)
        r.engine.updateConfig(Config(blockedApps: [BlockedApp(bundleID: "com.example.app", displayName: "Example")]))
        r.engine.updateConfig(Config())                      // removal is now waiting
        try r.restart()
        XCTAssertTrue(r.engine.status().isLocked)
        XCTAssertEqual(r.engine.config().blockedApps.count, 1)
        XCTAssertEqual(r.engine.status().pending.count, 1)
    }

    func testStateFileFromAnOlderVersionStillLoads() throws {
        let old = """
        {"version":1,"schedules":[],"blockedApps":[],"blockedDomains":["a.com"],
         "failedAttempts":2,"lockoutRemaining":0,"bypassRemaining":0,"events":[],
         "password":{"salt":"AAAA","hash":"BBBB","iterations":1000},
         "pending":{"id":"6F9619FF-8B86-D011-B42D-00C04FC964FF","mode":"blockList","startsIn":10,"duration":10}}
        """
        let r = try Rig()
        r.store.state = try JSONDecoder().decode(PersistedState.self, from: Data(old.utf8))
        try r.restart()
        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com"])
        XCTAssertEqual(r.engine.status().longestDelay, 0)       // old saves had no per-tab delays
    }
}
