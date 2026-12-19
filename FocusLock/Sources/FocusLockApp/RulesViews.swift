#if os(macOS)
import SwiftUI
import AppKit
import FocusLockCore

// MARK: - Helpers shared by the two tabs

private func isRemoval(_ action: PendingAction, of line: String) -> Bool {
    if case .removeRuleLine(let text) = action { return text == line }
    return false
}

private func isAddition(_ action: PendingAction, of line: String) -> Bool {
    if case .addRuleLine(let text) = action { return text == line }
    return false
}

/// One time limit as it appears in the rules.
private struct LimitRow: Identifiable {
    var line: String
    var app: String
    var minutes: Int
    /// Text for a conditional limit ("on weekdays"); nil for a plain one.
    var condition: String?
    var id: String { line }
    var isPlain: Bool { condition == nil }
}

private func limitRows(_ lines: [String]) -> [LimitRow] {
    var rows: [LimitRow] = []
    let defs = RuleParser.buildDefs(lines)
    for line in lines {
        guard case .rule(let rule) = RuleParser.parseLine(line, defs: defs), rule.isLimit,
              case .app(let app)? = rule.targets?.first, let minutes = rule.limitMinutes else { continue }
        var condition: String?
        if case .all(let parts)? = rule.when, parts.count == 2 { condition = RuleText.describeCondition(parts[0]) }
        rows.append(LimitRow(line: line, app: app, minutes: minutes, condition: condition))
    }
    return rows
}

// MARK: - Limits

struct LimitsTab: View {
    @ObservedObject var model: SettingsModel
    @State private var installed: [InstalledApp] = []
    @State private var appName = ""
    @State private var minutes = 30
    @State private var editing: String?
    @State private var editMinutes = 30

    private var reachable: Bool { model.status != nil }
    private var rules: RulesSettings { model.status?.rules ?? RulesSettings() }
    private var usage: [AppUsage] { model.status?.usageToday ?? [] }
    private var rows: [LimitRow] { limitRows(rules.lines) }
    private var pausedLimits: [LimitRow] { limitRows(rules.ghosts) }

    private func used(_ app: String) -> Double { AppUsage.minutes(for: app, in: usage) }

    private func add() {
        let name = appName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, minutes >= 1 else { return }
        model.updateRules(RulesUpdate(add: [RuleText.limitLine(app: name, minutes: min(minutes, RuleParser.maxLimitMinutes))]))
        appName = ""
    }

    private func change(_ row: LimitRow, to newMinutes: Int) {
        guard newMinutes != row.minutes, newMinutes >= 1 else { return }
        // The new limit is added at once (a limit only restricts); the old one is removed, which waits when that loosens.
        model.updateRules(RulesUpdate(add: [RuleText.limitLine(app: row.app, minutes: min(newMinutes, RuleParser.maxLimitMinutes))],
                                      remove: [row.line]))
    }

    var body: some View {
        Form {
            HeaderSection("Daily time limits") {
                HelpText("A limit blocks an app for the rest of the day once you have used it for that long. Time is counted while the app is in front, and starts again at midnight. Setting a lower limit, or adding one, is instant. Raising a limit, or pausing one, waits the Rules delay, and a paused limit stays listed so you can switch it back on.")

                if rows.isEmpty {
                    Text("No limits yet.").foregroundColor(Theme.muted)
                }
                ForEach(rows) { row in
                    limitRow(row)
                }

                FlowRow(spacing: 8) {
                    TextField("App name, like Steam or Discord", text: $appName)
                        .onSubmit(add)
                        .frame(minWidth: 220, idealWidth: 260)
                    Menu("Pick") {
                        ForEach(installed, id: \.key) { app in
                            Button(app.name) { appName = app.name }
                        }
                    }
                    .frame(width: 70)
                    TextField("", value: $minutes, format: .number)
                        .multilineTextAlignment(.trailing)
                        .frame(width: 60)
                    Text("min")
                    ForEach([15, 30, 60, 120], id: \.self) { preset in
                        Button(SuiteFormat.minutes(preset)) { minutes = preset }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                    }
                    Button("Add limit", action: add)
                        .disabled(!reachable || appName.trimmingCharacters(in: .whitespaces).isEmpty || minutes < 1)
                        .fixedSize()
                }
            }

            if !pausedLimits.isEmpty {
                HeaderSection("Paused limits") {
                    PausedBox {
                        ForEach(pausedLimits) { row in
                            PausedRow(
                                title: "\(row.app): \(SuiteFormat.minutes(row.minutes)) a day",
                                subtitle: row.condition.map { "when " + $0 },
                                onRestore: { model.updateRules(RulesUpdate(add: [row.line])) },
                                onDelete: { model.updateRules(RulesUpdate(deleteGhosts: [row.line])) })
                        }
                    }
                }
            }

            HeaderSection("Used today") {
                if usage.isEmpty {
                    Text("Nothing counted yet. The Focus Filter Suite app reports which app is in front, so keep it running.")
                        .font(Theme.caption)
                        .foregroundColor(Theme.muted)
                }
                ForEach(usage.prefix(8)) { entry in
                    LabeledContent(entry.name) { Text(RuleParserFormat.minutes(entry.minutes)).monospacedDigit() }
                }
            }

            HeaderSection("Delay") {
                WaitingBox(model: model, areas: [.rules])
                DelayBar(model: model, area: .rules, what: "pausing a limit, raising it, or loosening any rule")
            }
        }
        .formStyle(.grouped)
        .onAppear { if installed.isEmpty { installed = AppInventory.scan().filter { !$0.isSystem }.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending } } }
    }

    @ViewBuilder
    private func limitRow(_ row: LimitRow) -> some View {
        let spent = used(row.app)
        let over = spent >= Double(row.minutes)
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Image(systemName: over ? "hourglass.bottomhalf.filled" : "hourglass")
                    .foregroundColor(over ? Theme.red : Theme.muted)
                    .accessibilityLabel(over ? "Limit reached" : "Limit")
                Text(row.app).font(Theme.headline)
                Text(SuiteFormat.minutes(row.minutes) + " a day").foregroundColor(Theme.muted)
                if let condition = row.condition {
                    Text("when " + condition).font(Theme.caption).foregroundColor(Theme.muted)
                }
                Spacer()
                if let waiting = model.pendingChange({ isRemoval($0, of: row.line) }) {
                    Text(SuiteFormat.appliesIn(waiting.remaining))
                        .font(Theme.caption).monospacedDigit().foregroundColor(Theme.orange)
                    Button("Keep") { model.cancelChange(waiting.id) }.controlSize(.small)
                } else {
                    if row.isPlain {
                        Button("Change") { editMinutes = row.minutes; editing = row.line }.controlSize(.small)
                    }
                    Button("Pause") { model.updateRules(RulesUpdate(remove: [row.line])) }.controlSize(.small)
                }
            }
            ProgressView(value: min(spent, Double(row.minutes)), total: Double(max(row.minutes, 1)))
                .tint(over ? Theme.red : Theme.accent)
            Text(over ? "Blocked for the rest of today (\(RuleParserFormat.minutes(spent)) used)"
                      : "\(RuleParserFormat.minutes(spent)) used, \(RuleParserFormat.minutes(Double(row.minutes) - spent)) left")
                .font(Theme.caption)
                .foregroundColor(over ? Theme.red : Theme.muted)
            if editing == row.line {
                HStack {
                    TextField("", value: $editMinutes, format: .number)
                        .multilineTextAlignment(.trailing)
                        .frame(width: 70)
                    Text("min a day")
                    Spacer()
                    Button("Cancel") { editing = nil }
                    Button("Save") { change(row, to: editMinutes); editing = nil }
                        .keyboardShortcut(.defaultAction)
                }
                Text(editMinutes < row.minutes
                     ? "Lower: applies at once."
                     : "Higher: the old limit stays until the Rules delay has passed.")
                    .font(Theme.caption)
                    .foregroundColor(Theme.muted)
            }
        }
        .padding(.vertical, 4)
    }
}

enum RuleParserFormat {
    static func minutes(_ value: Double) -> String {
        let total = max(0, Int(value.rounded()))
        if total >= 60 { return "\(total / 60)h \(total % 60)m" }
        return "\(total)m"
    }
}

// MARK: - Rules

struct RulesTab: View {
    @ObservedObject var model: SettingsModel
    @StateObject private var order = SectionOrder("rules", [("rules", "Your rules"), ("meaning", "What your rules mean"), ("paused", "Paused rules"), ("manual", "Writing rules by hand"), ("delay", "Delay"), ("old", "Old Apps list"), ("schedules", "Schedules"), ("warnings", "Warnings")])
    @State private var text = ""
    @State private var loadedOnce = false
    /// The saved lines the editor was last brought up to date with.
    @State private var synced: [String] = []
    @State private var testSubject = ""

    private var reachable: Bool { model.status != nil }
    private var saved: RulesSettings { model.status?.rules ?? RulesSettings() }

    private var draftLines: [String] {
        text.components(separatedBy: "\n").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    private var changes: (add: [String], remove: [String]) {
        var remaining = saved.lines
        var added: [String] = []
        for line in draftLines {
            if let index = remaining.firstIndex(of: line) { remaining.remove(at: index) } else { added.append(line) }
        }
        return (added, remaining)
    }

    /// Lines ending in `friction` can't be loosened without a typed reason.
    private func applyRules() {
        let change = changes
        var update = RulesUpdate(add: change.add, remove: change.remove)
        let needed = RuleChange.reasonsNeeded(add: change.add, remove: change.remove, existing: saved.lines, ghosts: saved.ghosts)
        if !needed.isEmpty {
            guard let reason = Dialogs.askReason(for: needed, minLength: RuleChange.minReasonLength) else { return }
            var reasons: [String: String] = [:]
            for line in needed { reasons[line] = reason }
            update.reasons = reasons
        }
        if needed.isEmpty { model.updateRules(update) } else { model.updateRulesWithFriction(update, lines: needed) }
    }

    private var changed: Bool { !changes.add.isEmpty || !changes.remove.isEmpty }

    /// A rule written with the guided sheet goes into the editor; if nothing else was half-edited it is applied at once.
    private func addGuided(_ line: String) {
        let wasClean = !changed
        text += (text.isEmpty || text.hasSuffix("\n") ? "" : "\n") + line
        if wasClean {
            applyRules()
        } else {
            model.flash("Added to the editor. Press Apply rules to save it.", error: false)
        }
    }

    private func load() {
        guard !loadedOnce, model.status != nil else { return }
        text = saved.lines.joined(separator: "\n")
        synced = saved.lines
        loadedOnce = true
    }

    /// Rules can change from outside the editor (the element picker, the menu, a delay ending). Bring those changes
    /// in without throwing away anything half-typed here.
    private func sync() {
        guard model.status != nil else { return }
        guard loadedOnce else { load(); return }
        let new = saved.lines
        guard new != synced else { return }
        if draftLines == synced {
            text = new.joined(separator: "\n")
        } else {
            let gone = Set(synced).subtracting(new)
            var lines = text.components(separatedBy: "\n").filter { !gone.contains($0.trimmingCharacters(in: .whitespaces)) }
            for line in new where !synced.contains(line) && !draftLines.contains(line) { lines.append(line) }
            text = lines.joined(separator: "\n")
        }
        synced = new
    }

    private var parsed: [RuleLine] { RuleParser.parseAll(draftLines) }

    private var problems: [(Int, String)] {
        parsed.enumerated().compactMap { index, line in
            if case .error(let message) = line { return (index + 1, message) }
            return nil
        }
    }

    private func pendingFor(_ line: String) -> PendingChange? {
        model.pendingChange { isRemoval($0, of: line) || isAddition($0, of: line) }
    }

    private func testResult() -> String {
        let subject = testSubject.trimmingCharacters(in: .whitespaces)
        guard !subject.isEmpty else { return "" }
        let target: RuleTarget
        if subject.lowercased().hasPrefix("script:") { target = .script(String(subject.dropFirst(7))) }
        else if subject.lowercased().hasPrefix("app:") { target = .app(String(subject.dropFirst(4))) }
        else if subject.contains(".") && !subject.contains(" ") { target = .site(subject.lowercased()) }
        else { target = .app(subject) }
        let rules = RuleParser.parsedRules(draftLines)
        let usage = model.status?.usageToday ?? []
        var context = RuleContext(target: target, now: Date(), downtimeActive: model.status?.scheduleEndsIn != nil,
                                  usageMinutes: { AppUsage.minutes(for: $0, in: usage) })
        context.lockActive = model.status?.isLocked ?? false
        let outcome = RuleEngine.evaluate(rules, context)
        switch outcome.decision {
        case .block?: return "Blocked now by: \(outcome.decidingRule ?? "a rule")"
        case .allow?: return "Allowed by: \(outcome.decidingRule ?? "a rule")"
        case nil:
            if outcome.checks.isEmpty { return "No rule blocks it right now." }
            return "The AI judges it against: \(outcome.checks.joined(separator: ", ")). It is blocked if it matches."
        }
    }

    @ViewBuilder private func section(_ id: String) -> some View {
        switch id {
        case "rules": rulesSection
        case "meaning": meaningSection
        case "paused": pausedSection
        case "manual": manualSection
        case "delay": delaySection
        case "old": oldSection
        case "schedules": schedulesSection
        case "warnings": WarningsSection()
        default: EmptyView()
        }
    }

    @ViewBuilder private var rulesSection: some View {
        HeaderSection("Your rules") {
            HelpText("One rule per line. Stricter applies at once; allow, unblock, uncheck and removing a rule wait the Rules delay (`delay 2h` makes one wait longer).")
            TextEditor(text: $text)
                .font(Theme.mono)
                .frame(minHeight: 150)
                .border(Color.secondary.opacity(0.3))
            if !problems.isEmpty {
                ForEach(problems, id: \.0) { number, message in
                    Label("Line \(number): \(message)", systemImage: "exclamationmark.triangle.fill")
                        .font(Theme.caption)
                        .foregroundColor(Theme.orange)
                }
            }
            // Two rows: what you can add (wraps in a narrow window), then saving. Buttons keep their natural size.
            FlowRow(spacing: 8) {
                Button("New rule...") { model.showNewRule = true }.disabled(!reachable)
                Button("Add app...") {
                    if let line = model.appRuleLine() { text += (text.isEmpty || text.hasSuffix("\n") ? "" : "\n") + line }
                }.disabled(!reachable)
                Button("Cover part of an app...") { model.onPickElement?() }
                    .disabled(!reachable)
                    .help("Click a part, or drag a box (for apps like Obsidian that don't expose their parts)")
            }
            HStack(spacing: 8) {
                if changed {
                    Text("\(changes.add.count) to add, \(changes.remove.count) to remove")
                        .font(Theme.caption).foregroundColor(Theme.muted)
                        .lineLimit(1)
                }
                Spacer(minLength: 8)
                Button("Revert") { text = saved.lines.joined(separator: "\n") }.disabled(!changed).fixedSize()
                Button("Apply rules") { applyRules() }
                    .disabled(!reachable || !changed || !problems.isEmpty)
                    .fixedSize()
            }
        }
    }

    @ViewBuilder private var meaningSection: some View {
        HeaderSection("What your rules mean") {
            let lines = saved.lines
            if lines.isEmpty {
                Text("No rules yet.").foregroundColor(Theme.muted)
                Button("Add rule") { model.showNewRule = true }.disabled(!reachable)
            }
            ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                let defs = RuleParser.buildDefs(lines)
                let groups = RuleParser.groupTable(lines)
                VStack(alignment: .leading, spacing: 2) {
                    switch RuleParser.parseLine(RuleParser.expandGroups(line, table: groups), defs: defs) {
                    case .rule(let rule):
                        Label { Text(RuleText.describe(rule)) } icon: { SuiteIconView(name: SuiteIconName.ruleKind(of: rule)).foregroundColor(Theme.muted) }
                    case .define(let name, let when):
                        Label { Text("`\(name)` means \(RuleText.describeCondition(when))") } icon: { SuiteIconView(name: name == "downtime" ? SuiteIconName.ruleKind("Downtime") : "rule-clock").foregroundColor(Theme.muted) }
                    case .comment: Text(line).foregroundColor(Theme.muted)
                    case .blank: EmptyView()
                    case .elsewhere(let other): Text(other.label).foregroundColor(Theme.muted)
                    case .error(let message): Text(message).foregroundColor(Theme.orange)
                    }
                    if let waiting = pendingFor(line) {
                        Text(SuiteFormat.appliesIn(waiting.remaining))
                            .font(Theme.caption).monospacedDigit().foregroundColor(Theme.orange)
                    }
                }
            }
            if let waitingAdds = model.status?.pending.filter({ if case .addRuleLine = $0.action { return true }; return false }), !waitingAdds.isEmpty {
                ForEach(waitingAdds) { change in
                    HStack {
                        Text(change.summary).foregroundColor(Theme.orange)
                        Spacer()
                        Text(SuiteFormat.appliesIn(change.remaining)).monospacedDigit().foregroundColor(Theme.orange)
                        Button("Cancel") { model.cancelChange(change.id) }.controlSize(.small)
                    }
                }
            }
        }
    }

    @ViewBuilder private var pausedSection: some View {
        if !saved.ghosts.isEmpty {
            HeaderSection("Paused rules") {
                PausedBox {
                    ForEach(saved.ghosts, id: \.self) { line in
                        PausedRow(title: line, subtitle: nil,
                                  onRestore: { model.updateRules(RulesUpdate(add: [line])) },
                                  onDelete: { model.updateRules(RulesUpdate(deleteGhosts: [line])) })
                    }
                }
            }
        }
    }

    @ViewBuilder private var manualSection: some View {
        HeaderSection("Writing rules by hand") {
            DisclosureGroup("Examples and words (or use New rule...)") {
                Text(Self.manual)
                    .font(Theme.mono)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }

    @ViewBuilder private var delaySection: some View {
        HeaderSection("Delay") {
            WaitingBox(model: model, areas: [.rules])
            DelayBar(model: model, area: .rules, what: "removing a rule, or adding an allow, unblock or uncheck rule")
        }
    }

    @ViewBuilder private var oldSection: some View {
        if !model.draft.blockedApps.isEmpty {
            HeaderSection("Old Apps list") {
                HelpText("These came from the Apps tab, which rules replace. They still block during locks. Turn them into rules, and the old entries are removed once the Apps delay has passed.")
                ForEach(model.draft.blockedApps, id: \.self) { app in
                    Text(app.displayName + (app.scriptContains != nil ? " (command)" : ""))
                }
                Button("Turn into rules") { model.convertAppsToRules() }.disabled(!reachable)
            }
        }
    }

    @ViewBuilder private var schedulesSection: some View {
        if !model.draft.schedules.isEmpty {
            ScheduleSections(model: model)     // schedules made before rules could lock: edit or remove them here
        }
    }


    var body: some View {
        Form {
            ForEach(order.ids, id: \.self) { id in section(id) }
            ArrangeButton(order: order)
        }
        .formStyle(.grouped)
        .onAppear { sync() }
        .onChange(of: model.status == nil) { _ in sync() }
        .onChange(of: saved.lines) { _ in sync() }
        .sheet(isPresented: $model.showNewRule) {
            NewRuleSheet(model: model, onAdd: { addGuided($0) })
        }
    }

    static let manual = """
    block app:Steam, reddit.com            block an app (by name or bundle ID) or a whole website
    block app:Discord when 09:00-17:00 weekdays
    block app:Steam when locked            closed during any lock (a timer or a schedule)
    block script:yt-dlp when weekdays      a command-line tool or script (matches any part of its command)
    group games = app:Steam, app:Discord   a named list; use it as group:games in any rule
    block group:games when weekdays 09:00-17:00
    block group:games when until 2026-12-10T20:30   a timed block (or: focuslockctl block group:games for 2h)
    block everything when 22:00-07:00      lock the whole Mac (full screen) at those times
    downtime 23:00-07:00 daily             says when downtime is; blocks nothing by itself
    block everything when downtime         lock the whole Mac during downtime
    lock 23:00-07:00 daily                 nothing that loosens can be started (the same word as on your other devices)
    lock 23:00-07:00 daily pause           also stops waiting changes counting down
    lock when downtime
    lock until 2026-12-20
    quiet 23:00-07:00 daily                older way of writing lock … pause
    unblock reddit.com when weekends       an exception (waits the delay)
    limit app:Steam 1h30m                  daily time limit (apps only)
    limit app:Steam 30m when weekdays
    limit group:games 1h                   one shared pool for every app in the group
    goal group:games under 5h              a weekly target, shown in the weekly report (blocks nothing)
    block app:Steam when wifi "Home"       only on that Wi-Fi (the menu-bar padlock > Where am I? tells you the name)
    block app:Discord when near 51.5072 -0.1276 200m    within 200 m of a place
    block app:Steam friction               loosening it asks for a reason, 60 seconds, and a second confirmation
    intent app:Discord                     closed until you say what you are here for and for how long (5-30 min); counted in the weekly report
    intent app:Discord when 20:00-23:00
    block app:Steam when strikes 3 in 1h   closed once it was stopped 3 times in the last hour (stays closed until the 3 age out)
    protect app:Firefox                    can't be deleted, moved or updated while the line exists (removing the line waits the Rules delay)
    allow app:Notes priority 5             on block and allow lines, the higher priority wins before anything else is compared
    block app:Steam trial 7d               ends by itself 7 days after it was added (it stays on the list, paused)
    block app:Steam when locked            what the old Apps tab did: closed during any lock
    block script:yt-dlp                    a command-line tool or script
    check gaming, "celebrity gossip" on app:Steam
    cover app:Obsidian label "Web viewer" region 0.3,0.1,0.7,0.8   a barrier over part of an app's window
    cover app:Slack label "Sidebar" element "AXGroup||sidebar" when downtime
    check browsers                         no app named = the AI judges every installed app
    check gaming on downloads              the AI judges each yt-dlp video and stops it if it matches
                                           the AI judges the app against these
    uncheck gaming on app:Steam            an exception to a check (waits)
    downtime 23:00-07:00 daily             what `downtime` means in a condition
    define work = 09:00-17:00 weekdays     a named condition
    block app:Steam when work delay 2h     delay = how long loosening this line waits at least

    when: 09:00-17:00 | weekdays | weekends | mon,tue | daily | downtime
          usage app:Steam over 20m | strikes 3 in 1h | wifi "Name" | near LAT LON 200m | a name from define | and, or, not, ( )

    At the end of a line, in any order: friction | delay 2h | priority 5 | trial 7d
    Then: the highest priority wins; else the most specific target; else block beats allow.
    Websites are blocked by the browser extension, as a whole domain (no paths). Time is only counted for apps.
    """
}
#endif
