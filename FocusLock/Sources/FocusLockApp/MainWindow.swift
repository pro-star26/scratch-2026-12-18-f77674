#if os(macOS)
import SwiftUI
import AppKit
import FocusLockCore

// MARK: - The pages of the main window

enum AppSection: String, CaseIterable, Codable, Identifiable {
    // The suite's five tabs, in this order, on every app (SUITE-SPEC.md §2). The old Sharing page now lives in
    // Protection > Partner and Settings > Sync.
    case today, rules, protection, history, settings

    var id: String { rawValue }

    var title: String {
        switch self {
        case .today: return "Today"
        case .rules: return "Rules"
        case .protection: return "Protection"
        case .history: return "History"
        case .settings: return "Settings"
        }
    }

    var icon: String {
        switch self {
        case .today: return "sun.max"
        case .rules: return "text.badge.checkmark"
        case .protection: return "checkmark.shield"
        case .history: return "clock.arrow.circlepath"
        case .settings: return "gearshape"
        }
    }

    /// What the page is for, in plain words (shown when arranging the sidebar).
    var blurb: String {
        switch self {
        case .today: return "Your devices, what is blocked now and what is waiting."
        case .rules: return "What is blocked, limited or locked, and when."
        case .protection: return "Checks, this Mac, browsers and your partner."
        case .history: return "Changes with undo, streaks and stats."
        case .settings: return "Look, sync, AI, data and help."
        }
    }
}

/// The order of the sidebar and which pages are shown. Kept on this Mac only (it is just how the window looks).
final class SidebarLayout: ObservableObject {
    @Published private(set) var order: [AppSection]
    @Published private(set) var hidden: Set<AppSection>

    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        let saved = (defaults.stringArray(forKey: "sidebarOrder") ?? []).compactMap { AppSection(rawValue: $0) }
        var result: [AppSection] = []
        for item in saved where !result.contains(item) { result.append(item) }
        for item in AppSection.allCases where !result.contains(item) { result.append(item) }   // pages added later
        order = result
        hidden = Set((defaults.stringArray(forKey: "sidebarHidden") ?? []).compactMap { AppSection(rawValue: $0) }).subtracting([.settings])
    }

    var visible: [AppSection] { order.filter { !hidden.contains($0) } }

    func moveVisible(from source: IndexSet, to destination: Int) {
        var shown = visible
        shown.move(fromOffsets: source, toOffset: destination)
        order = shown + order.filter { hidden.contains($0) }
        save()
    }

    func move(_ section: AppSection, by offset: Int) {
        guard let index = order.firstIndex(of: section) else { return }
        let target = index + offset
        guard target >= 0, target < order.count else { return }
        order.swapAt(index, target)
        save()
    }

    /// Settings can't be hidden, so there is always a way back to this screen.
    func setShown(_ section: AppSection, _ shown: Bool) {
        if shown { hidden.remove(section) } else if section != .settings { hidden.insert(section) }
        save()
    }

    func reset() {
        order = AppSection.allCases
        hidden = []
        save()
    }

    private func save() {
        defaults.set(order.map { $0.rawValue }, forKey: "sidebarOrder")
        defaults.set(hidden.map { $0.rawValue }.sorted(), forKey: "sidebarHidden")
    }
}

// MARK: - Window root

struct SettingsView: View {
    /// Small enough for a 13-inch screen next to another window; every row below wraps instead of squashing.
    static let minimumSize = CGSize(width: 760, height: 520)
    @ObservedObject var model: SettingsModel
    @StateObject private var layout = SidebarLayout()

    private var problemCount: Int {
        HealthChecks.rows(status: model.status, health: model.health, accessibility: model.accessibilityOK, extensionsConfigured: !model.saved.protectedExtensions.isEmpty)
            .filter { $0.level != .good }.count
    }

    var body: some View {
        HStack(spacing: 0) {
            // Plain buttons, not list selection: selection on a sidebar list can swallow clicks in this window.
            List {
                ForEach(layout.visible) { section in
                    Button { model.section = section } label: {
                        HStack {
                            Label(section.title, systemImage: section.icon)
                            Spacer()
                            if badge(for: section) > 0 {
                                Text("\(badge(for: section))")
                                    .font(.caption2).bold()
                                    .padding(.horizontal, 6).padding(.vertical, 1)
                                    .background(Capsule().fill(Theme.orange.opacity(0.85)))
                                    .foregroundColor(.white)
                            }
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .padding(.vertical, 2)
                    .listRowBackground(model.section == section ? Theme.accent.opacity(0.22) : Color.clear)
                }
                .onMove { layout.moveVisible(from: $0, to: $1) }
            }
            .listStyle(.sidebar)
            .frame(width: 190)

            Divider()

            VStack(spacing: 0) {
                if model.status == nil { OfflineBanner() }
                if model.section != .today { PendingStrip(model: model, compact: true) }
                content
                if model.isDirty || model.banner != nil {
                    Divider()
                    SaveBar(model: model)
                }
            }
        }
        .frame(minWidth: SettingsView.minimumSize.width, minHeight: SettingsView.minimumSize.height)
        .tint(Theme.accent)
        .accentColor(Theme.accent)
        .onAppear { model.refreshHealth(force: true) }
    }

    private func badge(for section: AppSection) -> Int {
        switch section {
        case .today: return model.status?.pending.count ?? 0
        case .protection: return problemCount
        default: return 0
        }
    }

    /// The rules page keeps its half-written text when you look at another page and come back.
    private var content: some View {
        ZStack {
            RulesTab(model: model)
                .opacity(model.section == .rules ? 1 : 0)
                .allowsHitTesting(model.section == .rules)
            if model.section != .rules { other }
        }
    }

    @ViewBuilder private var other: some View {
        switch model.section {
        case .today: TodayView(model: model)
        case .rules: EmptyView()
        case .protection: ProtectionView(model: model)
        case .history: HistorySection(model: model)
        case .settings: SettingsSection(model: model, layout: layout)
        }
    }
}

// MARK: - Pending changes

/// Everything that is waiting for its delay, with a live countdown and a Cancel button.
struct PendingStrip: View {
    @ObservedObject var model: SettingsModel
    let compact: Bool

    private var waiting: [PendingChange] { model.status?.pending ?? [] }

    var body: some View {
        if !waiting.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                if !compact {
                    Text("Waiting to take effect").font(.headline)
                    HelpText("Loosening anything waits out the delay you set. Until then the old rule still applies, and you can cancel at any time.")
                }
                ForEach(compact ? Array(waiting.prefix(2)) : waiting) { change in
                    HStack(spacing: 8) {
                        Image(systemName: change.awaitingPartner == true ? "person.badge.key" : "clock")
                            .fixedSize()
                            .foregroundColor(Theme.orange)
                        Text(change.summary).lineLimit(1)
                        Spacer()
                        if change.awaitingPartner == true {
                            Text("waiting for your partner").foregroundColor(Theme.orange)
                        } else {
                            Text(OverlayController.format(change.remaining)).monospacedDigit().foregroundColor(Theme.orange)
                        }
                        Button("Cancel") { model.cancelChange(change.id) }.controlSize(.small).fixedSize()
                    }
                    .font(compact ? .caption : .callout)
                }
                if compact && waiting.count > 2 {
                    Button("and \(waiting.count - 2) more...") { model.section = .today }
                        .buttonStyle(.link).font(.caption)
                }
            }
            .padding(compact ? 8 : 12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Theme.orange.opacity(0.12))
            .cornerRadius(compact ? 0 : 8)
        }
    }
}

// MARK: - Today

struct TodayView: View {
    @ObservedObject var model: SettingsModel
    @AppStorage("setupChecklistHidden") private var checklistHidden = false
    @StateObject private var order = SectionOrder("today", [("devices", "All devices"), ("status", "Status"), ("local", "Local model warning"), ("setup", "Getting started"), ("waiting", "Waiting to take effect"), ("sessions", "Focus sessions"), ("protection", "Protection"), ("checked", "Who checked"), ("quick", "Quick actions")])

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                ForEach(order.ids, id: \.self) { id in section(id) }
                ArrangeButton(order: order)
            }
            .padding(20)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder private func section(_ id: String) -> some View {
        switch id {
        case "devices":
            DevicesCard(model: model)
        case "sessions":
            FocusSessionsCard(model: model)
        case "status":
            VStack(alignment: .leading, spacing: 4) {
                Text(model.statusHeadline).font(.title2).bold()
                if !model.statusDetail.isEmpty {
                    Text(model.statusDetail).font(.callout).foregroundColor(Theme.muted)
                }
            }
        case "local":
            LocalModelWarning(model: model)
        case "setup":
            if !checklistHidden && !SetupSteps.requiredDone(model) {
                SetupChecklist(model: model, hide: { checklistHidden = true })
            }
        case "waiting":
            PendingStrip(model: model, compact: false)
        case "protection":
            HealthSummary(model: model)
        case "checked":
            AIAnswersCard(model: model)
        case "quick":
            VStack(alignment: .leading, spacing: 8) {
                Text("Quick actions").font(.headline)
                FlowRow {
                    Button("New rule...") { model.section = .rules; model.showNewRule = true }
                    Button("Cover part of an app...") { model.onPickElement?() }
                    Button("Weekly report...") { model.onShowReport?() }
                    Button("Why was this blocked?...") { model.onShowBlockLog?() }
                }
                .disabled(model.status == nil)
            }
        default:
            EmptyView()
        }
    }
}

/// The few things on the health panel that need attention, with a way to the full list.
struct HealthSummary: View {
    @ObservedObject var model: SettingsModel

    var body: some View {
        let rows = HealthChecks.rows(status: model.status, health: model.health, accessibility: model.accessibilityOK, extensionsConfigured: !model.saved.protectedExtensions.isEmpty)
        let attention = rows.filter { $0.level != .good }
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Protection").font(.headline)
                Spacer()
                Button("See everything") { model.section = .protection; model.protectionPage = .checks }.buttonStyle(.link).fixedSize()
            }
            if attention.isEmpty {
                Label("Everything is switched on and working.", systemImage: "checkmark.circle.fill").foregroundColor(Theme.green)
            } else {
                ForEach(attention) { row in HealthRowView(model: model, row: row) }
            }
        }
    }
}

struct HealthRowView: View {
    @ObservedObject var model: SettingsModel
    let row: HealthRow

    private var color: Color {
        switch row.level {
        case .good: return Theme.green
        case .warning: return Theme.orange
        case .problem: return Theme.red
        }
    }

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: row.level == .good ? "checkmark.circle.fill" : (row.level == .warning ? "exclamationmark.triangle.fill" : "xmark.octagon.fill"))
                .foregroundColor(color)
            VStack(alignment: .leading, spacing: 2) {
                Text(row.title).fontWeight(.medium)
                Text(row.detail).font(.caption).foregroundColor(Theme.muted).fixedSize(horizontal: false, vertical: true)
            }
            Spacer()
            if let target = row.fixSection.flatMap({ AppSection(rawValue: $0) }), let label = row.fixLabel {
                Button(label) {
                    if row.id == "access" { AX.openSettings() } else {
                        model.section = target
                        if label == "Browsers" { model.protectionPage = .browsers }
                    }
                }.controlSize(.small).fixedSize()
            }
        }
    }
}

// MARK: - Setup checklist (only until it is done)

enum SetupSteps {
    static func serviceRunning(_ model: SettingsModel) -> Bool { model.status != nil }
    static func hasDelay(_ model: SettingsModel) -> Bool { (model.status?.longestDelay ?? 0) > 0 }
    static func hasRule(_ model: SettingsModel) -> Bool { !(model.status?.rules.lines ?? []).isEmpty }
    /// The checklist disappears by itself once these three are done.
    static func requiredDone(_ model: SettingsModel) -> Bool {
        serviceRunning(model) && hasDelay(model) && hasRule(model)
    }
}

struct SetupChecklist: View {
    @ObservedObject var model: SettingsModel
    let hide: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Getting started").font(.headline)
                Spacer()
                Button("Hide") { hide() }.buttonStyle(.link)
            }
            HelpText("Focus Filter Suite makes it slow to undo your own rules: making things stricter is instant, but loosening them waits out a delay you choose. This list goes away when the first three are done.")
            item("The background service is running", done: SetupSteps.serviceRunning(model),
                 help: "It does the blocking, so closing this window changes nothing. If this stays unticked, run scripts/install-dev.sh.",
                 button: nil)
            item("Choose how long loosening waits", done: SetupSteps.hasDelay(model),
                 help: "With no wait, everything can be undone instantly and Focus Filter Suite is only a suggestion.",
                 button: ("Set it", { model.section = .rules }))
            item("Add your first rule", done: SetupSteps.hasRule(model),
                 help: "Pick a website or app to block. You can also bring your list across from the browser extension.",
                 button: ("New rule...", { model.section = .rules; model.showNewRule = true }))
            Label("Blocked apps are quit without asking (and force-quit after three seconds), so unsaved work in them is lost. Save first, or block them only for times you are not working.", systemImage: "exclamationmark.triangle.fill")
                .font(.caption).foregroundColor(Theme.orange).fixedSize(horizontal: false, vertical: true)
            Text("Also worth doing").font(.subheadline).foregroundColor(Theme.muted).padding(.top, 4)
            item("Keep the browser extension installed", done: !model.saved.protectedExtensions.isEmpty,
                 help: "Focus Filter Suite can install it for you and close the browser if it is removed or switched off, so save what you are typing in the browser first. Chrome and Edge then say \"Managed by your organization\": that is just how the install is forced.",
                 button: ("Browsers", { model.section = .protection; model.protectionPage = .browsers }))
            item("Let Focus Filter Suite cover parts of apps", done: model.accessibilityOK,
                 help: "Needs the Accessibility permission. Skip it if you will never use covers.",
                 button: ("Allow...", { AX.openSettings() }))
            item("Pick a partner", done: false,
                 help: "Someone you trust sets a password you don't know. Loosening then needs your wait and their password.",
                 button: ("Set up", { model.section = .protection; model.protectionPage = .partner }))
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Theme.accent.opacity(0.08))
        .cornerRadius(8)
    }

    private func item(_ title: String, done: Bool, help: String, button: (String, () -> Void)?) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: done ? "checkmark.circle.fill" : "circle").foregroundColor(done ? Theme.green : Theme.muted)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).fontWeight(.medium)
                Text(help).font(.caption).foregroundColor(Theme.muted).fixedSize(horizontal: false, vertical: true)
            }
            Spacer()
            if let button = button, !done { Button(button.0, action: button.1).controlSize(.small).fixedSize() }
        }
    }
}

// MARK: - Protection

/// The Protection sub-pages, with the suite's names (SUITE-SPEC.md §2).
enum ProtectionPage: String, CaseIterable, Identifiable {
    case checks = "Checks", device = "This device", browsers = "Browsers", partner = "Partner", harder = "Making loosening harder"
    var id: String { rawValue }
}

struct ProtectionView: View {
    @ObservedObject var model: SettingsModel

    var body: some View {
        VStack(spacing: 0) {
            SubPagePicker(selection: $model.protectionPage)
            Divider()
            switch model.protectionPage {
            case .checks:
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Is everything working?").font(.title3).bold()
                        ForEach(HealthChecks.rows(status: model.status, health: model.health, accessibility: model.accessibilityOK, extensionsConfigured: !model.saved.protectedExtensions.isEmpty)) { row in
                            HealthRowView(model: model, row: row)
                        }
                    }
                    .padding(20)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            case .device:
                ThisDeviceView(model: model)
            case .browsers:
                ExtensionsTab(model: model)
            case .partner:
                PartnerView(client: model.daemon, footer: AnyView(SharingSections(model: model)))
            case .harder:
                LooseningHarderView(model: model)
            }
        }
    }
}

/// A row of sub-page buttons that wraps in a narrow window (a segmented picker squashes its labels instead).
struct SubPagePicker<Page: Hashable & Identifiable & RawRepresentable & CaseIterable>: View where Page.RawValue == String, Page.AllCases: RandomAccessCollection {
    @Binding var selection: Page

    var body: some View {
        FlowRow(spacing: 6, lineSpacing: 6) {
            ForEach(Page.allCases) { page in
                Button { selection = page } label: {
                    Text(page.rawValue)
                        .padding(.horizontal, 10).padding(.vertical, 4)
                        .foregroundColor(selection == page ? .white : Theme.text)
                        .background(Capsule().fill(selection == page ? Theme.accent : Theme.surface))
                        .overlay(Capsule().stroke(selection == page ? Color.clear : Theme.line))
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .fixedSize()
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// An honest list of what this app will not stop.
struct LimitsNote: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("What Focus Filter Suite can't stop").font(.headline)
            Text("Focus Filter Suite adds friction: it makes undoing your rules slow and deliberate. It is not a wall.")
                .font(.callout)
            ForEach(Self.points, id: \.self) { point in
                HStack(alignment: .top, spacing: 8) {
                    Text("•")
                    Text(point).font(.callout).foregroundColor(Theme.muted).fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    static let points = [
        "Someone with this Mac's administrator password can remove Focus Filter Suite. The wait and a partner password make that slow, not impossible.",
        "Starting the Mac in Recovery or Safe mode, or from another disk, runs without Focus Filter Suite.",
        "Other devices (your phone, another computer) are not covered by these rules.",
        "A website, app or browser you haven't named or set up isn't blocked. Focus Filter Suite only knows what you tell it.",
        "A browser that can't be forced to install the extension (some Chrome setups on a personal Mac) can't be watched, so it is left open.",
    ]
}

// MARK: - History

struct HistorySection: View {
    @ObservedObject var model: SettingsModel
    @State private var page = 0

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Picker("", selection: $page) {
                    Text("Changes and undo").tag(0)
                    Text("Streaks and stats").tag(1)
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .fixedSize()
                Spacer(minLength: 8)
                Button("Weekly report...") { model.onShowReport?() }.fixedSize()
                Button("Why was this blocked?...") { model.onShowBlockLog?() }.fixedSize()
            }
            .disabled(model.status == nil)
            .padding(12)
            Divider()
            if page == 0 { HistoryView(client: model.daemon) } else {
                VStack(spacing: 0) {
                    StreakCard(model: model).padding(16).frame(maxWidth: .infinity, alignment: .leading)
                    Divider()
                    StatsView(client: model.daemon)
                }
            }
        }
    }
}

// MARK: - Warnings before things start

enum WarningPreferences {
    static let allLeads = [15, 5, 1]

    static func leads(_ defaults: UserDefaults = .standard) -> [Int] {
        guard let text = defaults.string(forKey: "warnLeads") else { return allLeads }
        return text.split(separator: ",").compactMap { Int($0) }
    }

    static func notifications(_ defaults: UserDefaults = .standard) -> Bool {
        defaults.object(forKey: "warnNotify") as? Bool ?? true
    }
}

struct WarningsView: View {
    var body: some View {
        Form { WarningsSection() }.formStyle(.grouped)
    }
}

struct WarningsSection: View {
    @AppStorage("warnLeads") private var leadsText = "15,5,1"
    @AppStorage("warnNotify") private var notify = true

    private var leads: Set<Int> { Set(leadsText.split(separator: ",").compactMap { Int($0) }) }

    private func binding(_ minutes: Int) -> Binding<Bool> {
        Binding(get: { leads.contains(minutes) }, set: { on in
            var next = leads
            if on { next.insert(minutes) } else { next.remove(minutes) }
            leadsText = next.sorted(by: >).map(String.init).joined(separator: ",")
        })
    }

    var body: some View {
            Section("Warn me before something starts") {
                HelpText("A heads-up before a lock, downtime, a block with a time window, or a schedule starts, so you can save your work. Warnings never loosen anything; they only tell you what is coming.")
                Toggle("15 minutes before", isOn: binding(15))
                Toggle("5 minutes before", isOn: binding(5))
                Toggle("1 minute before", isOn: binding(1))
                Toggle("Also send a macOS notification", isOn: $notify)
                HelpText("Time limits still warn at 5 and 1 minutes left. Notifications need Focus Filter Suite to be allowed in System Settings > Notifications.")
            }
    }
}

// MARK: - Settings (AI, sidebar, help)

/// The Settings sub-pages, with the suite's names (SUITE-SPEC.md §2).
enum SettingsPage: String, CaseIterable, Identifiable {
    case look = "Look", sync = "Sync", ai = "AI", data = "Data", help = "Help"
    var id: String { rawValue }
}

struct SettingsSection: View {
    @ObservedObject var model: SettingsModel
    @ObservedObject var layout: SidebarLayout
    @AppStorage("setupChecklistHidden") private var checklistHidden = false
    @AppStorage("appearance") private var appearance = AppearanceChoice.system.rawValue
    @State private var aiPage = 0

    var body: some View {
        VStack(spacing: 0) {
            SubPagePicker(selection: $model.settingsPage)
            Divider()
            switch model.settingsPage {
            case .look: look
            case .sync: SyncSettingsView(model: model)
            case .ai:
                VStack(spacing: 0) {
                    Picker("", selection: $aiPage) {
                        Text("Claude").tag(0)
                        Text("Model on this Mac").tag(1)
                    }
                    .pickerStyle(.segmented).labelsHidden().fixedSize().padding(.top, 10)
                    if aiPage == 0 { AITab(model: model) } else { LocalAIView(client: model.daemon) }
                }
            case .data: DataSettingsView(model: model)
            case .help: help
            }
        }
    }

    private var look: some View {
        Form {
            Section("Appearance") {
                Picker("Theme", selection: $appearance) {
                    ForEach(AppearanceChoice.allCases) { Text($0.rawValue).tag($0.rawValue) }
                }
                .pickerStyle(.segmented)
                .fixedSize()
                .onChange(of: appearance) { AppearanceChoice.apply($0) }
            }
            sidebarSection
            WarningsSection()
        }
        .formStyle(.grouped)
    }

    private var sidebarSection: some View {
            Section("Arrange the sidebar") {
                HelpText("Drag the pages in the sidebar, or use the arrows. Switch a page off to hide it. Settings always stays, so you can come back here. This only changes how the window looks, so it applies at once.")
                ForEach(layout.order) { section in
                    HStack {
                        Toggle("", isOn: Binding(get: { !layout.hidden.contains(section) },
                                                  set: { layout.setShown(section, $0) }))
                            .labelsHidden()
                            .disabled(section == .settings)
                        Label(section.title, systemImage: section.icon)
                            .fixedSize()
                        Text(section.blurb).font(.caption).foregroundColor(Theme.muted).lineLimit(1)
                        Spacer(minLength: 8)
                        Button { layout.move(section, by: -1) } label: { Image(systemName: "arrow.up") }.fixedSize()
                        Button { layout.move(section, by: 1) } label: { Image(systemName: "arrow.down") }.fixedSize()
                    }
                }
                Button("Put everything back in the usual order") { layout.reset() }.fixedSize()
            }
    }

    private var help: some View {
        Form {
            Section("Help") {
                Button("Show the getting-started list again") { checklistHidden = false; model.section = .today }
                Button("Where am I? (Wi-Fi name and place)...") { model.onAction?("where-am-i") }
                Text("The Wi-Fi name and place are what rules like `when wifi \"Home\"` and `when near ...` use.")
                    .font(.caption).foregroundColor(Theme.muted)
            }
            Section { LimitsNote() }
        }
        .formStyle(.grouped)
    }
}

// MARK: - A guided way to write a rule

struct NewRuleSheet: View {
    @ObservedObject var model: SettingsModel
    let onAdd: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    enum Kind: String, CaseIterable, Identifiable {
        // The suite's rule kinds, same names and order on every app (SUITE-SPEC.md §2).
        case block = "Block", allow = "Allow", limit = "Limit", downtime = "Downtime", lock = "Lock", intent = "Ask why first", quiet = "No loosening"
        var id: String { rawValue }
        var help: String {
            switch self {
            case .block: return "It can't be opened or visited."
            case .allow: return "An exception to a block."
            case .limit: return "Closed once you've used it for this long today. Apps only."
            case .downtime: return "Says when downtime is; other rules can then say `when downtime`."
            case .lock: return "The whole Mac locks, full screen, at set times."
            case .quiet: return "While it is on, nothing that loosens Focus Filter Suite can be started, and waiting changes stop counting down."
            case .intent: return "Opens only after you say what you're there for and for how long."
            }
        }
    }
    enum Target: String, CaseIterable, Identifiable {
        case site = "Website", app = "App", group = "Group"
        var id: String { rawValue }
    }
    enum Days: String, CaseIterable, Identifiable {
        case every = "Every day", weekdays = "Weekdays", weekends = "Weekends"
        var id: String { rawValue }
        var word: String { self == .every ? "daily" : (self == .weekdays ? "weekdays" : "weekends") }
    }

    @State private var kind: Kind = .block
    @State private var target: Target = .site
    @State private var name = ""
    @State private var limitMinutes = 60
    @State private var timed = false
    @State private var from = "09:00"
    @State private var until = "17:00"
    @State private var days: Days = .every
    @State private var reasonToLoosen = false
    @State private var extraWait = 0      // minutes
    @State private var quietBlocks = true
    @State private var quietPauses = true

    private var usesTarget: Bool { kind != .lock && kind != .quiet && kind != .downtime }
    private var timeRequired: Bool { kind == .lock || kind == .quiet || kind == .downtime }

    var line: String {
        let subject: String
        switch target {
        case .site: subject = name.trimmingCharacters(in: .whitespaces).lowercased()
        case .app: subject = name.hasPrefix("app:") ? name : "app:" + name.trimmingCharacters(in: .whitespaces)
        case .group: subject = name.hasPrefix("group:") ? name : "group:" + name.trimmingCharacters(in: .whitespaces)
        }
        let range = "\(from.trimmingCharacters(in: .whitespaces))-\(until.trimmingCharacters(in: .whitespaces))"
        var when: [String] = []
        if timed || timeRequired { when.append(range) }
        if days != .every || (timeRequired) { when.append(days.word) }
        let condition = when.isEmpty ? "" : " when " + when.joined(separator: " ")
        var text: String
        switch kind {
        case .block: text = "block \(subject)\(condition)"
        case .allow: text = "allow \(subject)\(condition)"
        case .limit: text = "limit \(subject) \(Self.duration(limitMinutes))\(condition)"
        case .lock: text = "block everything when \(range) \(days.word)"
        case .downtime: text = "downtime \(range) \(days.word)"
        case .quiet:
            if quietBlocks { text = "lock \(range) \(days.word)" + (quietPauses ? " pause" : "") }
            else { text = "quiet \(range) \(days.word) nolock" }
        case .intent: text = "intent \(subject)\(condition)"
        }
        if kind != .allow && kind != .downtime {
            if reasonToLoosen { text += " friction" }
            if extraWait > 0 { text += " delay \(Self.duration(extraWait))" }
        }
        return text
    }

    static func duration(_ minutes: Int) -> String {
        if minutes >= 60 && minutes % 60 == 0 { return "\(minutes / 60)h" }
        if minutes > 60 { return "\(minutes / 60)h\(minutes % 60)m" }
        return "\(minutes)m"
    }

    private var problem: String? {
        if usesTarget && name.trimmingCharacters(in: .whitespaces).isEmpty { return "Say what it applies to." }
        if kind == .limit && target == .site { return "Time limits only work for apps." }
        switch RuleParser.parseAll([line]).first {
        case .error(let message)?: return message
        default: return nil
        }
    }

    private var preview: String {
        if case .rule(let rule)? = RuleParser.parseAll([line]).first { return RuleText.describe(rule) }
        return ""
    }

    private var loosens: Bool { kind == .allow }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("New rule").font(.title3).bold()

            Picker("What should it do?", selection: $kind) {
                ForEach(Kind.allCases) { Text($0.rawValue).tag($0) }
            }
            .fixedSize()
            HelpText(kind.help)

            if usesTarget {
                HStack {
                    Picker("It applies to", selection: $target) {
                        ForEach(Target.allCases) { Text($0.rawValue).tag($0) }
                    }
                    .fixedSize()
                    TextField(placeholder, text: $name)
                    if target == .app {
                        Button("Choose app...") {
                            if let chosen = model.appRuleLine() {
                                let parts = chosen.split(separator: " ")
                                if parts.count > 1 { name = String(parts[1]) }
                            }
                        }
                        .fixedSize()
                    }
                }
            }
            if kind == .limit {
                MinutesField("Daily limit (minutes)", value: $limitMinutes, presets: [15, 30, 60, 120])
            }

            if timeRequired {
                timeFields
                if kind == .downtime || kind == .lock {
                    Picker("On", selection: $days) { ForEach(Days.allCases) { Text($0.rawValue).tag($0) } }
                        .pickerStyle(.segmented)
                }
                if kind == .quiet {
                    Picker("On", selection: $days) { ForEach(Days.allCases) { Text($0.rawValue).tag($0) } }
                        .pickerStyle(.segmented)
                    Toggle("Don't allow starting anything that loosens Focus Filter Suite", isOn: $quietBlocks)
                    Toggle("Pause changes that are waiting (they don't count down)", isOn: $quietPauses)
                        .disabled(!quietBlocks && !quietPauses)
                }
            } else {
                Toggle("Only at certain times", isOn: $timed)
                if timed { timeFields }
                Picker("On", selection: $days) { ForEach(Days.allCases) { Text($0.rawValue).tag($0) } }
                    .pickerStyle(.segmented)
            }

            if kind != .allow && kind != .downtime {
                Toggle("Ask me for a typed reason before this can be loosened", isOn: $reasonToLoosen)
                MinutesField("Extra wait before loosening (minutes)", value: $extraWait, presets: [0, 60, 24 * 60])
            }

            GroupBox {
                VStack(alignment: .leading, spacing: 4) {
                    Text("The rule, as text").font(.caption).foregroundColor(Theme.muted)
                    Text(line).font(.system(.body, design: .monospaced)).textSelection(.enabled)
                    if let problem = problem {
                        Label(problem, systemImage: "exclamationmark.triangle.fill").font(.caption).foregroundColor(Theme.orange)
                    } else {
                        Text(preview).font(.caption).foregroundColor(Theme.muted)
                        if loosens {
                            Label("This loosens your rules, so it waits \(model.delayText(.rules)) before it takes effect.",
                                  systemImage: "clock").font(.caption).foregroundColor(Theme.orange)
                        } else {
                            Label("This is stricter, so it applies at once.", systemImage: "bolt").font(.caption).foregroundColor(Theme.muted)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            HStack {
                Spacer()
                Button("Cancel") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Add rule") { onAdd(line); dismiss() }
                    .keyboardShortcut(.defaultAction)
                    .disabled(problem != nil)
            }
        }
        .padding(20)
        .frame(width: 600)
    }

    private var placeholder: String {
        switch target {
        case .site: return "reddit.com"
        case .app: return "com.valvesoftware.steam, or Steam"
        case .group: return "games (made with: group games = ...)"
        }
    }

    private var timeFields: some View {
        HStack {
            Text("From"); TextField("09:00", text: $from).frame(width: 70)
            Text("until"); TextField("17:00", text: $until).frame(width: 70)
            Text("(24-hour clock)").font(.caption).foregroundColor(Theme.muted)
        }
    }
}
#endif
