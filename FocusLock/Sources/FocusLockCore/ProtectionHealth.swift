import Foundation

/// What the background service knows about the browser guard, for the "Protection health" panel.
public struct BrowserHealth: Codable, Equatable, Identifiable {
    public var id: String { name }
    public var name: String
    /// Is the browser watched right now? Firefox always is; Zen and Chromium browsers only after their extension has checked in once.
    public var watched: Bool
    /// Seconds since the extension last checked in (nil = never since the service started).
    public var secondsSinceCheckIn: Double?

    public init(name: String, watched: Bool, secondsSinceCheckIn: Double?) {
        self.name = name
        self.watched = watched
        self.secondsSinceCheckIn = secondsSinceCheckIn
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
            if !browser.watched {
                rows.append(HealthRow(id: "browser-" + browser.name, title: browser.name,
                                      detail: "Not watched yet. It starts once the extension has checked in once in this browser.",
                                      level: .warning, fixSection: "protection", fixLabel: "Browsers"))
            } else if let ago = browser.secondsSinceCheckIn, ago <= FirefoxHeartbeat.staleAfter {
                rows.append(HealthRow(id: "browser-" + browser.name, title: browser.name,
                                      detail: "The extension checked in \(Int(ago)) s ago.", level: .good))
            } else {
                rows.append(HealthRow(id: "browser-" + browser.name, title: browser.name,
                                      detail: "The extension isn't checking in. If \(browser.name) is open it will be closed.",
                                      level: .problem, fixSection: "protection", fixLabel: "Browsers"))
            }
        }
        return rows
    }
}
