#if os(macOS)
import Foundation
import Darwin
import FocusLockCore

/// Keeps protected Firefox add-ons installed.
///
/// 1. `applyPolicy`: writes Firefox's enterprise-policy plist in /Library/Preferences, which
///    force-installs each add-on. Firefox then greys out Remove/Disable in about:addons and
///    re-installs the add-on itself if it ever vanishes. (The plist is used instead of
///    Firefox.app/Contents/Resources/distribution/policies.json so the Firefox app bundle is
///    never modified, which macOS can block and which could upset its code signature.)
/// 2. `watch`: fallback in case the policy is not honoured. If a profile that has had the
///    add-on active no longer has it, Firefox is closed (after a start-up grace period so the
///    policy has time to re-install it) until it is back.
final class FirefoxGuard {
    private static let policyPlists = [
        "/Library/Preferences/org.mozilla.firefox.plist",
        "/Library/Preferences/org.mozilla.firefoxdeveloperedition.plist",
        "/Library/Preferences/org.mozilla.nightly.plist",
        "/Library/Preferences/app.zen-browser.zen.plist",       // Zen: the plist is named after the app's bundle ID
    ]
    private static let zenPlist = "/Library/Preferences/app.zen-browser.zen.plist"
    private static let copyFolder = "/Library/Application Support/FocusLock/extensions"
    private static let graceSeconds: TimeInterval = 90

    private let supportDir: String
    private let log: (String, String) -> Void
    private let listener: HeartbeatListener

    private var appliedList: [ProtectedExtension]?
    private var managedIDs: Set<String>
    private var seen: Set<String>                  // "id<TAB>user/profile": was active there once
    private var firstSeenRunning: [Int32: Date] = [:]
    private var ownedPIDs: [Int32: HeartbeatFamily] = [:]
    private var termSentAt: [Int32: Date] = [:]
    private var violationLogged: Set<HeartbeatFamily> = []
    /// Zen is only policed after Zen itself has sent a heartbeat (it has its own secret, in its own policy file), i.e.
    /// once the policy is known to work there. Until then it is left alone: a Zen that ignores the policy can never beat.
    private var zenLearned: Bool
    var isZenWatched: Bool { zenLearned }
    private var zenLearnedPath: String { supportDir + "/zen-learned-v2" }

    private var managedPath: String { supportDir + "/firefox-managed.json" }
    private var seenPath: String { supportDir + "/firefox-seen.json" }

    init(supportDir: String, listener: HeartbeatListener, log: @escaping (String, String) -> Void) {
        self.supportDir = supportDir
        self.listener = listener
        self.log = log
        self.zenLearned = FileManager.default.fileExists(atPath: supportDir + "/zen-learned-v2")
        self.managedIDs = Set(Self.loadList(supportDir + "/firefox-managed.json"))
        self.seen = Set(Self.loadList(supportDir + "/firefox-seen.json"))
    }

    // MARK: - Layer 1: force-install policy

    func applyPolicy(_ allList: [ProtectedExtension], recheck: Bool) {
        let list = allList.filter { !ChromiumPolicy.isChromiumID($0.id) }
        guard list != appliedList || recheck else { return }
        if list.isEmpty && managedIDs.isEmpty {
            appliedList = list
            return
        }

        var urls: [String: String] = [:]
        for item in list { urls[item.id] = resolvedURL(for: item) }

        // The heartbeat's port and secret reach the extension through the same policy (managed storage).
        // Zen's policy file carries Zen's own secret, so a beat tells us which browser it came from.
        var firefoxStorage: [String: [String: Any]] = [:]
        var zenStorage: [String: [String: Any]] = [:]
        if !list.isEmpty {
            listener.ensureRunning()
            for item in list {
                firefoxStorage[item.id] = FirefoxHeartbeat.managedStorage(port: listener.port, secret: listener.secret(for: .firefox))
                zenStorage[item.id] = FirefoxHeartbeat.managedStorage(port: listener.port, secret: listener.secret(for: .zen))
            }
        }

        var changed = false
        for path in Self.policyPlists {
            let storage = path == Self.zenPlist ? zenStorage : firefoxStorage
            if writePlist(path, list: list, urls: urls, storage: storage) { changed = true }
        }
        if changed {
            _ = run("/usr/bin/killall", ["cfprefsd"])      // so Firefox does not read a cached copy
            log("firefoxPolicy", list.isEmpty ? "Removed Firefox extension protection" : "Firefox will keep \(list.count) extension(s) installed")
        }

        let ids = Set(list.map { $0.id })
        managedIDs = ids
        seen = seen.filter { ids.contains(String($0.split(separator: "\t", maxSplits: 1).first ?? "")) }
        Self.saveList(Array(managedIDs), to: managedPath)
        Self.saveList(Array(seen), to: seenPath)
        appliedList = list
    }

    /// Returns true when the file was changed.
    private func writePlist(_ path: String, list: [ProtectedExtension], urls: [String: String],
                            storage: [String: [String: Any]]) -> Bool {
        let existing = (NSDictionary(contentsOfFile: path) as? [String: Any]) ?? [:]
        var merged = FirefoxPolicy.merge(existing: existing, managed: list, previous: managedIDs, installURLs: urls, managedStorage: storage)
        let fm = FileManager.default

        if list.isEmpty {
            merged.removeValue(forKey: "EnterprisePoliciesEnabled")
            if merged.isEmpty {
                guard fm.fileExists(atPath: path) else { return false }
                try? fm.removeItem(atPath: path)
                return true
            }
        } else {
            merged["EnterprisePoliciesEnabled"] = true
        }

        if fm.fileExists(atPath: path), (merged as NSDictionary).isEqual(to: existing) { return false }
        guard (merged as NSDictionary).write(toFile: path, atomically: true) else {
            print("focuslockd: could not write \(path)")
            return false
        }
        try? fm.setAttributes([.posixPermissions: 0o644], ofItemAtPath: path)
        return true
    }

    /// A local .xpi is copied somewhere root-owned that Firefox can read, so it cannot be swapped
    /// or deleted from the user's own folders.
    private func resolvedURL(for item: ProtectedExtension) -> String {
        if FirefoxPolicy.isRemoteOrFileURL(item.source) { return item.source }
        let fm = FileManager.default
        guard fm.fileExists(atPath: item.source) else { return FirefoxPolicy.installURL(for: item.source) }

        let safe = String(item.id.map { $0.isLetter || $0.isNumber || $0 == "." || $0 == "-" || $0 == "@" ? $0 : "_" })
        let destination = Self.copyFolder + "/" + safe + ".xpi"
        try? fm.createDirectory(atPath: Self.copyFolder, withIntermediateDirectories: true,
                                attributes: [.posixPermissions: 0o755])
        let bytes = fm.contents(atPath: item.source) ?? Data()
        if fm.contents(atPath: destination) != bytes {
            try? bytes.write(to: URL(fileURLWithPath: destination), options: .atomic)
            try? fm.setAttributes([.posixPermissions: 0o644], ofItemAtPath: destination)
        }
        return URL(fileURLWithPath: destination).absoluteString
    }

    // MARK: - Layer 2: close Firefox while a protected add-on is missing

    func watch(_ allList: [ProtectedExtension], processes: [RunningProcess], heartbeatRequired: Bool = true) {
        let list = allList.filter { !ChromiumPolicy.isChromiumID($0.id) }
        guard !list.isEmpty else {
            firstSeenRunning.removeAll()
            termSentAt.removeAll()
            violationLogged.removeAll()
            return
        }
        let now = Date()
        // Zen is guarded once Zen itself (its own secret) has sent a heartbeat: that proves its policy file works.
        if !zenLearned, listener.lastBeat(for: .zen) != nil {
            zenLearned = true
            FileManager.default.createFile(atPath: zenLearnedPath, contents: Data())
            log("zenLearned", "Zen sent a heartbeat, so it is now guarded like Firefox")
        }
        check(.firefox, list: list, processes: processes.filter { Self.isFirefox($0) }, folder: "Firefox",
              heartbeatRequired: heartbeatRequired, now: now)
        check(.zen, list: list, processes: zenLearned ? processes.filter { Self.isZen($0) } : [], folder: "zen",
              heartbeatRequired: heartbeatRequired, now: now)
    }

    private func check(_ family: HeartbeatFamily, list: [ProtectedExtension], processes: [RunningProcess], folder: String,
                       heartbeatRequired: Bool, now: Date) {
        let live = Set(processes.map { $0.pid })
        for pid in firstSeenRunning.keys where !live.contains(pid) && ownedPIDs[pid] == family { firstSeenRunning[pid] = nil; ownedPIDs[pid] = nil }
        for p in processes where firstSeenRunning[p.pid] == nil { firstSeenRunning[p.pid] = now; ownedPIDs[p.pid] = family }
        guard !processes.isEmpty else { violationLogged.remove(family); return }

        var problems = scanProfiles(list, folder: folder)
        // Heartbeat: the browser running with no beat is a problem (extension never installed, removed, disabled or
        // blocked from private windows, safe mode, a profile without the policy ...). For Firefox it applies from the
        // very first run; until the extension is installed and beating, the browser is closed again and again.
        if heartbeatRequired, let started = processes.compactMap({ firstSeenRunning[$0.pid] }).min(),
           FirefoxHeartbeat.isOverdue(lastBeat: listener.lastBeat(for: family), firefoxStarted: started, now: now) {
            problems.append("A protected extension stopped sending its heartbeat while \(family == .zen ? "Zen" : "Firefox") is running")
        }
        if problems.isEmpty {
            violationLogged.remove(family)
            for p in processes { termSentAt[p.pid] = nil }
            return
        }
        if violationLogged.insert(family).inserted {
            log("firefoxExtensionMissing", problems.joined(separator: "; "))
        }

        guard let oldest = processes.compactMap({ firstSeenRunning[$0.pid] }).min(),
              now.timeIntervalSince(oldest) >= Self.graceSeconds else { return }
        for p in processes {
            if let first = termSentAt[p.pid] {
                if now.timeIntervalSince(first) > 3 { kill(p.pid, SIGKILL) }
            } else {
                kill(p.pid, SIGTERM)
                termSentAt[p.pid] = now
            }
        }
    }

    private static func isZen(_ p: RunningProcess) -> Bool {
        guard let name = p.appBundleName?.lowercased() else { return false }
        return name == "zen" || name.hasPrefix("zen ")
    }

    private static func isFirefox(_ p: RunningProcess) -> Bool {
        guard let name = p.appBundleName else { return false }
        return name.lowercased().hasPrefix("firefox")
    }

    /// Looks at every user's Firefox profiles. Remembers where each add-on was seen active and
    /// reports the places where it no longer is. Unreadable files never count as a problem.
    private func scanProfiles(_ list: [ProtectedExtension], folder: String) -> [String] {
        let fm = FileManager.default
        var problems: [String] = []
        var learned = false
        let users = (try? fm.contentsOfDirectory(atPath: "/Users")) ?? []
        for user in users where user != "Shared" && !user.hasPrefix(".") {
            do {
            let base = "/Users/\(user)/Library/Application Support/\(folder)/Profiles"
            guard let profiles = try? fm.contentsOfDirectory(atPath: base) else { continue }
            for profile in profiles {
                guard let data = fm.contents(atPath: base + "/" + profile + "/extensions.json") else { continue }
                // Private windows are a way round the protection, so the add-on must be allowed there too.
                let prefs = fm.contents(atPath: base + "/" + profile + "/extension-preferences.json")
                for item in list {
                    if FirefoxPolicy.extensionIsActive(extensionsJSON: data, id: item.id) == true,
                       let prefs = prefs,
                       FirefoxPolicy.allowedInPrivateWindows(extensionPreferencesJSON: prefs, id: item.id) == false {
                        problems.append("\(item.name) is not allowed in private windows in \(user)'s Firefox profile")
                    }
                    let key = item.id + "\t" + user + "/" + profile
                    switch FirefoxPolicy.extensionIsActive(extensionsJSON: data, id: item.id) {
                    case .some(true):
                        if seen.insert(key).inserted { learned = true }
                    case .some(false):
                        if seen.contains(key) {
                            problems.append("\(item.name) is missing or disabled in \(user)'s Firefox profile")
                        }
                    case .none:
                        break
                    }
                }
            }
            }
        }
        if learned { Self.saveList(Array(seen), to: seenPath) }
        return problems
    }

    // MARK: - Small helpers

    private static func loadList(_ path: String) -> [String] {
        guard let data = FileManager.default.contents(atPath: path),
              let list = try? JSONDecoder().decode([String].self, from: data) else { return [] }
        return list
    }

    private static func saveList(_ list: [String], to path: String) {
        guard let data = try? JSONEncoder().encode(list.sorted()) else { return }
        try? data.write(to: URL(fileURLWithPath: path), options: .atomic)
    }

    @discardableResult
    private func run(_ path: String, _ arguments: [String]) -> Int32 {
        SystemLaunchControl.run(path, arguments).status
    }
}
#endif
