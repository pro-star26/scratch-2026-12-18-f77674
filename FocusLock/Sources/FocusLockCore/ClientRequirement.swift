#if os(macOS)
import Foundation
import Security

/// Who may talk to the root daemon over XPC.
///
/// Without an Apple Developer team ID there is no certificate the daemon can pin that the user's own processes
/// couldn't also sign with (the "FocusLock Local" key sits in the login keychain). So instead the daemon pins the
/// exact code of the installed clients: the code-directory hash (cdhash) of /Applications/FocusLock.app and
/// /usr/local/bin/focuslockctl. Both are installed root-owned, so no other process can run code with those hashes.
/// A rebuilt and reinstalled client gets a new hash, which is picked up on the next connection.
///
/// With a real team ID filled in (`focusLockClientRequirement`), that requirement is used instead.
public enum ClientRequirement {
    public static let defaultClientPaths = ["/Applications/FocusLock.app", "/usr/local/bin/focuslockctl"]

    /// The client paths to pin: `FOCUSLOCK_XPC_CLIENTS` (colon-separated; only root can set the daemon's
    /// environment) or the default install locations.
    public static func clientPaths(environment: [String: String] = ProcessInfo.processInfo.environment) -> [String] {
        if let raw = environment["FOCUSLOCK_XPC_CLIENTS"] {
            let paths = raw.split(separator: ":").map(String.init).filter { !$0.isEmpty }
            if !paths.isEmpty { return paths }
        }
        return defaultClientPaths
    }

    /// The team-ID requirement, if it has been filled in.
    public static func teamRequirement(_ text: String = focusLockClientRequirement) -> String? {
        text.contains("REPLACE_TEAM_ID") ? nil : text
    }

    /// `cdhash H"…" or cdhash H"…"` for the given hashes (lower-case hex), or nil when there are none.
    public static func pinned(cdhashes: [String]) -> String? {
        let clean = Array(Set(cdhashes.map { $0.lowercased() }.filter { isHex($0) && $0.count >= 40 })).sorted()
        guard !clean.isEmpty else { return nil }
        return clean.map { "cdhash H\"\($0)\"" }.joined(separator: " or ")
    }

    /// Only files nobody but root can change are worth pinning: a client the user could replace would let any
    /// program in. True when the file is owned by root and not writable by group or others.
    public static func isRootControlled(owner: Int, permissions: Int) -> Bool {
        owner == 0 && permissions & 0o022 == 0
    }

    static func isHex(_ s: String) -> Bool { !s.isEmpty && s.allSatisfy { $0.isHexDigit } }

    /// The cdhash of the validly signed code at `path` (an app bundle or a plain executable), or nil if it is
    /// missing, unsigned, its signature is broken, or (with `requireRootOwned`) someone other than root could change it.
    public static func cdhash(atPath path: String, requireRootOwned: Bool = true) -> String? {
        let fm = FileManager.default
        guard fm.fileExists(atPath: path) else { return nil }
        if requireRootOwned {
            var toCheck = [path]
            if let exe = Bundle(path: path)?.executablePath, exe != path { toCheck.append(exe) }
            for p in toCheck {
                guard let attrs = try? fm.attributesOfItem(atPath: p),
                      let owner = (attrs[.ownerAccountID] as? NSNumber)?.intValue,
                      let perms = (attrs[.posixPermissions] as? NSNumber)?.intValue,
                      isRootControlled(owner: owner, permissions: perms) else { return nil }
            }
        }
        var code: SecStaticCode?
        guard SecStaticCodeCreateWithPath(URL(fileURLWithPath: path) as CFURL, [], &code) == errSecSuccess,
              let staticCode = code,
              SecStaticCodeCheckValidity(staticCode, [], nil) == errSecSuccess else { return nil }
        var info: CFDictionary?
        guard SecCodeCopySigningInformation(staticCode, [], &info) == errSecSuccess,
              let dict = info as? [String: Any],
              let unique = dict[kSecCodeInfoUnique as String] as? Data, !unique.isEmpty else { return nil }
        return unique.map { String(format: "%02x", $0) }.joined()
    }

    /// The requirement to put on a new connection, and what it pins (for the log). nil requirement = none can be built.
    public static func current(paths: [String] = clientPaths()) -> (requirement: String?, pinnedPaths: [String]) {
        if let team = teamRequirement() { return (team, ["team ID"]) }
        var hashes: [String] = []
        var pinnedPaths: [String] = []
        for path in paths {
            if let hash = cdhash(atPath: path) { hashes.append(hash); pinnedPaths.append(path) }
        }
        return (pinned(cdhashes: hashes), pinnedPaths)
    }

    /// Whether the code at `path` meets `requirement` (used by tests and the self-check).
    public static func check(path: String, against requirement: String) -> Bool {
        var code: SecStaticCode?
        var req: SecRequirement?
        guard SecStaticCodeCreateWithPath(URL(fileURLWithPath: path) as CFURL, [], &code) == errSecSuccess,
              let staticCode = code,
              SecRequirementCreateWithString(requirement as CFString, [], &req) == errSecSuccess,
              let parsed = req else { return false }
        return SecStaticCodeCheckValidity(staticCode, [], parsed) == errSecSuccess
    }
}

/// Keeps the requirement for a short while, so a burst of connections doesn't re-hash the app each time, while a
/// reinstalled client is still recognised within a few seconds.
public final class ClientRequirementCache {
    private let lock = NSLock()
    private var cached: (requirement: String?, pinnedPaths: [String])?
    private var cachedAt = Date.distantPast
    private let maxAge: TimeInterval
    private let compute: () -> (requirement: String?, pinnedPaths: [String])

    public init(maxAge: TimeInterval = 10, compute: @escaping () -> (requirement: String?, pinnedPaths: [String]) = { ClientRequirement.current() }) {
        self.maxAge = maxAge
        self.compute = compute
    }

    public func current() -> (requirement: String?, pinnedPaths: [String]) {
        lock.lock(); defer { lock.unlock() }
        let now = Date()
        if let c = cached, now.timeIntervalSince(cachedAt) < maxAge, now >= cachedAt { return c }
        let fresh = compute()
        cached = fresh
        cachedAt = now
        return fresh
    }
}
#endif
