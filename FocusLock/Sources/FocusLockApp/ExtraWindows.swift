#if os(macOS)
import AppKit
import SwiftUI
import Charts
import CoreLocation
import FocusLockCore

/// Small windows for the newer features. Each is opened from the menu-bar menu.
final class ExtraWindows: NSObject, NSWindowDelegate {
    private var windows: [String: NSWindow] = [:]

    func show<Content: View>(_ id: String, title: String, size: NSSize, @ViewBuilder _ content: () -> Content) {
        if let existing = windows[id] {
            NSApp.activate(ignoringOtherApps: true)
            existing.makeKeyAndOrderFront(nil)
            return
        }
        let window = NSWindow(contentViewController: NSHostingController(rootView: content().font(Theme.body).tint(Theme.accent)))
        window.title = title
        window.styleMask = [.titled, .closable, .miniaturizable, .resizable]
        window.setContentSize(size)
        window.isReleasedWhenClosed = false
        window.delegate = self
        window.center()
        windows[id] = window
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
    }

    func close(_ id: String) {
        windows[id]?.close()
    }

    func windowWillClose(_ notification: Notification) {
        guard let window = notification.object as? NSWindow else { return }
        windows = windows.filter { $0.value !== window }
    }
}

private func onMain(_ work: @escaping () -> Void) { DispatchQueue.main.async(execute: work) }

// MARK: - Rule history

struct HistoryView: View {
    let client: DaemonClient
    @State private var entries: [RuleHistoryEntry] = []
    @State private var message = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HelpText("Every change to your rules, newest first. Undo puts the lines back; putting back something stricter is instant, putting back something looser waits the Rules delay like any other change.")
            if !message.isEmpty { Text(message).font(Theme.body).foregroundColor(Theme.orange) }
            List(entries) { entry in
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(entry.summary).font(Theme.body)
                        HelpText("\(entry.at.formatted(date: .abbreviated, time: .shortened)) - \(entry.source)\(entry.undone ? " - undone" : "")")
                    }
                    Spacer()
                    Button("Undo") { undo(entry) }.disabled(entry.undone)
                }
                .padding(.vertical, 2)
            }
            HStack { Spacer(); Button("Refresh") { load() } }
        }
        .padding(16)
        .frame(minWidth: 560, minHeight: 360)
        .onAppear { load() }
    }

    private func load() {
        client.request("ruleHistory", as: [RuleHistoryEntry].self) { result in
            onMain {
                switch result {
                case .success(let list): entries = list
                case .failure(let error): message = String(describing: error)
                }
            }
        }
    }

    private func undo(_ entry: RuleHistoryEntry) {
        client.command("undoRule", body: ["id": entry.id.uuidString]) { result in
            onMain {
                switch result {
                case .success: message = "Done. A looser line may be waiting for its delay."
                case .failure(let error): message = String(describing: error)
                }
                load()
            }
        }
    }
}

// MARK: - Stats

struct StatsView: View {
    let client: DaemonClient
    @State private var report: WeeklyReport?
    @State private var message = "Loading..."

    var body: some View {
        ScrollView {
            if let report = report {
                VStack(alignment: .leading, spacing: 18) {
                    summary(report)
                    Text("Minutes per day").font(Theme.headline)
                    Chart(report.days, id: \.day) { day in
                        BarMark(x: .value("Day", String(day.day.suffix(5))), y: .value("Minutes", day.minutes))
                    }
                    .frame(height: 160)
                    if !report.apps.isEmpty {
                        Text("Where the week went (this week and last)").font(Theme.headline)
                        let top = Array(report.apps.prefix(8))
                        Chart {
                            ForEach(top, id: \.name) { app in
                                BarMark(x: .value("Minutes", app.minutes), y: .value("App", app.name))
                                    .position(by: .value("Week", "This week"))
                                    .foregroundStyle(by: .value("Week", "This week"))
                                BarMark(x: .value("Minutes", app.previous), y: .value("App", app.name))
                                    .position(by: .value("Week", "Last week"))
                                    .foregroundStyle(by: .value("Week", "Last week"))
                            }
                        }
                        .frame(height: CGFloat(top.count) * 46 + 40)
                    }
                    if !report.goals.isEmpty {
                        Text("Goals").font(Theme.headline)
                        ForEach(report.goals, id: \.label) { goal in
                            HStack {
                                Image(systemName: goal.met ? "checkmark.circle.fill" : "xmark.circle.fill")
                                    .foregroundColor(goal.met ? Theme.green : Theme.red)
                                    .accessibilityLabel(goal.met ? "Met" : "Missed")
                                Text("\(goal.label): \(Int(goal.usedMinutes.rounded())) of \(goal.limitMinutes) min")
                                Spacer()
                            }
                            ProgressView(value: min(goal.usedMinutes, Double(max(goal.limitMinutes, 1))), total: Double(max(goal.limitMinutes, 1)))
                        }
                    }
                    if !report.intents.isEmpty {
                        Text("What you opened things for").font(Theme.headline)
                        Chart(report.intents, id: \.app) { stat in
                            BarMark(x: .value("Sessions", stat.sessions), y: .value("App", stat.app))
                        }
                        .frame(height: CGFloat(report.intents.count) * 34 + 30)
                    }
                    HelpText("Loosening requests: \(report.requests.count) (\(report.appliedCount) went through, \(report.cancelledCount) cancelled). Stops by the AI filter: \(report.filterBlocks).")
                }
                .padding(18)
            } else {
                Text(message).padding(40)
            }
        }
        .frame(minWidth: 560, minHeight: 480)
        .onAppear {
            client.weeklyReport { result in
                onMain {
                    switch result {
                    case .success(let value): report = value
                    case .failure(let error): message = String(describing: error)
                    }
                }
            }
        }
    }

    @ViewBuilder private func summary(_ report: WeeklyReport) -> some View {
        let tracked = max(report.trackedDays, 1)
        let average = report.totalMinutes / Double(tracked)
        let change = report.previousMinutes > 0 ? (report.totalMinutes - report.previousMinutes) / report.previousMinutes * 100 : nil
        let tracking = report.days.filter { $0.minutes > 0 }
        HStack(spacing: 28) {
            stat("This week", Self.hours(report.totalMinutes))
            stat("Per day", Self.hours(average))
            if let change = change { stat("Vs last week", String(format: "%+.0f%%", change)) }
            if let low = tracking.min(by: { $0.minutes < $1.minutes }) { stat("Lightest day", String(low.day.suffix(5))) }
            if let high = tracking.max(by: { $0.minutes < $1.minutes }) { stat("Busiest day", String(high.day.suffix(5))) }
        }
    }

    private func stat(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading) {
            Text(value).font(Theme.title).bold()
            Text(label).font(Theme.caption).foregroundColor(Theme.muted)
        }
    }

    static func hours(_ minutes: Double) -> String {
        let total = Int(minutes.rounded())
        return total >= 60 ? "\(total / 60)h \(total % 60)m" : "\(total)m"
    }
}

// MARK: - Partner password

struct PartnerView: View {
    let client: DaemonClient
    /// Shown under the partner password (the rule sharing that used to be its own page).
    var footer: AnyView = AnyView(EmptyView())
    @State private var info = PartnerInfo(isSet: false, email: nil, waitingForPartner: [])
    @State private var password = ""
    @State private var confirm = ""
    @State private var email = ""
    @State private var current = ""
    @State private var message = ""
    @State private var codeKey = ""
    @State private var setup: PartnerCodeSetup?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                HelpText("A partner password is held by someone else. With it set, every change that loosens Focus Filter Suite needs the password as well as the delay: the delay runs first, then the change waits for your partner to type it. Making things stricter never needs it.")
                if !message.isEmpty { Text(message).foregroundColor(Theme.orange) }
                if !info.isSet {
                    Text("Set it with your partner next to you, and don't keep a note of it.").font(Theme.headline)
                    SecureField("Password", text: $password)
                    SecureField("Again", text: $confirm)
                    TextField("Partner's email (optional, for your weekly report)", text: $email)
                    Button("Set the partner password") { set(currentPassword: "") }
                        .disabled(password.count < 4 || password != confirm)
                } else {
                    Text("A partner password is set.").font(Theme.headline)
                    if !info.waitingForPartner.isEmpty {
                        Text("Waiting for the partner to approve:").font(Theme.headline)
                        ForEach(info.waitingForPartner) { change in
                            HStack {
                                Text(change.summary)
                                Spacer()
                                Button("Approve...") { approve(change) }
                                    .accessibilityLabel("Approve: \(change.summary)")
                            }
                        }
                    }
                    if let others = info.otherRequests, !others.isEmpty {
                        Text("Waiting on your other devices").font(Theme.headline)
                        ForEach(others) { request in
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(request.change)
                                    Text(request.from).font(Theme.caption).foregroundColor(Theme.muted)
                                }
                                Spacer()
                                Button("Approve with code...") { approveRemote(request) }
                                    .disabled(info.hasCode != true)
                                    .accessibilityLabel("Approve on \(request.from): \(request.change)")
                            }
                        }
                    }
                    Divider()
                    partnerCodeSection
                    Divider()
                    if let address = info.email {
                        Button("Email my weekly report to \(address)") { emailReport(address) }
                    }
                    Text("Change it (needs the current one)").font(Theme.headline)
                    SecureField("Current password", text: $current)
                    SecureField("New password", text: $password)
                    SecureField("New password again", text: $confirm)
                    TextField("Partner's email", text: $email)
                    HStack {
                        Button("Change") { set(currentPassword: current) }
                            .disabled(current.isEmpty || password.count < 4 || password != confirm)
                        Button("Remove it") { remove() }.disabled(current.isEmpty)
                    }
                    Button("I forgot it (it goes away after 7 days)") { forgot() }
                }
                footer
            }
            .padding(18)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .onAppear { load() }
    }

    private func load() {
        client.request("partnerInfo", as: PartnerInfo.self) { result in
            onMain {
                if case .success(let value) = result { info = value; if email.isEmpty { email = value.email ?? "" } }
            }
        }
    }

    private func finish(_ result: Result<Void, ClientError>, ok: String) {
        onMain {
            switch result {
            case .success: message = ok; password = ""; confirm = ""; current = ""
            case .failure(let error): message = String(describing: error)
            }
            load()
        }
    }

    private func set(currentPassword: String) {
        client.command("setPartner", body: ["password": password, "email": email, "current": currentPassword]) { finish($0, ok: "Saved.") }
    }

    private func remove() {
        client.command("removePartner", body: ["current": current]) { finish($0, ok: "Removed.") }
    }

    private func forgot() {
        client.command("forgotPartner") { finish($0, ok: "The password will be removed in a week.") }
    }

    private func approve(_ change: PendingChange) {
        let ask = info.hasCode == true ? "Your partner types their password, or reads out the 6-digit code from their authenticator." : change.summary
        guard let typed = Dialogs.prompt(title: "Partner approval", message: change.summary + "\n\n" + ask, secure: true) else { return }
        let isCode = info.hasCode == true && typed.filter({ $0.isNumber }).count == 6 && typed.allSatisfy { $0.isNumber || $0 == " " }
        client.command("approvePending", body: ["id": change.id.uuidString, isCode ? "code" : "password": typed]) { finish($0, ok: "Approved.") }
    }

    private func approveRemote(_ request: PartnerRequest) {
        guard let typed = Dialogs.prompt(title: "Approve on another device", message: request.change + "\n\nYour partner reads out the 6-digit code from their authenticator.", secure: true) else { return }
        client.command("approveRemote", body: ["id": request.id, "code": typed]) { finish($0, ok: "Approved. The other device lets it through at its next sync.") }
    }

    /// SUITE-SPEC.md §10: one key in the partner's authenticator, the same on every device, so a code approves anywhere.
    @ViewBuilder private var partnerCodeSection: some View {
        Text("Partner code").font(Theme.headline)
        HelpText("With a partner code, your partner can approve from any of your devices with a code from their authenticator app. Use the same key on every device: make it on one, then paste it on the others. The key is shown once and never synced.")
        if let setup = setup {
            Text("Send this to your partner to add to their authenticator, and paste the key on your other devices. It isn't shown again.")
                .font(Theme.caption).foregroundColor(Theme.muted)
            Text(setup.key).font(Theme.mono).textSelection(.enabled).accessibilityLabel("Partner key")
            Text(setup.link).font(Theme.mono).textSelection(.enabled).accessibilityLabel("Authenticator link")
            Button("Done") { self.setup = nil }
        } else if info.hasCode == true {
            Text("A partner code is set on this Mac.").foregroundColor(Theme.green)
            HStack {
                SecureField("Partner password", text: $current)
                Button("Remove the code") {
                    client.command("removePartnerCode", body: ["password": current]) { finish($0, ok: "The partner code was removed.") }
                }.disabled(current.isEmpty)
            }
        } else {
            SecureField("Partner password", text: $current)
            TextField("Key from your other device (leave empty to make a new one)", text: $codeKey)
            Button(codeKey.isEmpty ? "Make a partner code" : "Use this key") {
                client.request("setPartnerCode", body: ["key": codeKey, "password": current], as: PartnerCodeSetup.self) { result in
                    onMain {
                        switch result {
                        case .success(let value): setup = value; codeKey = ""; current = ""; message = ""
                        case .failure(let error): message = String(describing: error)
                        }
                        load()
                    }
                }
            }.disabled(current.isEmpty)
        }
    }

    private func emailReport(_ address: String) {
        client.weeklyReport { result in
            onMain {
                guard case .success(let report) = result else { return }
                let body = String(report.text().prefix(1800))
                var parts = URLComponents()
                parts.scheme = "mailto"
                parts.path = address
                parts.queryItems = [URLQueryItem(name: "subject", value: "My Focus Filter Suite week"), URLQueryItem(name: "body", value: body)]
                if let url = parts.url { NSWorkspace.shared.open(url) }
            }
        }
    }
}

// MARK: - Local model

struct LocalAIView: View {
    let client: DaemonClient
    @State private var enabled = false
    @State private var host = "http://localhost:11434"
    @State private var model = "gemma3:4b"
    @State private var first = false
    @State private var message = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HelpText("Use a model running on this Mac (Ollama) for the AI checks instead of an API key. Nothing leaves your Mac, and there is no key to delete. Install Ollama, then run `ollama pull gemma3:4b` in Terminal (or any model you prefer; small models guess worse than Claude).")
            Toggle("Use the local model for AI checks", isOn: $enabled)
            TextField("Address", text: $host)
            TextField("Model", text: $model)
            Picker("When it is on", selection: $first) {
                Text("Local, Claude only if it is off").tag(false)
                Text("Local first, Claude when unsure").tag(true)
            }
            .pickerStyle(.radioGroup).horizontalRadioGroupLayout().labelsHidden().disabled(!enabled)
            if !message.isEmpty { Text(message).foregroundColor(Theme.orange) }
            HStack {
                Button("Check connection") { check() }
                Button("Save") { save() }
            }
            HelpText("With an API key saved, Claude answers whenever the local model can't. Asking Claude less (local first, then local only) waits the AI delay, and asking it more is instant. With no key, turning it off waits.")
            Spacer()
        }
        .padding(18)
        .frame(minWidth: 520, minHeight: 300)
        .onAppear {
            client.request("localAIInfo", as: LocalAISettings.self) { result in
                onMain {
                    if case .success(let value) = result { enabled = value.enabled; host = value.host; model = value.model; first = value.first == true }
                }
            }
        }
    }

    private func save() {
        client.command("setLocalAI", body: ["enabled": enabled ? "true" : "false", "host": host, "model": model, "first": first ? "true" : "false"]) { result in
            onMain {
                switch result {
                case .success: message = "Saved. A change that has to wait is listed under Waiting on the Today page."
                case .failure(let error): message = String(describing: error)
                }
            }
        }
    }

    private func check() {
        guard let url = URL(string: host.trimmingCharacters(in: CharacterSet(charactersIn: "/ ")) + "/api/tags") else {
            message = "That address doesn't look right."
            return
        }
        message = "Checking..."
        URLSession.shared.dataTask(with: url) { data, _, error in
            onMain {
                guard error == nil, let data = data,
                      let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
                      let models = json["models"] as? [[String: Any]] else {
                    message = "Can't reach Ollama there. Is it running?"
                    return
                }
                let names = models.compactMap { $0["name"] as? String }
                let wanted = model.lowercased()
                if names.contains(where: { $0.lowercased() == wanted || $0.lowercased().hasPrefix(wanted + ":") }) {
                    message = "Ollama is running and has \(model)."
                } else {
                    message = "Ollama is running, but not \(model). Run `ollama pull \(model)`. It has: " + names.joined(separator: ", ")
                }
            }
        }.resume()
    }
}

// MARK: - First-run setup guide

final class LocationAsker: NSObject, ObservableObject {
    private let manager = CLLocationManager()
    func ask() { manager.requestWhenInUseAuthorization() }
    var granted: Bool {
        switch manager.authorizationStatus {
        case .authorizedAlways, .authorized: return true
        default: return false
        }
    }
}

#endif
