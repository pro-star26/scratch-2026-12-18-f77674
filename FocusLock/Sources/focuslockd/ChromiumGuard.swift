#if os(macOS)
import Foundation
import FocusLockCore

/// Chrome, Brave, Edge, Chromium and Vivaldi. Same idea as FirefoxGuard: a managed policy force-installs the
/// extension (and turns incognito off), and the browser is closed if the extension stops sending its heartbeat.
///
/// Chrome only honours `ExtensionInstallForcelist` on a Mac that counts as managed, and a plain personal Mac often
/// doesn't. So a browser is only guarded once its extension has actually sent a heartbeat with that browser's own
/// secret, which proves the policy works on this Mac. Until then it is left alone rather than closed forever (and shows
/// as "not protected yet" on Protection > Browsers).
///
/// Chrome, Edge and the other Chromium browsers (Brave, Chromium, Vivaldi) each have their own secret, learned flag and
/// beat, so Edge answering never keeps a Chrome that runs without the extension open.
final class ChromiumGuard {
    private static let graceSeconds: TimeInterval = 90
    private static let policyFolder = "/Library/Managed Preferences"
    static let families: [HeartbeatFamily] = [.chrome, .edge, .otherChromium]

    private let supportDir: String
    private let listener: HeartbeatListener
    private let log: (String, String) -> Void

    private var appliedList: [ProtectedExtension]?
    private var managedIDs: Set<String>
    private var learned: Set<HeartbeatFamily>
    private let stateLock = NSLock()
    func isWatched(_ family: HeartbeatFamily) -> Bool { stateLock.lock(); defer { stateLock.unlock() }; return learned.contains(family) }
    private var firstSeen: [Int32: Date] = [:]
    private var termSentAt: [Int32: Date] = [:]
    private var violationLogged: Set<HeartbeatFamily> = []

    private var managedPath: String { supportDir + "/chromium-managed.json" }
    /// Chrome keeps the file name from when every Chromium browser shared one flag.
    static func learnedFile(_ family: HeartbeatFamily) -> String {
        family == .chrome ? "chromium-learned-v1" : family.rawValue + "-learned-v1"
    }

    init(supportDir: String, listener: HeartbeatListener, log: @escaping (String, String) -> Void) {
        self.supportDir = supportDir
        self.listener = listener
        self.log = log
        learned = Set(Self.families.filter { FileManager.default.fileExists(atPath: supportDir + "/" + Self.learnedFile($0)) })
        if let data = FileManager.default.contents(atPath: supportDir + "/chromium-managed.json"),
           let ids = try? JSONDecoder().decode([String].self, from: data) { managedIDs = Set(ids) } else { managedIDs = [] }
    }

    func applyPolicy(_ allList: [ProtectedExtension], recheck: Bool) {
        let list = allList.filter { ChromiumPolicy.isChromiumID($0.id) }
        guard list != appliedList || recheck else { return }
        if list.isEmpty && managedIDs.isEmpty { appliedList = list; return }
        if !list.isEmpty { listener.ensureRunning() }

        var changed = false
        let fm = FileManager.default
        for browser in ChromiumPolicy.browsers {
            let path = Self.policyFolder + "/" + browser.domain + ".plist"
            // Don't create policy files for browsers that aren't installed.
            if list.isEmpty == false, !fm.fileExists(atPath: path), !Self.installed(browser) { continue }
            // Each browser gets only the extensions from its own store (Edge's come from Edge Add-ons), and its own secret.
            let forThisBrowser = list.filter { ChromiumPolicy.appliesTo($0, browser) }
            var storage: [String: [String: Any]] = [:]
            for item in forThisBrowser {
                storage[item.id] = FirefoxHeartbeat.managedStorage(port: listener.port, secret: listener.secret(for: browser.family))
            }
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

    static func installed(_ browser: ChromiumBrowser) -> Bool {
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
        guard !list.isEmpty else { firstSeen.removeAll(); termSentAt.removeAll(); violationLogged = []; return }
        let now = Date()
        for family in Self.families where !isWatched(family) && listener.lastBeat(for: family) != nil {
            stateLock.lock(); learned.insert(family); stateLock.unlock()
            FileManager.default.createFile(atPath: supportDir + "/" + Self.learnedFile(family), contents: Data())
            log("chromiumLearned", "\(BrowserCheck.title(family)) sent a heartbeat, so it is now guarded")
        }
        guard heartbeatRequired else { firstSeen.removeAll(); termSentAt.removeAll(); return }

        // Only browsers that were given the extension are watched, so protecting Edge doesn't close a Chrome that was never meant to have it.
        let browsers = processes.compactMap { p -> (RunningProcess, ChromiumBrowser)? in
            guard let name = p.appBundleName, let browser = ChromiumPolicy.browser(forApp: name),
                  ChromiumPolicy.guards(appNamed: name, items: list) else { return nil }
            return (p, browser)
        }
        let live = Set(browsers.map { $0.0.pid })
        firstSeen = firstSeen.filter { live.contains($0.key) }
        termSentAt = termSentAt.filter { live.contains($0.key) }
        for (p, _) in browsers where firstSeen[p.pid] == nil { firstSeen[p.pid] = now }

        for family in Self.families {
            let mine = browsers.filter { $0.1.family == family }.map { $0.0 }
            guard isWatched(family), let started = mine.compactMap({ firstSeen[$0.pid] }).min() else { violationLogged.remove(family); continue }
            guard FirefoxHeartbeat.isOverdue(lastBeat: listener.lastBeat(for: family), firefoxStarted: started, now: now) else {
                violationLogged.remove(family)
                for p in mine { termSentAt.removeValue(forKey: p.pid) }
                continue
            }
            if !violationLogged.contains(family) {
                violationLogged.insert(family)
                log("chromiumExtensionMissing", "\(BrowserCheck.title(family)) is running without the protected extension answering, so it is being closed")
            }
            guard now.timeIntervalSince(started) >= Self.graceSeconds else { continue }
            for p in mine {
                if let first = termSentAt[p.pid] {
                    if now.timeIntervalSince(first) > 3 { kill(p.pid, SIGKILL) }
                } else {
                    kill(p.pid, SIGTERM)
                    termSentAt[p.pid] = now
                }
            }
        }
    }
}
#endif
