import Foundation

/// Which browser family a heartbeat came from. Each family has its own secret, so a beat from one can never
/// stand in for another (a Firefox beat doesn't keep Chrome open, an Edge beat doesn't keep a Chrome without the
/// extension open, and a test beat sent by hand doesn't switch Zen's guard on).
public enum HeartbeatFamily: String, CaseIterable, Codable {
    case firefox                          // Firefox, Firefox Nightly, Developer Edition
    case zen
    /// Google Chrome. The raw value is kept from when every Chromium browser shared one secret (file names use it).
    case chrome = "chromium"
    case edge
    /// Brave, Chromium and Vivaldi.
    case otherChromium = "chromium-other"
}

public struct ChromiumBrowser: Equatable {
    public let name: String
    /// The browser's preferences domain, which names its managed-policy file.
    public let domain: String
    /// Lower-case name of the .app (the start of it).
    public let appName: String
    /// The policy that switches private windows off. Chrome, Brave, Chromium and Vivaldi call it
    /// `IncognitoModeAvailability`; Microsoft Edge has its own, `InPrivateModeAvailability` (1 = not available).
    public let privateKey: String
    /// Where this browser fetches a forced extension from when none is given.
    public let updateURL: String
    public var isEdge: Bool { domain == ChromiumPolicy.edgeDomain }
    /// Whose secret this browser is given, and whose beats keep it open.
    public var family: HeartbeatFamily {
        domain == ChromiumPolicy.edgeDomain ? .edge : domain == ChromiumPolicy.chromeDomain ? .chrome : .otherChromium
    }
}

/// The pure parts of force-installing an extension into Chrome and other Chromium browsers on a Mac:
/// `ExtensionInstallForcelist` in the browser's managed preferences, incognito switched off (Chromium has no way to
/// allow one extension there), and the heartbeat's port and secret handed over as the extension's managed storage.
public enum ChromiumPolicy {
    public static let defaultUpdateURL = "https://clients2.google.com/service/update2/crx"
    /// Edge installs from the Edge Add-ons website, not the Chrome Web Store. The Chrome address does not work there.
    public static let edgeUpdateURL = "https://edge.microsoft.com/extensionwebstorebase/v1/crx"
    public static let edgeDomain = "com.microsoft.Edge"
    public static let chromeDomain = "com.google.Chrome"

    public static let browsers: [ChromiumBrowser] = [
        ChromiumBrowser(name: "Google Chrome", domain: chromeDomain, appName: "google chrome",
                        privateKey: "IncognitoModeAvailability", updateURL: defaultUpdateURL),
        ChromiumBrowser(name: "Brave", domain: "com.brave.Browser", appName: "brave browser",
                        privateKey: "IncognitoModeAvailability", updateURL: defaultUpdateURL),
        ChromiumBrowser(name: "Microsoft Edge", domain: edgeDomain, appName: "microsoft edge",
                        privateKey: "InPrivateModeAvailability", updateURL: edgeUpdateURL),
        ChromiumBrowser(name: "Chromium", domain: "org.chromium.Chromium", appName: "chromium",
                        privateKey: "IncognitoModeAvailability", updateURL: defaultUpdateURL),
        ChromiumBrowser(name: "Vivaldi", domain: "com.vivaldi.Vivaldi", appName: "vivaldi",
                        privateKey: "IncognitoModeAvailability", updateURL: defaultUpdateURL),
    ]

    /// Chromium extension IDs are 32 letters, a to p.
    public static func isChromiumID(_ id: String) -> Bool {
        id.count == 32 && id.unicodeScalars.allSatisfy { $0.value >= 97 && $0.value <= 112 }
    }

    /// The browser a running app is, by the name of its .app ("Microsoft Edge", "Google Chrome Canary", ...).
    public static func browser(forApp name: String) -> ChromiumBrowser? {
        let lower = name.lowercased()
        return browsers.first { lower == $0.appName || lower.hasPrefix($0.appName + " ") }
    }

    public static func isChromiumApp(named name: String) -> Bool { browser(forApp: name) != nil }

    /// An entry whose install address is the Edge Add-ons one belongs to Edge, which has its own IDs.
    public static func isEdgeItem(_ item: ProtectedExtension) -> Bool {
        item.source.lowercased().contains("edge.microsoft.com")
    }

    /// An Edge entry goes to Edge only, and every other entry to the other Chromium browsers only: an ID from one store
    /// means nothing to the other.
    public static func appliesTo(_ item: ProtectedExtension, _ browser: ChromiumBrowser) -> Bool {
        isEdgeItem(item) == browser.isEdge
    }

    /// Whether a running app is a browser that has been given at least one of these extensions.
    public static func guards(appNamed name: String, items: [ProtectedExtension]) -> Bool {
        guard let found = ChromiumPolicy.browser(forApp: name) else { return false }
        return items.contains { appliesTo($0, found) }
    }

    /// `id;update-url`. The source can be the update URL; anything else means the browser's own store.
    public static func forcelistEntry(for item: ProtectedExtension, browser: ChromiumBrowser? = nil) -> String {
        let source = item.source.trimmingCharacters(in: .whitespacesAndNewlines)
        let url = source.lowercased().hasPrefix("https://") ? source : (browser?.updateURL ?? defaultUpdateURL)
        return item.id + ";" + url
    }

    /// Adds our entries to a browser's managed preferences and takes out the ones we added earlier (`previous`).
    /// Everything else in the dictionary is kept.
    public static func merge(existing: [String: Any], managed: [ProtectedExtension], previous: Set<String>,
                             storage: [String: [String: Any]] = [:], browser: ChromiumBrowser? = nil) -> [String: Any] {
        let privateKey = browser?.privateKey ?? "IncognitoModeAvailability"
        var result = existing
        let ours = previous.union(managed.map { $0.id })

        var forcelist = (existing["ExtensionInstallForcelist"] as? [String]) ?? []
        forcelist.removeAll { entry in ours.contains(String(entry.split(separator: ";", maxSplits: 1).first ?? "")) }
        forcelist += managed.map { forcelistEntry(for: $0, browser: browser) }
        if forcelist.isEmpty { result.removeValue(forKey: "ExtensionInstallForcelist") } else { result["ExtensionInstallForcelist"] = forcelist }

        if !managed.isEmpty {
            result[privateKey] = 1                            // 1 = private windows are not available
        } else if !previous.isEmpty {
            result.removeValue(forKey: privateKey)
        }
        // An earlier version wrote Chrome's name for this into Edge's file, where it does nothing. Take it out again.
        if privateKey != "IncognitoModeAvailability", !managed.isEmpty || !previous.isEmpty,
           (result["IncognitoModeAvailability"] as? Int) == 1 {
            result.removeValue(forKey: "IncognitoModeAvailability")
        }

        var thirdParty = (existing["3rdparty"] as? [String: Any]) ?? [:]
        var extensions = (thirdParty["extensions"] as? [String: Any]) ?? [:]
        for id in ours { extensions.removeValue(forKey: id) }
        for item in managed { if let values = storage[item.id] { extensions[item.id] = values } }
        if extensions.isEmpty { thirdParty.removeValue(forKey: "extensions") } else { thirdParty["extensions"] = extensions }
        if thirdParty.isEmpty { result.removeValue(forKey: "3rdparty") } else { result["3rdparty"] = thirdParty }
        return result
    }
}
