import Foundation
#if canImport(Darwin)
import Darwin
#endif

// Stage 4 hardening building blocks. Everything here is friction, not magic: a person with
// root, Recovery mode or Safe Mode can still beat it. What it does is make the casual routes
// (Finder, the Trash, an uninstaller app, `sudo rm`, `launchctl bootout`, `kill`) fail or undo
// themselves within seconds, while a lock is running.

// MARK: - Where everything lives

/// Every path FocusLock installs. `root` is "" on a real Mac and a temp folder in tests.
public struct GuardLayout: Equatable {
    public var root: String
    public var supportDir: String

    public init(root: String = "", supportDir: String = "/var/db/focuslock") {
        self.root = root
        self.supportDir = supportDir
    }

    public var daemonPlist: String { root + "/Library/LaunchDaemons/com.focuslock.daemon.plist" }
    public var watchdogPlist: String { root + "/Library/LaunchDaemons/com.focuslock.watchdog.plist" }
    public var sentinelPlist: String { root + "/Library/LaunchDaemons/com.focuslock.sentinel.plist" }
    public var appAgentPlist: String { root + "/Library/LaunchAgents/com.focuslock.app.plist" }
    public var daemonBinary: String { root + "/usr/local/libexec/focuslockd" }
    public var watchdogBinary: String { root + "/usr/local/libexec/focuslockwatchdog" }
    public var ctlBinary: String { root + "/usr/local/bin/focuslockctl" }
    public var appBundle: String { root + "/Applications/FocusLock.app" }
    public var appExecutable: String { appBundle + "/Contents/MacOS/FocusLockApp" }
    public var hostsFile: String { root + "/etc/hosts" }

    /// Backups of everything above, used to restore deleted or replaced files.
    public var guardDir: String { root + supportDir + "/guard" }
    /// While this file is fresh, the daemon and watchdog stand down (install / uninstall).
    public var markerPath: String { guardDir + "/standdown.flag" }
    public var eventLogPath: String { root + supportDir + "/guard-events.log" }

    public var items: [GuardItem] {
        [
            GuardItem(livePath: daemonBinary, backupName: "focuslockd", isBundle: false, compareFile: daemonBinary),
            GuardItem(livePath: watchdogBinary, backupName: "focuslockwatchdog", isBundle: false, compareFile: watchdogBinary),
            GuardItem(livePath: ctlBinary, backupName: "focuslockctl", isBundle: false, compareFile: ctlBinary),
            GuardItem(livePath: daemonPlist, backupName: "com.focuslock.daemon.plist", isBundle: false, compareFile: daemonPlist),
            GuardItem(livePath: watchdogPlist, backupName: "com.focuslock.watchdog.plist", isBundle: false, compareFile: watchdogPlist),
            GuardItem(livePath: sentinelPlist, backupName: "com.focuslock.sentinel.plist", isBundle: false, compareFile: sentinelPlist),
            GuardItem(livePath: appAgentPlist, backupName: "com.focuslock.app.plist", isBundle: false, compareFile: appAgentPlist),
            GuardItem(livePath: appBundle, backupName: "FocusLock.app", isBundle: true, compareFile: appExecutable),
        ]
    }

    /// What `service`'s guardian is responsible for keeping alive and intact.
    public func guardedItems(for service: GuardedService) -> [GuardItem] {
        switch service {
        case .daemon:
            return items.filter { ["focuslockd", "focuslockctl", "com.focuslock.daemon.plist", "com.focuslock.app.plist", "FocusLock.app"].contains($0.backupName) }
        case .watchdog:
            return items.filter { ["focuslockwatchdog", "com.focuslock.watchdog.plist"].contains($0.backupName) }
        case .sentinel:
            return items.filter { ["com.focuslock.sentinel.plist"].contains($0.backupName) }
        }
    }

    public func backupPath(for item: GuardItem) -> String {
        guardDir + "/" + item.backupName
    }

    public func plistPath(for service: GuardedService) -> String {
        switch service {
        case .daemon: return daemonPlist
        case .watchdog: return watchdogPlist
        case .sentinel: return sentinelPlist
        }
    }
}

public struct GuardItem: Equatable {
    public var livePath: String
    public var backupName: String
    public var isBundle: Bool
    /// A single file whose size is compared with the backup to notice a replaced binary.
    public var compareFile: String
}

/// The root services that watch each other: the daemon, the watchdog, and the sentinel (a job launchd runs every 20 s
/// that brings the other two back even if both were stopped at once).
public enum GuardedService: String {
    case daemon
    case watchdog
    case sentinel

    public var label: String { "com.focuslock.\(rawValue)" }

    /// The sentinel is a periodic job: "loaded but not running" is its normal state between runs.
    public var staysRunning: Bool { self != .sentinel }
}

// MARK: - launchd

public enum LaunchJobState: Equatable {
    case notLoaded
    case stopped
    case running

    /// Reads the text of `launchctl print system/<label>` for a job that is loaded.
    public static func parse(printOutput: String) -> LaunchJobState {
        printOutput.contains("state = running") ? .running : .stopped
    }
}

public protocol LaunchControl {
    func state(of label: String) -> LaunchJobState
    func enable(label: String)
    func bootstrap(plist: String)
    func kickstart(label: String)
}

#if os(macOS)
/// The real thing: shells out to /bin/launchctl in the system domain (the caller is root).
public struct SystemLaunchControl: LaunchControl {
    public init() {}

    public func state(of label: String) -> LaunchJobState {
        let result = Self.run("/bin/launchctl", ["print", "system/\(label)"])
        if result.status != 0 { return .notLoaded }
        return LaunchJobState.parse(printOutput: result.output)
    }

    public func enable(label: String) {
        _ = Self.run("/bin/launchctl", ["enable", "system/\(label)"])
    }

    public func bootstrap(plist: String) {
        _ = Self.run("/bin/launchctl", ["bootstrap", "system", plist])
    }

    public func kickstart(label: String) {
        _ = Self.run("/bin/launchctl", ["kickstart", "system/\(label)"])
    }

    public static func run(_ path: String, _ arguments: [String]) -> (status: Int32, output: String) {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: path)
        process.arguments = arguments
        let pipe = Pipe()
        process.standardOutput = pipe
        process.standardError = FileHandle.nullDevice
        do {
            try process.run()
        } catch {
            return (-1, "")
        }
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        process.waitUntilExit()
        return (process.terminationStatus, String(data: data, encoding: .utf8) ?? "")
    }
}
#endif

// MARK: - Immutable ("system immutable", chflags schg) flags

public enum ImmutableFlags {
    /// SF_IMMUTABLE from <sys/stat.h>. Only root can set or clear it, and only while the
    /// kernel security level is at its macOS default.
    static let systemImmutable: UInt32 = 0x0002_0000

    public static func isSet(_ path: String) -> Bool {
        #if canImport(Darwin)
        var info = stat()
        guard lstat(path, &info) == 0 else { return false }
        return (info.st_flags & systemImmutable) != 0
        #else
        return false
        #endif
    }

    /// Sets or clears the flag on `path`, and on everything inside it when `recursive`.
    /// Missing paths and permission failures are ignored on purpose (best effort).
    public static func set(_ path: String, on: Bool, recursive: Bool = false) {
        #if canImport(Darwin)
        applyOne(path, on: on)
        guard recursive else { return }
        let fm = FileManager.default
        guard let walker = fm.enumerator(atPath: path) else { return }
        for case let relative as String in walker {
            applyOne(path + "/" + relative, on: on)
        }
        #endif
    }

    #if canImport(Darwin)
    private static func applyOne(_ path: String, on: Bool) {
        var info = stat()
        guard lstat(path, &info) == 0 else { return }
        let current: UInt32 = info.st_flags
        let wanted: UInt32 = on ? (current | systemImmutable) : (current & ~systemImmutable)
        if wanted != current {
            _ = lchflags(path, wanted)
        }
    }
    #endif
}

// MARK: - Stand-down marker

/// A fresh marker file tells the daemon and the watchdog "someone is installing or uninstalling
/// on purpose, do not repair anything". It expires by itself after two minutes, and a marker
/// dated in the future is ignored, so a stale or forged one cannot switch protection off forever.
public enum UninstallMarker {
    public static let maxAge: TimeInterval = 120
    static let futureTolerance: TimeInterval = 5

    public static func isActive(at path: String, now: Date = Date()) -> Bool {
        guard let attributes = try? FileManager.default.attributesOfItem(atPath: path),
              let modified = attributes[.modificationDate] as? Date else { return false }
        let age = now.timeIntervalSince(modified)
        return age >= -futureTolerance && age < maxAge
    }

    @discardableResult
    public static func write(at path: String, now: Date = Date()) -> Bool {
        let fm = FileManager.default
        let folder = (path as NSString).deletingLastPathComponent
        try? fm.createDirectory(atPath: folder, withIntermediateDirectories: true)
        let body = Data("\(Int(now.timeIntervalSince1970))\n".utf8)
        guard fm.createFile(atPath: path, contents: body) else { return false }
        try? fm.setAttributes([.modificationDate: now], ofItemAtPath: path)
        return true
    }

    public static func clear(at path: String) {
        try? FileManager.default.removeItem(atPath: path)
    }
}

// MARK: - Guard event log (written by the watchdog too, which has no engine)

public enum GuardLog {
    static let maxBytes = 100_000
    static let keepLines = 200

    public static func append(path: String, kind: String, detail: String, now: Date = Date()) {
        let fm = FileManager.default
        let folder = (path as NSString).deletingLastPathComponent
        try? fm.createDirectory(atPath: folder, withIntermediateDirectories: true)
        let cleanKind = clean(kind)
        let cleanDetail = clean(detail)
        let line = "\(Int(now.timeIntervalSince1970))\t\(cleanKind)\t\(cleanDetail)\n"

        var existing = (try? String(contentsOfFile: path, encoding: .utf8)) ?? ""
        if existing.utf8.count > maxBytes {
            let lines = existing.split(separator: "\n", omittingEmptySubsequences: true)
            existing = lines.suffix(keepLines).joined(separator: "\n") + "\n"
        }
        try? (existing + line).write(toFile: path, atomically: true, encoding: .utf8)
    }

    public static func read(path: String, limit: Int = 50) -> [TamperEvent] {
        guard let text = try? String(contentsOfFile: path, encoding: .utf8) else { return [] }
        var events: [TamperEvent] = []
        for line in text.split(separator: "\n", omittingEmptySubsequences: true) {
            let parts = line.split(separator: "\t", maxSplits: 2, omittingEmptySubsequences: false)
            guard parts.count == 3, let seconds = TimeInterval(parts[0]) else { continue }
            events.append(TamperEvent(at: Date(timeIntervalSince1970: seconds), kind: String(parts[1]), detail: String(parts[2])))
        }
        return Array(events.suffix(limit))
    }

    private static func clean(_ text: String) -> String {
        text.replacingOccurrences(of: "\t", with: " ").replacingOccurrences(of: "\n", with: " ")
    }
}

// MARK: - Guard actions and the kit itself

public struct GuardAction: Equatable {
    public var kind: String
    public var detail: String

    public init(_ kind: String, _ detail: String) {
        self.kind = kind
        self.detail = detail
    }
}

/// Backups, repairs and immutable flags. The daemon uses it on the watchdog, the watchdog uses
/// it on the daemon, and both stand down while the stand-down marker is fresh.
public final class GuardKit {
    public let layout: GuardLayout
    private let control: LaunchControl
    private let now: () -> Date

    public init(layout: GuardLayout, control: LaunchControl, now: @escaping () -> Date = { Date() }) {
        self.layout = layout
        self.control = control
        self.now = now
    }

    public var isStandingDown: Bool {
        UninstallMarker.isActive(at: layout.markerPath, now: now())
    }

    // MARK: Backups

    /// Copies each installed file into the guard folder if no backup exists yet. Existing
    /// backups are never overwritten: install-dev.sh wipes the folder when you reinstall.
    @discardableResult
    public func refreshBackups() -> Int {
        let fm = FileManager.default
        try? fm.createDirectory(atPath: layout.guardDir, withIntermediateDirectories: true,
                                attributes: [.posixPermissions: 0o700])
        var made = 0
        for item in layout.items {
            let backup = layout.backupPath(for: item)
            guard fm.fileExists(atPath: item.livePath), !fm.fileExists(atPath: backup) else { continue }
            do {
                try fm.copyItem(atPath: item.livePath, toPath: backup)
                ImmutableFlags.set(backup, on: false, recursive: item.isBundle)
                made += 1
            } catch {
                continue
            }
        }
        return made
    }

    // MARK: Repair

    /// Makes sure `service` has its files and is running. Returns what it had to fix.
    public func reconcile(_ service: GuardedService) -> [GuardAction] {
        guard !isStandingDown else { return [] }
        var actions: [GuardAction] = []

        for item in layout.guardedItems(for: service) {
            if let action = restoreIfNeeded(item) { actions.append(action) }
        }

        let label = service.label
        switch control.state(of: label) {
        case .running:
            break
        case .stopped:
            guard service.staysRunning else { break }
            control.kickstart(label: label)
            actions.append(GuardAction("serviceRestarted", "\(label) was loaded but not running"))
        case .notLoaded:
            // A user can `launchctl disable` a service so that bootstrap refuses it; undo that first.
            control.enable(label: label)
            control.bootstrap(plist: layout.plistPath(for: service))
            control.kickstart(label: label)
            actions.append(GuardAction("serviceRevived", "\(label) had been unloaded; loaded it again"))
        }
        return actions
    }

    private func restoreIfNeeded(_ item: GuardItem) -> GuardAction? {
        let fm = FileManager.default
        let backup = layout.backupPath(for: item)
        guard fm.fileExists(atPath: backup) else { return nil }

        let present = fm.fileExists(atPath: item.livePath)
        var needsRestore = !present
        if present {
            let liveSize = Self.size(of: item.compareFile)
            let backupSize = Self.size(of: item.isBundle
                ? backup + String(item.compareFile.dropFirst(item.livePath.count))
                : backup)
            if liveSize == nil || backupSize == nil || liveSize != backupSize { needsRestore = true }
        }
        guard needsRestore else { return nil }

        if present {
            ImmutableFlags.set(item.livePath, on: false, recursive: item.isBundle)
            try? fm.removeItem(atPath: item.livePath)
        }
        let folder = (item.livePath as NSString).deletingLastPathComponent
        try? fm.createDirectory(atPath: folder, withIntermediateDirectories: true)
        do {
            try fm.copyItem(atPath: backup, toPath: item.livePath)
            ImmutableFlags.set(item.livePath, on: false, recursive: item.isBundle)
            return GuardAction("fileRestored", "\((item.livePath as NSString).lastPathComponent) was \(present ? "replaced" : "missing"); restored from backup")
        } catch {
            return GuardAction("restoreFailed", "Could not restore \((item.livePath as NSString).lastPathComponent): \(error.localizedDescription)")
        }
    }

    private static func size(of path: String) -> UInt64? {
        guard let attributes = try? FileManager.default.attributesOfItem(atPath: path),
              let number = attributes[.size] as? NSNumber else { return nil }
        return number.uint64Value
    }

    // MARK: Immutable flags

    /// While a lock is running the installed files and their backups cannot be deleted, renamed
    /// or modified, not even by root, until the flag is cleared again.
    public func applyProtection(_ on: Bool) {
        for item in layout.items {
            ImmutableFlags.set(item.livePath, on: on, recursive: item.isBundle)
        }
        ImmutableFlags.set(layout.guardDir, on: on, recursive: true)
    }

    /// True when the main files currently carry the flag (used to skip redundant work).
    public var protectionLooksApplied: Bool {
        ImmutableFlags.isSet(layout.daemonBinary) && ImmutableFlags.isSet(layout.daemonPlist)
    }
}

// MARK: - Uninstall script

/// The shell script the daemon runs (as its own launchd job, so it outlives the daemon) once an
/// uninstall request has waited out its delay.
public enum UninstallScript {
    public static let jobLabel = "com.focuslock.uninstall"

    public static func render(layout: GuardLayout, consoleUID: UInt32?, scriptPath: String) -> String {
        func q(_ text: String) -> String {
            "'" + text.replacingOccurrences(of: "'", with: "'\\''") + "'"
        }
        var lines: [String] = []
        lines.append("#!/bin/sh")
        lines.append("# Written by focuslockd after a requested uninstall. Runs once, then deletes itself.")
        lines.append("sleep 2")
        lines.append("/bin/launchctl bootout system/\(GuardedService.sentinel.label) 2>/dev/null")
        lines.append("/bin/launchctl bootout system/\(GuardedService.watchdog.label) 2>/dev/null")
        lines.append("/bin/launchctl bootout system/\(GuardedService.daemon.label) 2>/dev/null")
        if let uid = consoleUID, uid != 0 {
            lines.append("/bin/launchctl bootout gui/\(uid)/com.focuslock.app 2>/dev/null")
        }
        lines.append("/usr/bin/killall FocusLockApp 2>/dev/null")

        var unflag = layout.items.map { $0.livePath }
        unflag.append(layout.guardDir)
        for path in unflag {
            lines.append("/usr/bin/chflags -R noschg \(q(path)) 2>/dev/null")
        }
        lines.append("/usr/bin/chflags noschg \(q(layout.hostsFile)) 2>/dev/null")
        lines.append("if /usr/bin/grep -q 'FOCUSLOCK BEGIN' \(q(layout.hostsFile)) 2>/dev/null; then")
        lines.append("  /usr/bin/sed -i '' '/# >>> FOCUSLOCK BEGIN/,/# <<< FOCUSLOCK END/d' \(q(layout.hostsFile))")
        lines.append("  /usr/bin/dscacheutil -flushcache 2>/dev/null")
        lines.append("  /usr/bin/killall -HUP mDNSResponder 2>/dev/null")
        lines.append("fi")

        for item in layout.items {
            lines.append("/bin/rm -rf \(q(item.livePath))")
        }
        lines.append("/bin/rm -rf \(q(layout.guardDir))")
        lines.append("/bin/rm -rf \(q(layout.root + layout.supportDir))")
        lines.append("/bin/rm -f /var/log/focuslockd.log /var/log/focuslockwatchdog.log")
        lines.append("/bin/launchctl remove \(jobLabel) 2>/dev/null")
        lines.append("/bin/rm -f \(q(scriptPath))")
        return lines.joined(separator: "\n") + "\n"
    }
}
