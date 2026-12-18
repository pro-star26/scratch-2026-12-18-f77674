import XCTest
@testable import FocusLockCore

final class ChromiumPolicyTests: XCTestCase {
    let id = "abcdefghijklmnopabcdefghijklmnop"

    func testChromiumIDDetection() {
        XCTAssertTrue(ChromiumPolicy.isChromiumID(id))
        XCTAssertFalse(ChromiumPolicy.isChromiumID("abcdefghijklmnopabcdefghijklmnoq"))   // q is out of range
        XCTAssertFalse(ChromiumPolicy.isChromiumID("short"))
        XCTAssertTrue(FirefoxPolicy.isValidID(id))
    }

    func testForcelistUsesStoreUnlessGivenAnAddress() {
        XCTAssertEqual(ChromiumPolicy.forcelistEntry(for: ProtectedExtension(id: id, name: "x", source: "")),
                       id + ";" + ChromiumPolicy.defaultUpdateURL)
        XCTAssertEqual(ChromiumPolicy.forcelistEntry(for: ProtectedExtension(id: id, name: "x", source: "https://e.com/u.xml")),
                       id + ";https://e.com/u.xml")
    }

    func testEdgeUsesItsOwnStoreAndItsOwnPrivateWindowPolicy() {
        let edge = ChromiumPolicy.browsers.first { $0.isEdge }!
        let chrome = ChromiumPolicy.browsers.first { $0.name == "Google Chrome" }!
        let item = ProtectedExtension(id: id, name: "x", source: ChromiumPolicy.edgeUpdateURL)
        XCTAssertTrue(ChromiumPolicy.isEdgeItem(item))
        XCTAssertTrue(ChromiumPolicy.appliesTo(item, edge))
        XCTAssertFalse(ChromiumPolicy.appliesTo(item, chrome))
        let plain = ProtectedExtension(id: id, name: "x", source: "")
        XCTAssertFalse(ChromiumPolicy.appliesTo(plain, edge))
        XCTAssertTrue(ChromiumPolicy.appliesTo(plain, chrome))
        XCTAssertEqual(ChromiumPolicy.forcelistEntry(for: plain, browser: edge), id + ";" + ChromiumPolicy.edgeUpdateURL)

        // An old Chrome-named setting written into Edge's file earlier is taken out; Edge's own name is written.
        let merged = ChromiumPolicy.merge(existing: ["IncognitoModeAvailability": 1], managed: [item], previous: [], browser: edge)
        XCTAssertEqual(merged["InPrivateModeAvailability"] as? Int, 1)
        XCTAssertNil(merged["IncognitoModeAvailability"])
        // Chrome still gets Chrome's name.
        let chromeMerged = ChromiumPolicy.merge(existing: [:], managed: [plain], previous: [], browser: chrome)
        XCTAssertEqual(chromeMerged["IncognitoModeAvailability"] as? Int, 1)
        XCTAssertNil(chromeMerged["InPrivateModeAvailability"])
    }

    func testOnlyBrowsersGivenTheExtensionAreWatched() {
        let edgeItem = ProtectedExtension(id: id, name: "x", source: ChromiumPolicy.edgeUpdateURL)
        XCTAssertTrue(ChromiumPolicy.guards(appNamed: "Microsoft Edge", items: [edgeItem]))
        XCTAssertFalse(ChromiumPolicy.guards(appNamed: "Google Chrome", items: [edgeItem]))
        XCTAssertFalse(ChromiumPolicy.guards(appNamed: "Safari", items: [edgeItem]))
    }

    func testMergeKeepsOtherKeysAndRemovesOnlyOurs() {
        let item = ProtectedExtension(id: id, name: "x", source: "")
        let existing: [String: Any] = ["ExtensionInstallForcelist": ["zzzz;https://other"], "HomepageLocation": "https://h"]
        let added = ChromiumPolicy.merge(existing: existing, managed: [item], previous: [],
                                         storage: [id: ["heartbeat": ["port": 1, "secret": "s"]]])
        XCTAssertEqual((added["ExtensionInstallForcelist"] as? [String])?.count, 2)
        XCTAssertEqual(added["IncognitoModeAvailability"] as? Int, 1)
        XCTAssertEqual(added["HomepageLocation"] as? String, "https://h")
        XCTAssertNotNil(((added["3rdparty"] as? [String: Any])?["extensions"] as? [String: Any])?[id])

        let removed = ChromiumPolicy.merge(existing: added, managed: [], previous: [id])
        XCTAssertEqual(removed["ExtensionInstallForcelist"] as? [String], ["zzzz;https://other"])
        XCTAssertNil(removed["IncognitoModeAvailability"])
        XCTAssertNil(removed["3rdparty"])
        XCTAssertEqual(removed["HomepageLocation"] as? String, "https://h")
    }

    func testMergeTwiceIsStable() {
        let item = ProtectedExtension(id: id, name: "x", source: "")
        let once = ChromiumPolicy.merge(existing: [:], managed: [item], previous: [])
        let twice = ChromiumPolicy.merge(existing: once, managed: [item], previous: [item.id])
        XCTAssertTrue((once as NSDictionary).isEqual(to: twice))
    }

    func testFamilySecretsAreTold() {
        let secrets: [HeartbeatFamily: String] = [.firefox: "aaa", .zen: "bbb", .chromium: "ccc"]
        let request = LocalRequest(method: "POST", path: "/beat", query: [:], headers: ["x-focuslock-secret": "bbb"], body: Data())
        XCTAssertEqual(LocalAPI.family(of: request, secrets: secrets), .zen)
    }
}

final class ExtensionLookupTests: XCTestCase {
    func testStorePageAddressesAreRecognised() {
        XCTAssertEqual(ExtensionLookup.parse("https://addons.mozilla.org/en-GB/firefox/addon/ublock-origin/"), .firefox(slug: "ublock-origin"))
        XCTAssertEqual(ExtensionLookup.parse("https://addons.mozilla.org/firefox/addon/ublock-origin/?utm=x"), .firefox(slug: "ublock-origin"))
        XCTAssertEqual(ExtensionLookup.parse("https://chromewebstore.google.com/detail/ublock-origin/cjpalhdlnbpafiamejdnhcphjbkeiagm"),
                       .chrome(id: "cjpalhdlnbpafiamejdnhcphjbkeiagm", name: "ublock origin"))
        XCTAssertEqual(ExtensionLookup.parse("https://chrome.google.com/webstore/detail/cjpalhdlnbpafiamejdnhcphjbkeiagm"),
                       .chrome(id: "cjpalhdlnbpafiamejdnhcphjbkeiagm", name: nil))
        XCTAssertEqual(ExtensionLookup.parse("https://microsoftedge.microsoft.com/addons/detail/focus-filter-suite/abcdefghijklmnopabcdefghijklmnop"),
                       .edge(id: "abcdefghijklmnopabcdefghijklmnop", name: "focus filter suite"))
        XCTAssertNil(ExtensionLookup.parse("http://addons.mozilla.org/firefox/addon/x/"))
        XCTAssertNil(ExtensionLookup.parse("https://example.com/firefox/addon/x/"))
        XCTAssertNil(ExtensionLookup.parse("not a link"))
    }

    func testAMOAnswerBecomesIDNameAndLatestAddress() throws {
        let json = #"{"guid":"uBlock0@raymondhill.net","slug":"ublock-origin","name":{"en-US":"uBlock Origin"}}"#
        let found = try XCTUnwrap(ExtensionLookup.parseAMO(Data(json.utf8), slug: "ublock-origin"))
        XCTAssertEqual(found, ExtensionLookup.Found(id: "uBlock0@raymondhill.net", name: "uBlock Origin",
                                                    source: "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi"))
        XCTAssertNil(ExtensionLookup.parseAMO(Data(#"{"detail":"Not found."}"#.utf8), slug: "x"))
        XCTAssertEqual(ExtensionLookup.apiURL(slug: "ublock-origin")?.absoluteString,
                       "https://addons.mozilla.org/api/v5/addons/addon/ublock-origin/?lang=en-US")
    }
}
