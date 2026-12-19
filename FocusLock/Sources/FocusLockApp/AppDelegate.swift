#if os(macOS)
import AppKit
import SwiftUI
import UniformTypeIdentifiers
import FocusLockCore

final class AppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate, NSMenuDelegate {
    private let client = DaemonClient()
    private lazy var model = SettingsModel(client: client)
    private let overlay = OverlayController()
    private let coverController = CoverController()
    private let picker = ElementPicker()
    /// The quick actions live in the Dock icon's right-click menu and in the menu-bar icon.
    private var dockMenu: NSMenu?
    private var statusItem: NSStatusItem?
    private var statusMenu = NSMenu()
    private var statusIconState: MenuBarIcon.State?
    private let environment = EnvironmentWatcher()
    private let calendar = CalendarWatcher()
    private let toast = Toast()
    private lazy var intents = IntentPrompter(client: client, toast: toast)
    private var pollCount = 0
    private var shownWarnings = Set<String>()
    private var lastWarningCheck = Date.distantPast
    private let notifier = Notifier()
    private var environmentTimer: Timer?
    private var usageTimer: Timer?
    private var settingsWindow: NSWindow?
    private let extras = ExtraWindows()
    private var sharedTimer: Timer?
    private static let sharedURLKey = "sharedRulesURL"
    private var pollTimer: Timer?
    private lazy var ollama = OllamaStarter(daemon: model.daemon)
    private var lastStatus: EngineStatus?
    private var failures = 0

    private static let openSettingsNotification = Notification.Name("com.focuslock.openSettings")

    func applicationDidFinishLaunching(_ notification: Notification) {
        AppearanceChoice.apply(UserDefaults.standard.string(forKey: "appearance") ?? AppearanceChoice.system.rawValue)
        toast.onShow = { [weak self] text in self?.model.flash(text, error: false) }
        toast.onNotify = { [weak self] title, message in self?.notifier.notify(title: title, message: message) }
        // Only one copy should run. If another is already up (for example the login agent's copy),
        // ask it to show its settings window and quit this one.
        let myPID = ProcessInfo.processInfo.processIdentifier
        let others = NSRunningApplication.runningApplications(withBundleIdentifier: "com.focuslock.app")
            .filter { $0.processIdentifier != myPID }
        if !others.isEmpty {
            if !CommandLine.arguments.contains("--background") {
                DistributedNotificationCenter.default().postNotificationName(
                    Self.openSettingsNotification, object: nil, userInfo: nil, deliverImmediately: true
                )
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { exit(0) }
            return
        }
        DistributedNotificationCenter.default().addObserver(
            forName: Self.openSettingsNotification, object: nil, queue: .main
        ) { [weak self] _ in self?.openSettings() }

        NSApp.setActivationPolicy(.regular)     // a normal app with a Dock icon
        installMainMenu()
        installStatusItem()
        rebuildMenu(status: nil)
        startUsageReporting()
        ollama.start()
        model.onPickElement = { [weak self] in self?.pickElement() }
        model.onShowReport = { [weak self] in self?.showReport() }
        model.onShowBlockLog = { [weak self] in self?.showBlockLog() }
        model.onAction = { [weak self] action in
            switch action {
            case "import-extension": self?.importFromExtension()
            case "import-rules": self?.importFocusRulesFromMenu()
            case "gist": self?.sharedURLFromMenu()
            case "export": self?.exportFocusRulesFromMenu()
            case "where-am-i": self?.showWhereAmI()
            default: break
            }
        }
        // Keep rules in step with a pasted focus-rules gist (if there is one): soon after launch, then every half hour.
        DispatchQueue.main.asyncAfter(deadline: .now() + 20) { [weak self] in self?.syncSharedRules(silent: true) }
        sharedTimer = Timer.scheduledTimer(withTimeInterval: 1800, repeats: true) { [weak self] _ in self?.syncSharedRules(silent: true) }
        // First run: open the window; the getting-started list on Today walks through the rest, until it is done.
        if !UserDefaults.standard.bool(forKey: "mainWindowShownOnce") {
            UserDefaults.standard.set(true, forKey: "mainWindowShownOnce")
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { [weak self] in self?.openSettings() }
        }

        NotificationCenter.default.addObserver(
            forName: NSApplication.didChangeScreenParametersNotification,
            object: nil, queue: .main
        ) { [weak self] _ in self?.overlay.rebuildIfVisible() }

        // The downtime screen can ask for the downtime to end early (after the Schedules delay).
        overlay.onEndDowntime = { [weak self] in
            self?.client.requestEndDowntime { result in
                DispatchQueue.main.async {
                    switch result {
                    case .success: self?.poll()
                    case .failure(let error): self?.overlay.showError(String(describing: error))
                    }
                }
            }
        }
        overlay.onCancelEnd = { [weak self] in
            guard let id = self?.lastStatus?.pending.first(where: { $0.action == .endDowntime })?.id else { return }
            self?.client.cancelPending(id: id) { result in
                DispatchQueue.main.async {
                    switch result {
                    case .success: self?.poll()
                    case .failure(let error): self?.overlay.showError(String(describing: error))
                    }
                }
            }
        }

        environmentTimer = Timer.scheduledTimer(withTimeInterval: 30, repeats: true) { [weak self] _ in self?.reportEnvironmentIfWanted() }
        pollTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in self?.poll() }
        poll()

        // The login agent starts us with --background (menu bar only). Opening the app yourself
        // from Applications or Spotlight shows the settings window.
        if !CommandLine.arguments.contains("--background") {
            openSettings()
        }
    }

    /// Refuse to quit while a lock is running. (The daemon also relaunches us if we are killed.)
    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        (lastStatus?.isLocked ?? false) ? .terminateCancel : .terminateNow
    }

    /// Right-clicking the Dock icon shows the quick actions (lock for 20 / 60 minutes, waiting changes).
    func applicationDockMenu(_ sender: NSApplication) -> NSMenu? { dockMenu }

    /// Closing the settings window must not quit the app.
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        false
    }

    /// Clicking the app in Applications / Dock while it is already running opens the window.
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        openSettings()
        return true
    }

    // MARK: - Settings window

    /// Every few seconds tells the daemon which app is in front, so it can count the day's time for limits.
    private func startUsageReporting() {
        // In the common run-loop modes, so it keeps beating while a dialog is open.
        let timer = Timer(timeInterval: 5, repeats: true) { [weak self] _ in
            guard let self = self else { return }
            // Always say "I'm alive" (a report with no time in it); the daemon restarts this app if it stops hearing it.
            self.client.reportUsage(bundleID: "", name: "", seconds: 0)
            guard let app = NSWorkspace.shared.frontmostApplication,
                  app.bundleIdentifier != Bundle.main.bundleIdentifier else { return }
            self.client.reportUsage(bundleID: app.bundleIdentifier ?? "", name: app.localizedName ?? "", seconds: 5)
        }
        RunLoop.main.add(timer, forMode: .common)
        usageTimer = timer
    }

    @objc private func pickElementFromMenu() { pickElement() }
    @objc private func showReportFromMenu() { showReport() }
    @objc private func showBlockLogFromMenu() { showBlockLog() }
    @objc private func importFromMenu() { importFromExtension() }

    // MARK: - Shared focus-rules file

    @objc private func importFocusRulesFromMenu() {
        NSApp.activate(ignoringOtherApps: true)
        let panel = NSOpenPanel()
        panel.message = "Choose a focus-rules.json file"
        panel.allowedContentTypes = [.json]
        guard panel.runModal() == .OK, let url = panel.url, let text = try? String(contentsOf: url, encoding: .utf8) else { return }
        runSharedImport(text, silent: false)
    }

    @objc private func sharedURLFromMenu() {
        let current = UserDefaults.standard.string(forKey: Self.sharedURLKey) ?? ""
        guard let typed = prompt(title: "Focus-rules gist link",
                                 message: "Paste the raw link of focus-rules.json from your gist. Focus Filter Suite reads it now and every half hour while it runs. Leave it empty to stop.",
                                 secure: false, placeholder: current.isEmpty ? "https://gist.githubusercontent.com/..." : current) else { return }
        let text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.isEmpty {
            UserDefaults.standard.removeObject(forKey: Self.sharedURLKey)
            alert("Stopped reading a gist.")
            return
        }
        guard let url = URL(string: text), url.scheme == "https", url.host != nil else {
            alert("The link must start with https://")
            return
        }
        UserDefaults.standard.set(text, forKey: Self.sharedURLKey)
        syncSharedRules(silent: false)
    }

    /// Reads the pasted link and brings the rules in line with it. Only tightening applies at once; whatever the file
    /// has dropped waits the Rules delay like any other loosening.
    private func syncSharedRules(silent: Bool) {
        guard let text = UserDefaults.standard.string(forKey: Self.sharedURLKey), let url = URL(string: text), url.scheme == "https" else { return }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 20)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        URLSession.shared.dataTask(with: request) { [weak self] data, response, error in
            DispatchQueue.main.async {
                guard let self = self else { return }
                guard error == nil, (response as? HTTPURLResponse)?.statusCode == 200, let data = data, data.count < 2_000_000,
                      let body = String(data: data, encoding: .utf8) else {
                    if !silent { self.alert("Couldn't read that link.") }
                    return
                }
                self.runSharedImport(body, silent: silent)
            }
        }.resume()
    }

    private func runSharedImport(_ text: String, silent: Bool) {
        client.request("importShared", body: ["json": text], as: SharedImportOutcome.self) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                switch result {
                case .success(let outcome):
                    self.poll()
                    if silent && outcome.added.isEmpty && outcome.waiting.isEmpty { return }
                    var lines = ["\(outcome.added.count) rule(s) added, \(outcome.unchanged) already there."]
                    if !outcome.waiting.isEmpty {
                        lines.append("\(outcome.waiting.count) rule(s) are no longer in the file; removing them waits the Rules delay.")
                    }
                    if !outcome.skipped.isEmpty {
                        lines.append("\nLeft out (\(outcome.skipped.count)):")
                        lines += outcome.skipped.prefix(6).map { "- " + $0 }
                    }
                    self.presentText("Shared rules", lines.joined(separator: "\n"))
                case .failure(let error):
                    if !silent { self.alert(String(describing: error)) }
                }
            }
        }
    }

    @objc private func exportFocusRulesFromMenu() {
        NSApp.activate(ignoringOtherApps: true)
        let panel = NSSavePanel()
        panel.nameFieldStringValue = "focus-rules.json"
        panel.message = "If you pick a file that already exists, its other entries are kept."
        panel.allowedContentTypes = [.json]
        guard panel.runModal() == .OK, let url = panel.url else { return }
        let existing = (try? String(contentsOf: url, encoding: .utf8)) ?? ""
        client.request("exportShared", body: ["existing": existing], as: SharedExport.self) { [weak self] result in
            DispatchQueue.main.async {
                switch result {
                case .success(let export):
                    do {
                        try export.json.write(to: url, atomically: true, encoding: .utf8)
                        self?.alert("Saved \(url.lastPathComponent).")
                    } catch {
                        self?.alert("Couldn't save the file: \(error.localizedDescription)")
                    }
                case .failure(let error): self?.alert(String(describing: error))
                }
            }
        }
    }

    /// Reads a list of sites or rules exported from the Focus Filter extension, shows what it would add, and adds it.
    private func importFromExtension() {
        NSApp.activate(ignoringOtherApps: true)
        let panel = NSOpenPanel()
        panel.message = "Choose the rules or site list exported from the extension (.json or .txt)"
        panel.allowedContentTypes = [.json, .plainText, .text]
        guard panel.runModal() == .OK, let url = panel.url,
              let text = try? String(contentsOf: url, encoding: .utf8) else { return }
        let existing = lastStatus?.rules.lines ?? []
        let result = ExtensionImport.parse(text, existing: existing)
        guard !result.lines.isEmpty else {
            alert(result.skipped.isEmpty ? "Nothing new to add." : "Nothing could be read as a rule.\n\n" + result.skipped.prefix(8).joined(separator: "\n"))
            return
        }
        var preview = result.lines.prefix(14).joined(separator: "\n")
        if result.lines.count > 14 { preview += "\n... and \(result.lines.count - 14) more" }
        if !result.skipped.isEmpty { preview += "\n\nLeft out (\(result.skipped.count)):\n" + result.skipped.prefix(5).joined(separator: "\n") }
        guard confirm(title: "Add \(result.lines.count) rules?", message: preview, yes: "Add them", no: "Cancel") else { return }
        client.updateRules(RulesUpdate(add: result.lines)) { [weak self] outcome in
            DispatchQueue.main.async {
                switch outcome {
                case .success: self?.poll()
                case .failure(let error): self?.alert(String(describing: error))
                }
            }
        }
    }

    /// What is blocked right now and why, and the last times something was stopped.
    private func showBlockLog() {
        client.blockLog { [weak self] result in
            DispatchQueue.main.async {
                switch result {
                case .success(let view): self?.presentText("Why was this blocked?", view.text())
                case .failure(let error): self?.alert(String(describing: error))
                }
            }
        }
    }

    /// The last seven days in plain text.
    private func showReport() {
        client.weeklyReport { [weak self] result in
            DispatchQueue.main.async {
                switch result {
                case .success(let report): self?.presentText("Your week", report.text())
                case .failure(let error): self?.alert(String(describing: error))
                }
            }
        }
    }

    private func presentText(_ title: String, _ text: String) {
        NSApp.activate(ignoringOtherApps: true)
        let scroll = NSTextView.scrollableTextView()
        scroll.frame = NSRect(x: 0, y: 0, width: 560, height: 400)
        if let view = scroll.documentView as? NSTextView {
            view.isEditable = false
            view.font = NSFont.monospacedSystemFont(ofSize: 12, weight: .regular)
            view.string = text
        }
        let alert = NSAlert()
        alert.messageText = title
        alert.accessoryView = scroll
        alert.addButton(withTitle: "Close")
        alert.runModal()
    }

    /// Hides the settings window, lets you click a part of any app, asks for a label, and adds a `cover` rule.
    private func pickElement() {
        guard !picker.isRunning else { return }
        let hadSettings = settingsWindow?.isVisible ?? false
        settingsWindow?.orderOut(nil)
        picker.start { [weak self] picked in
            guard let self = self else { return }
            defer { if hadSettings { self.openSettings() } }
            guard let picked = picked else {
                if !AX.trusted { self.explainAccessibility() }
                return
            }
            NSApp.activate(ignoringOtherApps: true)
            let field = NSTextField(string: picked.spec.label)
            field.frame = NSRect(x: 0, y: 0, width: 280, height: 24)
            let alert = NSAlert()
            alert.messageText = "Cover this part of \(picked.appName)?"
            let follow = picked.canFollow ? "" : "\n\nThis app gives nothing to recognise this part by, so the cover will stay in one place and will not follow scrolling or page changes."
            alert.informativeText = "Adding a cover is instant. Removing it later waits the Rules delay." + follow + "\n\nText shown on the cover:"
            alert.accessoryView = field
            alert.addButton(withTitle: "Add cover")
            alert.addButton(withTitle: "Cancel")
            guard alert.runModal() == .alertFirstButtonReturn else { return }
            var spec = picked.spec
            let label = field.stringValue.trimmingCharacters(in: .whitespaces)
            if !label.isEmpty { spec.label = label }
            let line = CoverSpec.line(app: picked.bundleID, spec)
            self.model.updateRules(RulesUpdate(add: [line]))
        }
    }

    /// One clear explanation instead of asking again and again.
    private func explainAccessibility() {
        NSApp.activate(ignoringOtherApps: true)
        let alert = NSAlert()
        alert.messageText = "Focus Filter Suite needs the Accessibility permission"
        alert.informativeText = """
        1. Open System Settings > Privacy & Security > Accessibility.
        2. Switch FocusLock on. If it is already on but this message keeps coming back, select it, press the minus (-) button to remove it, then press plus (+) and add FocusLock again. macOS forgets the permission when the app is rebuilt, because the new build has a different signature.
        3. Quit FocusLock (it restarts itself) and try again.

        To stop this after every rebuild, run: bash scripts/make-signing-cert.sh once, then rebuild.
        """
        alert.addButton(withTitle: "Open Accessibility Settings")
        alert.addButton(withTitle: "Cancel")
        if alert.runModal() == .alertFirstButtonReturn { AX.openSettings() }
    }

    private func showAlert(_ title: String, _ text: String) {
        NSApp.activate(ignoringOtherApps: true)
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = text
        alert.runModal()
    }

    @objc private func openSettings() {
        if settingsWindow == nil {
            let hosting = NSHostingController(rootView: SettingsView(model: model))
            let window = NSWindow(contentViewController: hosting)
            window.title = "Focus Filter Suite"
            window.styleMask = [.titled, .closable, .miniaturizable, .resizable]
            window.setContentSize(NSSize(width: 900, height: 640))
            window.contentMinSize = SettingsView.minimumSize
            window.isReleasedWhenClosed = false
            window.delegate = self
            window.center()
            settingsWindow = window
        }
        model.refreshConfig(force: false)
        NSApp.activate(ignoringOtherApps: true)
        settingsWindow?.makeKeyAndOrderFront(nil)
    }

    func windowShouldClose(_ sender: NSWindow) -> Bool {
        guard model.isDirty else { return true }
        let discard = Dialogs.confirm(
            title: "Discard unsaved changes?",
            message: "You changed some settings but haven't saved them.",
            yes: "Discard", no: "Keep editing"
        )
        if discard { model.revert() }
        return discard
    }

    /// Without a main menu, Cmd-C / Cmd-V / Cmd-W don't work in text fields and windows.
    private func installMainMenu() {
        let main = NSMenu()

        let appItem = NSMenuItem()
        main.addItem(appItem)
        let appMenu = NSMenu()
        appItem.submenu = appMenu
        appMenu.addItem(withTitle: "About Focus Filter Suite", action: #selector(NSApplication.orderFrontStandardAboutPanel(_:)), keyEquivalent: "")
        appMenu.addItem(.separator())
        let settingsItem = NSMenuItem(title: "Settings...", action: #selector(goToSection(_:)), keyEquivalent: ",")
        settingsItem.target = self
        settingsItem.representedObject = AppSection.settings.rawValue
        appMenu.addItem(settingsItem)
        appMenu.addItem(.separator())
        appMenu.addItem(withTitle: "Hide Focus Filter Suite", action: #selector(NSApplication.hide(_:)), keyEquivalent: "h")
        appMenu.addItem(.separator())
        appMenu.addItem(withTitle: "Quit Focus Filter Suite", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")

        let editItem = NSMenuItem()
        main.addItem(editItem)
        let editMenu = NSMenu(title: "Edit")
        editItem.submenu = editMenu
        editMenu.addItem(withTitle: "Undo", action: Selector(("undo:")), keyEquivalent: "z")
        editMenu.addItem(withTitle: "Redo", action: Selector(("redo:")), keyEquivalent: "Z")
        editMenu.addItem(.separator())
        editMenu.addItem(withTitle: "Cut", action: #selector(NSText.cut(_:)), keyEquivalent: "x")
        editMenu.addItem(withTitle: "Copy", action: #selector(NSText.copy(_:)), keyEquivalent: "c")
        editMenu.addItem(withTitle: "Paste", action: #selector(NSText.paste(_:)), keyEquivalent: "v")
        editMenu.addItem(withTitle: "Select All", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")

        // Go: the five tabs, Cmd-1 to Cmd-5, in the suite's order (SUITE-SPEC.md §2, §10).
        let goItem = NSMenuItem()
        main.addItem(goItem)
        let goMenu = NSMenu(title: "Go")
        goItem.submenu = goMenu
        for (index, section) in AppSection.allCases.enumerated() {
            let item = NSMenuItem(title: section.title, action: #selector(goToSection(_:)), keyEquivalent: "\(index + 1)")
            item.target = self
            item.representedObject = section.rawValue
            goMenu.addItem(item)
        }

        // Focus: start the last session, write a rule, cover part of an app.
        let focusItem = NSMenuItem()
        main.addItem(focusItem)
        let focusMenu = NSMenu(title: "Focus")
        focusItem.submenu = focusMenu
        let startLast = NSMenuItem(title: "Start Last Session", action: #selector(startLastSession), keyEquivalent: "s")
        startLast.keyEquivalentModifierMask = [.command, .shift]
        startLast.target = self
        focusMenu.addItem(startLast)
        let newRule = NSMenuItem(title: "New Rule...", action: #selector(newRuleFromMenu), keyEquivalent: "n")
        newRule.target = self
        focusMenu.addItem(newRule)
        let lockHour = NSMenuItem(title: "Lock for an Hour...", action: #selector(lockHourFromMenu), keyEquivalent: "l")
        lockHour.keyEquivalentModifierMask = [.command, .shift]
        lockHour.target = self
        focusMenu.addItem(lockHour)

        let windowItem = NSMenuItem()
        main.addItem(windowItem)
        let windowMenu = NSMenu(title: "Window")
        windowItem.submenu = windowMenu
        windowMenu.addItem(withTitle: "Minimize", action: #selector(NSWindow.performMiniaturize(_:)), keyEquivalent: "m")
        windowMenu.addItem(withTitle: "Close", action: #selector(NSWindow.performClose(_:)), keyEquivalent: "w")

        NSApp.mainMenu = main
    }

    // MARK: - Polling

    private func poll() {
        client.status { [weak self] result in
            DispatchQueue.main.async { self?.handle(result) }
        }
    }

    private func handle(_ result: Result<EngineStatus, ClientError>) {
        switch result {
        case .success(let status):
            failures = 0
            lastStatus = status
            render(status)
            coverController.update(status.covers ?? [])
            showWarnings(status)
            pollCount += 1
            if pollCount % 2 == 0, status.mode != .fullLock { intents.check() }
            model.apply(status: status)
        case .failure:
            failures += 1
            if failures >= 3 { model.markUnreachable() }
            // Keep the overlay up through a short daemon hiccup, but never trap you behind a
            // screen when the daemon has been gone for good (e.g. you uninstalled it).
            if failures > 30 {
                lastStatus = nil
                overlay.hide()
                NSApp.dockTile.badgeLabel = "offline"
            }
        }
    }

    private func render(_ status: EngineStatus) {
        if status.mode == .fullLock {
            overlay.show()
            let remaining = [status.timerRemaining, status.scheduleEndsIn].compactMap { $0 }.max()
            let canEnd = status.timerRemaining == nil && status.scheduleEndsIn != nil
            let waiting = status.pending.first { $0.action == .endDowntime }?.remaining
            overlay.update(remaining: remaining, reason: status.reason, canEnd: canEnd, endWaiting: waiting)
            overlay.reassert()
        } else if overlay.isVisible {
            overlay.hide()
        }

        if status.isLocked {
            let remaining = [status.timerRemaining, status.scheduleEndsIn].compactMap { $0 }.max()
            let text = remaining.map(OverlayController.format) ?? "on"
            NSApp.dockTile.badgeLabel = text
        } else {
            NSApp.dockTile.badgeLabel = nil
        }
        updateStatusIcon(MenuBarIcon.state(isLocked: status.isLocked, waitingCount: status.pending.count))
        rebuildMenu(status: status)
    }

    // MARK: - Warnings and where the Mac is

    /// Heads-ups 10 minutes and 1 minute before a lock, limit, downtime or session starts or ends (SUITE-SPEC.md §10).
    /// Each shows once, as an on-screen banner and, if switched on, a macOS notification.
    private func showWarnings(_ status: EngineStatus) {
        if status.mode == .fullLock { return }
        guard Date().timeIntervalSince(lastWarningCheck) >= 10 else { return }
        lastWarningCheck = Date()

        let usage = status.usageToday
        let defaults = UserDefaults.standard
        let now = status.now ?? Date()
        var warnings = RuleWarnings.upcoming(
            lines: status.rules.lines, usage: { AppUsage.minutes(for: $0, in: usage) }, now: now,
            downtimeActive: status.scheduleEndsIn != nil, lockActive: status.isLocked)
        warnings += RuleWarnings.upcomingStarts(lines: status.rules.lines, schedules: model.saved.schedules, now: now,
                                                lockEndsAt: status.timerRemaining.map { now.addingTimeInterval($0) })
        var running: [String: (started: Date, ends: Date)] = [:]
        for session in status.focusSessions ?? [] {
            if let ends = session.endsAt { running[session.name] = (started: now, ends: ends) }
        }
        warnings += RuleWarnings.sessions(lines: status.rules.lines, running: running, now: now)
        let notify = WarningPreferences.notifications(defaults)
        for warning in warnings where !shownWarnings.contains(warning.key) {
            shownWarnings.insert(warning.key)
            toast.show(title: warning.title, message: warning.message, notify: notify)
        }
        if shownWarnings.count > 300 { shownWarnings.removeAll() }
    }

    /// Only asks for Location (and only reports) when a rule actually mentions a Wi-Fi network or a place, and only
    /// asks for the calendar when a session says `when calendar`.
    private func reportEnvironmentIfWanted() {
        guard let lines = lastStatus?.rules.lines else { return }
        let place = lines.contains { let l = $0.lowercased(); return l.contains("wifi") || l.contains(" near ") }
        let calendarSessions = RuleParser.parsedRules(lines).contains { $0.session?.calendar != nil }
        guard place || calendarSessions else { return }
        if place { environment.start() }
        var report = place ? environment.snapshot() : EnvironmentReport()
        if calendarSessions {
            calendar.requestAccess()
            report.events = calendar.events()
        }
        client.reportEnvironment(report)
    }

    @objc private func showWhereAmI() {
        environment.start()
        let snapshot = environment.snapshot()
        var lines: [String] = []
        var text = "Wi-Fi: " + (snapshot.wifi ?? "not shown (macOS only shows it once Focus Filter Suite may use Location Services: System Settings > Privacy & Security > Location Services)")
        if let name = snapshot.wifi { lines.append("define here = wifi \"\(name)\"") }
        if let lat = snapshot.lat, let lon = snapshot.lon {
            text += String(format: "\nPlace: %.4f, %.4f", lat, lon)
            lines.append(String(format: "define here = near %.4f %.4f 200m", lat, lon))
        } else {
            text += "\nPlace: not known yet (allow Location for Focus Filter Suite, then try again in a minute)"
        }
        if !lines.isEmpty { text += "\n\nRule lines you can use:\n" + lines.joined(separator: "\n") + "\n\nThen: block app:Steam when not here" }
        NSApp.activate(ignoringOtherApps: true)
        let alert = NSAlert()
        alert.messageText = "Where this Mac is"
        alert.informativeText = text
        alert.addButton(withTitle: lines.isEmpty ? "Close" : "Copy rule lines")
        if !lines.isEmpty { alert.addButton(withTitle: "Close") }
        if alert.runModal() == .alertFirstButtonReturn, !lines.isEmpty {
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString(lines.joined(separator: "\n"), forType: .string)
        }
    }

    // MARK: - Menu

    /// A small padlock in the menu bar (an icon, no text). Its menu is rebuilt each time it is opened.
    private func installStatusItem() {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        statusMenu.delegate = self
        statusMenu.autoenablesItems = false
        item.menu = statusMenu
        statusItem = item
        updateStatusIcon(.unlocked)
    }

    /// Open padlock, closed padlock, or open with a small clock while a looser change waits out its delay.
    private func updateStatusIcon(_ state: MenuBarIcon.State) {
        guard statusIconState != state, let button = statusItem?.button else { return }
        statusIconState = state
        button.image = MenuBarIcon.image(state)     // a template image, tinted with the state's colour
        button.contentTintColor = MenuBarIcon.tint(state)
        button.imagePosition = .imageOnly
        button.title = ""
        button.toolTip = MenuBarIcon.description(state)
    }

    func menuNeedsUpdate(_ menu: NSMenu) {
        guard menu === statusMenu else { return }
        fillMenu(menu, status: lastStatus)
    }

    private func rebuildMenu(status: EngineStatus?) {
        let menu = NSMenu()
        fillMenu(menu, status: status)
        dockMenu = menu   // the Dock adds its own Quit item (which is refused while locked)
    }

    private func fillMenu(_ menu: NSMenu, status: EngineStatus?) {
        menu.removeAllItems()
        menu.autoenablesItems = false   // otherwise AppKit ignores our isEnabled settings

        let header = NSMenuItem(title: headerText(status), action: nil, keyEquivalent: "")
        header.isEnabled = false
        menu.addItem(header)

        let openItem = NSMenuItem(title: "Open Focus Filter Suite...", action: #selector(openSettings), keyEquivalent: ",")
        openItem.target = self
        menu.addItem(openItem)
        menu.addItem(.separator())

        let pick = NSMenuItem(title: "Cover part of an app...", action: #selector(pickElementFromMenu), keyEquivalent: "")
        pick.target = self
        menu.addItem(pick)

        // One line if something needs attention, which opens the Protection page.
        let problems = HealthChecks.rows(status: status, health: model.health, accessibility: AX.trusted, extensionsConfigured: !model.saved.protectedExtensions.isEmpty).filter { $0.level != .good }
        if status != nil, !problems.isEmpty {
            let attention = NSMenuItem(title: problems.count == 1 ? "1 thing needs attention..." : "\(problems.count) things need attention...",
                                       action: #selector(openProtectionFromMenu), keyEquivalent: "")
            attention.target = self
            menu.addItem(attention)
        }

        if let waiting = status?.pending, !waiting.isEmpty {
            menu.addItem(.separator())
            let title = NSMenuItem(title: "Waiting to take effect:", action: nil, keyEquivalent: "")
            title.isEnabled = false
            menu.addItem(title)
            for change in waiting.prefix(3) {
                let line = NSMenuItem(
                    title: change.awaitingPartner == true
                        ? "\(change.summary) - \(SuiteFormat.waitingForPartner)"
                        : "\(change.summary) - \(SuiteFormat.appliesIn(change.remaining))",
                    action: nil, keyEquivalent: ""
                )
                line.isEnabled = false
                menu.addItem(line)
            }
            if waiting.count > 3 {
                let more = NSMenuItem(title: "and \(waiting.count - 3) more...", action: #selector(openTodayFromMenu), keyEquivalent: "")
                more.target = self
                menu.addItem(more)
            }
        }
    }

    @objc private func goToSection(_ sender: NSMenuItem) {
        guard let raw = sender.representedObject as? String, let section = AppSection(rawValue: raw) else { return }
        model.section = section
        openSettings()
    }

    @objc private func startLastSession() {
        guard let name = model.lastSessionName else {
            model.section = .today
            openSettings()
            model.flash("Write a session under Rules first (for example: session deep 50m block reddit.com).", error: true)
            return
        }
        startSessionAsked(name, from: "menu")
    }

    @objc private func newRuleFromMenu() {
        model.section = .rules
        openSettings()
        model.showNewRule = true
    }

    @objc private func lockHourFromMenu() {
        guard confirm(title: "Lock everything for an hour?", message: "A lock can't be ended early.", yes: "Lock", no: "Cancel") else { return }
        start(minutes: 60, full: true)
    }

    // MARK: - focusfiltersuite:// links (SUITE-SPEC.md §10)

    /// Any app or page can open these, so they only start a session you wrote or open a tab (SuiteURL).
    func application(_ application: NSApplication, open urls: [URL]) {
        for url in urls {
            switch SuiteURL.parse(url) {
            case .startSession(let name)?: startSessionAsked(name, from: "link")
            case .open(let raw)?:
                if let section = AppSection(rawValue: raw) { model.section = section; openSettings() }
            case nil: NSLog("Ignored link %@", url.absoluteString)
            }
        }
    }

    /// Starts a written session. A strict one can't be ended early, so when a link asks for it, ask first:
    /// a page could otherwise lock you into hours of strict focus with one click.
    private func startSessionAsked(_ name: String, from source: String) {
        let session = model.status?.focusSessions?.first { $0.name == name }
        if source == "link", session?.strict ?? true {
            let length = session.map { SuiteFormat.minutes($0.minutes) } ?? "its full length"
            guard confirm(title: "Start strict session \"\(name)\"?",
                          message: "A link asked to start it. It runs for \(length) and can't be ended early.",
                          yes: "Start", no: "Cancel") else { return }
        }
        model.startSession(name)
    }

    @objc private func openProtectionFromMenu() { model.section = .protection; model.protectionPage = .checks; openSettings() }
    @objc private func openTodayFromMenu() { model.section = .today; openSettings() }

    private func headerText(_ status: EngineStatus?) -> String {
        guard let status = status else { return "Connecting to daemon..." }
        var parts: [String] = []
        if status.isLocked {
            parts.append("Locked (\(status.reason))")
        } else {
            parts.append("Not locked")
        }
        if !status.clockVerified { parts.append("clock not verified") }
        if status.tamperSuspected { parts.append("clock tampering noticed") }
        return parts.joined(separator: " - ")
    }

    private func timerItem(title: String, minutes: Int, full: Bool) -> NSMenuItem {
        let item = NSMenuItem(title: title, action: #selector(startFromMenu(_:)), keyEquivalent: "")
        item.target = self
        item.representedObject = ["minutes": minutes, "full": full] as [String: Any]
        return item
    }

    // MARK: - Actions

    @objc private func startFromMenu(_ sender: NSMenuItem) {
        guard let info = sender.representedObject as? [String: Any],
              let minutes = info["minutes"] as? Int,
              let full = info["full"] as? Bool else { return }
        start(minutes: minutes, full: full)
    }

    @objc private func customLock() {
        guard let text = prompt(title: "Custom lock", message: "How many minutes?", secure: false, placeholder: "20"),
              let minutes = Int(text.trimmingCharacters(in: .whitespaces)) else { return }
        start(minutes: minutes, full: true)
    }

    private func start(minutes: Int, full: Bool) {
        client.startTimer(minutes: minutes, fullLock: full) { [weak self] result in
            DispatchQueue.main.async {
                switch result {
                case .success: self?.poll()
                case .failure(let error): self?.alert(String(describing: error))
                }
            }
        }
    }

    // MARK: - Small dialogs

    private func prompt(title: String, message: String, secure: Bool, placeholder: String = "") -> String? {
        Dialogs.prompt(title: title, message: message, secure: secure, placeholder: placeholder)
    }

    private func confirm(title: String, message: String, yes: String, no: String) -> Bool {
        Dialogs.confirm(title: title, message: message, yes: yes, no: no)
    }

    private func alert(_ message: String) {
        Dialogs.alert(message)
    }
}
#endif
