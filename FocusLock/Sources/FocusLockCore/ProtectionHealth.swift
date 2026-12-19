import Foundation

/// What the background service knows about the browser guard, for Protection > Browsers and the health panel.
public struct BrowserHealth: Codable, Equatable, Identifiable {
    public var id: String { name }
    public var name: String
    /// Is the browser watched right now? Firefox always is; Zen and the Chromium browsers only after their extension
    /// has checked in once with that browser's own secret.
    public var watched: Bool
    /// Seconds since the extension last checked in (nil = never since the service started).
    public var secondsSinceCheckIn: Double?
    /// Which family (`HeartbeatFamily` raw value); nil from an older service.
    public var family: String?
    /// The browser is in /Applications (nil = unknown).
    public var installed: Bool?
    /// The browser is open now (nil = unknown).
    public var running: Bool?
    /// At least one extension is set to be kept installed in it (nil = unknown).
    public var extensionSet: Bool?

    public init(name: String, watched: Bool, secondsSinceCheckIn: Double?, family: HeartbeatFamily? = nil,
                installed: Bool? = nil, running: Bool? = nil, extensionSet: Bool? = nil) {
        self.name = name
        self.watched = watched
        self.secondsSinceCheckIn = secondsSinceCheckIn
        self.family = family?.rawValue
        self.installed = installed
        self.running = running
        self.extensionSet = extensionSet
    }

    public var state: BrowserCheck.State { BrowserCheck.state(self) }
}

/// SUITE-SPEC.md §10: the Mac checks Chrome, Edge and Firefox. A browser counts as protected only while its extension
/// is installed and answering; one that is open without it is closed (once its guard is on).
public enum BrowserCheck {
    public enum State: Equatable {
        /// The extension answered within the last 90 s.
        case protected
        /// Not open, and closed again if it is opened without the extension.
        case guarded
        /// Open, watched, and the extension isn't answering: it is being closed.
        case notAnswering
        /// An extension is set, but it has never answered in this browser, so the browser is left open.
        case notWatchedYet
        /// Installed, but no extension is set to be kept installed in it.
        case noExtension
        case notInstalled

        /// Counts as protected (green).
        public var isFine: Bool { self == .protected || self == .guarded || self == .notInstalled }
    }

    /// The three the spec names, in the order Protection > Browsers shows them.
    public static let shown: [HeartbeatFamily] = [.chrome, .edge, .firefox]

    public static func title(_ family: HeartbeatFamily) -> String {
        switch family {
        case .firefox: return "Firefox"
        case .zen: return "Zen"
        case .chrome: return "Chrome"
        case .edge: return "Edge"
        case .otherChromium: return "Brave, Chromium and Vivaldi"
        }
    }

    public static func state(_ b: BrowserHealth) -> State {
        if b.installed == false && b.running != true { return .notInstalled }
        if b.extensionSet == false { return .noExtension }
        if let ago = b.secondsSinceCheckIn, ago <= FirefoxHeartbeat.staleAfter { return .protected }
        if !b.watched { return .notWatchedYet }
        return b.running == false ? .guarded : .notAnswering
    }

    /// One plain sentence for the state.
    public static func detail(_ b: BrowserHealth) -> String {
        switch b.state {
        case .protected:
            return "Protected. The extension answered \(SuiteFormat.duration(b.secondsSinceCheckIn ?? 0)) ago."
        case .guarded: return "Protected. If it opens without the extension answering, it is closed."
        case .notAnswering: return "The extension isn't answering, so \(b.name) is being closed."
        case .notWatchedYet: return "Not protected yet. The extension hasn't answered here, so \(b.name) is left open."
        case .noExtension: return "Not protected. No extension is set to be kept installed in it."
        case .notInstalled: return "Not installed."
        }
    }

    /// ok / warn for the device file: warn when a browser that is open isn't protected, or one is being closed.
    public static func level(_ browsers: [BrowserHealth]) -> String {
        browsers.contains { b in
            let s = b.state
            return s == .notAnswering || (b.running == true && !s.isFine)
        } ? "warn" : "ok"
    }
}

public struct ProtectionHealth: Codable, Equatable {
    public var browsers: [BrowserHealth]
    public init(browsers: [BrowserHealth] = []) { self.browsers = browsers }
}

/// One row of the health panel (built in the app from the status and the health above).
public struct HealthRow: Equatable, Identifiable {
    public enum Level: Int { case good, warning, problem }
    public var id: String
    public var title: String
    public var detail: String
    public var level: Level
    /// Which part of the window helps ("protection", "rules" ...), or nil.
    public var fixSection: String?
    public var fixLabel: String?

    public init(id: String, title: String, detail: String, level: Level, fixSection: String? = nil, fixLabel: String? = nil) {
        self.id = id; self.title = title; self.detail = detail; self.level = level
        self.fixSection = fixSection; self.fixLabel = fixLabel
    }
}

public enum HealthChecks {
    /// Plain-language rows. `accessibility` is whether the app has that permission.
    public static func rows(status: EngineStatus?, health: ProtectionHealth?, accessibility: Bool, extensionsConfigured: Bool = true) -> [HealthRow] {
        guard let status = status else {
            return [HealthRow(id: "service", title: "Background service",
                              detail: "Focus Filter Suite can't reach it, so nothing is being enforced. Run scripts/install-dev.sh.",
                              level: .problem)]
        }
        var rows: [HealthRow] = [HealthRow(id: "service", title: "Background service", detail: "Running.", level: .good)]

        let longest = status.longestDelay
        if longest > 0 {
            rows.append(HealthRow(id: "delay", title: "Wait before loosening",
                                  detail: "Undoing a rule waits up to \(delayText(seconds: Int(longest.rounded()))).", level: .good))
        } else {
            rows.append(HealthRow(id: "delay", title: "Wait before loosening",
                                  detail: "There is no wait, so any rule can be undone instantly. Set one on the Rules page.",
                                  level: .warning, fixSection: "rules", fixLabel: "Set a wait"))
        }

        if status.tamperSuspected {
            rows.append(HealthRow(id: "clock", title: "Clock", detail: "Your clock was changed, so Focus Filter Suite is using network time instead.", level: .warning))
        } else if !status.clockVerified {
            rows.append(HealthRow(id: "clock", title: "Clock", detail: "Not checked against network time yet. This needs internet.", level: .warning))
        } else {
            rows.append(HealthRow(id: "clock", title: "Clock", detail: "Checked against network time.", level: .good))
        }

        if status.curfew.enabled {
            let what = [status.curfew.blocksLoosening ? "nothing that loosens can be started" : nil,
                        status.curfew.pausesDelays ? "waiting changes are paused" : nil].compactMap { $0 }.joined(separator: " and ")
            rows.append(HealthRow(id: "quiet", title: "Loosening lock",
                                  detail: status.curfewEndsIn != nil ? "In effect now: \(what)." : "Set (\(what) during its hours).",
                                  level: .good))
        }

        rows.append(HealthRow(id: "access", title: "Covers over parts of apps",
                              detail: accessibility ? "Allowed." : "Needs the Accessibility permission. Without it, apps with a cover on part of them are covered completely.",
                              level: accessibility ? .good : .warning, fixSection: accessibility ? nil : "settings", fixLabel: accessibility ? nil : "Open Settings"))

        if status.rules.lines.isEmpty {
            rows.append(HealthRow(id: "rules", title: "Rules", detail: "You have no rules yet, so nothing is blocked.",
                                  level: .warning, fixSection: "rules", fixLabel: "Add one"))
        } else {
            rows.append(HealthRow(id: "rules", title: "Rules", detail: "\(status.rules.lines.count) in place.", level: .good))
        }

        let blocksSites = RuleParser.parsedRules(status.rules.lines).contains { rule in
            rule.action == .block && !rule.isLock && rule.quiet == nil && rule.cover == nil
                && (rule.targets ?? []).contains { if case .site = $0 { return true }; return false }
        }
        if blocksSites && !extensionsConfigured {
            rows.append(HealthRow(id: "sites", title: "Website rules",
                                  detail: "Websites are blocked by the browser extension, and no extension is set to be kept installed, so these rules do nothing yet.",
                                  level: .warning, fixSection: "protection", fixLabel: "Browsers"))
        }

        for browser in health?.browsers ?? [] {
            let state = browser.state
            if state == .notInstalled { continue }
            let level: HealthRow.Level = state.isFine ? .good : state == .notAnswering ? .problem : .warning
            rows.append(HealthRow(id: "browser-" + browser.name, title: browser.name, detail: BrowserCheck.detail(browser),
                                  level: level, fixSection: state.isFine ? nil : "protection", fixLabel: state.isFine ? nil : "Browsers"))
        }
        return rows
    }
}

/// SUITE-SPEC.md §10: the same five setup steps on every device, in this order and with these names.
public enum GuidedSetup {
    public struct Step: Equatable, Identifiable {
        public var id: String
        public var title: String
        public var optional: Bool
        public var done: Bool
    }

    public static let titles = ["Name this device", "Protection checks", "Sync (optional)", "First rule", "Partner (optional)"]

    public static func steps(named: Bool, checksPass: Bool, syncOn: Bool, hasRule: Bool, partnerSet: Bool) -> [Step] {
        [Step(id: "name", title: titles[0], optional: false, done: named),
         Step(id: "checks", title: titles[1], optional: false, done: checksPass),
         Step(id: "sync", title: titles[2], optional: true, done: syncOn),
         Step(id: "rule", title: titles[3], optional: false, done: hasRule),
         Step(id: "partner", title: titles[4], optional: true, done: partnerSet)]
    }

    /// Setup is finished when every step that isn't optional is done.
    public static func finished(_ steps: [Step]) -> Bool { steps.allSatisfy { $0.optional || $0.done } }

    /// The protection checks pass when none of them is a problem (warnings are fine).
    public static func checksPass(_ rows: [HealthRow]) -> Bool { !rows.isEmpty && !rows.contains { $0.level == .problem } }
}

/// A device's protection health as its device file says (`protection`: ok, warn or off), for Today.
public enum DeviceHealth {
    public static func label(_ protection: String) -> String {
        switch protection {
        case "ok": return "Protection fine"
        case "warn": return "Protection needs a look"
        case "off": return "Protection off"
        default: return "Protection unknown"
        }
    }
}
