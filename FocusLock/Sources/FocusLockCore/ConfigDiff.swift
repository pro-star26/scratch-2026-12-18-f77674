import Foundation

/// Splits a saved settings change into the part that makes FocusLock stricter (applied at once)
/// and the part that makes it looser (queued behind the loosening delay).
///
/// Rules:
///  - a new schedule, app, website or protected extension: stricter, immediate
///  - a removed one: looser, delayed
///  - an edited schedule: immediate only if it is clearly at least as strict as before
///    (still on, same or stronger mode, same or more days, window covers the old one);
///    otherwise the old version stays active and the edit is delayed
///  - an edited protected extension keeps its old entry (remove and re-add to change it)
///  - a removed app / website / extension, once its delay is over, moves to a "paused" list instead
///    of vanishing. Putting it back (restore) is instant, and so is deleting it from there for good.
public enum ConfigDiff {

    public struct Result {
        public var merged: Config
        public var loosening: [PendingAction]
    }

    public static func apply(current: Config, proposed: Config) -> Result {
        var merged = current
        var loosening: [PendingAction] = []

        // Schedules
        for item in proposed.schedules {
            if let index = merged.schedules.firstIndex(where: { $0.id == item.id }) {
                let old = merged.schedules[index]
                if old == item { continue }
                if item.isAtLeastAsStrict(as: old) {
                    merged.schedules[index] = item
                } else {
                    loosening.append(.replaceSchedule(item))
                }
            } else {
                merged.schedules.append(item)
            }
        }
        for old in current.schedules where !proposed.schedules.contains(where: { $0.id == old.id }) {
            loosening.append(.removeSchedule(old.id))
        }

        // Apps
        for app in proposed.blockedApps where !merged.blockedApps.contains(app) {
            merged.blockedApps.append(app)
        }
        for app in current.blockedApps where !proposed.blockedApps.contains(app) {
            loosening.append(.removeApp(app))
        }

        // Websites
        for domain in proposed.blockedDomains where !merged.blockedDomains.contains(domain) {
            merged.blockedDomains.append(domain)
        }
        for domain in current.blockedDomains where !proposed.blockedDomains.contains(domain) {
            loosening.append(.removeDomain(domain))
        }

        // Protected Firefox extensions
        for item in proposed.protectedExtensions where !merged.protectedExtensions.contains(where: { $0.id == item.id }) {
            merged.protectedExtensions.append(item)
        }
        for old in current.protectedExtensions where !proposed.protectedExtensions.contains(where: { $0.id == old.id }) {
            loosening.append(.removeExtension(old.id))
        }

        // Paused (removed but still listed) items: the user can only take things OUT of these lists
        // (restore = it is active again, or delete for good). Only the daemon puts things in.
        merged.pausedApps = current.pausedApps.filter { proposed.pausedApps.contains($0) && !merged.blockedApps.contains($0) }
        merged.pausedDomains = current.pausedDomains.filter { proposed.pausedDomains.contains($0) && !merged.blockedDomains.contains($0) }
        merged.pausedExtensions = current.pausedExtensions.filter { old in
            proposed.pausedExtensions.contains { $0.id == old.id } && !merged.protectedExtensions.contains { $0.id == old.id }
        }

        // Each item's own time windows. More blocking is instant, less is delayed. (Extensions are the
        // other way round for their first and last window, see ItemSchedules.)
        for item in proposed.windows {
            if let index = merged.windows.firstIndex(where: { $0.id == item.id }) {
                let old = merged.windows[index]
                if old == item { continue }
                if ItemSchedules.editLoosens(old: old, new: item, current: current.windows) {
                    loosening.append(.replaceItemWindow(item))
                } else {
                    merged.windows[index] = item
                }
            } else if ItemSchedules.addLoosens(item, current: current.windows) {
                loosening.append(.addItemWindow(item))
            } else {
                merged.windows.append(item)
            }
        }
        for old in current.windows where !proposed.windows.contains(where: { $0.id == old.id }) {
            // Judge each removal against what is left AFTER this save, so deleting all of an extension's
            // windows at once ("protect it all the time again") counts as the stricter change it is.
            let leftAfterSave = current.windows.filter { w in
                w.id == old.id || proposed.windows.contains(where: { $0.id == w.id })
            }
            if ItemSchedules.removeLoosens(old, current: leftAfterSave) {
                loosening.append(.removeItemWindow(old))
            } else {
                merged.windows.removeAll { $0.id == old.id }
            }
        }
        merged.windows = ItemSchedules.prune(merged.windows, config: merged)

        return Result(merged: merged, loosening: loosening)
    }

    /// A waiting removal is dropped when the new settings contain the item again
    /// ("I changed my mind"), which is stricter and so needs no delay.
    public static func isCancelled(_ action: PendingAction, current: Config, proposed: Config) -> Bool {
        switch action {
        case .removeSchedule(let id):
            return proposed.schedules.contains { $0.id == id }
        case .replaceSchedule(let item):
            guard let now = current.schedules.first(where: { $0.id == item.id }),
                  let wanted = proposed.schedules.first(where: { $0.id == item.id }) else { return false }
            return now == wanted
        case .removeApp(let app):
            return proposed.blockedApps.contains(app)
        case .removeDomain(let domain):
            return proposed.blockedDomains.contains(domain)
        case .removeExtension(let id):
            return proposed.protectedExtensions.contains { $0.id == id }
        case .removeItemWindow(let window):
            return proposed.windows.contains { $0.id == window.id }
        case .replaceItemWindow(let window):
            guard let now = current.windows.first(where: { $0.id == window.id }),
                  let wanted = proposed.windows.first(where: { $0.id == window.id }) else { return false }
            return now == wanted
        case .addItemWindow:
            return false        // not in the saved settings yet; the Cancel button is how to drop it
        case .unlock, .setDelay, .setCurfew, .approveApp, .setAICriteria, .disableAI, .clearAIKey, .disableLocalAI, .enableLocalAI, .clearPartnerPassword, .disableProtection, .disableHeartbeatGuard, .endDowntime, .endSession, .disableSync, .removeDownloadRule, .disableDownloadGuard, .setDownloadWindows, .addRuleLine, .removeRuleLine, .uninstall,
             .setReductionPercent, .setReductionDelay:
            return false
        }
    }

    public static func summary(for action: PendingAction, in config: Config) -> String {
        switch action {
        case .unlock(let minutes):
            return "Unlock and pause schedules for \(ScheduleText.duration(minutes: minutes))"
        case .removeSchedule(let id):
            let name = config.schedules.first(where: { $0.id == id })?.name ?? "a schedule"
            return "Remove schedule \"\(name)\""
        case .replaceSchedule(let item):
            return "Loosen schedule \"\(item.name)\""
        case .removeApp(let app):
            return "Stop blocking \(app.displayName)"
        case .removeDomain(let domain):
            return "Stop blocking \(domain)"
        case .removeExtension(let id):
            let name = config.protectedExtensions.first(where: { $0.id == id })?.name ?? id
            return "Stop protecting the extension \(name)"
        case .addItemWindow(let w):
            return "Protect the extension only \(ItemSchedules.describe(w)) (it is protected all the time now)"
        case .removeItemWindow(let w):
            return "Remove the \(ItemSchedules.describe(w)) window from \(itemName(w, in: config))"
        case .replaceItemWindow(let w):
            return "Loosen the \(ItemSchedules.describe(w)) window of \(itemName(w, in: config))"
        case .setDelay(let area, let seconds):
            if seconds <= 0 { return "Remove the \(area.title) delay" }
            return "Shorten the \(area.title) delay to \(delayText(seconds: seconds))"
        case .setReductionPercent(let percent):
            return "Lower the delay-reduction percentage to \(percent)%"
        case .setReductionDelay(let seconds):
            return "Shorten the delay for lowering that percentage to \(delayText(seconds: seconds))"
        case .setCurfew(let settings):
            if !settings.enabled { return "Turn off the curfew" }
            var parts = ["hours \(ScheduleText.window(start: settings.startMinute, end: settings.endMinute))"]
            parts.append(settings.blocksLoosening ? "blocks looser changes" : "no longer blocks looser changes")
            parts.append(settings.pausesDelays ? "pauses delays" : "no longer pauses delays")
            return "Loosen the curfew (" + parts.joined(separator: ", ") + ")"
        case .approveApp(let key):
            return "Allow \(key), which the AI blocked"
        case .setAICriteria:
            return "Change what the AI blocks"
        case .disableAI:
            return "Turn the AI filter off"
        case .clearAIKey:
            return "Remove the AI API key (this also turns the AI filter off)"
        case .enableLocalAI(_, let model, let first):
            return first == true ? "Ask \(model) on this Mac first, and Claude only when it is unsure" : "Use \(model) on this Mac for AI checks instead of Claude"
        case .disableLocalAI:
            return "Stop using the local model for AI checks"
        case .clearPartnerPassword:
            return "Remove the partner password (you said you forgot it)"
        case .endDowntime:
            return "End the current downtime early"
        case .disableSync:
            return "Turn off sync with your other devices"
        case .endSession(let name):
            return "End focus session \"\(name)\" early"
        case .removeDownloadRule(let text):
            return "Deactivate the download category \"\(text)\""
        case .disableDownloadGuard:
            return "Turn off the download guard"
        case .addRuleLine(let line):
            return "Add the rule: \(line)"
        case .removeRuleLine(let line):
            return "Remove the rule: \(line)"
        case .setDownloadWindows:
            return "Narrow when the download guard applies"
        case .disableHeartbeatGuard:
            return "Stop closing Firefox when a protected extension's heartbeat stops"
        case .disableProtection:
            return "Turn off Focus Filter Suite's self-protection (its files could then be deleted)"
        case .uninstall:
            return "Uninstall Focus Filter Suite"
        }
    }
}

extension ConfigDiff {
    /// Readable name of the app / website / extension a window belongs to.
    static func itemName(_ w: ItemWindow, in config: Config) -> String {
        switch w.kind {
        case .app:
            return config.blockedApps.first { $0.scheduleKey == w.key }?.displayName
                ?? config.pausedApps.first { $0.scheduleKey == w.key }?.displayName ?? w.key
        case .website:
            return w.key
        case .addon:
            return config.protectedExtensions.first { $0.id == w.key }?.name
                ?? config.pausedExtensions.first { $0.id == w.key }?.name ?? w.key
        }
    }
}

/// "45 s", "10 min", "1 h 30 min" for a delay given in seconds.
public func delayText(seconds: Int) -> String {
    if seconds <= 0 { return "no delay" }
    if seconds < 60 { return "\(seconds) s" }
    if seconds % 60 != 0 { return "\(seconds / 60) min \(seconds % 60) s" }
    return ScheduleText.duration(minutes: seconds / 60)
}

extension Schedule {
    /// True when this schedule blocks at least everything `other` blocks. Deliberately
    /// conservative: when unsure it says false, which just means the edit waits for the delay.
    public func isAtLeastAsStrict(as other: Schedule) -> Bool {
        if !other.enabled || other.startMinute == other.endMinute { return true }   // blocked nothing before
        if !enabled || startMinute == endMinute { return false }
        if timeZoneID != other.timeZoneID { return false }
        if mode.strength < other.mode.strength { return false }
        if !weekdays.isSuperset(of: other.weekdays) { return false }

        let selfOvernight = startMinute > endMinute
        let otherOvernight = other.startMinute > other.endMinute
        if selfOvernight == otherOvernight {
            return startMinute <= other.startMinute && endMinute >= other.endMinute
        }
        if selfOvernight && !otherOvernight {
            // Only the evening part of an overnight window is on the same weekday.
            return other.startMinute >= startMinute
        }
        return false
    }
}
