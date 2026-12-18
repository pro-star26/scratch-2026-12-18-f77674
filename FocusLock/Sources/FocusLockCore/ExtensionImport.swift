import Foundation

/// One-way import of rules from the Focus Filter extensions (or any list of sites): the result is plain FocusLock
/// rule lines, shown to the person first and added through the normal rules path (so it is all stricter and instant,
/// or waits if it loosens).
public struct ExtensionImportResult: Equatable {
    public var lines: [String] = []
    public var skipped: [String] = []
    public init(lines: [String] = [], skipped: [String] = []) {
        self.lines = lines
        self.skipped = skipped
    }
}

public enum ExtensionImport {
    /// Reads JSON (an export with rules, blocked sites or domains in it), or plain text with one site or rule per line.
    public static func parse(_ text: String, existing: [String] = []) -> ExtensionImportResult {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        var candidates: [String] = []
        if trimmed.hasPrefix("{") || trimmed.hasPrefix("["),
           let data = trimmed.data(using: .utf8),
           let json = try? JSONSerialization.jsonObject(with: data) {
            collect(json, key: "", into: &candidates)
        } else {
            candidates = trimmed.components(separatedBy: .newlines)
        }
        return build(candidates, existing: existing)
    }

    private static let wantedKeys = ["rule", "block", "site", "domain", "host", "deny", "list", "filter"]
    private static let unwantedKeys = ["allow", "key", "token", "delay", "password", "email", "version", "friction"]

    private static func collect(_ node: Any, key: String, into out: inout [String]) {
        let lowered = key.lowercased()
        if unwantedKeys.contains(where: { lowered.contains($0) }) && !lowered.contains("block") { return }
        if let text = node as? String {
            if wantedKeys.contains(where: { lowered.contains($0) }) {
                out.append(contentsOf: text.components(separatedBy: .newlines))
            }
        } else if let array = node as? [Any] {
            for item in array {
                if let text = item as? String {
                    if wantedKeys.contains(where: { lowered.contains($0) }) { out.append(contentsOf: text.components(separatedBy: .newlines)) }
                } else if let dict = item as? [String: Any] {
                    // {"domain": "reddit.com", "enabled": true} style entries
                    if (dict["enabled"] as? Bool) == false { continue }
                    for (k, v) in dict.sorted(by: { $0.key < $1.key }) { collect(v, key: k, into: &out) }
                } else {
                    collect(item, key: key, into: &out)
                }
            }
        } else if let dict = node as? [String: Any] {
            for (k, v) in dict.sorted(by: { $0.key < $1.key }) { collect(v, key: k, into: &out) }
        }
    }

    static func domain(from raw: String) -> String? {
        var text = raw.lowercased()
        for prefix in ["https://", "http://", "*://", "||"] where text.hasPrefix(prefix) { text.removeFirst(prefix.count) }
        for prefix in ["*.", "www."] where text.hasPrefix(prefix) { text.removeFirst(prefix.count) }
        if let slash = text.firstIndex(where: { $0 == "/" || $0 == "^" || $0 == "?" }) { text = String(text[..<slash]) }
        guard text.contains("."), !text.hasPrefix("."), !text.hasSuffix(".") else { return nil }
        let allowed = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyz0123456789-.")
        guard text.unicodeScalars.allSatisfy({ allowed.contains($0) }) else { return nil }
        return text
    }

    private static func build(_ candidates: [String], existing: [String]) -> ExtensionImportResult {
        var cleaned: [String] = []
        for raw in candidates {
            var line = raw
            if let hash = line.range(of: " #") { line = String(line[..<hash.lowerBound]) }
            if let slashes = line.range(of: " //") { line = String(line[..<slashes.lowerBound]) }
            line = line.trimmingCharacters(in: .whitespacesAndNewlines)
                .trimmingCharacters(in: CharacterSet(charactersIn: "\",'"))
            if line.isEmpty || line.hasPrefix("#") || line.hasPrefix("//") { continue }
            if !line.contains(" "), let host = domain(from: line) { line = "block " + host }
            if !cleaned.contains(line) { cleaned.append(line) }
        }
        var result = validate(cleaned, existing: existing)
        result.lines.removeAll { existing.contains($0) }
        return result
    }

    /// Splits lines into the ones that read as FocusLock rules and the ones that don't.
    static func validate(_ lines: [String], existing: [String]) -> ExtensionImportResult {
        let defs = RuleParser.buildDefs(existing + lines)
        let groups = RuleParser.groupTable(existing + lines)
        var result = ExtensionImportResult()
        for line in lines {
            if case .invalid(let message) = RuleChange.kind(of: RuleParser.expandGroups(line, table: groups), defs: defs).0 {
                result.skipped.append("\(line)  (\(message))")
            } else {
                result.lines.append(line)
            }
        }
        return result
    }
}
