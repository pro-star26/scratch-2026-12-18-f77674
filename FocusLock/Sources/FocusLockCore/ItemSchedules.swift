import Foundation

/// What kind of thing a time window belongs to.
public enum ItemKind: String, Codable, CaseIterable {
    case app, website, addon

    /// Whose delay applies to loosening this item's windows.
    public var area: LockArea {
        switch self {
        case .app: return .apps
        case .website: return .websites
        case .addon: return .extensions
        }
    }

    public var title: String {
        switch self {
        case .app: return "app"
        case .website: return "website"
        case .addon: return "extension"
        }
    }
}

/// One recurring time window that belongs to ONE app, website or Firefox extension.
///
/// Apps and websites: with no window they are blocked while a lock (timer or schedule) is running, exactly
/// as before. With windows they are ALSO blocked whenever one of their own windows is open, lock or no lock.
///
/// Extensions are different because they are protected all the time by default: with no window an
/// extension is always protected; with windows it is protected only while a window is open (and during
/// any running lock). So adding the first window to an extension narrows its protection, which is looser,
/// and waits for the Extensions delay.
public struct ItemWindow: Codable, Equatable, Identifiable {
    public var kind: ItemKind
    /// `BlockedApp.scheduleKey`, the normalised domain, or the add-on ID.
    public var key: String
    public var schedule: Schedule

    public var id: UUID { schedule.id }

    public init(kind: ItemKind, key: String, schedule: Schedule) {
        self.kind = kind
        self.key = key
        self.schedule = schedule
    }

    /// A window that is switched off, empty or on no day does nothing.
    public var isEffective: Bool {
        schedule.enabled && schedule.startMinute != schedule.endMinute && !schedule.weekdays.isEmpty
    }

    public func isActive(at date: Date) -> Bool {
        isEffective && schedule.isActive(at: date)
    }

    public var windowKey: String { kind.rawValue + ":" + key }
}

extension BlockedApp {
    /// Stable identity used to attach windows: the bundle ID, or "name:<text>" for a by-name rule.
    public var scheduleKey: String {
        if let id = bundleID, !id.isEmpty { return id.lowercased() }
        if let script = scriptContains, !script.isEmpty { return "script:" + script.lowercased() }
        return "name:" + (nameContains ?? displayName).lowercased()
    }
}

extension ProtectedExtension {
    public var scheduleKey: String { id }
}

public enum ItemSchedules {

    // MARK: Queries

    public static func windows(_ kind: ItemKind, _ key: String, in all: [ItemWindow]) -> [ItemWindow] {
        all.filter { $0.kind == kind && $0.key == key }
    }

    public static func hasEffective(_ kind: ItemKind, _ key: String, in all: [ItemWindow], excluding: UUID? = nil) -> Bool {
        all.contains { $0.kind == kind && $0.key == key && $0.id != excluding && $0.isEffective }
    }

    public static func isOpenNow(_ kind: ItemKind, _ key: String, in all: [ItemWindow], at date: Date) -> Bool {
        all.contains { $0.kind == kind && $0.key == key && $0.isActive(at: date) }
    }

    // MARK: What to enforce right now

    /// During a lock every listed app is blocked; otherwise only the ones whose own window is open.
    public static func appsToBlock(_ apps: [BlockedApp], windows: [ItemWindow], locked: Bool, at date: Date) -> [BlockedApp] {
        if locked { return apps }
        return apps.filter { isOpenNow(.app, $0.scheduleKey, in: windows, at: date) }
    }

    public static func domainsToBlock(_ domains: [String], windows: [ItemWindow], locked: Bool, at date: Date) -> [String] {
        if locked { return domains }
        return domains.filter { isOpenNow(.website, $0, in: windows, at: date) }
    }

    /// Extensions with no window are always protected; with windows, only while one is open or a lock runs.
    public static func extensionsToProtect(_ items: [ProtectedExtension], windows: [ItemWindow], locked: Bool, at date: Date) -> [ProtectedExtension] {
        items.filter { item in
            locked
                || !hasEffective(.addon, item.id, in: windows)
                || isOpenNow(.addon, item.id, in: windows, at: date)
        }
    }

    // MARK: Is a change looser?

    /// Adding a window is stricter, except for an extension that had none (it was protected all the time).
    public static func addLoosens(_ added: ItemWindow, current: [ItemWindow]) -> Bool {
        added.kind == .addon && added.isEffective && !hasEffective(.addon, added.key, in: current)
    }

    /// Removing a window is looser, except the last one of an extension (it goes back to always protected).
    public static func removeLoosens(_ removed: ItemWindow, current: [ItemWindow]) -> Bool {
        guard removed.isEffective else { return false }
        if removed.kind == .addon {
            return hasEffective(.addon, removed.key, in: current, excluding: removed.id)
        }
        return true
    }

    /// Editing a window. Conservative: when unsure it says "looser", which only means it waits.
    public static func editLoosens(old: ItemWindow, new: ItemWindow, current: [ItemWindow]) -> Bool {
        if old.kind != new.kind || old.key != new.key { return true }
        if new.kind == .addon && !hasEffective(.addon, new.key, in: current, excluding: new.id) {
            if !old.isEffective && new.isEffective { return true }      // first real window: protection narrows
            if old.isEffective && !new.isEffective { return false }     // none left: always protected again
        }
        return !new.schedule.isAtLeastAsStrict(as: old.schedule)
    }

    // MARK: Housekeeping

    /// Keeps only windows whose item is still listed (active or paused). Deleting a paused item for good
    /// takes its windows with it.
    public static func prune(_ windows: [ItemWindow], config: Config) -> [ItemWindow] {
        var live = Set<String>()
        for app in config.blockedApps + config.pausedApps { live.insert(ItemKind.app.rawValue + ":" + app.scheduleKey) }
        for domain in config.blockedDomains + config.pausedDomains { live.insert(ItemKind.website.rawValue + ":" + domain) }
        for item in config.protectedExtensions + config.pausedExtensions { live.insert(ItemKind.addon.rawValue + ":" + item.id) }
        return windows.filter { live.contains($0.windowKey) }
    }

    /// Puts the keys in the same form the lists use.
    public static func normalize(_ windows: [ItemWindow]) -> [ItemWindow] {
        windows.map { w in
            var copy = w
            switch w.kind {
            case .app: copy.key = w.key.lowercased()
            case .website: copy.key = HostsFile.normalize(w.key)
            case .addon: copy.key = w.key.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            return copy
        }.filter { !$0.key.isEmpty }
    }

    public static func describe(_ w: ItemWindow) -> String {
        ScheduleText.days(w.schedule.weekdays) + " " + ScheduleText.window(start: w.schedule.startMinute, end: w.schedule.endMinute)
    }
}
