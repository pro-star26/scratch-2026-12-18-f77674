import Foundation

/// Keeps chosen Firefox add-ons from being removed.
///
/// Two layers (the daemon applies both):
///  1. Firefox enterprise policy: `ExtensionSettings` with `installation_mode = force_installed`.
///     Firefox then installs the add-on itself, hides the Remove/Disable buttons in about:addons
///     and re-installs it if it ever disappears.
///  2. A fallback watcher: if a profile that had the add-on running no longer has it active,
///     Firefox is closed until it is back. (macOS has no free way to cut the network of a single
///     app, so "no Firefox" is the equivalent.)
///
/// This file is the pure part: no files, no processes, easy to test.
public enum FirefoxPolicy {

    /// Add-on IDs look like "name@domain" or "{uuid}". No spaces, no slashes.
    public static func isValidID(_ id: String) -> Bool {
        guard id.count >= 3, id.count <= 200 else { return false }
        if id.contains(where: { $0.isWhitespace || $0 == "/" || $0 == "\\" || $0 == "\"" }) { return false }
        return id.contains("@") || (id.hasPrefix("{") && id.hasSuffix("}")) || ChromiumPolicy.isChromiumID(id)
    }

    public static func sanitize(_ list: [ProtectedExtension]) -> [ProtectedExtension] {
        var seen = Set<String>()
        var result: [ProtectedExtension] = []
        for item in list {
            let id = item.id.trimmingCharacters(in: .whitespacesAndNewlines)
            let source = item.source.trimmingCharacters(in: .whitespacesAndNewlines)
            var name = item.name.trimmingCharacters(in: .whitespacesAndNewlines)
            guard isValidID(id), !source.isEmpty, !seen.contains(id) else { continue }
            if name.isEmpty { name = id }
            seen.insert(id)
            result.append(ProtectedExtension(id: id, name: name, source: source))
        }
        return result
    }

    public static func isRemoteOrFileURL(_ source: String) -> Bool {
        let lower = source.lowercased()
        return lower.hasPrefix("https://") || lower.hasPrefix("http://") || lower.hasPrefix("file://")
    }

    /// The `install_url` Firefox is told to use.
    public static func installURL(for source: String) -> String {
        if isRemoteOrFileURL(source) { return source }
        return URL(fileURLWithPath: source).absoluteString
    }

    /// Adds our force-install entries to a Firefox policies dictionary and drops entries we added
    /// earlier (`previous`) that are no longer wanted. Everything else in the dictionary is kept.
    /// `installURLs` overrides the URL for an ID (used when a local file was copied somewhere
    /// Firefox can read).
    public static func merge(
        existing: [String: Any], managed: [ProtectedExtension],
        previous: Set<String>, installURLs: [String: String] = [:],
        managedStorage: [String: [String: Any]] = [:]
    ) -> [String: Any] {
        var result = existing
        var settings = (existing["ExtensionSettings"] as? [String: Any]) ?? [:]
        for id in previous { settings.removeValue(forKey: id) }
        for item in managed {
            settings[item.id] = [
                "installation_mode": "force_installed",
                "install_url": installURLs[item.id] ?? installURL(for: item.source),
                // Firefox 136+ / ESR 128.8+: switch the add-on on in private windows too.
                "private_browsing": true,
            ] as [String: Any]
        }
        if settings.isEmpty {
            result.removeValue(forKey: "ExtensionSettings")
        } else {
            result["ExtensionSettings"] = settings
        }

        // Values the extension reads from browser.storage.managed (3rdparty > Extensions > <id>).
        var thirdParty = (existing["3rdparty"] as? [String: Any]) ?? [:]
        var extensions = (thirdParty["Extensions"] as? [String: Any]) ?? [:]
        for id in previous { extensions.removeValue(forKey: id) }
        for (id, values) in managedStorage { extensions[id] = values }
        if extensions.isEmpty {
            thirdParty.removeValue(forKey: "Extensions")
        } else {
            thirdParty["Extensions"] = extensions
        }
        if thirdParty.isEmpty {
            result.removeValue(forKey: "3rdparty")
        } else {
            result["3rdparty"] = thirdParty
        }
        return result
    }

    /// Reads a profile's extension-preferences.json: is the add-on allowed to run in private windows?
    /// true = allowed, false = not allowed, nil = could not tell (unreadable or unexpected format).
    /// A missing entry means "not allowed": Firefox only writes the permission when it is granted.
    public static func allowedInPrivateWindows(extensionPreferencesJSON: Data, id: String) -> Bool? {
        guard let object = try? JSONSerialization.jsonObject(with: extensionPreferencesJSON),
              let root = object as? [String: Any] else { return nil }
        guard let entry = root[id] as? [String: Any],
              let permissions = entry["permissions"] as? [String] else { return false }
        return permissions.contains("internal:privateBrowsingAllowed")
    }

    /// Reads a profile's extensions.json. true = installed and enabled, false = missing or
    /// disabled, nil = could not tell (unreadable or unexpected format), which is never punished.
    public static func extensionIsActive(extensionsJSON: Data, id: String) -> Bool? {
        guard let object = try? JSONSerialization.jsonObject(with: extensionsJSON),
              let root = object as? [String: Any],
              let addons = root["addons"] as? [[String: Any]] else { return nil }
        guard let entry = addons.first(where: { ($0["id"] as? String) == id }) else { return false }
        let active = (entry["active"] as? Bool) ?? false
        let disabled = (entry["userDisabled"] as? Bool) ?? false
        return active && !disabled
    }
}
