import Foundation

/// A settings file you can save and load again (on this Mac after a reinstall, or on another one).
///
/// Export writes the schedules, apps, websites, extensions, per-item schedules, every tab's delay and the
/// curfew. It never contains the AI key (that is a secret) or the AI settings.
///
/// Import only ADDS: whatever is in the file and not on this Mac yet is added; nothing is removed or
/// changed. Adding is stricter, so it is instant. The file's delays and curfew go through the normal rules
/// (a longer delay or a wider curfew is instant, a shorter delay or narrower curfew waits).
public struct SettingsBackup: Codable, Equatable {
    public static let formatName = "focuslock-settings"
    public static let currentVersion = 1

    public var format: String
    public var version: Int
    public var exportedAt: Date
    public var config: Config
    /// Seconds per tab, keyed by LockArea.rawValue.
    public var delays: [String: Int]
    public var curfew: CurfewSettings?

    public enum BackupError: Error, CustomStringConvertible, Equatable {
        case notASettingsFile
        case newerVersion(Int)

        public var description: String {
            switch self {
            case .notASettingsFile: return "That doesn't look like a Focus Filter Suite settings file."
            case .newerVersion(let v): return "That file was made by a newer Focus Filter Suite (format \(v)). Update Focus Filter Suite first."
            }
        }
    }

    public init(config: Config, delays: [String: Int], curfew: CurfewSettings?, exportedAt: Date) {
        self.format = Self.formatName
        self.version = Self.currentVersion
        self.exportedAt = exportedAt
        self.config = config
        self.delays = delays
        self.curfew = curfew
    }

    /// What to write. Paused items are left out: they aren't enforced and can't be imported.
    public static func make(config: Config, status: EngineStatus, at date: Date) -> SettingsBackup {
        var exported = config
        exported.pausedApps = []
        exported.pausedDomains = []
        exported.pausedExtensions = []
        var delays: [String: Int] = [:]
        for area in LockArea.tabs { delays[area.rawValue] = Int(status.delay(for: area).rounded()) }
        return SettingsBackup(config: exported, delays: delays, curfew: status.curfew, exportedAt: date)
    }

    public func encoded() throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        encoder.dateEncodingStrategy = .iso8601
        return try encoder.encode(self)
    }

    public static func decode(_ data: Data) throws -> SettingsBackup {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        guard let file = try? decoder.decode(SettingsBackup.self, from: data), file.format == formatName else {
            throw BackupError.notASettingsFile
        }
        guard file.version <= currentVersion else { throw BackupError.newerVersion(file.version) }
        return file
    }

    public struct Merge {
        public var config: Config
        public var added: Int
        public var skipped: Int
    }

    /// `current` plus everything in `imported` that it doesn't have. Never removes or edits anything.
    /// The same window of time, whatever random id each copy was given.
    static func sameSchedule(_ a: Schedule, _ b: Schedule) -> Bool {
        a.name == b.name && a.weekdays == b.weekdays && a.startMinute == b.startMinute && a.endMinute == b.endMinute
            && a.mode == b.mode && a.timeZoneID == b.timeZoneID && a.enabled == b.enabled
    }

    public static func merged(current: Config, imported: Config) -> Merge {
        var result = current
        var added = 0
        var skipped = 0

        for schedule in imported.schedules where !result.schedules.contains(where: { $0.id == schedule.id || Self.sameSchedule($0, schedule) }) {
            result.schedules.append(schedule)
            added += 1
        }

        for app in imported.blockedApps {
            if let id = app.bundleID?.lowercased(), BlockMatcher.protectedBundleIDs.contains(id) { skipped += 1; continue }
            if let script = app.scriptContains?.lowercased(), script.count < 3 || script.contains("focuslock") { skipped += 1; continue }
            if result.blockedApps.contains(where: { $0.scheduleKey == app.scheduleKey }) { continue }
            result.blockedApps.append(app)
            added += 1
        }

        for raw in imported.blockedDomains {
            let domain = HostsFile.normalize(raw)
            if domain.isEmpty { skipped += 1; continue }
            if result.blockedDomains.contains(domain) { continue }
            result.blockedDomains.append(domain)
            added += 1
        }

        for item in imported.protectedExtensions {
            guard let clean = FirefoxPolicy.sanitize([item]).first else { skipped += 1; continue }
            if result.protectedExtensions.contains(where: { $0.id == clean.id }) { continue }
            result.protectedExtensions.append(clean)
            added += 1
        }

        for window in ItemSchedules.normalize(imported.windows) where !result.windows.contains(where: { $0.id == window.id || ($0.kind == window.kind && $0.key == window.key && Self.sameSchedule($0.schedule, window.schedule)) }) {
            result.windows.append(window)
            added += 1
        }
        return Merge(config: result, added: added, skipped: skipped)
    }
}
