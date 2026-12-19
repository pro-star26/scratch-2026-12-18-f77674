#if os(macOS)
import SwiftUI
import AppKit
import FocusLockCore

// MARK: - Window root

/// The window's one status bar, at the bottom (SUITE-SPEC.md §8). It shows, in this order: the service being
/// unreachable, the latest message (with at most one action, Undo or Cancel), or unsaved changes with Save. There are
/// no other toasts or notice bars.
struct SaveBar: View {
    @ObservedObject var model: SettingsModel

    static func shows(_ model: SettingsModel) -> Bool { model.status == nil || model.banner != nil || model.isDirty }

    var body: some View {
        HStack(spacing: 12) {
            if model.status == nil {
                Circle().fill(Theme.orange).frame(width: 8, height: 8)
                Text("Can't reach the background service, so locks and settings won't work.").foregroundColor(Theme.text)
                Spacer()
            } else if let banner = model.banner {
                Text(banner.text).foregroundColor(banner.isError ? Theme.red : Theme.text).lineLimit(2)
                Spacer()
                if let title = banner.actionTitle, let action = banner.action {
                    Button(title) { action(); model.banner = nil }
                }
            } else if model.isDirty {
                Text("Unsaved changes").foregroundColor(Theme.text)
                Spacer()
                Button("Revert") { model.revert() }
                Button("Save...") { model.save() }.keyboardShortcut(.defaultAction)
            }
        }
        .font(Theme.body)
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(Theme.surface)
    }
}

// MARK: - Small shared controls

/// An empty list (SUITE-SPEC.md §8): one sentence and one button that opens the matching editor. No templates.
struct EmptyState: View {
    let text: String
    let button: String?
    let action: () -> Void
    init(_ text: String, button: String?, action: @escaping () -> Void) {
        self.text = text; self.button = button; self.action = action
    }
    var body: some View {
        VStack(spacing: 10) {
            Text(text).foregroundColor(Theme.muted)
            if let button = button { Button(button, action: action) }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(20)
    }
}

struct MinutesField: View {
    let title: String
    @Binding var value: Int
    let presets: [Int]

    init(_ title: String, value: Binding<Int>, presets: [Int]) {
        self.title = title
        self._value = value
        self.presets = presets
    }

    var body: some View {
        // Wraps in a narrow window instead of squashing the title and the preset buttons.
        FlowRow(spacing: 8) {
            Text(title)
            TextField("", value: $value, format: .number)
                .multilineTextAlignment(.trailing)
                .frame(width: 70)
            ForEach(presets, id: \.self) { preset in
                Button(label(preset)) { value = preset }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
            }
        }
    }

    private func label(_ minutes: Int) -> String {
        minutes % 60 == 0 ? "\(minutes / 60)h" : "\(minutes)m"
    }
}

// MARK: - Countdowns for waiting changes

/// A small "Unprotecting in 04:32 [Cancel]" line shown on the row of the thing that is waiting.
struct PendingTag: View {
    @ObservedObject var model: SettingsModel
    let verb: String
    let change: PendingChange?

    var body: some View {
        if let change = change {
            HStack(spacing: 6) {
                Image(systemName: "clock").accessibilityHidden(true)
                Text(SuiteFormat.appliesIn(change.remaining))
                    .monospacedDigit()
                Button("Cancel") { model.cancelChange(change.id) }
                    .controlSize(.small)
            }
            .font(Theme.caption)
            .foregroundColor(Theme.orange)
        }
    }
}

/// All waiting changes of a tab, with live countdowns. Shows nothing when nothing is waiting.
struct WaitingBox: View {
    @ObservedObject var model: SettingsModel
    let areas: [LockArea]

    private var changes: [PendingChange] {
        (model.status?.pending ?? []).filter { change in
            guard let area = change.action.area else { return false }
            return areas.contains(area)
        }
    }

    var body: some View {
        if !changes.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                Text("Waiting for the delay")
                    .font(Theme.caption.weight(.semibold))
                    .foregroundColor(Theme.muted)
                ForEach(changes) { change in
                    HStack {
                        Image(systemName: "clock").accessibilityHidden(true)
                        Text(change.summary)
                        Spacer()
                        Text(SuiteFormat.appliesIn(change.remaining))
                            .monospacedDigit()
                            .foregroundColor(Theme.orange)
                        Button("Cancel") { model.cancelChange(change.id) }
                            .controlSize(.small)
                    }
                    .font(Theme.body)
                }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Theme.orange.opacity(0.08))
        }
    }
}

// MARK: - Paused items

/// One row of a "Paused" list: not enforced, Restore puts it back (instant), the trash deletes it
/// for good (instant). The trash needs a second tap within 3 seconds, like in the extension.
struct PausedRow: View {
    let title: String
    let subtitle: String?
    let onRestore: () -> Void
    let onDelete: () -> Void

    @State private var armed = false

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                if let subtitle = subtitle {
                    Text(subtitle).font(Theme.caption).foregroundColor(Theme.muted)
                }
            }
            Spacer()
            Button("Restore", action: onRestore)
                .help("Start blocking this again (instant)")
            Button(armed ? "Delete?" : "Delete") {
                if armed {
                    armed = false
                    onDelete()
                } else {
                    armed = true
                    DispatchQueue.main.asyncAfter(deadline: .now() + 3) { armed = false }
                }
            }
            .help("Delete permanently")
        }
    }
}

struct PausedBox<Content: View>: View {
    let content: Content
    init(@ViewBuilder content: () -> Content) { self.content = content() }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Paused - not blocking anything. Restore is instant.")
                .font(Theme.caption)
                .foregroundColor(Theme.muted)
            content
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.secondary.opacity(0.08))
    }
}

// MARK: - Per-tab delay

/// The delay setting every tab has (like the tabs of the Focus Filter Suite extension).
/// Looser changes in the tab wait this long; stricter ones are instant. 0 means no delay.
/// Raising it is instant; lowering it waits for the current delay.
struct DelayBar: View {
    @ObservedObject var model: SettingsModel
    let area: LockArea
    let what: String

    @State private var draftSeconds = 0
    @State private var loadedOnce = false

    private var reachable: Bool { model.status != nil }
    private var current: Int { Int((model.status?.delay(for: area) ?? 0).rounded()) }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            LabeledContent("Delay for \(what)") { Text(model.delayText(area)) }
            FlowRow(spacing: 8) {
                Text("New delay (seconds)")
                TextField("", value: $draftSeconds, format: .number)
                    .multilineTextAlignment(.trailing)
                    .frame(width: 80)
                ForEach([0, 60, 600, 3600], id: \.self) { preset in
                    Button(preset == 0 ? "None" : delayText(seconds: preset)) { draftSeconds = preset }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                }
                Button("Set delay") { model.setDelay(area, seconds: draftSeconds) }
                    .disabled(!reachable || draftSeconds < 0 || draftSeconds == current)
            }
            HelpText("Looser changes here (\(what)) wait this long before they happen. Stricter changes are always instant. A longer delay applies at once; a shorter one has to wait out the current delay first.")
        }
        .onAppear {
            if !loadedOnce { draftSeconds = current; loadedOnce = true }
        }
    }
}

// MARK: - Download guard

/// Its own categories and its own schedule, separate from the AI filter's rules for apps.
struct DownloadGuardEditor: View {
    @ObservedObject var model: SettingsModel
    @State private var enabled = false
    @State private var windows: [Schedule] = []
    @State private var newRule = ""
    @State private var editing: Schedule?
    @State private var loadedOnce = false

    private var reachable: Bool { model.status != nil }
    private var saved: DownloadGuardSettings { model.status?.downloadGuard ?? DownloadGuardSettings() }
    private var hasKey: Bool { model.status?.aiHasKey ?? false }
    private var changed: Bool {
        enabled != saved.enabled || windows != saved.windows
    }

    private func load() {
        guard !loadedOnce, model.status != nil else { return }
        enabled = saved.enabled
        windows = saved.windows
        loadedOnce = true
    }

    private func addRule() {
        let text = newRule.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        model.updateDownloadGuard(DownloadGuardUpdate(addRules: [text]))
        newRule = ""
    }

    /// The waiting "deactivate" for this category, if there is one.
    private func waitingDeactivation(_ rule: String) -> PendingChange? {
        model.pendingChange { action in
            if case .removeDownloadRule(let text) = action { return text.lowercased() == rule.lowercased() }
            return false
        }
    }

    private func describe(_ s: Schedule) -> String {
        ScheduleText.days(s.weekdays) + " " + ScheduleText.window(start: s.startMinute, end: s.endMinute)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Toggle("Check yt-dlp downloads", isOn: $enabled)
                .disabled(!hasKey && !saved.enabled)
            HelpText("When yt-dlp starts, Focus Filter Suite pauses it, looks the video up, and asks the AI whether it is in one of the categories below. If it is, the download is stopped; if not, it carries on. A download that can't be checked (no key, offline, a batch file, a search) is stopped. Only the video's title, channel and description are sent.")

            Text("Categories to block").font(Theme.caption.weight(.semibold))
            if saved.rules.isEmpty && saved.ghosts.isEmpty {
                Text("None yet. Add what you don't want to download, in plain words.")
                    .font(Theme.caption)
                    .foregroundColor(Theme.muted)
            }
            ForEach(saved.rules, id: \.self) { rule in
                HStack(spacing: 8) {
                    Image(systemName: "checkmark.circle.fill").foregroundColor(Theme.green).accessibilityLabel("Active")
                    Text(rule)
                    Spacer()
                    if let waiting = waitingDeactivation(rule) {
                        Text(SuiteFormat.appliesIn(waiting.remaining))
                            .font(Theme.caption)
                            .monospacedDigit()
                            .foregroundColor(Theme.orange)
                        Button("Keep") { model.cancelChange(waiting.id) }.controlSize(.small)
                    } else {
                        Button("Deactivate") {
                            model.updateDownloadGuard(DownloadGuardUpdate(deactivateRules: [rule]))
                        }
                        .controlSize(.small)
                        .disabled(!reachable)
                    }
                }
            }
            ForEach(saved.ghosts, id: \.self) { ghost in
                HStack(spacing: 8) {
                    Image(systemName: "circle.dashed").foregroundColor(Theme.muted).accessibilityHidden(true)
                    Text(ghost).foregroundColor(Theme.muted)
                    Text("not checked").font(Theme.caption).foregroundColor(Theme.muted)
                    Spacer()
                    Button("Activate") {
                        model.updateDownloadGuard(DownloadGuardUpdate(addRules: [ghost]))
                    }
                    .controlSize(.small)
                    .disabled(!reachable)
                    Button {
                        model.updateDownloadGuard(DownloadGuardUpdate(deleteGhosts: [ghost]))
                    } label: {
                        Image(systemName: "trash").accessibilityLabel("Delete")
                    }
                    .controlSize(.small)
                    .disabled(!reachable)
                }
            }
            HStack {
                TextField("Add a category, like \"gaming\" or \"celebrity gossip\"", text: $newRule)
                    .onSubmit(addRule)
                Button("Add", action: addRule)
                    .disabled(!reachable || newRule.trimmingCharacters(in: .whitespaces).isEmpty)
            }
            HelpText("Adding or re-activating a category is instant. Deactivating one waits the download delay, then it stays here greyed out so you can switch it back on. A deactivated category can be deleted.")

            Text("When it applies").font(Theme.caption.weight(.semibold))
            if windows.isEmpty {
                HelpText("All the time. Add a schedule to check downloads only at set times (that waits the download delay). It always applies during a lock.")
            }
            ForEach(Array(windows.enumerated()), id: \.element.id) { index, window in
                HStack(spacing: 6) {
                    Toggle("", isOn: Binding(
                        get: { window.enabled },
                        set: { windows[index].enabled = $0 }
                    ))
                    .labelsHidden()
                    .controlSize(.small)
                    Text(describe(window)).opacity(window.enabled ? 1 : 0.55)
                    Spacer()
                    Button("Edit") { editing = window }.controlSize(.small)
                    Button {
                        windows.remove(at: index)
                    } label: {
                        Image(systemName: "trash").accessibilityLabel("Delete")
                    }
                    .controlSize(.small)
                }
            }
            Button("Add a schedule...") {
                editing = Schedule(name: "Downloads", weekdays: Set(1...7), startMinute: 9 * 60, endMinute: 17 * 60, mode: .fullLock)
            }
            .controlSize(.small)

            HelpText("Switching it on or widening the schedule applies at once. Switching it off or narrowing the schedule waits the download guard delay (its own section below). Press Apply to save these two; categories above save as you click.")
            Button("Apply") {
                model.updateDownloadGuard(DownloadGuardUpdate(
                    enabled: enabled != saved.enabled ? enabled : nil,
                    windows: windows != saved.windows ? windows : nil))
            }
            .disabled(!reachable || !changed || (enabled && !hasKey && !saved.enabled))
        }
        .onAppear { load() }
        .onChange(of: model.status == nil) { _ in load() }
        .sheet(item: $editing) { schedule in
            ScheduleEditor(initial: schedule, isNew: !windows.contains(where: { $0.id == schedule.id })) { edited in
                var saved = edited
                saved.mode = .fullLock
                if let index = windows.firstIndex(where: { $0.id == saved.id }) {
                    windows[index] = saved
                } else {
                    windows.append(saved)
                }
            }
        }
    }
}

// MARK: - Delay reductions

/// How long shortening any delay waits (a percentage of that delay), and how long lowering that percentage waits.
struct ReductionEditor: View {
    @ObservedObject var model: SettingsModel
    @State private var percent = 100
    @State private var seconds = 3600
    @State private var loadedOnce = false

    private var reachable: Bool { model.status != nil }
    private var currentPercent: Int { model.status?.reductionPercent ?? 100 }
    private var currentSeconds: Int { model.status?.reductionDelay ?? 3600 }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            LabeledContent("Shortening a delay waits") { Text("\(currentPercent)% of that delay") }
            HStack {
                Text("Percentage (100 to 1000)")
                Spacer()
                TextField("", value: $percent, format: .number)
                    .multilineTextAlignment(.trailing)
                    .frame(width: 80)
                ForEach([100, 200, 500, 1000], id: \.self) { preset in
                    Button("\(preset)%") { percent = preset }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                }
            }
            HStack {
                Text("Delay for lowering the percentage (seconds)")
                Spacer()
                TextField("", value: $seconds, format: .number)
                    .multilineTextAlignment(.trailing)
                    .frame(width: 80)
            }
            HelpText("At 300%, shortening a 10 minute delay to 1 minute waits 30 minutes, and the old delay still applies meanwhile. Raising the percentage is instant. Lowering it, or shortening its own delay, waits that delay (now \(delayText(seconds: currentSeconds))) times the percentage,. It is not part of the settings export.")
            Button("Apply") {
                model.setDelayReduction(
                    percent: percent == currentPercent ? nil : percent,
                    delaySeconds: seconds == currentSeconds ? nil : seconds)
            }
            .disabled(!reachable || !(100...1000).contains(percent) || seconds < 0
                      || (percent == currentPercent && seconds == currentSeconds))
        }
        .onAppear {
            if !loadedOnce { percent = currentPercent; seconds = currentSeconds; loadedOnce = true }
        }
    }
}

// MARK: - Lock tab

struct LockSections: View {
    @ObservedObject var model: SettingsModel

    private var reachable: Bool { model.status != nil }
    private var isLocked: Bool { model.status?.isLocked ?? false }

    var body: some View {
        Group {
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    Text(model.statusHeadline)
                        .font(Theme.title)
                    if !model.statusDetail.isEmpty {
                        Text(model.statusDetail)
                            .foregroundColor(Theme.muted)
                    }
                }
                .padding(.vertical, 4)
            }

            HeaderSection("Waiting changes") {
                if let pending = model.status?.pending, !pending.isEmpty {
                    ForEach(pending) { change in
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(change.summary)
                                Text(SuiteFormat.appliesIn(change.remaining))
                                    .font(Theme.caption)
                                    .foregroundColor(Theme.muted)
                            }
                            Spacer()
                            Button("Cancel") { model.cancelChange(change.id) }
                        }
                    }
                } else {
                    Text("Nothing is waiting.")
                        .foregroundColor(Theme.muted)
                }
                HelpText("Anything that makes Focus Filter Suite stricter happens straight away. Anything that makes it looser (removing a schedule, app, website or protected extension, shortening the delay, uninstalling) waits for the delay of the tab it belongs to (set at the bottom of each tab, none by default). Cancelling a waiting change is instant.")
            }

            HeaderSection("Settings backup") {
                HelpText("Export saves your schedules, apps, websites, extensions, per-item schedules and delays to a file. Import adds what is in a file to what you already have: it never removes or changes anything. A shorter delay in the file still waits for its delay. The AI key and AI settings are not included.")
                FlowRow {
                    Button("Export settings...") { model.exportSettings() }
                        .disabled(!reachable)
                    Button("Import settings...") { model.importSettings() }
                        .disabled(!reachable)
                }
            }

            HeaderSection("Protection") {
                Toggle("Keep Focus Filter Suite's own files locked down all the time", isOn: Binding(
                    get: { model.status?.protectionOn ?? true },
                    set: { model.setProtection($0) }
                ))
                .disabled(!reachable)
                HelpText("On: its files can't be deleted or changed, even by an administrator, and a second service restarts it if stopped. That holds all the time, and always during a lock. Turning it on is instant. Turning it off is a looser change: it waits the longest delay of all the tabs (\(model.longestDelayText)). Removing Focus Filter Suite works the same way: ask below and it happens after that delay, if nothing is locked then.")
                Button("Show recent tamper events") { model.showEvents() }
                    .disabled(!reachable)
                Button("Uninstall Focus Filter Suite...") { model.uninstall() }
                    .disabled(!reachable || isLocked || model.status?.pendingUninstall != nil)
            }
        }
    }
}

struct LockTab: View {
    @ObservedObject var model: SettingsModel

    var body: some View {
        Form {
            LockSections(model: model)
        }
        .formStyle(.grouped)
    }
}

// MARK: - Schedules tab

struct SchedulesTab: View {
    @ObservedObject var model: SettingsModel
    @State private var editing: Schedule?

    var body: some View {
        VStack(spacing: 0) {
            if model.draft.schedules.isEmpty {
                EmptyState("No schedules yet.", button: "Add schedule") { editing = model.newSchedule() }
            } else {
                List {
                    ForEach(model.draft.schedules) { schedule in
                        ScheduleRow(schedule: schedule, model: model) {
                            editing = schedule
                        }
                    }
                }
            }
            Divider()
            HStack {
                Button {
                    editing = model.newSchedule()
                } label: {
                    Label("Add schedule", systemImage: "plus")
                }
                Spacer()
                Text("Schedules lock the apps and websites you chose. Press Save to apply changes.")
                    .font(Theme.caption)
                    .foregroundColor(Theme.muted)
            }
            .padding(12)
            Divider()
            WaitingBox(model: model, areas: [.schedules])
            DelayBar(model: model, area: .schedules, what: "removing or loosening a schedule")
                .padding(12)
        }
        .sheet(item: $editing) { schedule in
            ScheduleEditor(
                initial: schedule,
                isNew: !model.draft.schedules.contains(where: { $0.id == schedule.id })
            ) { edited in
                model.upsertSchedule(edited)
            }
        }
    }
}

/// The schedules list as sections, so the Rules tab can show it.
struct ScheduleSections: View {
    @ObservedObject var model: SettingsModel
    @State private var editing: Schedule?

    var body: some View {
        Group {
            HeaderSection("Schedules") {
                if model.draft.schedules.isEmpty {
                    Text("No schedules yet. Add a downtime window, like every night from 22:00 to 07:00, and Focus Filter Suite locks by itself.")
                        .foregroundColor(Theme.muted)
                }
                ForEach(model.draft.schedules) { schedule in
                    ScheduleRow(schedule: schedule, model: model) { editing = schedule }
                }
                HStack {
                    Button { editing = model.newSchedule() } label: { Label("Add schedule", systemImage: "plus") }
                    Spacer()
                    Text("Schedules lock the apps and websites you chose. Press Save to apply changes.")
                        .font(Theme.caption).foregroundColor(Theme.muted)
                }
                WaitingBox(model: model, areas: [.schedules])
                DelayBar(model: model, area: .schedules, what: "removing or loosening a schedule")
            }
        }
        .sheet(item: $editing) { schedule in
            ScheduleEditor(
                initial: schedule,
                isNew: !model.draft.schedules.contains(where: { $0.id == schedule.id })
            ) { edited in
                model.upsertSchedule(edited)
            }
        }
    }
}

struct ScheduleRow: View {
    let schedule: Schedule
    @ObservedObject var model: SettingsModel
    let onEdit: () -> Void

    private var summary: String {
        ScheduleText.days(schedule.weekdays) + "  |  " + ScheduleText.window(start: schedule.startMinute, end: schedule.endMinute)
    }

    var body: some View {
        HStack(spacing: 12) {
            Toggle("", isOn: Binding(
                get: { schedule.enabled },
                set: { model.setScheduleEnabled(schedule.id, $0) }
            ))
            .labelsHidden()

            VStack(alignment: .leading, spacing: 2) {
                Text(schedule.name)
                    .font(Theme.headline)
                Text(summary)
                    .font(Theme.body)
                    .foregroundColor(Theme.muted)
                PendingTag(model: model, verb: "Loosening", change: model.pendingChange { action in
                    switch action {
                    case .removeSchedule(let id): return id == schedule.id
                    case .replaceSchedule(let item): return item.id == schedule.id
                    default: return false
                    }
                })
            }
            Spacer()
            Button("Edit", action: onEdit)
            Button {
                model.removeSchedule(schedule.id)
            } label: {
                Image(systemName: "trash").accessibilityLabel("Delete")
            }
            .help("Delete schedule")
        }
        .padding(.vertical, 4)
        .opacity(schedule.enabled ? 1 : 0.55)
    }
}

struct ScheduleEditor: View {
    @Environment(\.dismiss) private var dismiss
    @State private var schedule: Schedule
    let isNew: Bool
    let onSave: (Schedule) -> Void

    init(initial: Schedule, isNew: Bool, onSave: @escaping (Schedule) -> Void) {
        _schedule = State(initialValue: initial)
        self.isNew = isNew
        self.onSave = onSave
    }

    private var valid: Bool {
        let named = !schedule.name.trimmingCharacters(in: .whitespaces).isEmpty
        return named && !schedule.weekdays.isEmpty && schedule.startMinute != schedule.endMinute
    }

    private func dayBinding(_ day: Int) -> Binding<Bool> {
        Binding(
            get: { schedule.weekdays.contains(day) },
            set: { isOn in
                if isOn {
                    _ = schedule.weekdays.insert(day)
                } else {
                    _ = schedule.weekdays.remove(day)
                }
            }
        )
    }

    private func timeBinding(_ keyPath: WritableKeyPath<Schedule, Int>) -> Binding<Date> {
        Binding(
            get: {
                let minute = schedule[keyPath: keyPath]
                return Calendar.current.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: Date()) ?? Date()
            },
            set: { date in
                let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
                schedule[keyPath: keyPath] = (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
            }
        )
    }

    var body: some View {
        VStack(spacing: 0) {
            Form {
                Section {
                    TextField("Name", text: $schedule.name)
                }
                HeaderSection("Days") {
                    HStack(spacing: 6) {
                        ForEach(ScheduleText.weekdayOrder, id: \.self) { day in
                            Toggle(ScheduleText.shortNames[day] ?? "", isOn: dayBinding(day))
                                .toggleStyle(.button)
                        }
                    }
                    HStack(spacing: 8) {
                        Button("Weekdays") { schedule.weekdays = Set([2, 3, 4, 5, 6]) }
                        Button("Weekends") { schedule.weekdays = Set([1, 7]) }
                        Button("Every day") { schedule.weekdays = Set(1...7) }
                    }
                    .controlSize(.small)
                }
                HeaderSection("Time") {
                    DatePicker("Start", selection: timeBinding(\.startMinute), displayedComponents: .hourAndMinute)
                    DatePicker("End", selection: timeBinding(\.endMinute), displayedComponents: .hourAndMinute)
                    if schedule.startMinute == schedule.endMinute {
                        Text("Start and end can't be the same time.")
                            .foregroundColor(Theme.red)
                    } else if schedule.endMinute < schedule.startMinute {
                        Text("This window runs overnight and ends the next morning.")
                            .foregroundColor(Theme.muted)
                    }
                    Text("Time zone: \(schedule.timeZoneID)")
                        .font(Theme.caption)
                        .foregroundColor(Theme.muted)
                }
            }
            .formStyle(.grouped)

            Divider()
            HStack {
                Spacer()
                Button("Cancel") { dismiss() }
                    .keyboardShortcut(.cancelAction)
                Button(isNew ? "Add" : "Done") {
                    onSave(schedule)
                    dismiss()
                }
                .keyboardShortcut(.defaultAction)
                .disabled(!valid)
            }
            .padding(12)
        }
        .frame(width: 460, height: 480)
    }
}

// MARK: - An item's own schedules (Apps and Extensions tabs)

/// The small "Schedules" block under an app, website or extension: its own time windows.
/// More blocking is instant; removing or loosening a window waits the tab's delay.
struct ItemWindowsSection: View {
    @ObservedObject var model: SettingsModel
    let kind: ItemKind
    let key: String

    @State private var editing: ItemWindow?

    private var windows: [ItemWindow] { model.itemWindows(kind, key) }

    private var note: String {
        switch kind {
        case .app, .website:
            return "Blocked during every lock. Add a schedule to also block it at set times."
        case .addon:
            return "Protected all the time. Add a schedule to protect it only at set times (that waits this tab's delay)."
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if windows.isEmpty {
                Text(note)
                    .font(Theme.caption)
                    .foregroundColor(Theme.muted)
            }
            ForEach(windows) { window in
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Toggle("", isOn: Binding(
                            get: { window.schedule.enabled },
                            set: { model.setItemWindowEnabled(window.id, $0) }
                        ))
                        .labelsHidden()
                        .controlSize(.small)
                        Text(ItemSchedules.describe(window))
                            .font(Theme.caption)
                            .opacity(window.schedule.enabled ? 1 : 0.55)
                        Spacer()
                        Button("Edit") { editing = window }
                            .controlSize(.small)
                        Button {
                            model.removeItemWindow(window.id)
                        } label: {
                            Image(systemName: "trash").accessibilityLabel("Delete")
                        }
                        .controlSize(.small)
                        .help("Delete this schedule")
                    }
                    PendingTag(model: model, verb: "Loosening", change: model.pendingChange { action in
                        switch action {
                        case .removeItemWindow(let other), .replaceItemWindow(let other): return other.id == window.id
                        default: return false
                        }
                    })
                }
            }
            PendingTag(model: model, verb: "Protecting only on a schedule", change: model.pendingChange { action in
                if case .addItemWindow(let other) = action { return other.kind == kind && other.key == key }
                return false
            })
            Button {
                editing = model.newItemWindow(kind, key)
            } label: {
                Label("Add schedule", systemImage: "calendar.badge.plus")
            }
            .controlSize(.small)
        }
        .sheet(item: $editing) { window in
            ScheduleEditor(
                initial: window.schedule,
                isNew: !model.draft.windows.contains(where: { $0.id == window.id })
            ) { edited in
                var saved = window
                saved.schedule = edited
                saved.schedule.mode = .blockList
                model.upsertItemWindow(saved)
            }
        }
    }
}

// MARK: - Apps tab

struct AppIcon: View {
    let bundleID: String?

    var body: some View {
        if let image = icon() {
            Image(nsImage: image)
                .resizable()
                .aspectRatio(contentMode: .fit)
        } else {
            Image(systemName: "app.dashed")
                .resizable()
                .aspectRatio(contentMode: .fit)
                .foregroundColor(Theme.muted)
        }
    }

    private func icon() -> NSImage? {
        guard let identifier = bundleID,
              let url = NSWorkspace.shared.urlForApplication(withBundleIdentifier: identifier) else { return nil }
        return NSWorkspace.shared.icon(forFile: url.path)
    }
}

struct AppsTab: View {
    @ObservedObject var model: SettingsModel

    private func subtitle(_ app: BlockedApp) -> String {
        if let identifier = app.bundleID { return identifier }
        if let script = app.scriptContains {
            return "Any command whose name or first words contain \"" + script + "\""
        }
        return "Any program whose name contains \"" + (app.nameContains ?? "") + "\""
    }

    var body: some View {
        VStack(spacing: 0) {
            if model.draft.blockedApps.isEmpty {
                EmptyState("No apps blocked yet.", button: "Add app") { model.chooseApps() }
            } else {
                List {
                    ForEach(model.draft.blockedApps, id: \.self) { app in
                        HStack(spacing: 10) {
                            AppIcon(bundleID: app.bundleID)
                                .frame(width: 28, height: 28)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(app.displayName)
                                    .font(Theme.headline)
                                Text(subtitle(app))
                                    .font(Theme.caption)
                                    .foregroundColor(Theme.muted)
                                PendingTag(model: model, verb: "Unblocking",
                                           change: model.pendingChange { $0 == .removeApp(app) })
                                ItemWindowsSection(model: model, kind: .app, key: app.scheduleKey)
                                    .padding(.top, 2)
                            }
                            Spacer()
                            Button {
                                model.removeApp(app)
                            } label: {
                                Image(systemName: "trash").accessibilityLabel("Delete")
                            }
                            .help("Remove from block list")
                        }
                        .padding(.vertical, 2)
                    }
                }
            }
            Divider()
            HStack {
                Button {
                    model.chooseApps()
                } label: {
                    Label("Add app...", systemImage: "plus")
                }
                Button("Add by name...") { model.addAppByName() }
                Button("Add script...") { model.addScriptRule() }
                    .help("Block a command-line tool or script, like yt-dlp")
                Spacer()
                HelpText("Blocked apps are closed within a second during a lock, and whenever one of their own schedules is open. Removing one waits for this tab's delay, then keeps it under Paused so you can restore it. Press Save to apply.")
            }
            .padding(12)
            Divider()
            if !model.draft.pausedApps.isEmpty {
                PausedBox {
                    ForEach(model.draft.pausedApps, id: \.self) { app in
                        PausedRow(title: app.displayName, subtitle: nil,
                                  onRestore: { model.restoreApp(app) },
                                  onDelete: { model.deletePausedApp(app) })
                    }
                }
                Divider()
            }
            WaitingBox(model: model, areas: [.apps])
            DelayBar(model: model, area: .apps, what: "unblocking an app")
                .padding(12)
        }
    }
}

// MARK: - Extensions tab (Firefox)

struct ExtensionsTab: View {
    @ObservedObject var model: SettingsModel
    @State private var addonID = ""
    @State private var name = ""
    @State private var source = ""
    @State private var pageURL = ""
    @State private var looking = false

    private var canAdd: Bool {
        let id = addonID.trimmingCharacters(in: .whitespaces)
        return !id.isEmpty && (!source.trimmingCharacters(in: .whitespaces).isEmpty || ChromiumPolicy.isChromiumID(id))
    }

    private func lookUp() {
        looking = true
        model.lookUpExtension(pageURL: pageURL) { found in
            looking = false
            guard let found = found else { return }
            addonID = found.id
            name = found.name
            source = found.source
            pageURL = ""
        }
    }

    private func add() {
        if model.addExtension(id: addonID, name: name, source: source) {
            addonID = ""
            name = ""
            source = ""
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            BrowserStatusList(health: model.health)
                .padding(12)
            Divider()
            VStack(alignment: .leading, spacing: 8) {
                Text("Keep a browser extension installed")
                    .font(Theme.headline)
                HStack {
                    TextField("Paste the add-on's page address (addons.mozilla.org, the Chrome Web Store or Edge Add-ons)", text: $pageURL)
                    Button(looking ? "Looking..." : "Look up", action: lookUp)
                        .disabled(pageURL.trimmingCharacters(in: .whitespaces).isEmpty || looking)
                }
                Text("That fills in the ID, name and install address below. Or type them in yourself.")
                    .font(Theme.caption).foregroundColor(Theme.muted)
                TextField("Add-on ID (Firefox: name@example.com) or Chrome extension ID (32 letters)", text: $addonID)
                TextField("Name (optional)", text: $name)
                HStack {
                    TextField("Address of the signed .xpi, or choose the file", text: $source)
                    Button("Choose file...") {
                        if let path = model.chooseXPI() { source = path }
                    }
                }
                HStack {
                    Spacer()
                    Button("Protect extension", action: add)
                        .disabled(!canAdd)
                }
            }
            .padding(12)

            Divider()
            VStack(alignment: .leading, spacing: 6) {
                Toggle("Close the browser if a protected extension stops checking in", isOn: Binding(
                    get: { model.status?.heartbeatGuardOn ?? true },
                    set: { model.setHeartbeatGuard($0) }
                ))
                .disabled(model.status == nil)
                HelpText("Only for extensions built to check in with Focus Filter Suite; a browser silent for about 90 seconds is closed. Firefox is watched from the start; Chrome, Edge and the others each once their own extension has checked in once. Switching this on is instant; switching it off waits this page's delay.")
            }
            .padding(12)
            Divider()
            if model.draft.protectedExtensions.isEmpty {
                EmptyState("No protected extensions yet.", button: nil) {}
            } else {
                List {
                    ForEach(model.draft.protectedExtensions) { item in
                        HStack {
                            Image(systemName: "puzzlepiece.extension")
                                .foregroundColor(Theme.muted)
                                .accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(item.name)
                                Text(item.id)
                                    .font(Theme.caption)
                                    .foregroundColor(Theme.muted)
                                PendingTag(model: model, verb: "Unprotecting",
                                           change: model.pendingChange { $0 == .removeExtension(item.id) })
                                ItemWindowsSection(model: model, kind: .addon, key: item.id)
                                    .padding(.top, 2)
                            }
                            Spacer()
                            Button {
                                model.removeExtension(item.id)
                            } label: {
                                Image(systemName: "trash").accessibilityLabel("Delete")
                            }
                            .help("Stop protecting this extension")
                        }
                    }
                }
            }
            Divider()
            HelpText("Firefox is told to install these itself, so they can't be removed or disabled. If one still goes missing, or isn't allowed in private windows, Firefox is closed until it is back. Firefox only installs signed extensions, so use a file signed on addons.mozilla.org. Adding one is instant; removing one waits for this tab's delay. With no schedule an extension is protected all the time; with schedules, only while one is open (and during any lock). Press Save to apply.")
                .padding(10)
            Divider()
            if !model.draft.pausedExtensions.isEmpty {
                PausedBox {
                    ForEach(model.draft.pausedExtensions) { item in
                        PausedRow(title: item.name, subtitle: item.id,
                                  onRestore: { model.restoreExtension(item) },
                                  onDelete: { model.deletePausedExtension(item) })
                    }
                }
                Divider()
            }
            WaitingBox(model: model, areas: [.extensions])
            DelayBar(model: model, area: .extensions, what: "unprotecting an extension")
                .padding(12)
        }
    }
}

/// Chrome, Edge and Firefox (SUITE-SPEC.md §10): each is protected only while its extension is installed and answering.
struct BrowserStatusList: View {
    let health: ProtectionHealth?

    private func color(_ state: BrowserCheck.State) -> Color {
        switch state {
        case .protected, .guarded: return Theme.green
        case .notAnswering: return Theme.red
        case .notWatchedYet, .noExtension: return Theme.orange
        case .notInstalled: return Theme.muted
        }
    }

    private func word(_ state: BrowserCheck.State) -> String {
        switch state {
        case .protected, .guarded: return "Protected"
        case .notAnswering: return "Closing"
        case .notWatchedYet, .noExtension: return "Not protected"
        case .notInstalled: return "Not installed"
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Browsers on this Mac").font(Theme.headline)
            if let browsers = health?.browsers, !browsers.isEmpty {
                ForEach(browsers) { browser in
                    let state = browser.state
                    HStack(alignment: .top, spacing: 10) {
                        SuiteIconView(name: browser.family.flatMap(HeartbeatFamily.init(rawValue:)).map(SuiteIconName.device) ?? "device-chrome", size: 18)
                            .foregroundColor(Theme.text)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(browser.name).fontWeight(.medium)
                            Text(BrowserCheck.detail(browser)).font(Theme.caption).foregroundColor(Theme.muted)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        Spacer()
                        Text(word(state)).foregroundColor(color(state)).fixedSize()
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel("\(browser.name): \(word(state)). \(BrowserCheck.detail(browser))")
                }
            } else {
                Text("The background service isn't answering, so the browsers can't be checked.").foregroundColor(Theme.muted)
            }
            HelpText("A browser counts as protected only while its extension answers. Chrome and Edge are guarded once their extension has answered once on this Mac (that proves the browser takes the Mac's policy); from then on, opening one without the extension answering closes it after about 90 seconds. Firefox is guarded from the start.")
        }
    }
}

// MARK: - Curfew tab

struct CurfewTab: View {
    @ObservedObject var model: SettingsModel
    @State private var enabled = false
    @State private var startMinute = 22 * 60
    @State private var endMinute = 6 * 60
    @State private var blocksLoosening = true
    @State private var pausesDelays = true
    @State private var loadedOnce = false

    private var reachable: Bool { model.status != nil }
    private var saved: CurfewSettings { model.status?.curfew ?? CurfewSettings() }

    private func timeBinding(_ value: Binding<Int>) -> Binding<Date> {
        Binding(
            get: {
                Calendar.current.date(bySettingHour: value.wrappedValue / 60, minute: value.wrappedValue % 60, second: 0, of: Date()) ?? Date()
            },
            set: { date in
                let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
                value.wrappedValue = (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
            }
        )
    }

    private func curfewActiveText(_ ends: TimeInterval) -> String {
        var parts: [String] = []
        if saved.blocksLoosening { parts.append("nothing that loosens Focus Filter Suite can be started") }
        if saved.pausesDelays { parts.append("waiting delays are paused") }
        if parts.isEmpty { return "Both curfew rules are switched off. Curfew hours end in \(OverlayController.format(ends))." }
        let joined = parts.joined(separator: " and ")
        let sentence = String(joined.prefix(1)).uppercased() + String(joined.dropFirst())
        return "\(sentence) for another \(OverlayController.format(ends))."
    }

    private var changed: Bool {
        enabled != saved.enabled || startMinute != saved.startMinute || endMinute != saved.endMinute
            || blocksLoosening != saved.blocksLoosening || pausesDelays != saved.pausesDelays
    }

    var body: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    if let ends = model.status?.curfewEndsIn {
                        Text("Curfew is on").font(Theme.title)
                        Text(curfewActiveText(ends))
                            .foregroundColor(Theme.muted)
                    } else if saved.enabled {
                        Text("Curfew is set, not active right now").font(Theme.title)
                        Text(ScheduleText.window(start: saved.startMinute, end: saved.endMinute))
                            .foregroundColor(Theme.muted)
                    } else {
                        Text("Curfew is off").font(Theme.title)
                    }
                }
                .padding(.vertical, 4)
            }

            HeaderSection("Curfew hours") {
                Toggle("Curfew on", isOn: $enabled)
                DatePicker("From", selection: timeBinding($startMinute), displayedComponents: .hourAndMinute)
                DatePicker("Until", selection: timeBinding($endMinute), displayedComponents: .hourAndMinute)
                if startMinute == endMinute {
                    Text("Start and end can't be the same time.").foregroundColor(Theme.red)
                }
                Toggle("Block starting looser changes during these hours", isOn: $blocksLoosening)
                Toggle("Pause waiting delays during these hours", isOn: $pausesDelays)
                HelpText("Block starting: during these hours nothing that loosens Focus Filter Suite can be started; stricter changes still work. That covers removing a schedule, app, website or extension, loosening a schedule, shortening any delay and uninstalling. Pause delays: a change that is already waiting stops counting down during these hours and carries on afterwards (nothing is lost). Turning the curfew on, widening it or switching a toggle on is instant. Turning it off, narrowing it or switching a toggle off waits the delay below, and can be started at any time.")
                Button("Apply") {
                    model.setCurfew(CurfewSettings(enabled: enabled, startMinute: startMinute, endMinute: endMinute, timeZoneID: saved.timeZoneID,
                                               blocksLoosening: blocksLoosening, pausesDelays: pausesDelays))
                }
                .disabled(!reachable || !changed || startMinute == endMinute)
            }

            HeaderSection("Delay") {
                WaitingBox(model: model, areas: [.curfew])
                DelayBar(model: model, area: .curfew, what: "turning off or narrowing the curfew")
            }
        }
        .formStyle(.grouped)
        .onAppear {
            if !loadedOnce, model.status != nil {
                enabled = saved.enabled
                startMinute = saved.startMinute
                endMinute = saved.endMinute
                blocksLoosening = saved.blocksLoosening
                pausesDelays = saved.pausesDelays
                loadedOnce = true
            }
        }
        .onChange(of: model.status == nil) { _ in
            if !loadedOnce, model.status != nil {
                enabled = saved.enabled
                startMinute = saved.startMinute
                endMinute = saved.endMinute
                loadedOnce = true
            }
        }
    }
}
// MARK: - AI tab

struct AITab: View {
    @ObservedObject var model: SettingsModel
    @State private var keyText = ""
    @State private var criteria = AISettings.defaultCriteria
    @State private var enabled = false
    @State private var loadedOnce = false
    @State private var showAllowed = false

    private var status: EngineStatus? { model.status }
    private var reachable: Bool { status != nil }
    private var saved: AISettings { status?.ai ?? AISettings() }
    private var hasKey: Bool { status?.aiHasKey ?? false }
    private var criteriaChanged: Bool {
        criteria.trimmingCharacters(in: .whitespacesAndNewlines) != saved.criteria || enabled != saved.enabled
    }

    private var blockedApps: [AIAppView] {
        model.aiApps.filter { $0.status == .blocked || $0.status == .blockedUnchecked || $0.status == .approved }
    }
    private var otherApps: [AIAppView] {
        model.aiApps.filter { !($0.status == .blocked || $0.status == .blockedUnchecked || $0.status == .approved) }
    }

    private func load() {
        guard !loadedOnce, let s = status else { return }
        criteria = s.ai.criteria
        enabled = s.ai.enabled
        loadedOnce = true
    }

    private func badge(_ app: AIAppView) -> String {
        switch app.status {
        case .blocked: return "Blocked"
        case .blockedUnchecked: return "Blocked (not checked)"
        case .approved: return "Allowed by you"
        case .allowed: return "OK"
        case .checking: return "Checking"
        case .exempt: return "System"
        }
    }

    var body: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    Text(saved.enabled ? "AI filter is on" : "AI filter is off")
                        .font(Theme.title)
                    if saved.enabled, let s = status {
                        Text("\(s.aiJudged) of \(s.aiTotal) apps checked - \(s.aiBlockedCount) blocked")
                            .foregroundColor(Theme.muted)
                        if let problem = s.aiProblem {
                            Text(problem + " Apps that aren't checked get blocked after 90 seconds, and are checked again as soon as the AI answers.")
                                .foregroundColor(Theme.orange)
                                .font(Theme.body)
                        }
                    } else {
                        HelpText("Claude judges every installed app against your rules. Apps it blocks stay blocked until you allow them, which waits the delay below.")
                    }
                }
                .padding(.vertical, 4)
            }

            HeaderSection("API key") {
                HStack {
                    SecureField(hasKey ? "A key is saved. Paste a new one to replace it" : "Anthropic API key (sk-ant-...)", text: $keyText)
                    Button("Save key") {
                        model.saveAIKey(keyText)
                        keyText = ""
                    }
                    .disabled(!reachable || keyText.trimmingCharacters(in: .whitespaces).isEmpty)
                }
                if hasKey {
                    Button("Remove key...") { model.saveAIKey("") }
                        .disabled(!reachable)
                }
                HelpText("The key is kept only by the background service, which is the only thing that talks to the AI. Saving a key is instant. Removing it also turns the filter off, so it waits the delay. Only each app's name, bundle ID and category are sent, never your files.")
            }

            HeaderSection("What should be blocked") {
                Toggle("Turn the AI filter on", isOn: $enabled)
                    .disabled(!hasKey && !saved.enabled)
                TextEditor(text: $criteria)
                    .font(Theme.body)
                    .frame(minHeight: 110)
                HelpText("Adding to the end of the text is stricter, so it applies at once. Rewriting it, or turning the filter off, waits the delay. Changed rules make every app get judged again. Without a key the filter can't be turned on.")
                Button("Apply") {
                    model.configureAI(enabled: enabled, criteria: criteria)
                }
                .disabled(!reachable || !criteriaChanged || (enabled && !hasKey))
            }

            HeaderSection("Apps the AI blocked") {
                if blockedApps.isEmpty {
                    Text(saved.enabled ? "Nothing blocked right now." : "Turn the filter on to see results.")
                        .foregroundColor(Theme.muted)
                }
                ForEach(blockedApps) { app in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(app.name)
                            Text(app.reason.isEmpty ? badge(app) : badge(app) + " - " + app.reason)
                                .font(Theme.caption)
                                .foregroundColor(Theme.muted)
                        }
                        Spacer()
                        if app.status == .approved {
                            Button("Block again") { model.blockAIAppAgain(app.key) }
                        } else if app.approvalWaiting {
                            Button("Cancel") { model.blockAIAppAgain(app.key) }
                            Text("Allowing...").font(Theme.caption).foregroundColor(Theme.muted)
                        } else {
                            Button("Allow...") { model.approveAIApp(app.key) }
                                .help("Starts the delay; the app is allowed when it ends")
                        }
                    }
                }
            }

            Section {
                DisclosureGroup("Other apps (\(otherApps.count))", isExpanded: $showAllowed) {
                    ForEach(otherApps) { app in
                        HStack {
                            Text(app.name)
                            Spacer()
                            Text(badge(app)).font(Theme.caption).foregroundColor(Theme.muted)
                        }
                    }
                }
            }

            HeaderSection("Download guard (yt-dlp)") {
                DownloadGuardEditor(model: model)
            }

            HeaderSection("Download guard delay") {
                WaitingBox(model: model, areas: [.downloads])
                DelayBar(model: model, area: .downloads, what: "removing a download category, switching the download guard off, or narrowing when it applies")
            }

            HeaderSection("AI delay") {
                WaitingBox(model: model, areas: [.ai])
                DelayBar(model: model, area: .ai, what: "allowing an app, rewriting the rules, or turning the AI off")
            }
        }
        .formStyle(.grouped)
        .onAppear { load() }
        .onChange(of: model.status == nil) { _ in load() }
    }
}
#endif
