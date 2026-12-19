#if os(macOS)
import Foundation
import Darwin
import FocusLockCore

enum InstallPaths {
    static let appExecutable = "/Applications/FocusLock.app/Contents/MacOS/FocusLockApp"
    static let appLaunchAgent = "/Library/LaunchAgents/com.focuslock.app.plist"
    static let appLaunchLabel = "com.focuslock.app"
}

/// Once a second: advance the engine, then make reality match what it says.
///   - blocked apps (the block list during a lock or while an app's own window is open, AI-blocked apps always)
///     get SIGTERM, then SIGKILL if they ignore it
///   - blocked sites are left to the browser extension (older versions wrote /etc/hosts; that block is removed)
///   - in full-lock mode the overlay app is (re)started if it is not running
///
/// Polling every second is the simple, free-to-build approach. The better one is Apple's
/// Endpoint Security framework (deny the launch before it happens), which needs an
/// entitlement from Apple.
final class Enforcer {
    private let engine: LockEngine
    private let supportDir: String
    private let kit: GuardKit
    private let firefox: FirefoxGuard
    private let chromium: ChromiumGuard
    private let beatListener: HeartbeatListener
    private let extensionsLock = NSLock()
    private var lastExtensions: [ProtectedExtension] = []
    private var lastProcesses: [RunningProcess] = []
    private var processesListedAt = Date.distantPast
    private let queue = DispatchQueue(label: "com.focuslock.enforcer")
    private let resyncQueue = DispatchQueue(label: "com.focuslock.resync")
    private var sweepTimer: DispatchSourceTimer?

    private var tickCount = 0
    private var termSentAt: [Int32: Date] = [:]
    private var bundleIDCache: [String: String] = [:]      // .app path -> bundle id ("" = none)
    private var lastOverlayLaunch = Date.distantPast
    private var appliedDomains: [String]? = ["<unknown>"]   // forces a reconcile on the first sweep
    private var protectionApplied: Bool?                     // nil = not known yet
    private var backupsChecked = false
    private var lastAppRestart = Date.distantPast
    private let protectQueue = DispatchQueue(label: "com.focuslock.protect")
    private var protectBusy = false

    init(engine: LockEngine, supportDir: String, kit: GuardKit) {
        self.engine = engine
        self.supportDir = supportDir
        self.kit = kit
        let listener = HeartbeatListener(configPath: supportDir + "/firefox-heartbeat.json",
                                         statePath: supportDir + "/extension-state.json",
                                         rules: { Data(engine.exportSharedRules(merging: nil).json.utf8) })
        let logger: (String, String) -> Void = { kind, detail in
            print("focuslockd: \(kind): \(detail)")
            engine.recordEvent(kind, detail)
        }
        self.firefox = FirefoxGuard(supportDir: supportDir, listener: listener, log: logger)
        self.chromium = ChromiumGuard(supportDir: supportDir, listener: listener, log: logger)
        self.beatListener = listener
    }

    func start() {
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now(), repeating: .seconds(1), leeway: .milliseconds(250))
        timer.setEventHandler { [weak self] in self?.sweep() }
        timer.resume()
        sweepTimer = timer
    }

    // MARK: - The loop

    private func sweep() {
        tickCount += 1

        let snapshot = engine.enforcementSnapshot()
        let status = snapshot.status

        // Network time: retry every 30s until verified, then every 10 minutes.
        let resyncEvery = status.clockVerified ? 600 : 30
        if tickCount == 3 || tickCount % resyncEvery == 0 {
            resyncQueue.async { [engine] in engine.resyncClock() }
        }

        if snapshot.uninstallApproved {
            // The delay has passed: take FocusLock off this Mac.
            engine.consumeUninstallApproval()
            engine.recordEvent("uninstall", "Requested uninstall started after its delay")
            if let problem = Uninstaller.begin(kit: kit) {
                print("focuslockd: uninstall failed: \(problem)")
                engine.recordEvent("uninstallFailed", problem)
            }
            return
        }

        guardTick(protectionWanted: snapshot.protectionWanted)
        firefoxTick(snapshot.protectedExtensions, heartbeatRequired: snapshot.status.heartbeatGuardOn)
        // Websites are blocked by the browser extension (it reads the rules from the app), not through /etc/hosts. This
        // call only takes out the block an older version wrote (and clears its immutable flag), once, then does nothing.
        syncHosts(active: true, domains: [])
        protectTick(specs: snapshot.protectedSpecs, previous: snapshot.protectedPaths)
        appTick(snapshot)

        // Apps the AI filter blocked, and apps the written rules block (limits used up, a block rule that applies
        // now, a category the AI matched), are blocked all the time.
        let appsToStop = snapshot.appsNow + snapshot.aiBlockedApps + snapshot.ruleBlockedApps
        guard status.isLocked || !appsToStop.isEmpty else {
            termSentAt.removeAll()
            return
        }

        // Command lines are only read when a script rule exists (it costs one system call per process).
        let processes = listProcesses(withArguments: appsToStop.contains { $0.scriptContains != nil })
        if status.mode == .fullLock { ensureOverlayRunning(processes) }
        terminateBlocked(processes, apps: appsToStop)
    }

    // MARK: - Self-protection

    /// - keeps backup copies of the installed files (made once, never overwritten)
    /// - while a lock is running or waiting: installed files + backups get the immutable flag;
    ///   when it ends the flag is removed again so updates and uninstalls stay possible
    /// - every 5 s makes sure the watchdog's files exist and the watchdog is running
    /// All of it pauses while the install/uninstall marker is fresh.
    private func guardTick(protectionWanted: Bool) {
        if tickCount % 10 == 0 { AliveWatch.writeStamp(supportDir: supportDir, lockActive: protectionWanted) }
        if kit.isStandingDown {
            protectionApplied = nil
            return
        }
        if !backupsChecked {
            backupsChecked = true
            let made = kit.refreshBackups()
            if made > 0 { print("focuslockd: saved \(made) backup copies for self-repair") }
        }
        if protectionApplied != protectionWanted || (protectionWanted && tickCount % 30 == 0) {
            kit.applyProtection(protectionWanted)
            protectionApplied = protectionWanted
        }
        if tickCount % 5 == 0 {
            for service in [GuardedService.watchdog, .sentinel] {
                for action in kit.reconcile(service) {
                    print("focuslockd: \(action.kind): \(action.detail)")
                    engine.recordEvent(action.kind, action.detail)
                }
            }
        }
    }

    // MARK: - Firefox extensions

    /// Always on (not only during a lock): the policy is refreshed every 30 s, and every 5 s we
    /// check that the protected add-ons are still active in Firefox's profiles.
    /// For the health panel in the app.
    func health() -> ProtectionHealth {
        extensionsLock.lock(); let list = lastExtensions; var processes = lastProcesses; let listedAt = processesListedAt; extensionsLock.unlock()
        if Date().timeIntervalSince(listedAt) > 10 {
            processes = listProcesses(withArguments: false)
            extensionsLock.lock(); lastProcesses = processes; processesListedAt = Date(); extensionsLock.unlock()
        }
        func ago(_ family: HeartbeatFamily) -> Double? { beatListener.lastBeat(for: family).map { Date().timeIntervalSince($0) } }
        func runningChromium(_ family: HeartbeatFamily) -> Bool {
            processes.contains { p in p.appBundleName.flatMap { ChromiumPolicy.browser(forApp: $0) }?.family == family }
        }
        func installedChromium(_ family: HeartbeatFamily) -> Bool {
            ChromiumPolicy.browsers.contains { $0.family == family && ChromiumGuard.installed($0) }
        }
        func hasItem(_ family: HeartbeatFamily) -> Bool {
            ChromiumPolicy.browsers.contains { b in b.family == family && list.contains { ChromiumPolicy.isChromiumID($0.id) && ChromiumPolicy.appliesTo($0, b) } }
        }
        let firefoxItems = list.contains { !ChromiumPolicy.isChromiumID($0.id) }
        let apps = (try? FileManager.default.contentsOfDirectory(atPath: "/Applications")) ?? []
        func appInstalled(_ prefix: String) -> Bool { apps.contains { $0.lowercased().hasPrefix(prefix) && $0.hasSuffix(".app") } }

        // Chrome, Edge and Firefox are always shown (SUITE-SPEC.md §10); Zen and the other Chromium browsers when they matter.
        var browsers: [BrowserHealth] = []
        for family in BrowserCheck.shown {
            if family == .firefox {
                browsers.append(BrowserHealth(name: "Firefox", watched: true, secondsSinceCheckIn: ago(.firefox), family: .firefox,
                                              installed: appInstalled("firefox"), running: processes.contains { FirefoxGuard.isFirefox($0) },
                                              extensionSet: firefoxItems))
            } else {
                browsers.append(BrowserHealth(name: BrowserCheck.title(family), watched: chromium.isWatched(family), secondsSinceCheckIn: ago(family),
                                              family: family, installed: installedChromium(family), running: runningChromium(family),
                                              extensionSet: hasItem(family)))
            }
        }
        let zenRunning = processes.contains { FirefoxGuard.isZen($0) }
        if firefoxItems && (appInstalled("zen") || zenRunning) {
            browsers.append(BrowserHealth(name: "Zen", watched: firefox.isZenWatched, secondsSinceCheckIn: ago(.zen), family: .zen,
                                          installed: true, running: zenRunning, extensionSet: true))
        }
        if hasItem(.otherChromium) && installedChromium(.otherChromium) {
            browsers.append(BrowserHealth(name: BrowserCheck.title(.otherChromium), watched: chromium.isWatched(.otherChromium),
                                          secondsSinceCheckIn: ago(.otherChromium), family: .otherChromium, installed: true,
                                          running: runningChromium(.otherChromium), extensionSet: true))
        }
        return ProtectionHealth(browsers: browsers)
    }

    private func firefoxTick(_ extensions: [ProtectedExtension], heartbeatRequired: Bool) {
        extensionsLock.lock(); lastExtensions = extensions; extensionsLock.unlock()
        firefox.applyPolicy(extensions, recheck: tickCount % 30 == 0)
        chromium.applyPolicy(extensions, recheck: tickCount % 30 == 0)
        if !extensions.isEmpty && tickCount % 5 == 0 {
            let processes = listProcesses()
            extensionsLock.lock(); lastProcesses = processes; processesListedAt = Date(); extensionsLock.unlock()
            firefox.watch(extensions, processes: processes, heartbeatRequired: heartbeatRequired)
            chromium.watch(extensions, processes: processes, heartbeatRequired: heartbeatRequired)
        }
    }

    // MARK: - Keeping the FocusLock app running

    /// The FocusLock app counts the time for limits, draws covers and asks "what are you here for?". If it stops
    /// talking (quit, crashed, unloaded, frozen) it is started again; until it is back, the apps that limits watch
    /// count as in use for as long as they run.
    private func appTick(_ snapshot: EnforcementSnapshot) {
        guard snapshot.protectionWanted, !kit.isStandingDown, !snapshot.usageReporterAlive else { return }
        if !snapshot.usageWatched.isEmpty {
            let running = listProcesses(withArguments: false)
            for app in snapshot.usageWatched where running.contains(where: { !BlockMatcher.isProtected($0) && BlockMatcher.matches($0, app) }) {
                engine.recordUsage(bundleID: nil, name: app.displayName, seconds: 1)
            }
        }
        guard Date().timeIntervalSince(lastAppRestart) > 10, let uid = consoleUserUID(), uid != 0 else { return }
        lastAppRestart = Date()
        run("/bin/launchctl", ["bootstrap", "gui/\(uid)", InstallPaths.appLaunchAgent])
        run("/bin/launchctl", ["kickstart", "-k", "gui/\(uid)/\(InstallPaths.appLaunchLabel)"])
    }

    // MARK: - Protected apps

    /// `protect app:X`: while the line exists, the app's bundle is immutable (can't be trashed, moved or edited, so it
    /// can't update itself either). Removing the line (after the Rules delay) clears it again. Checked every 10 s.
    private func protectTick(specs: [String], previous: [String]) {
        guard tickCount % 10 == 2, !protectBusy else { return }
        protectBusy = true
        protectQueue.async { [weak self] in
            guard let self = self else { return }
            let desired = Set(specs.compactMap { AppLocator.find($0) })
            let before = Set(previous)
            // Write down what is about to be flagged first, so a crash half way can still be undone later.
            if !desired.isSubset(of: before) { self.engine.recordProtectedPaths(Array(desired.union(before))) }
            for path in before.subtracting(desired) { self.setBundleFlag(path, on: false) }
            for path in desired where !ImmutableFlags.isSet(path) { self.setBundleFlag(path, on: true) }
            if desired != before { self.engine.recordProtectedPaths(Array(desired)) }
            self.queue.async { self.protectBusy = false }
        }
    }

    /// The whole bundle, except the folder the Firefox policy is written into (so that keeps working).
    private func setBundleFlag(_ bundle: String, on: Bool) {
        let distribution = "Contents/Resources/distribution"
        if !on { ImmutableFlags.set(bundle, on: false) }
        if let walker = FileManager.default.enumerator(atPath: bundle) {
            for case let relative as String in walker {
                if relative == distribution { walker.skipDescendants(); continue }
                ImmutableFlags.set(bundle + "/" + relative, on: on)
            }
        }
        if on { ImmutableFlags.set(bundle, on: true) }      // the top last, so a half-done job is retried
    }

    // MARK: - Apps

    private func terminateBlocked(_ processes: [RunningProcess], apps: [BlockedApp]) {
        guard !apps.isEmpty else { return }
        let now = Date()
        var stillRunning = Set<Int32>()
        var stopped = Set<String>()
        for p in processes where p.pid != getpid() && BlockMatcher.shouldTerminate(p, blocked: apps) {
            stillRunning.insert(p.pid)
            if let first = termSentAt[p.pid] {
                if now.timeIntervalSince(first) > 3 { kill(p.pid, SIGKILL) }
            } else {
                kill(p.pid, SIGTERM)
                termSentAt[p.pid] = now
                if let hit = apps.first(where: { BlockMatcher.shouldTerminate(p, blocked: [$0]) }) { stopped.insert(hit.displayName) }
            }
        }
        termSentAt = termSentAt.filter { stillRunning.contains($0.key) }
        // The "why was this blocked?" log, `strikes`, and the question an `intent` app asks.
        for name in stopped.sorted() { engine.recordBlockAttempt(name: name) }
    }

    private func listProcesses(withArguments: Bool = false) -> [RunningProcess] {
        let count = Int(proc_listallpids(nil, 0))
        guard count > 0 else { return [] }
        var pids = [pid_t](repeating: 0, count: count + 64)
        let got = Int(proc_listallpids(&pids, Int32(pids.count * MemoryLayout<pid_t>.stride)))
        guard got > 0 else { return [] }

        var result: [RunningProcess] = []
        var pathBuffer = [CChar](repeating: 0, count: 4096)
        for pid in pids.prefix(got) where pid > 0 {
            let length = proc_pidpath(pid, &pathBuffer, UInt32(pathBuffer.count))
            guard length > 0 else { continue }
            let path = String(cString: pathBuffer)
            result.append(RunningProcess(
                pid: pid, executablePath: path, bundleID: bundleID(forExecutable: path),
                arguments: withArguments ? commandLine(of: pid) : []
            ))
        }
        return result
    }

    /// The first few words of a process's command line (KERN_PROCARGS2: argc, the program path, then argv).
    private func commandLine(of pid: pid_t) -> [String] {
        var mib: [Int32] = [CTL_KERN, KERN_PROCARGS2, pid]
        var size = 0
        guard sysctl(&mib, 3, nil, &size, nil, 0) == 0, size > MemoryLayout<Int32>.size else { return [] }
        var buffer = [UInt8](repeating: 0, count: size)
        guard sysctl(&mib, 3, &buffer, &size, nil, 0) == 0, size > MemoryLayout<Int32>.size else { return [] }

        var argc: Int32 = 0
        memcpy(&argc, buffer, MemoryLayout<Int32>.size)
        var index = MemoryLayout<Int32>.size
        while index < size && buffer[index] != 0 { index += 1 }      // the program path
        while index < size && buffer[index] == 0 { index += 1 }      // padding

        var words: [String] = []
        while index < size && words.count < min(Int(argc), 12) {
            var end = index
            while end < size && buffer[end] != 0 { end += 1 }
            words.append(String(decoding: buffer[index..<end], as: UTF8.self))
            index = end + 1
        }
        return words
    }

    private func bundleID(forExecutable path: String) -> String? {
        guard let bundle = RunningProcess.appBundlePath(for: path) else { return nil }
        if let cached = bundleIDCache[bundle] { return cached.isEmpty ? nil : cached }
        let plist = NSDictionary(contentsOfFile: bundle + "/Contents/Info.plist")
        let id = (plist?["CFBundleIdentifier"] as? String) ?? ""
        bundleIDCache[bundle] = id
        return id.isEmpty ? nil : id
    }

    // MARK: - Overlay app

    private func ensureOverlayRunning(_ processes: [RunningProcess]) {
        let running = processes.contains { $0.executablePath == InstallPaths.appExecutable }
        guard !running, Date().timeIntervalSince(lastOverlayLaunch) > 1 else { return }
        lastOverlayLaunch = Date()

        guard let uid = consoleUserUID(), uid != 0 else { return }   // nobody logged in yet
        // The agent plist lives in /Library/LaunchAgents (root-owned), so the user cannot delete it.
        // bootstrap fails harmlessly if it is already loaded; kickstart then starts it.
        run("/bin/launchctl", ["bootstrap", "gui/\(uid)", InstallPaths.appLaunchAgent])
        run("/bin/launchctl", ["kickstart", "gui/\(uid)/\(InstallPaths.appLaunchLabel)"])
    }

    private func consoleUserUID() -> uid_t? {
        guard let attributes = try? FileManager.default.attributesOfItem(atPath: "/dev/console"),
              let owner = attributes[.ownerAccountID] as? NSNumber else { return nil }
        return owner.uint32Value
    }

    // MARK: - Websites

    private func syncHosts(active: Bool, domains: [String]) {
        if tickCount % 60 == 0 { refreshHostsBackup() }
        let desired: [String]? = (active && !domains.isEmpty) ? domains.sorted() : nil
        // Re-check the file every 30s while active, in case something rewrote it.
        let forceRecheck = desired != nil && tickCount % 30 == 0
        guard desired != appliedDomains || forceRecheck else { return }

        let hostsPath = "/etc/hosts"
        // /etc is a symlink to /private/etc; flags must go on the real file, not on the link.
        let realHosts = URL(fileURLWithPath: hostsPath).resolvingSymlinksInPath().path
        // Never leave the file immutable when nothing is being blocked.
        if desired == nil { ImmutableFlags.set(realHosts, on: false) }
        guard let current = try? String(contentsOfFile: hostsPath, encoding: .utf8) else { return }

        refreshHostsBackup(current)

        let updated = HostsFile.render(existing: current, domains: desired ?? [])
        if updated != current {
            ImmutableFlags.set(realHosts, on: false)   // an immutable file cannot be replaced
            do {
                try updated.write(toFile: hostsPath, atomically: true, encoding: .utf8)
                run("/usr/bin/dscacheutil", ["-flushcache"])
                run("/usr/bin/killall", ["-HUP", "mDNSResponder"])
            } catch {
                print("focuslockd: could not update /etc/hosts: \(error)")
                return
            }
        }
        // While sites are blocked, nobody (not even root) can edit the file without clearing the flag first.
        if desired != nil { ImmutableFlags.set(realHosts, on: true) }
        appliedDomains = desired
    }

    /// hosts.orig: a copy of the user's own /etc/hosts entries (everything outside our managed block), kept up to date
    /// when they change. It was written once and never refreshed, so it went stale. It is only a record: nothing is
    /// ever restored from it, and the managed block is always rebuilt from the rules, so editing the user's entries (or
    /// this copy) can't take a block away. It never contains the managed block itself, and lives in the root-only
    /// state folder.
    private func refreshHostsBackup(_ known: String? = nil) {
        guard let current = known ?? (try? String(contentsOfFile: "/etc/hosts", encoding: .utf8)) else { return }
        let userPart = HostsFile.userEntries(current)
        let backup = supportDir + "/hosts.orig"
        guard (try? String(contentsOfFile: backup, encoding: .utf8)) != userPart else { return }
        do {
            try userPart.write(toFile: backup, atomically: true, encoding: .utf8)
            try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: backup)
        } catch {
            print("focuslockd: could not refresh hosts.orig: \(error)")
        }
    }

    // MARK: - Helpers

    @discardableResult
    private func run(_ path: String, _ arguments: [String]) -> Int32 {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: path)
        process.arguments = arguments
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        do {
            try process.run()
            process.waitUntilExit()
            return process.terminationStatus
        } catch {
            return -1
        }
    }
}
#endif
