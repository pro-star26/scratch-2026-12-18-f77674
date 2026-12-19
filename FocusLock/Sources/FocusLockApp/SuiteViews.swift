#if os(macOS)
import SwiftUI
import AppKit
import FocusLockCore

private func onMainThread(_ work: @escaping () -> Void) {
    if Thread.isMainThread { work() } else { DispatchQueue.main.async(execute: work) }
}

/// 24-hour `21:30`, with the weekday in front when it isn't today.
private func clock(_ date: Date) -> String {
    if Calendar.current.isDateInToday(date) { return SuiteFormat.time(date) }
    let f = DateFormatter()
    f.dateFormat = "EEE"
    return f.string(from: date) + " " + SuiteFormat.time(date)
}

private func span(_ seconds: TimeInterval) -> String { SuiteFormat.duration(seconds) }

// MARK: - Today hero (SUITE-SPEC.md §8)

/// The three states at a glance, the same everywhere: free (muted), locked (red), waiting (orange).
enum GlanceState: Equatable {
    case free, locked, waiting

    static func of(_ status: EngineStatus?) -> GlanceState {
        guard let s = status else { return .free }
        if s.isLocked { return .locked }
        return s.pending.isEmpty ? .free : .waiting
    }

    var word: String { self == .locked ? "Locked" : self == .waiting ? "Waiting" : "Free" }
    var color: Color { self == .locked ? Theme.red : self == .waiting ? Theme.orange : Theme.muted }
}

/// One card at the top of Today: the status word in its colour, time left, and one primary button.
struct TodayHero: View {
    @ObservedObject var model: SettingsModel
    @State private var lockOpen = false
    @State private var newSession = false
    @State private var syncOn = false

    private var state: GlanceState { GlanceState.of(model.status) }

    private var timeLeft: String? {
        guard let s = model.status else { return nil }
        switch state {
        case .locked: return [s.timerRemaining, s.scheduleEndsIn].compactMap { $0 }.max().map { SuiteFormat.duration($0) + " left" }
        case .waiting:
            let soonest = s.pending.filter { $0.awaitingPartner != true }.map { $0.remaining }.min()
            return soonest.map { SuiteFormat.appliesIn($0) } ?? SuiteFormat.waitingForPartner
        case .free:
            if let ends = s.focusSessions?.compactMap({ $0.endsAt }).max() { return "Focus until " + clock(ends) }
            return nil
        }
    }

    var body: some View {
        HStack(alignment: .center, spacing: 16) {
            VStack(alignment: .leading, spacing: 4) {
                Text(model.status == nil ? "Offline" : state.word).font(Theme.title).foregroundColor(state.color)
                if let left = timeLeft { Text(left).font(Theme.mono).foregroundColor(Theme.text) }
                if !model.statusDetail.isEmpty { Text(model.statusDetail).font(Theme.caption).foregroundColor(Theme.muted) }
            }
            Spacer(minLength: 8)
            if state == .free {
                Button("Start focus") { startFocus() }.buttonStyle(.borderedProminent).controlSize(.large)
            } else {
                Button("Lock everywhere") { lockOpen = true }.buttonStyle(.borderedProminent).controlSize(.large)
            }
        }
        .disabled(model.status == nil)
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: Theme.cardRadius).fill(Theme.surface))
        .overlay(RoundedRectangle(cornerRadius: Theme.cardRadius).stroke(Theme.line))
        .sheet(isPresented: $lockOpen) { LockEverywhereSheet(model: model, syncOn: syncOn) {} }
        .sheet(isPresented: $newSession) { NewSessionSheet(model: model) }
        .onAppear {
            model.daemon.request("syncInfo", as: SyncInfo.self) { result in
                onMainThread { if case .success(let info) = result { syncOn = info.enabled } }
            }
        }
    }

    /// Starts the first focus session written under Rules, or opens the editor to write one.
    private func startFocus() {
        guard let session = model.status?.focusSessions?.first(where: { $0.endsAt == nil && $0.fromCalendar != true }) else { newSession = true; return }
        model.startSession(session.name)
    }
}

// MARK: - History: this week, all devices (SUITE-SPEC.md §9)

struct WeekAcrossDevicesCard: View {
    @ObservedObject var model: SettingsModel
    @StateObject private var store = SyncInfoStore()

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("This week, all devices").font(Theme.headline)
            if let info = store.info, info.enabled, !info.devices.isEmpty {
                let week = WeekAcrossDevices.build(info.devices, today: Self.dayKey(info.now))
                FlowRow(spacing: 24) {
                    stat(SuiteFormat.minutes(week.total.focusMinutes), "focus")
                    stat("\(week.total.blocked)", "blocked")
                    stat(SuiteFormat.minutes(week.total.limitedMinutes), "on limited apps")
                }
                ForEach(week.rows) { row in
                    HStack {
                        Text(row.name).lineLimit(1)
                        Spacer()
                        Text("\(SuiteFormat.minutes(row.total.focusMinutes)) focus, \(row.total.blocked) blocked, \(SuiteFormat.minutes(row.total.limitedMinutes)) limited")
                            .font(Theme.mono).foregroundColor(Theme.muted)
                    }
                }
            } else {
                Text("Set up sync to add up your devices.").foregroundColor(Theme.muted)
                Button("Set up sync") { model.section = .settings; model.settingsPage = .sync }
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: Theme.cardRadius).fill(Theme.surface))
        .overlay(RoundedRectangle(cornerRadius: Theme.cardRadius).stroke(Theme.line))
        .onAppear { store.start(model.daemon) }
        .onDisappear { store.stop() }
    }

    private func stat(_ value: String, _ label: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(value).font(Theme.headline).monospacedDigit()
            Text(label).font(Theme.caption).foregroundColor(Theme.muted)
        }
    }

    static func dayKey(_ date: Date) -> String {
        let parts = Calendar.current.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }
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
                Text("All devices").font(Theme.headline)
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
                if let error = info.lastError { Label(error, systemImage: "exclamationmark.triangle.fill").font(Theme.caption).foregroundColor(Theme.orange) }
            } else {
                HStack {
                    Text("Set up sync to see your phone and browsers here.").foregroundColor(Theme.muted)
                    Button("Set up sync...") { model.section = .settings; model.settingsPage = .sync }.buttonStyle(.link).fixedSize()
                }
            }
        }
        .padding(12)
        .background(RoundedRectangle(cornerRadius: Theme.cardRadius).fill(Theme.surface))
        .overlay(RoundedRectangle(cornerRadius: Theme.cardRadius).stroke(Theme.line))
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

    private var icon: String { SuiteIconName.device(device.kind) }

    private var healthColor: Color {
        switch device.protection {
        case "ok": return Theme.green
        case "off": return Theme.red
        default: return Theme.orange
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
            SuiteIconView(name: icon, size: 18, label: device.kind).frame(width: 20).foregroundColor(stale ? Theme.muted : Theme.text)
            VStack(alignment: .leading, spacing: 1) {
                Text(device.name + (isThisMac ? " (this Mac)" : "")).fontWeight(.medium).lineLimit(1)
                HStack(spacing: 6) {
                    // Each device's protection health, from its device file (SUITE-SPEC.md §10).
                    Circle().fill(stale ? Theme.muted : healthColor).frame(width: 7, height: 7).accessibilityHidden(true)
                    Text(DeviceHealth.label(device.protection)).font(Theme.caption).foregroundColor(stale ? Theme.muted : healthColor).lineLimit(1)
                    Text(device.app).font(Theme.caption).foregroundColor(Theme.muted).lineLimit(1)
                }
            }
            Spacer(minLength: 8)
            Text(state.0).foregroundColor(stale ? Theme.muted : state.1).lineLimit(1).fixedSize()
            Text(lastSeen).font(Theme.caption).foregroundColor(Theme.muted).frame(minWidth: 110, alignment: .trailing).fixedSize()
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(device.name)\(isThisMac ? ", this Mac" : ""): \(state.0). \(DeviceHealth.label(device.protection)). \(lastSeen)")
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
    /// Empty = a lock; otherwise one of this Mac's sessions, started everywhere.
    @State private var session = ""
    @State private var message = ""
    @State private var working = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Lock everywhere").font(Theme.headline).bold()
            HelpText(syncOn
                     ? "Locks this Mac and every device that syncs through your gist until the time below. It can't be ended early, on any device: deleting the file doesn't unlock."
                     : "Locks this Mac now. Sync isn't set up, so your other devices won't hear about it (Settings > Sync).")
            if let sessions = model.status?.focusSessions, !sessions.isEmpty {
                Picker("What", selection: $session) {
                    Text("A full lock").tag("")
                    ForEach(sessions) { Text("Focus session \"\($0.name)\" (\(SuiteFormat.minutes($0.minutes)))").tag($0.name) }
                }
                .fixedSize()
            }
            if session.isEmpty {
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
                .font(Theme.caption).foregroundColor(Theme.orange)
            } else {
                Text("Devices with a session of this name start it; the others lock until it ends.")
                    .font(Theme.caption).foregroundColor(Theme.muted)
            }
            if !message.isEmpty { Text(message).font(Theme.caption).foregroundColor(Theme.red) }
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
        model.daemon.command("lockEverywhere", body: ["minutes": String(minutes), "reason": reason, "session": session]) { result in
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
                Text("Focus sessions").font(Theme.headline)
                Spacer()
                if !sessions.isEmpty { Button("New session...") { newOpen = true }.fixedSize().disabled(model.status == nil) }
            }
            if sessions.isEmpty {
                Text("No focus sessions yet.").foregroundColor(Theme.muted)
                Button("Add session") { newOpen = true }.disabled(model.status == nil)
            }
            ForEach(sessions) { session in
                FlowRow(spacing: 8) {
                    Image(systemName: session.endsAt != nil ? "timer" : "play.circle")
                        .foregroundColor(session.endsAt != nil ? Theme.accent : Theme.muted)
                        .accessibilityHidden(true)
                    Text(session.name).fontWeight(.medium)
                    Text(SuiteFormat.minutes(session.minutes) + (session.strict ? ", strict" : "")).foregroundColor(Theme.muted)
                    if !session.blocks.isEmpty { Text("blocks " + session.blocks).font(Theme.caption).foregroundColor(Theme.muted).lineLimit(1) }
                    if let ends = session.endsAt {
                        Text("until " + clock(ends)).foregroundColor(Theme.accent)
                        if let pause = session.breakUntil, pause > now {
                            Text("on a break until " + clock(pause)).foregroundColor(Theme.orange)
                        } else if let next = session.nextBreak, next < ends {
                            Text("break at " + clock(next)).font(Theme.caption).foregroundColor(Theme.muted)
                        }
                        if session.fromCalendar == true {
                            Text("with its calendar event").font(Theme.caption).foregroundColor(Theme.muted)
                        }
                        if session.strict {
                            Text("can't be ended early").font(Theme.caption).foregroundColor(Theme.muted)
                        } else if session.endingEarly {
                            Text("ending early after your delay").font(Theme.caption).foregroundColor(Theme.orange)
                        } else {
                            Button("End early...") { end(session) }.controlSize(.small)
                        }
                        Button("Restart") { start(session) }.controlSize(.small)
                    } else if session.fromCalendar == true {
                        Text("starts with its calendar event").font(Theme.caption).foregroundColor(Theme.muted)
                    } else {
                        Button("Start") { start(session) }.controlSize(.small)
                            .accessibilityLabel("Start focus session \(session.name)")
                    }
                }
            }
        }
        .sheet(isPresented: $newOpen) { NewSessionSheet(model: model) }
    }

    private func start(_ session: FocusSessionView) {
        model.startSession(session.name)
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
        switch RuleParser.parseAll([line]).first {
        case .error(let message)?: return message
        case .elsewhere(let other)?: return other.label
        default: return nil
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("New focus session").font(Theme.headline).bold()
            TextField("Name (one word, like deep or study)", text: $name)
            MinutesField("Length (minutes)", value: $minutes, presets: [])
            TextField("Block (apps and websites, like app:Steam, reddit.com)", text: $blocks)
            Toggle("Strict: can't be ended early, and nothing that loosens can be started while it runs", isOn: $strict)
            GroupBox {
                VStack(alignment: .leading, spacing: 4) {
                    Text(line).font(Theme.mono).textSelection(.enabled)
                    if let problem = problem {
                        Label(problem, systemImage: "exclamationmark.triangle.fill").font(Theme.caption).foregroundColor(Theme.orange)
                    } else {
                        Text("Adding it is instant. Start it from Today whenever you like.").font(Theme.caption).foregroundColor(Theme.muted)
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
                Text("Streak").font(Theme.headline)
                FlowRow(spacing: 24) {
                    stat("\(streak.current)", streak.current == 1 ? "day without loosening" : "days without loosening")
                    stat("\(streak.best)", "best so far")
                    stat("\(streak.sessionsThisWeek)", streak.sessionsThisWeek == 1 ? "focus session this week" : "focus sessions this week")
                    stat(RuleParserFormat.minutes(Double(streak.sessionMinutesThisWeek)), "in focus sessions")
                }
                HelpText("A day counts when nothing was loosened on it. Starting a loosening doesn't break it; the day it goes through does, and cancelling it in time keeps your streak.")
                if let today = streak.today {
                    CleanDayMonth(today: today, since: streak.since ?? today, loosened: Set(streak.loosenedDays ?? []))
                        .padding(.top, 6)
                }
            }
        }
    }

    private func stat(_ value: String, _ label: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(value).font(Theme.title).monospacedDigit()
            Text(label).font(Theme.caption).foregroundColor(Theme.muted)
        }
    }
}

/// SUITE-SPEC.md §10: the clean-day calendar, a month grid: clean days in green, the others muted, today outlined.
struct CleanDayMonth: View {
    let today: String
    let since: String
    let loosened: Set<String>
    @State private var offset = 0          // months back from this one

    private var shown: (year: Int, month: Int) {
        let parts = today.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return (2026, 1) }
        let total = parts[0] * 12 + (parts[1] - 1) - offset
        return (total / 12, total % 12 + 1)
    }

    var body: some View {
        let (year, month) = shown
        let weeks = CleanDayCalendar.month(year: year, month: month, loosened: loosened, since: since, today: today)
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Button { offset += 1 } label: { Image(systemName: "chevron.left") }
                    .buttonStyle(.borderless).accessibilityLabel("Previous month")
                Text(CleanDayCalendar.title(year: year, month: month)).font(Theme.headline)
                Button { offset -= 1 } label: { Image(systemName: "chevron.right") }
                    .buttonStyle(.borderless).disabled(offset == 0).accessibilityLabel("Next month")
            }
            Grid(horizontalSpacing: 6, verticalSpacing: 6) {
                GridRow {
                    ForEach(["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"], id: \.self) { name in
                        Text(name).font(Theme.caption).foregroundColor(Theme.muted).frame(width: 30)
                    }
                }
                ForEach(Array(weeks.enumerated()), id: \.offset) { _, week in
                    GridRow {
                        ForEach(0..<7, id: \.self) { index in
                            if let day = week[index] { cell(day) } else { Color.clear.frame(width: 30, height: 30) }
                        }
                    }
                }
            }
            HStack(spacing: 14) {
                legend(Theme.green, "Clean")
                legend(Theme.muted.opacity(0.35), "Loosened or not counted")
            }
            .font(Theme.caption)
        }
    }

    private func cell(_ day: CleanDayCalendar.Day) -> some View {
        let clean = day.kind == .clean
        return Text("\(day.number)")
            .font(Theme.caption.monospacedDigit())
            .foregroundColor(clean ? Theme.surface : Theme.muted)        // surface on green reads in both themes
            .frame(width: 30, height: 30)
            .background(RoundedRectangle(cornerRadius: 8).fill(clean ? Theme.green : Theme.muted.opacity(0.12)))
            .overlay(RoundedRectangle(cornerRadius: 8).stroke(day.isToday ? Theme.accent : .clear, lineWidth: 2))
            .accessibilityElement()
            .accessibilityLabel("\(day.key): \(day.kind == .clean ? "clean" : day.kind == .loosened ? "loosened" : "not counted")\(day.isToday ? ", today" : "")")
    }

    private func legend(_ color: Color, _ text: String) -> some View {
        HStack(spacing: 4) {
            RoundedRectangle(cornerRadius: 3).fill(color).frame(width: 10, height: 10).accessibilityHidden(true)
            Text(text).foregroundColor(Theme.muted)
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
            HeaderSection("Sync with your other devices") {
                HelpText("Uses the same private GitHub gist and token as the browser extension and the Pixel app. Locks and longer delays arrive at once; anything looser waits out this Mac's own delay, and the gist can never end a lock.")
                if let info = store.info {
                    LabeledContent("Sync") {
                        Text(info.enabled ? (info.disablePending ? "on (turning off after your delay)" : "on") : "off")
                            .foregroundColor(info.enabled ? Theme.green : Theme.muted)
                    }
                    if let id = info.gistID { LabeledContent("Gist") { Text(id).textSelection(.enabled).font(Theme.mono) } }
                    if let last = info.lastSync { LabeledContent("Last synced") { Text(clock(last)) } }
                    if let device = info.deviceID { LabeledContent("This Mac in the gist") { Text(DeviceRecord.fileName(device)).font(Theme.mono) } }
                    if let error = info.lastError { Label(error, systemImage: "exclamationmark.triangle.fill").foregroundColor(Theme.orange).font(Theme.caption) }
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
                if !message.isEmpty { Text(message).font(Theme.caption).foregroundColor(Theme.orange) }
            }
            HeaderSection("Follow a shared rules file") {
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
            HeaderSection("Settings backup") {
                HelpText("Export saves your rules, delays and protected extensions to a file. Import only adds: it never removes or loosens anything, and a shorter delay in the file still waits. The AI key is not included.")
                FlowRow {
                    Button("Export settings...") { model.exportSettings() }.disabled(!reachable)
                    Button("Import settings...") { model.importSettings() }.disabled(!reachable)
                }
            }
            HeaderSection("Your rules as a shared file") {
                HelpText("focus-rules.json is the format the browser extension and the Pixel app read too.")
                FlowRow {
                    Button("Export focus-rules.json...") { model.onAction?("export") }.disabled(!reachable)
                    Button("Import focus-rules.json...") { model.onAction?("import-rules") }.disabled(!reachable)
                }
            }
            HeaderSection("Records") {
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
            HeaderSection("This Mac") {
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
            HeaderSection("Waiting changes") {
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
            HeaderSection("The delay") {
                WaitingBox(model: model, areas: [.rules])
                DelayBar(model: model, area: .rules, what: "removing a rule, or adding an allow, unblock or uncheck rule")
            }
            HeaderSection("More friction") {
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
            Text("Share rules").font(Theme.headline)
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
