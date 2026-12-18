import Foundation

/// The shared "focus-rules" v1 file (see SHARED-RULES-FORMAT.md): one JSON file for the browser extension, the Mac
/// app and the Pixel app. It is untrusted input: every entry is checked and anything not understood is ignored.
public struct FocusRulesError: Error, CustomStringConvertible, Equatable {
    public var description: String
    public init(_ text: String) { description = text }
}

public struct SharedRulesParse: Equatable {
    /// Every rule line the file asks for, valid ones only.
    public var lines: [String] = []
    /// What could not be used, with the reason.
    public var skipped: [String] = []
    public var generatedAt: String?
}

public struct SharedImportOutcome: Codable, Equatable {
    public var added: [String]
    /// Removals the file asked for that are now waiting out the delay (or were refused).
    public var waiting: [String]
    public var skipped: [String]
    public var unchanged: Int
    public init(added: [String], waiting: [String], skipped: [String], unchanged: Int) {
        self.added = added
        self.waiting = waiting
        self.skipped = skipped
        self.unchanged = unchanged
    }
}

public struct SharedExport: Codable, Equatable {
    public var json: String
    public init(json: String) { self.json = json }
}

public enum FocusRulesFile {
    public static let format = "focus-rules"
    public static let knownVersion = 1
    static let maxEntries = 500

    // MARK: Reading

    public static func parse(_ data: Data) throws -> SharedRulesParse {
        guard data.count <= 2_000_000, let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw FocusRulesError("That isn't a focus-rules file (it should be a JSON object).")
        }
        guard (object["format"] as? String) == format else { throw FocusRulesError("That isn't a focus-rules file.") }
        guard let version = object["version"] as? Int, version >= 1 else { throw FocusRulesError("The file has no readable version.") }
        guard version <= knownVersion else {
            throw FocusRulesError("That file is version \(version); this version of Focus Filter Suite only reads version \(knownVersion). Update Focus Filter Suite.")
        }

        var result = SharedRulesParse()
        result.generatedAt = object["generatedAt"] as? String
        var wanted: [String] = []
        func skip(_ text: String) { result.skipped.append(text) }
        func entries(_ key: String) -> [[String: Any]] {
            ((object[key] as? [Any]) ?? []).prefix(maxEntries).compactMap { $0 as? [String: Any] }
        }

        for entry in entries("block") {
            guard let raw = entry["site"] as? String, let host = ExtensionImport.domain(from: raw), !raw.contains("/") else {
                skip("a block entry without a usable site"); continue
            }
            if let path = entry["path"] as? String, !path.isEmpty {
                skip("\(host)\(path) (Focus Filter Suite blocks whole sites, not parts of a site, so it was left out rather than blocking all of \(host))")
                continue
            }
            wanted.append("block " + host)
        }
        for entry in entries("limit") {
            let site = (entry["site"] as? String) ?? "a site"
            skip("a time limit on \(site) (the Mac can't time a website; only apps can have a limit)")
        }
        for entry in entries("downtime") {
            guard let from = time(entry["from"]), let to = time(entry["to"]), from != to else {
                skip("a downtime window that isn't HH:MM to HH:MM"); continue
            }
            wanted.append("block everything when \(from)-\(to) daily")
        }
        if let apps = object["apps"] as? [String: Any], let mac = apps["mac"] as? [Any] {
            for case let entry as [String: Any] in mac.prefix(maxEntries) {
                guard let id = entry["bundleId"] as? String, isBundleID(id) else { skip("a Mac app entry without a bundle ID"); continue }
                guard (entry["action"] as? String)?.lowercased() == "block" else { continue }
                wanted.append("block app:" + id)
            }
        }

        var seen = Set<String>()
        let unique = wanted.filter { seen.insert($0).inserted }
        let checked = ExtensionImport.validate(unique, existing: [])
        result.lines = checked.lines
        result.skipped += checked.skipped
        return result
    }

    /// The window of a `block everything when HH:MM-HH:MM daily` or `downtime HH:MM-HH:MM daily` line.
    private static func dailyWindow(_ words: [String]) -> String? {
        let lower = words.map { $0.lowercased() }
        if lower.count == 5, lower[0] == "block", lower[1] == "everything", lower[2] == "when", lower[4] == "daily" { return words[3] }
        if lower.count == 3, lower[0] == "downtime", lower[2] == "daily" { return words[1] }
        return nil
    }

    private static func time(_ value: Any?) -> String? {
        guard let text = value as? String else { return nil }
        let parts = text.split(separator: ":")
        guard parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]), (0...23).contains(h), (0...59).contains(m) else { return nil }
        return String(format: "%02d:%02d", h, m)
    }

    private static func isBundleID(_ text: String) -> Bool {
        guard text.contains("."), text.count <= 200 else { return false }
        return text.unicodeScalars.allSatisfy { CharacterSet.alphanumerics.contains($0) || $0 == "." || $0 == "-" || $0 == "_" }
    }

    // MARK: Writing

    /// Writes this app's sites, downtime and apps into the file. Whatever is already in `existing` stays: the extension's
    /// blocks, limits and downtime, and other programs' `apps` entries. Only `apps.mac` is replaced (it is ours).
    public static func export(lines: [String], merging existing: Data?, now: Date, version: String = "0.1") -> Data {
        var root = (existing.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [String: Any]) ?? [:]
        if (root["format"] as? String) != format || ((root["version"] as? Int) ?? 0) > knownVersion { root = [:] }

        var blocks = (root["block"] as? [[String: Any]]) ?? []
        var downtime = (root["downtime"] as? [[String: Any]]) ?? []
        var macApps: [[String: Any]] = []
        for raw in lines {
            let line = raw.trimmingCharacters(in: .whitespaces)
            let words = line.split(separator: " ").map(String.init)
            if words.count == 2, words[0].lowercased() == "block" {
                if words[1].lowercased().hasPrefix("app:") {
                    let id = String(words[1].dropFirst(4))
                    if isBundleID(id) { macApps.append(["bundleId": id, "action": "block"]) }
                } else if let host = ExtensionImport.domain(from: words[1]),
                          !blocks.contains(where: { ($0["site"] as? String) == host && $0["path"] == nil }) {
                    blocks.append(["site": host])
                }
            } else if let span = dailyWindow(words) {
                let range = span.split(separator: "-").map(String.init)
                if range.count == 2, let from = time(range[0]), let to = time(range[1]),
                   !downtime.contains(where: { ($0["from"] as? String) == from && ($0["to"] as? String) == to }) {
                    downtime.append(["from": from, "to": to])
                }
            }
        }

        var apps = (root["apps"] as? [String: Any]) ?? [:]
        if macApps.isEmpty { apps["mac"] = nil } else { apps["mac"] = macApps }

        root["format"] = format
        root["version"] = knownVersion
        let stamp = ISO8601DateFormatter()
        stamp.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        root["generatedAt"] = stamp.string(from: now)
        root["generatedBy"] = "focuslock-mac \(version)"
        root["block"] = blocks
        root["limit"] = (root["limit"] as? [Any]) ?? []
        root["downtime"] = downtime
        root["apps"] = apps
        if root["skipped"] == nil { root["skipped"] = 0 }
        return (try? JSONSerialization.data(withJSONObject: root, options: [.prettyPrinted, .sortedKeys])) ?? Data("{}".utf8)
    }
}

// MARK: - The engine side

extension LockEngine {
    /// Brings the rules in line with a shared file. Anything that tightens applies at once. Lines this engine took from
    /// an earlier version of the file and the file no longer has are removed the normal way, so they wait the Rules delay.
    /// A rule you wrote yourself is never removed because a file stopped mentioning it.
    @discardableResult
    public func importSharedRules(_ data: Data) throws -> SharedImportOutcome {
        let parsed = try FocusRulesFile.parse(data)
        let (existing, tracked, last) = withLock { (state.rules?.lines ?? [], state.sharedRuleLines ?? [], state.sharedRulesAt) }
        if let last = last, let now = parsed.generatedAt, now < last {
            throw EngineError.badRule("That file is older than the one imported last time (\(last)).")
        }
        let add = parsed.lines.filter { !existing.contains($0) }
        let remove = tracked.filter { existing.contains($0) && !parsed.lines.contains($0) }
        if !add.isEmpty || !remove.isEmpty {
            try updateRules(RulesUpdate(add: add.isEmpty ? nil : add, remove: remove.isEmpty ? nil : remove))
        }
        return withLock {
            let lines = state.rules?.lines ?? []
            var kept: [String] = []
            for line in tracked + add where lines.contains(line) && !kept.contains(line) { kept.append(line) }
            state.sharedRuleLines = kept.isEmpty ? nil : kept
            if let at = parsed.generatedAt { state.sharedRulesAt = at }
            addEventLocked("sharedRules", "Shared rules file: \(add.count) added, \(remove.count) removal(s) requested")
            persistLocked(force: true)
            return SharedImportOutcome(added: add, waiting: remove.filter { lines.contains($0) },
                                       skipped: parsed.skipped, unchanged: parsed.lines.count - add.count)
        }
    }

    public func exportSharedRules(merging existing: Data?) -> SharedExport {
        let lines = withLock { liveRuleLinesLocked() }
        let data = FocusRulesFile.export(lines: lines, merging: existing, now: Date())
        return SharedExport(json: String(decoding: data, as: UTF8.self))
    }
}
