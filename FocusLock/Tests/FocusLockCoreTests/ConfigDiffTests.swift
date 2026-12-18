import XCTest
@testable import FocusLockCore

final class ConfigDiffTests: XCTestCase {

    private func schedule(
        id: UUID = UUID(), _ name: String = "Night", days: Set<Int> = Set(1...7),
        start: Int = 22 * 60, end: Int = 6 * 60,
        mode: LockMode = .blockList, enabled: Bool = true
    ) -> Schedule {
        Schedule(id: id, name: name, weekdays: days, startMinute: start, endMinute: end, mode: mode, timeZoneID: "UTC", enabled: enabled)
    }

    // MARK: strictness of schedule edits

    func testEqualOrWiderOvernightWindowIsAtLeastAsStrict() {
        let base = schedule(start: 22 * 60, end: 6 * 60)
        XCTAssertTrue(base.isAtLeastAsStrict(as: base))
        XCTAssertTrue(schedule(id: base.id, start: 21 * 60, end: 7 * 60).isAtLeastAsStrict(as: base))
        XCTAssertFalse(schedule(id: base.id, start: 23 * 60, end: 6 * 60).isAtLeastAsStrict(as: base))
        XCTAssertFalse(schedule(id: base.id, start: 22 * 60, end: 5 * 60).isAtLeastAsStrict(as: base))
    }

    func testFewerDaysDisablingOrWeakerModeIsLooser() {
        let base = schedule(days: Set(1...7), mode: .fullLock)
        XCTAssertFalse(schedule(days: Set(2...6), mode: .fullLock).isAtLeastAsStrict(as: base))
        XCTAssertFalse(schedule(mode: .fullLock, enabled: false).isAtLeastAsStrict(as: base))
        XCTAssertFalse(schedule(mode: .blockList).isAtLeastAsStrict(as: base))
        XCTAssertTrue(schedule(mode: .fullLock).isAtLeastAsStrict(as: schedule(mode: .blockList)))
    }

    func testSameDayWindowRules() {
        let base = schedule(start: 9 * 60, end: 17 * 60)
        XCTAssertTrue(schedule(start: 8 * 60, end: 18 * 60).isAtLeastAsStrict(as: base))
        XCTAssertFalse(schedule(start: 10 * 60, end: 17 * 60).isAtLeastAsStrict(as: base))
        // An overnight window covers a same-day window only if that window sits in its evening part.
        XCTAssertTrue(schedule(start: 8 * 60, end: 6 * 60).isAtLeastAsStrict(as: base))
        XCTAssertFalse(schedule(start: 18 * 60, end: 6 * 60).isAtLeastAsStrict(as: base))
        // A same-day window never clearly covers an overnight one.
        XCTAssertFalse(base.isAtLeastAsStrict(as: schedule(start: 22 * 60, end: 6 * 60)))
    }

    func testAScheduleThatBlockedNothingCanBecomeAnything() {
        XCTAssertTrue(schedule(enabled: true).isAtLeastAsStrict(as: schedule(enabled: false)))
        XCTAssertTrue(schedule(start: 600, end: 700).isAtLeastAsStrict(as: schedule(start: 500, end: 500)))
        XCTAssertFalse(schedule(start: 500, end: 500).isAtLeastAsStrict(as: schedule(start: 600, end: 700)))
    }

    func testDifferentTimeZoneCountsAsLooser() {
        let base = schedule()
        var moved = base
        moved.timeZoneID = "Asia/Tokyo"
        XCTAssertFalse(moved.isAtLeastAsStrict(as: base))
    }

    // MARK: splitting a change

    func testAdditionsAreMergedAndRemovalsBecomeDelayedActions() {
        let kept = BlockedApp(bundleID: "com.keep", displayName: "Keep")
        let gone = BlockedApp(bundleID: "com.gone", displayName: "Gone")
        let added = BlockedApp(bundleID: "com.new", displayName: "New")
        let current = Config(blockedApps: [kept, gone], blockedDomains: ["a.com", "b.com"])
        let proposed = Config(blockedApps: [kept, added], blockedDomains: ["a.com", "c.com"])

        let result = ConfigDiff.apply(current: current, proposed: proposed)

        XCTAssertEqual(result.merged.blockedApps, [kept, gone, added])
        XCTAssertEqual(result.merged.blockedDomains, ["a.com", "b.com", "c.com"])
        XCTAssertEqual(Set(result.loosening.map { String(describing: $0) }).count, 2)
        XCTAssertTrue(result.loosening.contains(.removeApp(gone)))
        XCTAssertTrue(result.loosening.contains(.removeDomain("b.com")))
    }

    func testNoChangeMeansNothingToDo() {
        let config = Config(schedules: [schedule()], blockedApps: [BlockedApp(bundleID: "x.y", displayName: "XY")], blockedDomains: ["a.com"])
        let result = ConfigDiff.apply(current: config, proposed: config)
        XCTAssertEqual(result.merged, config)
        XCTAssertTrue(result.loosening.isEmpty)
    }

    func testEditingAProtectedExtensionKeepsTheOldEntry() {
        let old = ProtectedExtension(id: "a@b.com", name: "A", source: "https://x/a.xpi")
        var edited = old
        edited.source = "https://elsewhere/broken.xpi"
        let result = ConfigDiff.apply(current: Config(protectedExtensions: [old]), proposed: Config(protectedExtensions: [edited]))
        XCTAssertEqual(result.merged.protectedExtensions, [old])
        XCTAssertTrue(result.loosening.isEmpty)
    }

    func testCancellationRules() {
        let item = schedule()
        let current = Config(schedules: [item])
        XCTAssertTrue(ConfigDiff.isCancelled(.removeSchedule(item.id), current: current, proposed: current))
        XCTAssertFalse(ConfigDiff.isCancelled(.removeSchedule(item.id), current: current, proposed: Config()))
        XCTAssertFalse(ConfigDiff.isCancelled(.unlock(minutes: 15), current: current, proposed: current))
        XCTAssertFalse(ConfigDiff.isCancelled(.uninstall, current: current, proposed: current))
    }

    func testSummaries() {
        let item = schedule("Study time")
        let config = Config(schedules: [item], protectedExtensions: [ProtectedExtension(id: "a@b.com", name: "Focus Filter", source: "x")])
        XCTAssertEqual(ConfigDiff.summary(for: .removeSchedule(item.id), in: config), "Remove schedule \"Study time\"")
        XCTAssertEqual(ConfigDiff.summary(for: .removeExtension("a@b.com"), in: config), "Stop protecting the extension Focus Filter")
        XCTAssertEqual(ConfigDiff.summary(for: .setDelay(area: .websites, seconds: 600), in: config), "Shorten the Websites delay to 10 min")
        XCTAssertEqual(ConfigDiff.summary(for: .setDelay(area: .apps, seconds: 0), in: config), "Remove the Apps delay")
        XCTAssertEqual(delayText(seconds: 45), "45 s")
        XCTAssertEqual(delayText(seconds: 0), "no delay")
        XCTAssertEqual(ConfigDiff.summary(for: .uninstall, in: config), "Uninstall Focus Filter Suite")
    }
}

final class PausedItemsTests: XCTestCase {
    func testRemovedItemsMoveToPausedAfterTheDelay() throws {
        let r = try Rig(delay: 300)
        var config = r.engine.config()
        config.blockedDomains = ["a.com"]
        config.protectedExtensions = [ProtectedExtension(id: "x@y.com", name: "X", source: "https://e.com/x.xpi")]
        r.engine.updateConfig(config)

        config.blockedDomains = []
        config.protectedExtensions = []
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com"])      // still blocking while it waits
        XCTAssertTrue(r.engine.config().pausedDomains.isEmpty)

        r.time.advance(301)
        let after = r.engine.config()
        XCTAssertTrue(after.blockedDomains.isEmpty)
        XCTAssertEqual(after.pausedDomains, ["a.com"])
        XCTAssertEqual(after.pausedExtensions.map { $0.id }, ["x@y.com"])
        XCTAssertTrue(after.protectedExtensions.isEmpty)
    }

    func testRestoreIsInstantEvenWithADelay() throws {
        let r = try Rig(delay: 300)
        var config = r.engine.config()
        config.blockedDomains = ["a.com"]
        r.engine.updateConfig(config)
        config.blockedDomains = []
        r.engine.updateConfig(config)
        r.time.advance(301)

        var draft = r.engine.config()
        draft.pausedDomains = []
        draft.blockedDomains = ["a.com"]
        r.engine.updateConfig(draft)
        XCTAssertEqual(r.engine.config().blockedDomains, ["a.com"])
        XCTAssertTrue(r.engine.config().pausedDomains.isEmpty)
        XCTAssertTrue(r.engine.status().pending.isEmpty)
    }

    func testDeletingAPausedItemIsInstantAndDoesNotReblock() throws {
        let r = try Rig(delay: 0)
        var config = r.engine.config()
        config.blockedApps = [BlockedApp(bundleID: "com.x.y", displayName: "XY")]
        r.engine.updateConfig(config)
        config.blockedApps = []
        r.engine.updateConfig(config)                       // no delay: straight to paused
        XCTAssertEqual(r.engine.config().pausedApps.count, 1)

        var draft = r.engine.config()
        draft.pausedApps = []
        r.engine.updateConfig(draft)
        XCTAssertTrue(r.engine.config().pausedApps.isEmpty)
        XCTAssertTrue(r.engine.config().blockedApps.isEmpty)
    }

    func testClientCannotInventPausedItems() throws {
        let r = try Rig(delay: 0)
        var config = r.engine.config()
        config.pausedDomains = ["sneaky.com"]
        r.engine.updateConfig(config)
        XCTAssertTrue(r.engine.config().pausedDomains.isEmpty)
    }

    func testOldConfigJSONWithoutPausedListsStillDecodes() throws {
        let json = #"{"schedules":[],"blockedApps":[],"blockedDomains":["a.com"]}"#
        let config = try JSONDecoder().decode(Config.self, from: Data(json.utf8))
        XCTAssertEqual(config.blockedDomains, ["a.com"])
        XCTAssertTrue(config.pausedDomains.isEmpty)
    }
}
