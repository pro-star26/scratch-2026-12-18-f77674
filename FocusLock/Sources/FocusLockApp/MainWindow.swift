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

    /// The tab's icon from design/icons (SUITE-SPEC.md §10).
    var icon: String { SuiteIconName.tab(title) }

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

    /// The five tabs, always in the suite's order (SUITE-SPEC.md §2 and §8: no tab-order setting).
    var visible: [AppSection] { AppSection.allCases }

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
    @AppStorage(AccentChoice.key) private var accent = AccentChoice.blue.rawValue
    @AppStorage(TextSizeChoice.key) private var textSize = TextSizeChoice.standard.rawValue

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
                            Label { Text(section.title) } icon: { SuiteIconView(name: section.icon) }
                            Spacer()
                            if badge(for: section) > 0 {
                                Text("\(badge(for: section))")
                                    .font(Theme.caption).bold()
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
            }
            .listStyle(.sidebar)
            .frame(width: 190)

            Divider()

            VStack(spacing: 0) {
                if model.section != .today { PendingStrip(model: model, compact: true) }
                content
                if SaveBar.shows(model) {
                    Divider()
                    SaveBar(model: model)
                }
            }
        }
        .frame(minWidth: SettingsView.minimumSize.width, minHeight: SettingsView.minimumSize.height)
        .font(Theme.body)
        .tint(Theme.accent)
        .accentColor(Theme.accent)
        // A new accent or text size redraws everything (the colours and fonts are read when drawn).
        .id(accent + "-" + textSize)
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
                    Text("Waiting").font(Theme.headline)
                    HelpText("Loosening waits out your delay, and the old rule applies until then. You can cancel at any time.")
                }
                ForEach(compact ? Array(waiting.prefix(2)) : waiting) { change in
                    HStack(spacing: 8) {
                        Image(systemName: change.awaitingPartner == true ? "person.badge.key" : "clock")
                            .fixedSize()
                            .foregroundColor(Theme.orange)
                            .accessibilityLabel(change.awaitingPartner == true ? "Waiting for your partner" : "Waiting")
                        Text(change.summary).lineLimit(1)
                        Spacer()
                        if change.awaitingPartner == true {
                            Text(SuiteFormat.waitingForPartner).foregroundColor(Theme.orange)
                        } else {
                            Text(SuiteFormat.appliesIn(change.remaining)).monospacedDigit().foregroundColor(Theme.orange)
                        }
                        Button("Cancel") { model.cancelChange(change.id) }.controlSize(.small).fixedSize()
                    }
                    .font(compact ? Theme.caption : Theme.body)
                }
                if compact && waiting.count > 2 {
                    Button("and \(waiting.count - 2) more...") { model.section = .today }
                        .buttonStyle(.link).font(Theme.caption)
                }
            }
            .padding(compact ? 8 : 12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Theme.orange.opacity(0.12))
            .cornerRadius(compact ? 0 : Theme.cardRadius)
        }
    }
}

// MARK: - Today

struct TodayView: View {
    @ObservedObject var model: SettingsModel
    @AppStorage("setupChecklistHidden") private var checklistHidden = false
    @StateObject private var order = SectionOrder("today", [("devices", "All devices"), ("local", "Local model warning"), ("setup", "Getting started"), ("waiting", "Waiting"), ("sessions", "Focus sessions"), ("protection", "Protection"), ("checked", "Who checked"), ("quick", "Quick actions")])

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                TodayHero(model: model)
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
        case "local":
            LocalModelWarning(model: model)
        case "setup":
            if !checklistHidden && SetupSteps.serviceRunning(model) {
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
                Text("Quick actions").font(Theme.headline)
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
                Text("Protection").font(Theme.headline)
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
                .accessibilityLabel(row.level == .good ? "Fine" : (row.level == .warning ? "Needs a look" : "Problem"))
            VStack(alignment: .leading, spacing: 2) {
                Text(row.title).fontWeight(.medium)
                Text(row.detail).font(Theme.caption).foregroundColor(Theme.muted).fixedSize(horizontal: false, vertical: true)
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

/// Guided setup (SUITE-SPEC.md §10): the same five steps on every device. It goes away once the steps that aren't
/// optional are done.
struct SetupChecklist: View {
    @ObservedObject var model: SettingsModel
    let hide: () -> Void
    @StateObject private var sync = SyncInfoStore()
    @State private var partnerSet = false
    @State private var name = ""
    @State private var nameMessage = ""

    private var checksPass: Bool {
        GuidedSetup.checksPass(HealthChecks.rows(status: model.status, health: model.health, accessibility: model.accessibilityOK,
                                                 extensionsConfigured: !model.saved.protectedExtensions.isEmpty))
    }

    private var steps: [GuidedSetup.Step] {
        GuidedSetup.steps(named: sync.info?.deviceName != nil, checksPass: checksPass, syncOn: sync.info?.enabled ?? false,
                          hasRule: SetupSteps.hasRule(model), partnerSet: partnerSet)
    }

    var body: some View {
        let steps = self.steps
        if !GuidedSetup.finished(steps) {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("Set up").font(Theme.headline)
                    Spacer()
                    Button("Hide") { hide() }.buttonStyle(.link)
                }
                HelpText("Five steps, the same on your phone and in your browser. Stricter is instant; loosening waits out a delay you choose.")
                ForEach(Array(steps.enumerated()), id: \.element.id) { index, step in
                    stepRow(index + 1, step)
                }
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Theme.accent.opacity(0.08))
            .cornerRadius(Theme.cardRadius)
            .onAppear {
                sync.start(model.daemon)
                if name.isEmpty { name = Host.current().localizedName ?? "" }
                model.daemon.request("partnerInfo", as: PartnerInfo.self) { result in
                    DispatchQueue.main.async { if case .success(let info) = result { partnerSet = info.isSet } }
                }
            }
            .onDisappear { sync.stop() }
        }
    }

    @ViewBuilder private func stepRow(_ number: Int, _ step: GuidedSetup.Step) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: step.done ? "checkmark.circle.fill" : "\(number).circle")
                .foregroundColor(step.done ? Theme.green : Theme.muted)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text(step.title).fontWeight(.medium)
                switch step.id {
                case "name":
                    if !step.done {
                        HStack {
                            TextField("This Mac's name", text: $name).frame(maxWidth: 240)
                                .accessibilityLabel("This Mac's name")
                            Button("Save") {
                                model.daemon.command("setDeviceName", body: ["name": name]) { result in
                                    DispatchQueue.main.async {
                                        if case .failure(let error) = result { nameMessage = String(describing: error) } else { nameMessage = "" }
                                        sync.load(model.daemon)
                                    }
                                }
                            }.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                        }
                        if !nameMessage.isEmpty { Text(nameMessage).font(Theme.caption).foregroundColor(Theme.orange) }
                    } else if let named = sync.info?.deviceName {
                        Text(named).font(Theme.caption).foregroundColor(Theme.muted)
                    }
                case "checks":
                    HelpText(step.done ? "Everything that has to work does." : "Something needs fixing before blocking can be trusted.")
                case "sync":
                    HelpText("Connect your phone and browsers through a private gist, so locks and rules reach every device.")
                case "rule":
                    HelpText("Pick a website or app to block. Blocked apps are quit after three seconds, so save your work first.")
                default:
                    HelpText("Someone you trust approves loosening, with a password or a code from their authenticator.")
                }
            }
            Spacer()
            if !step.done, let button = button(step.id) {
                Button(button.0, action: button.1).controlSize(.small).fixedSize()
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Step \(number), \(step.title), \(step.done ? "done" : "not done")")
    }

    private func button(_ id: String) -> (String, () -> Void)? {
        switch id {
        case "checks": return ("Checks", { model.section = .protection; model.protectionPage = .checks })
        case "sync": return ("Set up sync", { model.section = .settings; model.settingsPage = .sync })
        case "rule": return ("Add rule", { model.section = .rules; model.showNewRule = true })
        case "partner": return ("Partner", { model.section = .protection; model.protectionPage = .partner })
        default: return nil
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
            switch model.protectionPage {
            case .checks:
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Is everything working?").font(Theme.headline).bold()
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

/// Sub-pages as a row of plain text tabs (SUITE-SPEC.md §8): sentence case, the selected one in the accent with a 2 pt
/// accent underline, and a 1 pt line under the row. No pills or segmented controls. Wraps in a narrow window.
struct TextTabs<Page: Hashable>: View {
    let pages: [(Page, String)]
    @Binding var selection: Page

    var body: some View {
        VStack(spacing: 0) {
            FlowRow(spacing: 20, lineSpacing: 4) {
                ForEach(pages, id: \.0) { page, title in
                    let selected = selection == page
                    Button { selection = page } label: {
                        Text(title)
                            .font(Theme.body.weight(selected ? .semibold : .regular))
                            .foregroundColor(selected ? Theme.accent : Theme.muted)
                            .padding(.vertical, 8)
                            .overlay(alignment: .bottom) {
                                Rectangle().fill(selected ? Theme.accent : Color.clear).frame(height: 2)
                            }
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .fixedSize()
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 6)
            .frame(maxWidth: .infinity, alignment: .leading)
            Rectangle().fill(Theme.line).frame(height: 1)
        }
    }
}

/// Text tabs for an enum of pages whose raw values are their titles.
struct SubPagePicker<Page: Hashable & RawRepresentable & CaseIterable>: View where Page.RawValue == String {
    @Binding var selection: Page
    var body: some View {
        TextTabs(pages: Page.allCases.map { ($0, $0.rawValue) }, selection: $selection)
    }
}

/// An honest list of what this app will not stop.
struct LimitsNote: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("What Focus Filter Suite can't stop").font(Theme.headline)
            Text("Focus Filter Suite adds friction: it makes undoing your rules slow and deliberate. It is not a wall.")
                .font(Theme.body)
            ForEach(Self.points, id: \.self) { point in
                HStack(alignment: .top, spacing: 8) {
                    Text("•")
                    Text(point).font(Theme.body).foregroundColor(Theme.muted).fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    static let points = [
        "Someone with this Mac's administrator password can remove Focus Filter Suite. The wait and a partner make that slow, not impossible.",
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
            TextTabs(pages: [(0, "Changes and undo"), (1, "Streaks and stats")], selection: $page)
            if page == 0 { HistoryView(client: model.daemon) } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        WeekAcrossDevicesCard(model: model)
                        StreakCard(model: model)
                        FlowRow(spacing: 8) {
                            Button("Weekly report...") { model.onShowReport?() }.fixedSize()
                            Button("Why was this blocked?...") { model.onShowBlockLog?() }.fixedSize()
                        }
                        .disabled(model.status == nil)
                    }
                    .padding(20)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Divider()
                    StatsView(client: model.daemon).frame(minHeight: 300)
                }
            }
        }
    }
}

// MARK: - Warnings before things start

enum WarningPreferences {
    static func notifications(_ defaults: UserDefaults = .standard) -> Bool {
        defaults.object(forKey: "warnNotify") as? Bool ?? true
    }
}

struct WarningsView: View {
    var body: some View {
        Form { WarningsSection() }.formStyle(.grouped)
    }
}

/// SUITE-SPEC.md §10: warnings come 10 minutes and 1 minute before, the same on every device, so there is no lead
/// time to choose any more; only whether macOS notifications go with them.
struct WarningsSection: View {
    @AppStorage("warnNotify") private var notify = true

    var body: some View {
            HeaderSection("Warnings") {
                HelpText("A heads-up 10 minutes and 1 minute before a lock, limit, downtime or session starts or ends. Warnings never loosen anything; they only tell you what is coming. Notifications need Focus Filter Suite to be allowed in System Settings > Notifications.")
                Toggle("Also send a macOS notification", isOn: $notify)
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
    @AppStorage(AccentChoice.key) private var accent = AccentChoice.blue.rawValue
    @AppStorage(TextSizeChoice.key) private var textSize = TextSizeChoice.standard.rawValue
    @AppStorage(BlockScreenStyle.blackKey) private var pureBlack = false
    @State private var aiPage = 0

    var body: some View {
        VStack(spacing: 0) {
            SubPagePicker(selection: $model.settingsPage)
            switch model.settingsPage {
            case .look: look
            case .sync: SyncSettingsView(model: model)
            case .ai:
                VStack(spacing: 0) {
                    TextTabs(pages: [(0, "Claude"), (1, "Model on this Mac")], selection: $aiPage)
                    if aiPage == 0 { AITab(model: model) } else { LocalAIView(client: model.daemon) }
                }
            case .data: DataSettingsView(model: model)
            case .help: help
            }
        }
    }

    /// Settings > Look, the same on all three apps (SUITE-SPEC.md §8): Theme, Accent, Text size, and the block
    /// screen's pure black. Nothing else.
    private var look: some View {
        Form {
            HeaderSection("Look") {
                Picker("Theme", selection: $appearance) {
                    ForEach(AppearanceChoice.allCases) { Text($0.rawValue).tag($0.rawValue) }
                }
                .onChange(of: appearance) { AppearanceChoice.apply($0) }
                LabeledContent("Accent") {
                    HStack(spacing: 10) {
                        ForEach(AccentChoice.allCases) { choice in
                            Button { accent = choice.rawValue } label: {
                                Circle()
                                    .fill(Color(nsColor: Theme.pair(choice.light, choice.dark)))
                                    .frame(width: 22, height: 22)
                                    .overlay(Circle().stroke(Theme.text, lineWidth: accent == choice.rawValue ? 2 : 0).padding(-3))
                            }
                            .buttonStyle(.plain)
                            .help(choice.title)
                            .accessibilityLabel(choice.title)
                            .accessibilityAddTraits(accent == choice.rawValue ? .isSelected : [])
                        }
                    }
                }
                Picker("Text size", selection: $textSize) {
                    ForEach(TextSizeChoice.allCases) { Text($0.title).tag($0.rawValue) }
                }
                Toggle("Pure black block screen", isOn: $pureBlack)
            }
        }
        .formStyle(.grouped)
    }

    private var help: some View {
        Form {
            HeaderSection("Help") {
                Button("Show the getting-started list again") { checklistHidden = false; model.section = .today }
                Button("Where am I? (Wi-Fi name and place)...") { model.onAction?("where-am-i") }
                Text("The Wi-Fi name and place are what rules like `when wifi \"Home\"` and `when near ...` use.")
                    .font(Theme.caption).foregroundColor(Theme.muted)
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
        case .elsewhere(let other)?: return other.label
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
            Text("New rule").font(Theme.headline).bold()

            Picker("What should it do?", selection: $kind) {
                ForEach(Kind.allCases) { kind in
                    Label { Text(kind.rawValue) } icon: { SuiteIconView(name: SuiteIconName.ruleKind(kind.rawValue)) }.tag(kind)
                }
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
                        .pickerStyle(.radioGroup).horizontalRadioGroupLayout()
                }
                if kind == .quiet {
                    Picker("On", selection: $days) { ForEach(Days.allCases) { Text($0.rawValue).tag($0) } }
                        .pickerStyle(.radioGroup).horizontalRadioGroupLayout()
                    Toggle("Don't allow starting anything that loosens Focus Filter Suite", isOn: $quietBlocks)
                    Toggle("Pause changes that are waiting (they don't count down)", isOn: $quietPauses)
                        .disabled(!quietBlocks && !quietPauses)
                }
            } else {
                Toggle("Only at certain times", isOn: $timed)
                if timed { timeFields }
                Picker("On", selection: $days) { ForEach(Days.allCases) { Text($0.rawValue).tag($0) } }
                    .pickerStyle(.radioGroup).horizontalRadioGroupLayout()
            }

            if kind != .allow && kind != .downtime {
                Toggle("Ask me for a typed reason before this can be loosened", isOn: $reasonToLoosen)
                MinutesField("Extra wait before loosening (minutes)", value: $extraWait, presets: [0, 60, 24 * 60])
            }

            GroupBox {
                VStack(alignment: .leading, spacing: 4) {
                    Text("The rule, as text").font(Theme.caption).foregroundColor(Theme.muted)
                    Text(line).font(Theme.mono).textSelection(.enabled)
                    if let problem = problem {
                        Label(problem, systemImage: "exclamationmark.triangle.fill").font(Theme.caption).foregroundColor(Theme.orange)
                    } else {
                        Text(preview).font(Theme.caption).foregroundColor(Theme.muted)
                        if loosens {
                            Label("This loosens your rules, so it waits \(model.delayText(.rules)) before it takes effect.",
                                  systemImage: "clock").font(Theme.caption).foregroundColor(Theme.orange)
                        } else {
                            Label("This is stricter, so it applies at once.", systemImage: "bolt").font(Theme.caption).foregroundColor(Theme.muted)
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
            Text("(24-hour clock)").font(Theme.caption).foregroundColor(Theme.muted)
        }
    }
}
#endif
