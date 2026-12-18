import XCTest
@testable import FocusLockCore

final class SettingsBackupTests: XCTestCase {
    private let ext = ProtectedExtension(id: "focus@example.com", name: "Focus", source: "https://example.com/f.xpi")

    private func sampleConfig() -> Config {
        let app = BlockedApp(bundleID: "com.example.Game", displayName: "Game")
        let script = BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp (command)")
        let schedule = Schedule(name: "Night", weekdays: Set(1...7), startMinute: 22 * 60, endMinute: 6 * 60, timeZoneID: "UTC")
        let window = ItemWindow(kind: .app, key: app.scheduleKey,
                                schedule: Schedule(name: "Work", weekdays: Set(2...6), startMinute: 9 * 60, endMinute: 17 * 60, timeZoneID: "UTC"))
        return Config(schedules: [schedule], blockedApps: [app, script], blockedDomains: ["reddit.com"],
                      protectedExtensions: [ext], pausedApps: [BlockedApp(bundleID: "com.old.App", displayName: "Old")],
                      windows: [window])
    }

    func testRoundTripKeepsEverythingButPausedItems() throws {
        let r = try Rig(delay: 600)
        r.engine.resyncClock()
        r.engine.updateConfig(sampleConfig())
        let backup = SettingsBackup.make(config: r.engine.config(), status: r.engine.status(), at: r.time.real)
        let loaded = try SettingsBackup.decode(try backup.encoded())

        XCTAssertEqual(loaded.config.blockedApps.count, 2)
        XCTAssertEqual(loaded.config.blockedDomains, ["reddit.com"])
        XCTAssertEqual(loaded.config.protectedExtensions, [ext])
        XCTAssertEqual(loaded.config.schedules.count, 1)
        XCTAssertEqual(loaded.config.windows.count, 1)
        XCTAssertTrue(loaded.config.pausedApps.isEmpty)
        XCTAssertEqual(loaded.delays[LockArea.apps.rawValue], 600)
        XCTAssertEqual(loaded.curfew, r.engine.status().curfew)
    }

    func testRejectsFilesThatAreNotSettings() {
        XCTAssertThrowsError(try SettingsBackup.decode(Data("hello".utf8))) {
            XCTAssertEqual($0 as? SettingsBackup.BackupError, .notASettingsFile)
        }
        XCTAssertThrowsError(try SettingsBackup.decode(Data(#"{"format":"something-else","version":1}"#.utf8)))
    }

    func testRejectsAFileFromANewerVersion() throws {
        var backup = SettingsBackup(config: Config(), delays: [:], curfew: nil, exportedAt: Date())
        backup.version = 99
        let data = try backup.encoded()
        XCTAssertThrowsError(try SettingsBackup.decode(data)) {
            XCTAssertEqual($0 as? SettingsBackup.BackupError, .newerVersion(99))
        }
    }

    func testMergeOnlyAddsAndNeverRemovesOrChanges() {
        var current = Config()
        current.blockedDomains = ["a.com"]
        current.blockedApps = [BlockedApp(bundleID: "com.keep.Me", displayName: "Keep")]
        let result = SettingsBackup.merged(current: current, imported: sampleConfig())

        XCTAssertEqual(Set(result.config.blockedDomains), ["a.com", "reddit.com"])
        XCTAssertEqual(result.config.blockedApps.count, 3)
        XCTAssertTrue(result.config.blockedApps.contains { $0.bundleID == "com.keep.Me" })
        XCTAssertEqual(result.config.protectedExtensions, [ext])
        XCTAssertEqual(result.config.schedules.count, 1)
        XCTAssertEqual(result.config.windows.count, 1)
        XCTAssertTrue(result.config.pausedApps.isEmpty)        // paused items are never imported
        XCTAssertEqual(result.added, 6)
    }

    func testMergingTheSameFileTwiceAddsNothing() {
        let once = SettingsBackup.merged(current: Config(), imported: sampleConfig())
        let twice = SettingsBackup.merged(current: once.config, imported: sampleConfig())
        XCTAssertEqual(twice.added, 0)
        XCTAssertEqual(twice.config, once.config)
    }

    func testMergeSkipsThingsThatCantBeBlockedOrAreInvalid() {
        var imported = Config()
        imported.blockedApps = [
            BlockedApp(bundleID: "com.apple.finder", displayName: "Finder"),
            BlockedApp(scriptContains: "focuslockd", displayName: "x"),
            BlockedApp(scriptContains: "yt", displayName: "too short"),
        ]
        imported.blockedDomains = ["not a domain", "ok.com"]
        imported.protectedExtensions = [ProtectedExtension(id: "not an id", name: "x", source: "https://x.com/a.xpi")]
        let result = SettingsBackup.merged(current: Config(), imported: imported)
        XCTAssertTrue(result.config.blockedApps.isEmpty)
        XCTAssertEqual(result.config.blockedDomains, ["ok.com"])
        XCTAssertTrue(result.config.protectedExtensions.isEmpty)
        XCTAssertEqual(result.skipped, 5)
        XCTAssertEqual(result.added, 1)
    }

    func testImportingThroughTheEngineIsInstantAndIdempotent() throws {
        let r = try Rig(delay: 1800)
        r.engine.resyncClock()
        let merge = SettingsBackup.merged(current: r.engine.config(), imported: sampleConfig())
        r.engine.updateConfig(merge.config)
        XCTAssertEqual(r.engine.config().blockedDomains, ["reddit.com"])
        XCTAssertEqual(r.engine.config().blockedApps.count, 2)
        // The extension's first window narrows its protection, so only apps' windows are checked here.
        XCTAssertEqual(r.engine.config().windows.count, 1)
        XCTAssertTrue(r.engine.status().pending.isEmpty)
    }
}
