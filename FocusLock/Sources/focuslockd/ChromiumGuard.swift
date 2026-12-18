#if os(macOS)
import Foundation
import FocusLockCore

/// Chrome, Brave, Edge, Chromium and Vivaldi. Same idea as FirefoxGuard: a managed policy force-installs the
/// extension (and turns incognito off), and the browser is closed if the extension stops sending its heartbeat.
///
/// Chrome only honours `ExtensionInstallForcelist` on a Mac that counts as managed, and a plain personal Mac often
/// doesn't. So the browser is only guarded once the extension has actually sent a heartbeat (with the Chromium secret),
/// which proves the policy works on this Mac. Until then the browser is left alone rather than closed forever.
final class ChromiumGuard {
    private static let graceSeconds: TimeInterval = 90
    private static let policyFolder = "/Library/Managed Preferences"

    private let supportDir: String
    private let listener: HeartbeatListener
    private let log: (String, String) -> Void

    private var appliedList: [ProtectedExtension]?
    private var managedIDs: Set<String>
    private var learned: Bool
    var isWatched: Bool { learned }
    private var firstSeen: [Int32: Date] = [:]
    private var termSentAt: [Int32: Date] = [:]
    private var violationLogged = false

    private var managedPath: String { supportDir + "/chromium-managed.json" }
    private var learnedPath: String { supportDir + "/chromium-learned-v1" }

    init(supportDir: String, listener: HeartbeatListener, log: @escaping (String, String) -> Void) {
        self.supportDir = supportDir
        self.listener = listener
        self.log = log
        self.learned = FileManager.default.fileExists(atPath: supportDir + "/chromium-learned-v1")
        if let data = FileManager.default.contents(atPath: supportDir + "/chromium-managed.json"),
           let ids = try? JSONDecoder().decode([String].self, from: data) { managedIDs = Set(ids) } else { managedIDs = [] }
    }

    func applyPolicy(_ allList: [ProtectedExtension], recheck: Bool) {
        let list = allList.filter { ChromiumPolicy.isChromiumID($0.id) }
        guard list != appliedList || recheck else { return }
        if list.isEmpty && managedIDs.isEmpty { appliedList = list; return }

        var storage: [String: [String: Any]] = [:]
        if !list.isEmpty {
            listener.ensureRunning()
            for item in list {
                storage[item.id] = FirefoxHeartbeat.managedStorage(port: listener.port, secret: listener.secret(for: .chromium))
            }
        }

        var changed = false
        let fm = FileManager.default
        for browser in ChromiumPolicy.browsers {
            let path = Self.policyFolder + "/" + browser.domain + ".plist"
            // Don't create policy files for browsers that aren't installed.
            if list.isEmpty == false, !fm.fileExists(atPath: path), !Self.installed(browser) { continue }
            // Each browser gets only the extensions from its own store (Edge's come from Edge Add-ons).
            let forThisBrowser = list.filter { ChromiumPolicy.appliesTo($0, browser) }
            if write(path, list: forThisBrowser, storage: storage, browser: browser) { changed = true }
        }
        if changed {
            _ = SystemLaunchControl.run("/usr/bin/killall", ["cfprefsd"])
            log("chromiumPolicy", list.isEmpty ? "Removed Chromium extension protection" : "Chromium browsers will be told to keep \(list.count) extension(s) installed")
        }

        managedIDs = Set(list.map { $0.id })
        if let data = try? JSONEncoder().encode(managedIDs.sorted()) { try? data.write(to: URL(fileURLWithPath: managedPath), options: .atomic) }
        appliedList = list
    }

    private static func installed(_ browser: ChromiumBrowser) -> Bool {
        let fm = FileManager.default
        let names = (try? fm.contentsOfDirectory(atPath: "/Applications")) ?? []
        return names.contains { $0.lowercased().hasPrefix(browser.appName) && $0.hasSuffix(".app") }
    }

    private func write(_ path: String, list: [ProtectedExtension], storage: [String: [String: Any]], browser: ChromiumBrowser) -> Bool {
        let fm = FileManager.default
        let existing = (NSDictionary(contentsOfFile: path) as? [String: Any]) ?? [:]
        let merged = ChromiumPolicy.merge(existing: existing, managed: list, previous: managedIDs, storage: storage, browser: browser)
        if merged.isEmpty {
            guard fm.fileExists(atPath: path) else { return false }
            try? fm.removeItem(atPath: path)
            return true
        }
        if fm.fileExists(atPath: path), (merged as NSDictionary).isEqual(to: existing) { return false }
        try? fm.createDirectory(atPath: Self.policyFolder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o755])
        guard (merged as NSDictionary).write(toFile: path, atomically: true) else {
            print("focuslockd: could not write \(path)")
            return false
        }
        try? fm.setAttributes([.posixPermissions: 0o644], ofItemAtPath: path)
        return true
    }

    func watch(_ allList: [ProtectedExtension], processes: [RunningProcess], heartbeatRequired: Bool) {
        let list = allList.filter { ChromiumPolicy.isChromiumID($0.id) }
        guard !list.isEmpty else { firstSeen.removeAll(); termSentAt.removeAll(); violationLogged = false; return }
        let now = Date()
        if !learned, listener.lastBeat(for: .chromium) != nil {
            learned = true
            FileManager.default.createFile(atPath: learnedPath, contents: Data())
            log("chromiumLearned", "A Chromium browser sent a heartbeat, so these browsers are now guarded")
        }
        guard learned, heartbeatRequired else { return }

        // Only browsers that were given the extension are watched, so protecting Edge doesn't close a Chrome that was never meant to have it.
        let browsers = processes.filter { p in p.appBundleName.map { ChromiumPolicy.guards(appNamed: $0, items: list) } ?? false }
        let live = Set(browsers.map { $0.pid })
        firstSeen = firstSeen.filter { live.contains($0.key) }
        for p in browsers where firstSeen[p.pid] == nil { firstSeen[p.pid] = now }
        guard let started = firstSeen.values.min() else { violationLogged = false; termSentAt.removeAll(); return }

        guard FirefoxHeartbeat.isOverdue(lastBeat: listener.lastBeat(for: .chromium), firefoxStarted: started, now: now) else {
            violationLogged = false
            termSentAt.removeAll()
            return
        }
        if !violationLogged {
            violationLogged = true
            log("chromiumExtensionMissing", "The protected extension stopped sending its heartbeat while a Chromium browser is running")
        }
        guard now.timeIntervalSince(started) >= Self.graceSeconds else { return }
        for p in browsers {
            if let first = termSentAt[p.pid] {
                if now.timeIntervalSince(first) > 3 { kill(p.pid, SIGKILL) }
            } else {
                kill(p.pid, SIGTERM)
                termSentAt[p.pid] = now
            }
        }
    }
}
#endif
