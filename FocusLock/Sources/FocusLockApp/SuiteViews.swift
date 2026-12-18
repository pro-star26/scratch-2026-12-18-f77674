#if os(macOS)
import SwiftUI
import AppKit
import FocusLockCore

private func onMainThread(_ work: @escaping () -> Void) {
    if Thread.isMainThread { work() } else { DispatchQueue.main.async(execute: work) }
}

private func clock(_ date: Date) -> String {
    let f = DateFormatter()
    f.dateFormat = Calendar.current.isDateInToday(date) ? "HH:mm" : "EEE HH:mm"
    return f.string(from: date)
}

private func span(_ seconds: TimeInterval) -> String {
    let minutes = Int(max(0, seconds) / 60)
    if minutes < 1 { return "less than a minute" }
    if minutes < 60 { return "\(minutes) min" }
    if minutes < 48 * 60 { return "\(minutes / 60) h" + (minutes % 60 == 0 || minutes >= 600 ? "" : " \(minutes % 60) min") }
    return "\(minutes / (24 * 60)) days"
}

// MARK: - Today: all devices (SUITE-SPEC.md §6)

/// Keeps the sync summary (devices, last sync) fresh while a view that shows it is open.
final class SyncInfoStore: ObservableObject {
    @Published var info: SyncInfo?
    @Published var busy = false
    private var timer: Timer?

    func start(_ client: DaemonClient) {
        load(client)
        guard timer == nil else { return }
        timer = Timer.scheduledTimer(withTimeInterval: 20, repeats: true) { [weak self] _ in self?.load(client) }
    }

    func stop() { timer?.invalidate(); timer = nil }

    func load(_ client: DaemonClient) {
        client.request("syncInfo", as: SyncInfo.self) { [weak self] result in
            onMainThread { if case .success(let info) = result { self?.info = info } }
        }
    }
}

struct DevicesCard: View {
    @ObservedObject var model: SettingsModel
    @StateObject private var store = SyncInfoStore()
    @State private var lockOpen = false

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("All devices").font(.headline)
                Spacer()
                Button {
                    lockOpen = true
                } label: {
                    Label("Lock everywhere...", systemImage: "lock.fill")
                }
                .fixedSize()
                .disabled(model.status == nil)
            }
            if let info = store.info, info.enabled {
                ForEach(info.devices) { device in
                    DeviceRow(device: device, now: info.now, isThisMac: device.id == info.deviceID)
                }
                if info.devices.isEmpty { Text("No device has written to the gist yet.").foregroundColor(Theme.muted) }
                if let error = info.lastError { Label(error, systemImage: "exclamationmark.triangle.fill").font(.caption).foregroundColor(Theme.orange) }
            } else {
                HStack {
                    Text("Set up sync to see your phone and browsers here.").foregroundColor(Theme.muted)
                    Button("Set up sync...") { model.section = .settings; model.settingsPage = .sync }.buttonStyle(.link).fixedSize()
                }
            }
        }
        .padding(12)
        .background(RoundedRectangle(cornerRadius: 10).fill(Theme.surface))
        .overlay(RoundedRectangle(cornerRadius: 10).stroke(Theme.line))
        .onAppear { store.start(model.daemon) }
        .onDisappear { store.stop() }
        .sheet(isPresented: $lockOpen) {
            LockEverywhereSheet(model: model, syncOn: store.info?.enabled ?? false) { store.load(model.daemon) }
        }
    }
}

struct DeviceRow: View {
    let device: DeviceRecord
    let now: Date
    let isThisMac: Bool

    private var seen: Date? { SuiteTime.date(device.at) }
    private var stale: Bool { seen.map { now.timeIntervalSince($0) > 15 * 60 } ?? true }

    private var icon: String {
        switch device.kind {
        case "mac": return "laptopcomputer"
        case "android": return "candybarphone"
        default: return "globe"
        }
    }

    private var state: (String, Color) {
        if device.locked {
            let until = SuiteTime.date(device.lockUntil).map { " until " + clock($0) } ?? ""
            return ("Locked" + until, Theme.red)
        }
        if device.downtime { return ("Downtime", Theme.orange) }
        if device.protection == "off" { return ("Protection off", Theme.orange) }
        if let session = SuiteTime.date(device.focusSession), session > now { return ("Focus session until " + clock(session), Theme.accent) }
        return ("Fine", Theme.green)
    }

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: icon).frame(width: 20).foregroundColor(stale ? Theme.muted : Theme.text)
            VStack(alignment: .leading, spacing: 1) {
                Text(device.name + (isThisMac ? " (this Mac)" : "")).fontWeight(.medium).lineLimit(1)
                Text(device.app).font(.caption).foregroundColor(Theme.muted).lineLimit(1)
            }
            Spacer(minLength: 8)
            Text(state.0).foregroundColor(stale ? Theme.muted : state.1).lineLimit(1).fixedSize()
            Text(lastSeen).font(.caption).foregroundColor(Theme.muted).frame(minWidth: 110, alignment: .trailing).fixedSize()
        }
    }

    private var lastSeen: String {
        guard let seen = seen else { return "never seen" }
        let ago = now.timeIntervalSince(seen)
        if ago > 15 * 60 { return "not seen for " + span(ago) }
        return ago < 90 ? "seen just now" : "seen \(span(ago)) ago"
    }
}

struct LockEverywhereSheet: View {
    @ObservedObject var model: SettingsModel
    let syncOn: Bool
    let done: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var minutes = 60
    @State private var reason = ""
    @State private var message = ""
    @State private var working = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Lock everywhere").font(.title3).bold()
            HelpText(syncOn
                     ? "Locks this Mac and every device that syncs through your gist until the time below. It can't be ended early, on any device: deleting the file doesn't unlock."
                     : "Locks this Mac now. Sync isn't set up, so your other devices won't hear about it (Settings > Sync).")
            Picker("For", selection: $minutes) {
                Text("30 minutes").tag(30)
                Text("1 hour").tag(60)
                Text("2 hours").tag(120)
                Text("4 hours").tag(240)
                Text("Until tomorrow (12 hours)").tag(720)
            }
            .fixedSize()
            TextField("Why (optional, shown on your devices)", text: $reason)
            Text("Until about \(clock(Date().addingTimeInterval(TimeInterval(minutes * 60)))). Save your work first: this Mac locks full screen.")
                .font(.caption).foregroundColor(Theme.orange)
            if !message.isEmpty { Text(message).font(.caption).foregroundColor(Theme.red) }
            HStack {
                Spacer()
                Button("Cancel") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Lock everywhere") { lock() }
                    .keyboardShortcut(.defaultAction)
                    .disabled(working)
            }
        }
        .padding(20)
        .frame(width: 440)
    }

    private func lock() {
        working = true
        model.daemon.command("lockEverywhere", body: ["minutes": String(minutes), "reason": reason]) { result in
            onMainThread {
                working = false
                switch result {
                case .success: done(); dismiss()
                case .failure(let error):
                    // "This Mac is locked, but …" is still a lock: show it, and let the window close.
                    message = String(describing: error)
                    done()
                }
            }
        }
    }
}

// MARK: - Focus sessions (SUITE-SPEC.md §7: the Pixel app's `session` lines)

struct FocusSessionsCard: View {
    @ObservedObject var model: SettingsModel
    @State private var newOpen = false

    private var sessions: [FocusSessionView] { model.status?.focusSessions ?? [] }
    private var now: Date { model.status?.now ?? Date() }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Focus sessions").font(.headline)
                Spacer()
                Button("New session...") { newOpen = true }.fixedSize().disabled(model.status == nil)
            }
            if sessions.isEmpty {
                HelpText("A focus session blocks what you name for a set time once you start it. Make one with New session, or write `session deep 50m block app:Steam, reddit.com` under Rules.")
            }
            ForEach(sessions) { session in
                FlowRow(spacing: 8) {
                    Image(systemName: session.endsAt != nil ? "timer" : "play.circle")
                        .foregroundColor(session.endsAt != nil ? Theme.accent : Theme.muted)
                    Text(session.name).fontWeight(.medium)
                    Text(RuleParser.formatDuration(session.minutes) + (session.strict ? ", strict" : "")).foregroundColor(Theme.muted)
                    if !session.blocks.isEmpty { Text("blocks " + session.blocks).font(.caption).foregroundColor(Theme.muted).lineLimit(1) }
                    if let ends = session.endsAt {
                        Text("until " + clock(ends)).foregroundColor(Theme.accent)
                        if session.strict {
                            Text("can't be ended early").font(.caption).foregroundColor(Theme.muted)
                        } else if session.endingEarly {
                            Text("ending early after your delay").font(.caption).foregroundColor(Theme.orange)
                        } else {
                            Button("End early...") { end(session) }.controlSize(.small)
                        }
                        Button("Restart") { start(session) }.controlSize(.small)
                    } else {
                        Button("Start") { start(session) }.controlSize(.small)
                    }
                }
            }
        }
        .sheet(isPresented: $newOpen) { NewSessionSheet(model: model) }
    }

    private func start(_ session: FocusSessionView) {
        model.daemon.request("startSession", body: ["name": session.name], as: EngineStatus.self) { result in
            onMainThread {
                switch result {
                case .success(let status): model.status = status; model.flash("Focus session \"\(session.name)\" started.", error: false)
                case .failure(let error): model.flash(String(describing: error), error: true)
                }
            }
        }
    }

    private func end(_ session: FocusSessionView) {
        guard Dialogs.confirm(title: "End \"\(session.name)\" early?",
                              message: "Ending a session early loosens your rules, so it waits \(model.delayText(.rules)). You can cancel it while it waits.",
                              yes: "End early", no: "Keep going") else { return }
        model.daemon.request("endSession", body: ["name": session.name], as: EngineStatus.self) { result in
            onMainThread {
                switch result {
                case .success(let status): model.status = status
                case .failure(let error): model.flash(String(describing: error), error: true)
                }
            }
        }
    }
}

/// Writes a `session` line (the same words as on the Pixel app) and adds it to the rules.
struct NewSessionSheet: View {
    @ObservedObject var model: SettingsModel
    @Environment(\.dismiss) private var dismiss
    @State private var name = "deep"
    @State private var minutes = 50
    @State private var strict = false
    @State private var blocks = ""

    private var line: String {
        var text = "session \(name.lowercased().trimmingCharacters(in: .whitespaces)) \(NewRuleSheet.duration(minutes))"
        if strict { text += " strict" }
        let targets = blocks.trimmingCharacters(in: .whitespaces)
        if !targets.isEmpty { text += " block " + targets }
        return text
    }

    private var problem: String? {
        if case .error(let message)? = RuleParser.parseAll([line]).first { return message }
        return nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("New focus session").font(.title3).bold()
            TextField("Name (one word, like deep or study)", text: $name)
            MinutesField("Length (minutes)", value: $minutes, presets: [25, 50, 90])
            TextField("Block (apps and websites, like app:Steam, reddit.com)", text: $blocks)
            Toggle("Strict: can't be ended early, and nothing that loosens can be started while it runs", isOn: $strict)
            GroupBox {
                VStack(alignment: .leading, spacing: 4) {
                    Text(line).font(.system(.body, design: .monospaced)).textSelection(.enabled)
                    if let problem = problem {
                        Label(problem, systemImage: "exclamationmark.triangle.fill").font(.caption).foregroundColor(Theme.orange)
                    } else {
                        Text("Adding it is instant. Start it from Today whenever you like.").font(.caption).foregroundColor(Theme.muted)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            HStack {
                Spacer()
                Button("Cancel") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Add session") { model.updateRules(RulesUpdate(add: [line])); dismiss() }
                    .keyboardShortcut(.defaultAction)
                    .disabled(problem != nil)
            }
        }
        .padding(20)
        .frame(width: 520)
    }
}

// MARK: - Streaks (SUITE-SPEC.md §7)

struct StreakCard: View {
    @ObservedObject var model: SettingsModel

    var body: some View {
        if let streak = model.status?.streak {
            VStack(alignment: .leading, spacing: 8) {
                Text("Streak").font(.headline)
                FlowRow(spacing: 24) {
                    stat("\(streak.current)", streak.current == 1 ? "day without loosening" : "days without loosening")
                    stat("\(streak.best)", "best so far")
                    stat("\(streak.sessionsThisWeek)", streak.sessionsThisWeek == 1 ? "focus session this week" : "focus sessions this week")
                    stat(RuleParserFormat.minutes(Double(streak.sessionMinutesThisWeek)), "in focus sessions")
                }
                HelpText("A day counts when nothing was loosened on it. Starting a loosening doesn't break it; the day it goes through does, and cancelling it in time keeps your streak.")
            }
        }
    }

    private func stat(_ value: String, _ label: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(value).font(.title2.weight(.semibold)).monospacedDigit()
            Text(label).font(.caption).foregroundColor(Theme.muted)
        }
    }
}

// MARK: - Settings > Sync (SUITE-SPEC.md §5)

struct SyncSettingsView: View {
    @ObservedObject var model: SettingsModel
    @StateObject private var store = SyncInfoStore()
    @State private var token = ""
    @State private var gist = ""
    @State private var message = ""
    @State private var working = false

    var body: some View {
        Form {
            Section("Sync with your other devices") {
                HelpText("Uses the same private GitHub gist and token as the browser extension and the Pixel app. Locks and longer delays arrive at once; anything looser waits out this Mac's own delay, and the gist can never end a lock.")
                if let info = store.info {
                    LabeledContent("Sync") {
                        Text(info.enabled ? (info.disablePending ? "on (turning off after your delay)" : "on") : "off")
                            .foregroundColor(info.enabled ? Theme.green : Theme.muted)
                    }
                    if let id = info.gistID { LabeledContent("Gist") { Text(id).textSelection(.enabled).font(.system(.body, design: .monospaced)) } }
                    if let last = info.lastSync { LabeledContent("Last synced") { Text(clock(last)) } }
                    if let device = info.deviceID { LabeledContent("This Mac in the gist") { Text(DeviceRecord.fileName(device)).font(.system(.caption, design: .monospaced)) } }
                    if let error = info.lastError { Label(error, systemImage: "exclamationmark.triangle.fill").foregroundColor(Theme.orange).font(.caption) }
                }
            }
            Section(store.info?.hasCredentials == true ? "Change the token" : "Set it up") {
                SecureField("GitHub token (with the gist permission)", text: $token)
                TextField("Gist id, or the gist's address", text: $gist)
                HelpText("The token is kept in the Keychain by the background service and never shown again. Make one at github.com > Settings > Developer settings > Personal access tokens, with only the gist permission.")
                FlowRow {
                    Button(store.info?.hasCredentials == true ? "Save and sync" : "Turn sync on") { save() }
                        .disabled(working || gist.trimmingCharacters(in: .whitespaces).isEmpty
                                  || (token.isEmpty && store.info?.hasCredentials != true))
                    Button("Sync now") { syncNow() }.disabled(working || store.info?.enabled != true)
                    Button("Turn sync off...") { turnOff() }.disabled(working || store.info?.enabled != true || store.info?.disablePending == true)
                }
                if !message.isEmpty { Text(message).font(.caption).foregroundColor(Theme.orange) }
            }
            Section("Follow a shared rules file") {
                HelpText("Or, without a token: paste the raw link to someone's focus-rules.json and it is read every 30 minutes (rules only, no devices or locks).")
                Button("Follow a shared link...") { model.onAction?("gist") }.fixedSize().disabled(model.status == nil)
            }
        }
        .formStyle(.grouped)
        .onAppear {
            store.start(model.daemon)
            if gist.isEmpty, let id = store.info?.gistID { gist = id }
        }
        .onChange(of: store.info?.gistID) { id in if gist.isEmpty, let id = id { gist = id } }
        .onDisappear { store.stop() }
    }

    private func save() {
        working = true
        message = "Checking the gist..."
        model.daemon.request("setSync", body: ["token": token, "gist": gist], as: SyncInfo.self) { result in
            onMainThread {
                working = false
                switch result {
                case .success(let info): store.info = info; token = ""; message = info.lastError ?? "Synced."
                case .failure(let error): message = String(describing: error)
                }
            }
        }
    }

    private func syncNow() {
        working = true
        model.daemon.request("syncNow", as: SyncInfo.self) { result in
            onMainThread {
                working = false
                switch result {
                case .success(let info): store.info = info; message = "Synced."
                case .failure(let error): message = String(describing: error)
                }
            }
        }
    }

    private func turnOff() {
        guard Dialogs.confirm(title: "Turn sync off?",
                              message: "Without sync, a lock started on another device can't reach this Mac, so turning it off waits your longest delay (\(model.longestDelayText)). You can cancel it while it waits.",
                              yes: "Turn off after the delay", no: "Keep it on") else { return }
        model.daemon.command("disableSync") { result in
            onMainThread {
                if case .failure(let error) = result { message = String(describing: error) }
                store.load(model.daemon)
            }
        }
    }
}

// MARK: - Settings > Data

struct DataSettingsView: View {
    @ObservedObject var model: SettingsModel
    private var reachable: Bool { model.status != nil }

    var body: some View {
        Form {
            Section("Settings backup") {
                HelpText("Export saves your rules, delays and protected extensions to a file. Import only adds: it never removes or loosens anything, and a shorter delay in the file still waits. The AI key is not included.")
                FlowRow {
                    Button("Export settings...") { model.exportSettings() }.disabled(!reachable)
                    Button("Import settings...") { model.importSettings() }.disabled(!reachable)
                }
            }
            Section("Your rules as a shared file") {
                HelpText("focus-rules.json is the format the browser extension and the Pixel app read too.")
                FlowRow {
                    Button("Export focus-rules.json...") { model.onAction?("export") }.disabled(!reachable)
                    Button("Import focus-rules.json...") { model.onAction?("import-rules") }.disabled(!reachable)
                }
            }
            Section("Records") {
                FlowRow {
                    Button("Weekly report...") { model.onShowReport?() }.disabled(!reachable)
                    Button("Why was this blocked?...") { model.onShowBlockLog?() }.disabled(!reachable)
                    Button("Recent tamper events") { model.showEvents() }.disabled(!reachable)
                }
            }
        }
        .formStyle(.grouped)
    }
}

// MARK: - Protection > This device

struct ThisDeviceView: View {
    @ObservedObject var model: SettingsModel
    private var reachable: Bool { model.status != nil }
    private var isLocked: Bool { model.status?.isLocked ?? false }

    var body: some View {
        Form {
            Section("This Mac") {
                Toggle("Keep Focus Filter Suite's own files locked down", isOn: Binding(
                    get: { model.status?.protectionOn ?? true },
                    set: { model.setProtection($0) }
                ))
                .disabled(!reachable)
                HelpText("On: its files can't be deleted or changed, even by an administrator, and a second service restarts it if it is stopped. Turning it on is instant; turning it off waits your longest delay (\(model.longestDelayText)).")
                FlowRow {
                    Button("Show recent tamper events") { model.showEvents() }.disabled(!reachable)
                    Button("Uninstall Focus Filter Suite...") { model.uninstall() }
                        .disabled(!reachable || isLocked || model.status?.pendingUninstall != nil)
                }
            }
            Section("Waiting changes") {
                WaitingBox(model: model, areas: LockArea.tabs)
                if (model.status?.pending ?? []).isEmpty { Text("Nothing is waiting.").foregroundColor(Theme.muted) }
            }
            Section { LimitsNote() }
        }
        .formStyle(.grouped)
    }
}

// MARK: - Protection > Making loosening harder

struct LooseningHarderView: View {
    @ObservedObject var model: SettingsModel

    var body: some View {
        Form {
            Section("The delay") {
                WaitingBox(model: model, areas: [.rules])
                DelayBar(model: model, area: .rules, what: "removing a rule, or adding an allow, unblock or uncheck rule")
            }
            Section("More friction") {
                row("No loosening at set times", "A `lock` line: while it holds, nothing that loosens can be started, and with `pause` waiting changes stand still.") {
                    model.section = .rules; model.showNewRule = true
                }
                row("Ask why first", "Add `friction` to a line: loosening it then asks for a typed reason and a second confirmation.") {
                    model.section = .rules; model.showNewRule = true
                }
                row("Strict focus sessions", "A `session … strict` can't be ended early and blocks loosening while it runs.") {
                    model.section = .today
                }
                row("Partner password", "Someone else holds a password that every loosening needs, after its delay.") {
                    model.protectionPage = .partner
                }
            }
        }
        .formStyle(.grouped)
    }

    private func row(_ title: String, _ help: String, action: @escaping () -> Void) -> some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).fontWeight(.medium)
                HelpText(help)
            }
            Spacer()
            Button("Set up") { action() }.fixedSize()
        }
    }
}

// MARK: - Protection > Partner: sharing rules (was its own Sharing page)

struct SharingSections: View {
    @ObservedObject var model: SettingsModel

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Divider().padding(.vertical, 6)
            Text("Share rules").font(.headline)
            HelpText("Bring rules in from the browser extension or a file, or send yours out. Anything that loosens your rules waits out your delay, like any other change.")
            FlowRow {
                Button("Import from the browser extension...") { model.onAction?("import-extension") }
                Button("Import focus-rules.json...") { model.onAction?("import-rules") }
                Button("Export focus-rules.json...") { model.onAction?("export") }
            }
            .disabled(model.status == nil)
        }
    }
}

// MARK: - Settings > Look

enum AppearanceChoice: String, CaseIterable, Identifiable {
    case system = "System", light = "Light", dark = "Dark"
    var id: String { rawValue }

    static func apply(_ raw: String) {
        switch AppearanceChoice(rawValue: raw) ?? .system {
        case .system: NSApp.appearance = nil
        case .light: NSApp.appearance = NSAppearance(named: .aqua)
        case .dark: NSApp.appearance = NSAppearance(named: .darkAqua)
        }
    }
}
#endif
