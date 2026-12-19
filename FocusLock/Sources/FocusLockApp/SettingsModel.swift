#if os(macOS)
import AppKit
import SwiftUI
import UniformTypeIdentifiers
import FocusLockCore

/// The one status message at the bottom of the window (SUITE-SPEC.md §8): at most one action, Undo or Cancel.
struct Banner: Identifiable, Equatable {
    let id = UUID()
    let text: String
    let isError: Bool
    var actionTitle: String? = nil
    var action: (() -> Void)? = nil
    static func == (a: Banner, b: Banner) -> Bool { a.id == b.id }
}

/// Everything the settings window shows and does. All of it runs on the main thread.
///
/// Settings (schedules, apps, websites) are edited in a local *draft* and only sent to the
/// daemon when you press Save: stricter changes apply at once, looser ones wait for the delay. Locks (start,
/// starting a lock) go straight to the daemon.
final class SettingsModel: ObservableObject {
    @Published var status: EngineStatus?
    @Published private(set) var saved = Config()
    @Published var draft = Config()
    @Published private(set) var loaded = false
    @Published var banner: Banner?
    /// Set by the app: starts the element picker.
    var onPickElement: (() -> Void)?
    var onShowReport: (() -> Void)?
    var onShowBlockLog: (() -> Void)?
    @Published private(set) var aiApps: [AIAppView] = []
    /// Which page of the main window is open, and the other bits of navigation.
    @Published var section: AppSection = .today
    @Published var protectionPage: ProtectionPage = .checks
    @Published var settingsPage: SettingsPage = .look
    @Published var showNewRule = false
    @Published private(set) var health: ProtectionHealth?
    @Published private(set) var accessibilityOK = AX.trusted
    /// Set by the app: runs the import/export/location actions that need system dialogs.
    var onAction: ((String) -> Void)?
    private var lastHealthFetch = Date.distantPast
    var daemon: DaemonClient { client }
    private var lastAIFetch = Date.distantPast

    private let client: DaemonClient
    private var fetching = false
    private var lastFetch = Date.distantPast

    var isDirty: Bool { loaded && draft != saved }

    init(client: DaemonClient) {
        self.client = client
    }

    // MARK: - Fed by the app's 1-second poll

    /// Fills in an extension's ID, name and install address from its store page address.
    func lookUpExtension(pageURL: String, done: @escaping (ExtensionLookup.Found?) -> Void) {
        guard let page = ExtensionLookup.parse(pageURL) else {
            flash("That isn't an addons.mozilla.org, Chrome Web Store or Microsoft Edge Add-ons page address.", error: true)
            done(nil)
            return
        }
        switch page {
        case .chrome(let id, let name):
            done(ExtensionLookup.Found(id: id, name: (name ?? "").capitalized, source: ""))
        case .edge(let id, let name):
            done(ExtensionLookup.Found(id: id, name: (name ?? "").capitalized, source: ChromiumPolicy.edgeUpdateURL))
        case .firefox(let slug):
            guard let url = ExtensionLookup.apiURL(slug: slug) else { done(nil); return }
            URLSession.shared.dataTask(with: url) { [weak self] data, _, _ in
                let found = data.flatMap { ExtensionLookup.parseAMO($0, slug: slug) }
                DispatchQueue.main.async {
                    if found == nil { self?.flash("Couldn't find that add-on on addons.mozilla.org. Check the address and your connection.", error: true) }
                    done(found)
                }
            }.resume()
        }
    }

    func refreshHealth(force: Bool) {
        accessibilityOK = AX.trusted
        guard force || Date().timeIntervalSince(lastHealthFetch) > 5 else { return }
        lastHealthFetch = Date()
        client.request("health", as: ProtectionHealth.self) { [weak self] result in
            DispatchQueue.main.async {
                if case .success(let value) = result { self?.health = value }
            }
        }
    }

    func apply(status newStatus: EngineStatus) {
        status = newStatus
        refreshHealth(force: false)
        if newStatus.ai.enabled || !aiApps.isEmpty, Date().timeIntervalSince(lastAIFetch) > 3 {
            refreshAIApps()
        }
        if !loaded {
            if !fetching { refreshConfig(force: false) }
        } else if !isDirty && Date().timeIntervalSince(lastFetch) > 10 {
            refreshConfig(force: false)    // picks up changes made from the command line
        }
    }

    func markUnreachable() {
        status = nil
    }

    // MARK: - Status text

    var statusHeadline: String {
        guard let s = status else { return "Can't reach the Focus Filter Suite service" }
        if s.isLocked {
            let left = [s.timerRemaining, s.scheduleEndsIn].compactMap { $0 }.max()
            return "Locked" + (left.map { " - \(SuiteFormat.duration($0)) left" } ?? "")
        }
        return "Not locked"
    }

    var statusDetail: String {
        guard let s = status else {
            return "Run the install script to start the background service, then try again."
        }
        var parts: [String] = []
        if s.isLocked {
            parts.append(s.reason.isEmpty ? "Full lock" : "Full lock (" + s.reason + ")")
        }
        if !s.clockVerified { parts.append("Network time not confirmed yet") }
        if s.tamperSuspected { parts.append("Your clock was changed, so Focus Filter Suite is using network time") }
        return parts.joined(separator: " - ")
    }

    /// Delay of one tab as text: "no delay", "45 s", "10 min" ...
    func delayText(_ area: LockArea) -> String {
        guard let s = status else { return "-" }
        return FocusLockCore.delayText(seconds: Int(s.delay(for: area).rounded()))
    }

    /// The longest delay of any tab (what uninstalling waits for).
    var longestDelayText: String {
        guard let s = status else { return "-" }
        return FocusLockCore.delayText(seconds: Int(s.longestDelay.rounded()))
    }

    private var afterLongest: String {
        longestDelayText == "no delay" ? "right away" : "after " + longestDelayText
    }

    /// Phrase for "ends X from now" / "after X": reads "right away" for no delay.
    /// How long the waiting rule changes really have (a line's own `delay` can be longer than the Rules delay).
    private func ruleWait(_ status: EngineStatus) -> String {
        let waits = status.pending.compactMap { change -> TimeInterval? in
            switch change.action {
            case .addRuleLine, .removeRuleLine: return change.remaining
            default: return nil
            }
        }
        guard let longest = waits.max(), longest > 0 else { return "right away" }
        let shortest = waits.min() ?? longest
        if Int(shortest) == Int(longest) { return "after \(FocusLockCore.delayText(seconds: Int(longest)))" }
        return "after \(FocusLockCore.delayText(seconds: Int(shortest))) to \(FocusLockCore.delayText(seconds: Int(longest)))"
    }

    private func after(_ area: LockArea) -> String {
        let text = delayText(area)
        return text == "no delay" ? "right away" : "after \(text)"
    }

    // MARK: - Config load / save

    func refreshConfig(force: Bool) {
        fetching = true
        client.getConfig { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.fetching = false
                self.lastFetch = Date()
                guard case .success(let config) = result else { return }
                let wasDirty = self.isDirty
                self.saved = config
                if force || !wasDirty || !self.loaded { self.draft = config }
                self.loaded = true
            }
        }
    }

    func revert() {
        draft = saved
    }

    func save(then afterSuccess: (() -> Void)? = nil) {
        client.updateConfig(draft) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                switch result {
                case .success:
                    self.refreshConfig(force: true)
                    afterSuccess?()
                    self.client.status { statusResult in
                        DispatchQueue.main.async {
                            if case .success(let newStatus) = statusResult { self.status = newStatus }
                            let waiting = self.status?.pending.count ?? 0
                            if waiting > 0 {
                                self.flash("Saved. Stricter changes apply now; \(waiting) looser change(s) are waiting for their tab's delay.", error: false)
                            } else {
                                self.flash("Saved.", error: false)
                            }
                        }
                    }
                case .failure(let error):
                    self.flash(String(describing: error), error: true)
                }
            }
        }
    }

    // MARK: - Export / import

    /// Writes the saved settings (not unsaved edits) to a file the user picks.
    func exportSettings() {
        guard let status = status else {
            flash("Focus Filter Suite's background service can't be reached, so there is nothing to export yet.", error: true)
            return
        }
        let file = SettingsBackup.make(config: saved, status: status, at: Date())
        let panel = NSSavePanel()
        panel.title = "Export Focus Filter Suite settings"
        panel.prompt = "Export"
        panel.nameFieldStringValue = "Focus Filter Suite settings.json"
        panel.allowedContentTypes = [.json]
        NSApp.activate(ignoringOtherApps: true)
        guard panel.runModal() == .OK, let url = panel.url else { return }
        do {
            try file.encoded().write(to: url, options: .atomic)
            flash("Exported to \(url.lastPathComponent).", error: false)
        } catch {
            flash("Couldn't write the file: \(error.localizedDescription)", error: true)
        }
    }

    /// Adds everything in a settings file that isn't here yet. Never removes or edits anything; the file's
    /// delays and curfew follow the normal rules.
    func importSettings() {
        guard status != nil else {
            flash("Focus Filter Suite's background service can't be reached, so settings can't be imported yet.", error: true)
            return
        }
        guard !isDirty else {
            flash("You have unsaved changes. Save or revert them first, then import.", error: true)
            return
        }
        let panel = NSOpenPanel()
        panel.title = "Import Focus Filter Suite settings"
        panel.prompt = "Choose"
        panel.allowedContentTypes = [.json]
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        NSApp.activate(ignoringOtherApps: true)
        guard panel.runModal() == .OK, let url = panel.url else { return }

        let backup: SettingsBackup
        do {
            backup = try SettingsBackup.decode(Data(contentsOf: url))
        } catch {
            flash(String(describing: error), error: true)
            return
        }
        let merge = SettingsBackup.merged(current: saved, imported: backup.config)
        let skippedNote = merge.skipped > 0 ? " \(merge.skipped) item(s) were skipped because they aren't valid or can't be blocked." : ""
        let ok = Dialogs.confirm(
            title: "Import these settings?",
            message: "\(merge.added) new item(s) (schedules, apps, websites, extensions) will be added. Nothing you already have is removed or changed. Delays and the curfew from the file follow the usual rules: longer or wider applies now, shorter or narrower waits for its delay.\(skippedNote)",
            yes: "Import", no: "Cancel"
        )
        guard ok else { return }

        draft = merge.config
        save { [weak self] in self?.applyImported(backup) }
    }

    /// The file's delays and curfew, through the same calls the tabs use (so a looser value is queued).
    private func applyImported(_ backup: SettingsBackup) {
        let group = DispatchGroup()
        let refused = Counter()
        func finished(_ result: Result<EngineStatus, ClientError>) {
            DispatchQueue.main.async {
                if case .failure = result { refused.value += 1 }
                group.leave()
            }
        }
        for area in LockArea.tabs {
            guard let wanted = backup.delays[area.rawValue], wanted >= 0,
                  wanted != Int((status?.delay(for: area) ?? 0).rounded()) else { continue }
            group.enter()
            client.setDelay(area, seconds: wanted) { finished($0) }
        }
        if let curfew = backup.curfew, curfew != status?.curfew {
            group.enter()
            client.setCurfew(curfew) { finished($0) }
        }
        group.notify(queue: .main) { [weak self] in
            guard let self = self else { return }
            self.client.status { result in
                DispatchQueue.main.async {
                    if case .success(let newStatus) = result { self.status = newStatus }
                    let waiting = self.status?.pending.count ?? 0
                    var text = "Imported."
                    if waiting > 0 { text += " \(waiting) looser change(s) are waiting for their delay." }
                    if refused.value > 0 { text += " \(refused.value) delay/curfew setting(s) were refused (for example during curfew)." }
                    self.flash(text, error: refused.value > 0)
                }
            }
        }
    }

    private final class Counter { var value = 0 }

    // MARK: - Locks

    func startNow(minutes: Int) {
        let what = "Your whole screen will be covered"
        let ok = Dialogs.confirm(
            title: "Start a \(ScheduleText.duration(minutes: minutes)) lock?",
            message: "\(what) for \(ScheduleText.duration(minutes: minutes)). It can't be ended early, so pick a length you're happy with.",
            yes: "Start lock", no: "Cancel"
        )
        guard ok else { return }
        client.startTimer(minutes: minutes, fullLock: true) { [weak self] result in
            DispatchQueue.main.async { self?.finish(result, success: "Lock started.") }
        }
    }

    /// Firefox heartbeat guard: on is instant, off waits the Extensions tab delay.
    func setHeartbeatGuard(_ on: Bool) {
        client.setHeartbeatGuard(on) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                switch result {
                case .success(let newStatus):
                    self.status = newStatus
                    if on {
                        self.flash("Firefox heartbeat guard is on.", error: false)
                    } else if newStatus.heartbeatGuardOn {
                        self.flash("Turning the heartbeat guard off \(self.after(.extensions)) (see Waiting changes).", error: false)
                    } else {
                        self.flash("Heartbeat guard is off.", error: false)
                    }
                case .failure(let error):
                    self.flash(String(describing: error), error: true)
                }
            }
        }
    }

    /// Always-on protection of FocusLock's files: on is instant, off waits the longest tab delay.
    func setProtection(_ on: Bool) {
        client.setProtection(on) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                switch result {
                case .success(let newStatus):
                    self.status = newStatus
                    if on {
                        self.flash("Protection is on.", error: false)
                    } else if newStatus.protectionOn {
                        self.flash("Turning protection off in \(self.longestDelayText) (see Waiting changes in the Lock tab).", error: false)
                    } else {
                        self.flash("Protection is off. It still turns on during a lock.", error: false)
                    }
                case .failure(let error):
                    self.flash(String(describing: error), error: true)
                }
            }
        }
    }

    /// Download guard: more categories / switching it on / a wider schedule apply now; the rest waits the AI delay.
    func updateDownloadGuard(_ update: DownloadGuardUpdate) {
        client.updateDownloadGuard(update) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                if case .success(let newStatus) = result {
                    let waiting = newStatus.pending.contains {
                        switch $0.action {
                        case .removeDownloadRule, .disableDownloadGuard, .setDownloadWindows: return true
                        default: return false
                        }
                    }
                    self.finish(result, success: waiting
                        ? "Saved. Deactivating or loosening applies \(self.after(.downloads))."
                        : "Download guard saved.")
                } else {
                    self.finish(result, success: "")
                }
            }
        }
    }

    /// Written rules and limits: stricter edits apply now; looser ones wait the Rules delay.
    func updateRules(_ update: RulesUpdate) {
        client.updateRules(update) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                if case .success(let newStatus) = result {
                    let waiting = newStatus.pending.contains {
                        switch $0.action {
                        case .addRuleLine, .removeRuleLine: return true
                        default: return false
                        }
                    }
                    self.finish(result, success: waiting
                        ? "Saved. The looser parts apply \(self.ruleWait(newStatus))."
                        : "Saved.")
                } else {
                    self.finish(result, success: "")
                }
            }
        }
    }

    /// Rules with `friction`: the first ask starts a 60 second cool-off at the daemon; wait it out, confirm, then ask again.
    func updateRulesWithFriction(_ update: RulesUpdate, lines: [String]) {
        client.updateRules(update) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                guard case .failure(.daemon(let message)) = result, message.hasPrefix(EngineError.frictionPrefix) else {
                    // Nothing to wait for (or a different refusal): show what happened.
                    if case .success(let newStatus) = result {
                        self.status = newStatus
                        self.flash("Saved.", error: false)
                    } else {
                        self.finish(result, success: "")
                    }
                    return
                }
                let list = lines.prefix(4).map { "- " + $0 }.joined(separator: "\n")
                guard Dialogs.countdownConfirm(title: "Wait before loosening this", message: "You asked to loosen:\n\(list)\n\nTake the minute. Is this really worth it?",
                                               seconds: 60, go: "Continue", stop: "Keep it") else { return }
                guard Dialogs.confirm(title: "Really loosen this?", message: list + "\n\nThe usual delay still applies after this.",
                                      yes: "Yes, loosen it", no: "No, keep it") else { return }
                self.updateRules(update)
            }
        }
    }

    /// Delay reductions: raising either value is instant, lowering either waits.
    func setDelayReduction(percent: Int?, delaySeconds: Int?) {
        client.setDelayReduction(percent: percent, delaySeconds: delaySeconds) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                if case .success(let newStatus) = result {
                    let waiting = newStatus.pending.contains {
                        switch $0.action {
                        case .setReductionPercent, .setReductionDelay: return true
                        default: return false
                        }
                    }
                    self.finish(result, success: waiting
                        ? "Lowering requested. It is listed under Waiting changes."
                        : "Delay reductions saved.")
                } else {
                    self.finish(result, success: "")
                }
            }
        }
    }

    /// Curfew: turning it on or widening it is instant; turning it off or narrowing it waits the Curfew delay.
    func setCurfew(_ settings: CurfewSettings) {
        client.setCurfew(settings) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                if case .success(let newStatus) = result {
                    let waiting = newStatus.pending.contains { if case .setCurfew = $0.action { return true } else { return false } }
                    self.finish(result, success: waiting
                        ? "Looser curfew requested. It applies \(self.after(.curfew))."
                        : "Curfew saved.")
                } else {
                    self.finish(result, success: "")
                }
            }
        }
    }

    /// The waiting change (if any) whose action matches, for showing a countdown next to the thing it affects.
    func pendingChange(_ matches: (PendingAction) -> Bool) -> PendingChange? {
        status?.pending.first { matches($0.action) }
    }

    func cancelChange(_ id: UUID) {
        client.cancelPending(id: id) { [weak self] result in
            DispatchQueue.main.async { self?.finish(result, success: "Cancelled.") }
        }
    }

    func setDelay(_ area: LockArea, seconds: Int) {
        client.setDelay(area, seconds: seconds) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                if case .success(let newStatus) = result {
                    let wanted = TimeInterval(seconds)
                    let text = wanted < newStatus.delay(for: area)
                        ? "Shorter \(area.title) delay requested. It applies \(self.after(area))."
                        : "\(area.title) delay set to \(self.delayText(area))."
                    self.finish(result, success: text)
                } else {
                    self.finish(result, success: "")
                }
            }
        }
    }

    func uninstall() {
        let ok = Dialogs.confirm(
            title: "Uninstall Focus Filter Suite?",
            message: "Focus Filter Suite will remove itself \(afterLongest) (the longest delay of any tab), and only if nothing is locked then. You can cancel the request before that.",
            yes: "Request uninstall", no: "Cancel"
        )
        guard ok else { return }
        client.requestUninstall { [weak self] result in
            DispatchQueue.main.async {
                switch result {
                case .success:
                    self?.flash("Uninstall requested. It happens \(self?.afterLongest ?? "after the delay").", error: false)
                case .failure(let error):
                    self?.flash(String(describing: error), error: true)
                }
            }
        }
    }

    func showEvents() {
        client.events { result in
            DispatchQueue.main.async {
                switch result {
                case .success(let events):
                    let interesting = events.suffix(12)
                    if interesting.isEmpty {
                        Dialogs.alert("No events recorded yet.")
                        return
                    }
                    let formatter = DateFormatter()
                    formatter.dateStyle = .short
                    formatter.timeStyle = .medium
                    let text = interesting.reversed()
                        .map { formatter.string(from: $0.at) + "  " + $0.kind + ": " + $0.detail }
                        .joined(separator: "\n")
                    Dialogs.alert(text)
                case .failure(let error):
                    Dialogs.alert(String(describing: error))
                }
            }
        }
    }

    private func finish(_ result: Result<EngineStatus, ClientError>, success: String) {
        switch result {
        case .success(let newStatus):
            status = newStatus
            flash(success, error: false)
        case .failure(let error):
            flash(String(describing: error), error: true)
        }
    }

    // MARK: - Draft editing: schedules

    func newSchedule() -> Schedule {
        Schedule(name: "Downtime", weekdays: Set(1...7), startMinute: 22 * 60, endMinute: 7 * 60, mode: .fullLock)
    }

    func upsertSchedule(_ schedule: Schedule) {
        if let index = draft.schedules.firstIndex(where: { $0.id == schedule.id }) {
            draft.schedules[index] = schedule
        } else {
            draft.schedules.append(schedule)
        }
    }

    func setScheduleEnabled(_ id: UUID, _ enabled: Bool) {
        guard let index = draft.schedules.firstIndex(where: { $0.id == id }) else { return }
        draft.schedules[index].enabled = enabled
    }

    func removeSchedule(_ id: UUID) {
        draft.schedules.removeAll { $0.id == id }
    }

    // MARK: - Draft editing: an app / website / extension's own schedules

    func itemWindows(_ kind: ItemKind, _ key: String) -> [ItemWindow] {
        ItemSchedules.windows(kind, key, in: draft.windows)
    }

    func newItemWindow(_ kind: ItemKind, _ key: String) -> ItemWindow {
        let schedule = Schedule(name: "Schedule", weekdays: Set(1...7), startMinute: 9 * 60, endMinute: 17 * 60, mode: .blockList)
        return ItemWindow(kind: kind, key: key, schedule: schedule)
    }

    func upsertItemWindow(_ window: ItemWindow) {
        if let index = draft.windows.firstIndex(where: { $0.id == window.id }) {
            draft.windows[index] = window
        } else {
            draft.windows.append(window)
        }
    }

    func setItemWindowEnabled(_ id: UUID, _ enabled: Bool) {
        guard let index = draft.windows.firstIndex(where: { $0.id == id }) else { return }
        draft.windows[index].schedule.enabled = enabled
    }

    func removeItemWindow(_ id: UUID) {
        draft.windows.removeAll { $0.id == id }
    }

    // MARK: - Draft editing: apps

    /// Pick an app in a file dialog and get the rule line that blocks it during locks (what the Apps tab did).
    func appRuleLine() -> String? {
        let panel = NSOpenPanel()
        panel.title = "Choose an app to block"
        panel.prompt = "Add"
        panel.allowedContentTypes = [.application]
        panel.allowsMultipleSelection = false
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.directoryURL = URL(fileURLWithPath: "/Applications")
        NSApp.activate(ignoringOtherApps: true)
        guard panel.runModal() == .OK, let url = panel.url else { return nil }
        let fallback = url.deletingPathExtension().lastPathComponent
        guard let bundle = Bundle(url: url), let identifier = bundle.bundleIdentifier else {
            flash("\(fallback) doesn't look like an app.", error: true)
            return nil
        }
        if BlockMatcher.protectedBundleIDs.contains(identifier.lowercased()) {
            flash("\(fallback) can't be blocked because macOS or Focus Filter Suite needs it.", error: true)
            return nil
        }
        return "block app:\(identifier) when locked   # \(fallback)"
    }

    /// Old Apps-tab entries become rule lines (stricter, so at once); the old entries then go the usual way, after the Apps delay.
    func convertAppsToRules() {
        var lines: [String] = []
        for app in draft.blockedApps {
            let windows = ItemSchedules.windows(.app, app.scheduleKey, in: draft.windows).map { $0.schedule }
            lines += RuleText.lines(for: app, windows: windows)
        }
        guard !lines.isEmpty else { return }
        updateRules(RulesUpdate(add: lines))
        draft.blockedApps.removeAll()
        draft.windows.removeAll { $0.kind == .app }
        save()
    }

    func chooseApps() {
        let panel = NSOpenPanel()
        panel.title = "Choose apps to block"
        panel.prompt = "Add"
        panel.allowedContentTypes = [.application]
        panel.allowsMultipleSelection = true
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.directoryURL = URL(fileURLWithPath: "/Applications")
        NSApp.activate(ignoringOtherApps: true)
        guard panel.runModal() == .OK else { return }
        addApps(panel.urls)
    }

    func addApps(_ urls: [URL]) {
        for url in urls {
            let fallbackName = url.deletingPathExtension().lastPathComponent
            guard let bundle = Bundle(url: url), let identifier = bundle.bundleIdentifier else {
                flash("\(fallbackName) doesn't look like an app.", error: true)
                continue
            }
            let name = (bundle.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String)
                ?? (bundle.object(forInfoDictionaryKey: "CFBundleName") as? String)
                ?? fallbackName
            if BlockMatcher.protectedBundleIDs.contains(identifier.lowercased()) {
                flash("\(name) can't be blocked because macOS or Focus Filter Suite needs it.", error: true)
                continue
            }
            let alreadyThere = draft.blockedApps.contains { $0.bundleID?.lowercased() == identifier.lowercased() }
            if !alreadyThere {
                draft.blockedApps.append(BlockedApp(bundleID: identifier, nameContains: nil, displayName: name))
            }
        }
        draft.blockedApps.sort { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }
    }

    func addAppByName() {
        guard let typed = Dialogs.prompt(
            title: "Block by name",
            message: "Any program whose name contains this text will be closed. Use at least 3 letters.",
            secure: false, placeholder: "steam"
        ) else { return }
        let text = typed.trimmingCharacters(in: .whitespaces)
        guard text.count >= 3 else {
            flash("Use at least 3 letters so Focus Filter Suite doesn't block too much.", error: true)
            return
        }
        if !draft.blockedApps.contains(where: { $0.nameContains?.lowercased() == text.lowercased() }) {
            draft.blockedApps.append(BlockedApp(bundleID: nil, nameContains: text, displayName: text))
        }
    }

    func addScriptRule() {
        guard let typed = Dialogs.prompt(
            title: "Block a script or command",
            message: "Any program whose name, or whose command's first words, contain this text is closed. Works for command-line tools like yt-dlp (also add yt_dlp if you want `python -m yt_dlp` covered). Use at least 3 letters.",
            secure: false, placeholder: "yt-dlp"
        ) else { return }
        let text = typed.trimmingCharacters(in: .whitespaces)
        guard text.count >= 3 else {
            flash("Use at least 3 letters so Focus Filter Suite doesn't block too much.", error: true)
            return
        }
        if text.lowercased().contains("focuslock") {
            flash("Focus Filter Suite can't block itself.", error: true)
            return
        }
        if !draft.blockedApps.contains(where: { $0.scriptContains?.lowercased() == text.lowercased() }) {
            draft.blockedApps.append(BlockedApp(bundleID: nil, nameContains: nil, scriptContains: text, displayName: text + " (command)"))
        }
    }

    func removeApp(_ app: BlockedApp) {
        draft.blockedApps.removeAll { $0 == app }
    }

    // MARK: - Draft editing: websites

    @discardableResult
    func addDomain(_ raw: String) -> Bool {
        let domain = HostsFile.normalize(raw)
        guard !domain.isEmpty else {
            flash("\"\(raw)\" doesn't look like a website address.", error: true)
            return false
        }
        if !draft.blockedDomains.contains(domain) {
            draft.blockedDomains.append(domain)
            draft.blockedDomains.sort()
        }
        return true
    }

    func removeDomain(_ domain: String) {
        draft.blockedDomains.removeAll { $0 == domain }
    }

    // MARK: - Draft editing: Firefox extensions

    func chooseXPI() -> String? {
        let panel = NSOpenPanel()
        panel.title = "Choose the signed extension file (.xpi)"
        panel.prompt = "Choose"
        panel.allowsMultipleSelection = false
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        if let xpi = UTType(filenameExtension: "xpi") { panel.allowedContentTypes = [xpi] }
        NSApp.activate(ignoringOtherApps: true)
        return panel.runModal() == .OK ? panel.url?.path : nil
    }

    @discardableResult
    func addExtension(id rawID: String, name: String, source: String) -> Bool {
        let id = rawID.trimmingCharacters(in: .whitespacesAndNewlines)
        guard FirefoxPolicy.isValidID(id) else {
            flash("That doesn't look like an add-on ID. It looks like name@example.com or {a-uuid}, and is in the extension's manifest.json.", error: true)
            return false
        }
        var trimmedSource = source.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmedSource.lowercased() == "edge" { trimmedSource = ChromiumPolicy.edgeUpdateURL }                          // Edge Add-ons
        if trimmedSource.isEmpty && ChromiumPolicy.isChromiumID(id) { trimmedSource = ChromiumPolicy.defaultUpdateURL }   // Chrome Web Store
        guard !trimmedSource.isEmpty else {
            flash("Give the address of the signed .xpi, or choose the file.", error: true)
            return false
        }
        draft.protectedExtensions.removeAll { $0.id == id }
        draft.protectedExtensions.append(ProtectedExtension(id: id, name: name, source: trimmedSource))
        return true
    }

    func removeExtension(_ id: String) {
        draft.protectedExtensions.removeAll { $0.id == id }
    }

    // MARK: - AI filter

    func refreshAIApps() {
        lastAIFetch = Date()
        client.aiApps { [weak self] result in
            DispatchQueue.main.async {
                if case .success(let apps) = result, apps != self?.aiApps { self?.aiApps = apps }
            }
        }
    }

    func saveAIKey(_ key: String) {
        client.setAIKey(key) { [weak self] result in
            DispatchQueue.main.async {
                let removing = key.trimmingCharacters(in: .whitespaces).isEmpty
                self?.finish(result, success: removing ? "Asked to remove the key. It happens \(self?.after(.ai) ?? "after the delay")." : "Key saved.")
            }
        }
    }

    func configureAI(enabled: Bool, criteria: String) {
        client.configureAI(enabled: enabled, criteria: criteria) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                var text = "Saved."
                if case .success(let s) = result, !s.pending.isEmpty { text = "Saved. The looser part applies \(self.after(.ai))." }
                self.finish(result, success: text)
                self.refreshAIApps()
            }
        }
    }

    func approveAIApp(_ key: String) {
        client.aiApprove(key: key) { [weak self] result in
            DispatchQueue.main.async {
                self?.finish(result, success: "Allowing it \(self?.after(.ai) ?? "after the delay").")
                self?.refreshAIApps()
            }
        }
    }

    func blockAIAppAgain(_ key: String) {
        client.aiUnapprove(key: key) { [weak self] result in
            DispatchQueue.main.async {
                self?.finish(result, success: "Blocked again.")
                self?.refreshAIApps()
            }
        }
    }

    // MARK: - Paused items (removed after their delay, still listed)
    // Restoring is stricter and deleting a paused item changes nothing that is enforced, so both are
    // instant: they edit the draft and save straight away.

    func restoreApp(_ app: BlockedApp) {
        draft.pausedApps.removeAll { $0 == app }
        if !draft.blockedApps.contains(app) { draft.blockedApps.append(app) }
        save()
    }

    func deletePausedApp(_ app: BlockedApp) {
        draft.pausedApps.removeAll { $0 == app }
        save()
    }

    func restoreDomain(_ domain: String) {
        draft.pausedDomains.removeAll { $0 == domain }
        if !draft.blockedDomains.contains(domain) { draft.blockedDomains.append(domain); draft.blockedDomains.sort() }
        save()
    }

    func deletePausedDomain(_ domain: String) {
        draft.pausedDomains.removeAll { $0 == domain }
        save()
    }

    func restoreExtension(_ item: ProtectedExtension) {
        draft.pausedExtensions.removeAll { $0.id == item.id }
        if !draft.protectedExtensions.contains(where: { $0.id == item.id }) { draft.protectedExtensions.append(item) }
        save()
    }

    func deletePausedExtension(_ item: ProtectedExtension) {
        draft.pausedExtensions.removeAll { $0.id == item.id }
        save()
    }

    // MARK: - Banner

    /// Shows a message in the bottom bar. `cancel` adds a Cancel button (for a change that just started waiting).
    /// The session started last from this Mac (menu, Today, or a focusfiltersuite:// link), for "Start last session".
    static let lastSessionKey = "lastSession"
    var lastSessionName: String? {
        let names = status?.focusSessions?.map(\.name) ?? []
        if let last = UserDefaults.standard.string(forKey: Self.lastSessionKey), names.contains(last) { return last }
        return status?.focusSessions?.first(where: { $0.fromCalendar != true })?.name
    }

    /// Starts a written session. Starting is tightening, so the daemon does it at once.
    func startSession(_ name: String, done: ((Bool) -> Void)? = nil) {
        client.request("startSession", body: ["name": name], as: EngineStatus.self) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                switch result {
                case .success(let status):
                    self.status = status
                    UserDefaults.standard.set(name, forKey: Self.lastSessionKey)
                    self.flash("Focus session \"\(name)\" started.", error: false)
                    done?(true)
                case .failure(let error):
                    self.flash(String(describing: error), error: true)
                    done?(false)
                }
            }
        }
    }

    func flash(_ text: String, error: Bool, cancel: (() -> Void)? = nil) {
        let shown = Banner(text: text, isError: error, actionTitle: cancel == nil ? nil : "Cancel", action: cancel)
        banner = shown
        DispatchQueue.main.asyncAfter(deadline: .now() + (cancel == nil ? 6 : 12)) { [weak self] in
            if self?.banner?.id == shown.id { self?.banner = nil }
        }
    }
}
#endif
