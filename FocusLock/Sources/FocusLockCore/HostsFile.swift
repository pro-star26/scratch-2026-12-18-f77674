import Foundation

/// Pure helpers for the website-blocking part: a managed block inside /etc/hosts.
public enum HostsFile {
    public static let beginMarker = "# >>> FOCUSLOCK BEGIN (managed, do not edit) >>>"
    public static let endMarker = "# <<< FOCUSLOCK END <<<"

    /// Turns "https://www.Reddit.com/r/x?y=1" into "reddit.com". Returns "" for anything
    /// that is not a plain hostname, so nothing can be smuggled into /etc/hosts.
    public static func normalize(_ raw: String) -> String {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if let r = s.range(of: "://") { s = String(s[r.upperBound...]) }
        if let cut = s.firstIndex(where: { $0 == "/" || $0 == "?" || $0 == "#" }) { s = String(s[..<cut]) }
        if let colon = s.firstIndex(of: ":") { s = String(s[..<colon]) }
        if s.hasPrefix("www.") { s = String(s.dropFirst(4)) }

        let allowed = Set("abcdefghijklmnopqrstuvwxyz0123456789-.")
        guard !s.isEmpty, s.contains("."), s.allSatisfy({ allowed.contains($0) }) else { return "" }
        guard !s.hasPrefix("."), !s.hasSuffix("."), !s.hasPrefix("-") else { return "" }
        return s
    }

    /// Removes our managed block, leaving everything else untouched.
    public static func strip(_ contents: String) -> String {
        var kept: [String] = []
        var skipping = false
        for line in contents.components(separatedBy: "\n") {
            if line.hasPrefix(beginMarker) { skipping = true; continue }
            if skipping {
                if line.hasPrefix(endMarker) { skipping = false }
                continue
            }
            kept.append(line)
        }
        return kept.joined(separator: "\n")
    }

    /// The user's own entries: the file without our managed block (what hosts.orig keeps a copy of).
    public static func userEntries(_ contents: String) -> String {
        strip(contents)
    }

    /// Returns the hosts file with a fresh managed block for `domains` (or none if empty).
    public static func render(existing: String, domains: [String]) -> String {
        var base = strip(existing)
        let cleaned = Array(Set(domains.map { normalize($0) }.filter { !$0.isEmpty })).sorted()
        guard !cleaned.isEmpty else { return base }

        if !base.hasSuffix("\n") { base += "\n" }
        var lines = [beginMarker]
        for domain in cleaned {
            for host in [domain] + ["www.", "m.", "mobile.", "old.", "new.", "web."].map({ $0 + domain }) {
                lines.append("0.0.0.0 \(host)")
                lines.append("::1 \(host)")
            }
        }
        lines.append(endMarker)
        return base + lines.joined(separator: "\n") + "\n"
    }
}
