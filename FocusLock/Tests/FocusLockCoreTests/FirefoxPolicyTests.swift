import XCTest
@testable import FocusLockCore

final class FirefoxPolicyTests: XCTestCase {

    func testAddonIDValidation() {
        XCTAssertTrue(FirefoxPolicy.isValidID("focus-filter@example.com"))
        XCTAssertTrue(FirefoxPolicy.isValidID("{d10d0bf8-f5b5-c8b4-a8b2-2b9879e08c5d}"))
        XCTAssertFalse(FirefoxPolicy.isValidID("no-at-sign"))
        XCTAssertFalse(FirefoxPolicy.isValidID("has space@example.com"))
        XCTAssertFalse(FirefoxPolicy.isValidID("a@"))
        XCTAssertFalse(FirefoxPolicy.isValidID(""))
    }

    func testSanitizeTrimsDedupesAndDropsBadEntries() {
        let cleaned = FirefoxPolicy.sanitize([
            ProtectedExtension(id: " a@b.com ", name: "", source: " https://x/y.xpi "),
            ProtectedExtension(id: "a@b.com", name: "dup", source: "https://x/z.xpi"),
            ProtectedExtension(id: "bad id", name: "bad", source: "https://x"),
            ProtectedExtension(id: "c@d.com", name: "No source", source: "  "),
        ])
        XCTAssertEqual(cleaned.count, 1)
        XCTAssertEqual(cleaned[0].id, "a@b.com")
        XCTAssertEqual(cleaned[0].name, "a@b.com")          // empty name falls back to the ID
        XCTAssertEqual(cleaned[0].source, "https://x/y.xpi")
    }

    func testInstallURLs() {
        XCTAssertEqual(FirefoxPolicy.installURL(for: "https://addons.mozilla.org/x.xpi"), "https://addons.mozilla.org/x.xpi")
        XCTAssertEqual(FirefoxPolicy.installURL(for: "/Users/jai/ext.xpi"), "file:///Users/jai/ext.xpi")
    }

    func testMergeForceInstallsAndKeepsOtherPolicies() {
        let existing: [String: Any] = [
            "DisableTelemetry": true,
            "ExtensionSettings": ["other@x.com": ["installation_mode": "blocked"]],
        ]
        let merged = FirefoxPolicy.merge(
            existing: existing,
            managed: [ProtectedExtension(id: "a@b.com", name: "A", source: "https://x/a.xpi")],
            previous: []
        )
        XCTAssertEqual(merged["DisableTelemetry"] as? Bool, true)
        let settings = merged["ExtensionSettings"] as? [String: Any]
        XCTAssertNotNil(settings?["other@x.com"])
        let entry = settings?["a@b.com"] as? [String: Any]
        XCTAssertEqual(entry?["installation_mode"] as? String, "force_installed")
        XCTAssertEqual(entry?["install_url"] as? String, "https://x/a.xpi")
    }

    func testMergeRemovesOnlyEntriesWeAddedEarlier() {
        let existing: [String: Any] = [
            "ExtensionSettings": [
                "a@b.com": ["installation_mode": "force_installed", "install_url": "https://x/a.xpi"],
                "other@x.com": ["installation_mode": "blocked"],
            ],
        ]
        let merged = FirefoxPolicy.merge(existing: existing, managed: [], previous: ["a@b.com"])
        let settings = merged["ExtensionSettings"] as? [String: Any]
        XCTAssertNil(settings?["a@b.com"])
        XCTAssertNotNil(settings?["other@x.com"])
    }

    func testMergeDropsTheKeyWhenNothingIsLeft() {
        let existing: [String: Any] = ["ExtensionSettings": ["a@b.com": ["installation_mode": "force_installed"]]]
        let merged = FirefoxPolicy.merge(existing: existing, managed: [], previous: ["a@b.com"])
        XCTAssertNil(merged["ExtensionSettings"])
    }

    func testInstallURLOverrideIsUsed() {
        let merged = FirefoxPolicy.merge(
            existing: [:],
            managed: [ProtectedExtension(id: "a@b.com", name: "A", source: "/Users/jai/a.xpi")],
            previous: [], installURLs: ["a@b.com": "file:///Library/Application%20Support/FocusLock/extensions/a@b.com.xpi"]
        )
        let entry = (merged["ExtensionSettings"] as? [String: Any])?["a@b.com"] as? [String: Any]
        XCTAssertEqual(entry?["install_url"] as? String, "file:///Library/Application%20Support/FocusLock/extensions/a@b.com.xpi")
    }

    func testExtensionsJSONReading() {
        let json = """
        {"schemaVersion":36,"addons":[
          {"id":"on@x.com","active":true,"userDisabled":false},
          {"id":"off@x.com","active":false,"userDisabled":true},
          {"id":"half@x.com","active":true,"userDisabled":true}
        ]}
        """.data(using: .utf8)!
        XCTAssertEqual(FirefoxPolicy.extensionIsActive(extensionsJSON: json, id: "on@x.com"), true)
        XCTAssertEqual(FirefoxPolicy.extensionIsActive(extensionsJSON: json, id: "off@x.com"), false)
        XCTAssertEqual(FirefoxPolicy.extensionIsActive(extensionsJSON: json, id: "half@x.com"), false)
        XCTAssertEqual(FirefoxPolicy.extensionIsActive(extensionsJSON: json, id: "gone@x.com"), false)
    }

    func testUnreadableExtensionsJSONIsNeverPunished() {
        XCTAssertNil(FirefoxPolicy.extensionIsActive(extensionsJSON: Data("not json".utf8), id: "a@b.com"))
        XCTAssertNil(FirefoxPolicy.extensionIsActive(extensionsJSON: Data("{}".utf8), id: "a@b.com"))
    }

    func testOldSavedConfigWithoutExtensionsStillDecodes() throws {
        let old = #"{"schedules":[],"blockedApps":[],"blockedDomains":["x.com"]}"#.data(using: .utf8)!
        let config = try JSONDecoder().decode(Config.self, from: old)
        XCTAssertEqual(config.blockedDomains, ["x.com"])
        XCTAssertTrue(config.protectedExtensions.isEmpty)
    }

    func testAddingAProtectedExtensionIsInstantAndRemovingItWaitsForTheDelay() throws {
        let r = try Rig()
        let item = ProtectedExtension(id: "a@b.com", name: "A", source: "https://x/a.xpi")
        var config = r.engine.config()
        config.protectedExtensions = [item]
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().protectedExtensions, [item])
        XCTAssertEqual(r.engine.enforcementSnapshot().protectedExtensions.count, 1)

        config.protectedExtensions = []
        r.engine.updateConfig(config)
        XCTAssertEqual(r.engine.config().protectedExtensions, [item])       // still protected
        XCTAssertEqual(r.engine.status().pending.count, 1)

        r.time.advance(Rig.delay + 1)
        XCTAssertTrue(r.engine.config().protectedExtensions.isEmpty)
    }

    func testPrivateWindowPermissionIsRead() {
        let json = Data("""
        {"on@x.com": {"permissions": ["internal:privateBrowsingAllowed"], "origins": []},
         "off@x.com": {"permissions": [], "origins": []}}
        """.utf8)
        XCTAssertEqual(FirefoxPolicy.allowedInPrivateWindows(extensionPreferencesJSON: json, id: "on@x.com"), true)
        XCTAssertEqual(FirefoxPolicy.allowedInPrivateWindows(extensionPreferencesJSON: json, id: "off@x.com"), false)
        XCTAssertEqual(FirefoxPolicy.allowedInPrivateWindows(extensionPreferencesJSON: json, id: "none@x.com"), false)
        XCTAssertNil(FirefoxPolicy.allowedInPrivateWindows(extensionPreferencesJSON: Data("nope".utf8), id: "on@x.com"))
    }

    func testPolicyAsksForPrivateBrowsing() {
        let item = ProtectedExtension(id: "a@b.com", name: "A", source: "https://x.com/a.xpi")
        let merged = FirefoxPolicy.merge(existing: [:], managed: [item], previous: [])
        let settings = merged["ExtensionSettings"] as? [String: Any]
        let entry = settings?["a@b.com"] as? [String: Any]
        XCTAssertEqual(entry?["private_browsing"] as? Bool, true)
    }
}
