#if os(macOS)
import Foundation
import FocusLockCore

// Command-line client for the daemon, handy for testing without the GUI.
// Rule of thumb: anything that makes FocusLock stricter happens at once; anything that makes it
// looser (remove-*, set-delay to a shorter time, uninstall) is queued and only happens
// after the delay of the tab it belongs to (default 0 = instant). See `focuslockctl status` for what is waiting.

let environment = ProcessInfo.processInfo.environment
let arguments = Array(CommandLine.arguments.dropFirst())
let client = DaemonClient()

func fail(_ message: String) -> Never {
    FileHandle.standardError.write(Data((message + "\n").utf8))
    exit(1)
}

func call<T>(_ body: (@escaping (Result<T, ClientError>) -> Void) -> Void) -> T {
    let semaphore = DispatchSemaphore(value: 0)
    var outcome: Result<T, ClientError>?
    body { result in
        outcome = result
        semaphore.signal()
    }
    if semaphore.wait(timeout: .now() + 15) == .timedOut { fail("error: timed out waiting for the daemon") }
    switch outcome {
    case .success(let value)?: return value
    case .failure(let error)?: fail("error: \(error)")
    case nil: fail("error: no reply")
    }
}

func hms(_ seconds: TimeInterval?) -> String {
    guard let seconds = seconds else { return "-" }
    let total = max(0, Int(seconds.rounded(.up)))
    return String(format: "%d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
}

func shortID(_ id: UUID) -> String {
    String(id.uuidString.prefix(8)).lowercased()
}

func printStatus(_ s: EngineStatus) {
    print("locked:          \(s.isLocked)\(s.mode.map { " (\($0.rawValue))" } ?? "")")
    print("reason:          \(s.reason.isEmpty ? "-" : s.reason)")
    print("timer left:      \(hms(s.timerRemaining))")
    print("schedule ends:   \(hms(s.scheduleEndsIn))")
    print("paused for:      \(hms(s.bypassRemaining > 0 ? s.bypassRemaining : nil))")
    print("protection:      \(s.protectionOn ? "on (files locked down all the time)" : "off (only during a lock)")")
    print("firefox heartbeat: \(s.heartbeatGuardOn ? "on (Firefox is closed if the extension stops beating)" : "off")")
    print("download guard:  \(s.downloadGuard.enabled ? "on" : "off") (\(s.downloadGuard.rules.count) categor\(s.downloadGuard.rules.count == 1 ? "y" : "ies"))")
    let delayList = LockArea.tabs.map { "\($0.rawValue) \(delayText(seconds: Int(s.delay(for: $0))))" }
    print("delays:          \(delayList.joined(separator: ", "))")
    if s.ai.enabled {
        print("ai filter:       on (\(s.aiJudged)/\(s.aiTotal) apps judged, \(s.aiBlockedCount) blocked)\(s.aiProblem.map { " - " + $0 } ?? "")")
    } else {
        print("ai filter:       off\(s.aiHasKey ? " (key saved)" : "")")
    }
    print("clock verified:  \(s.clockVerified)")
    print("tamper noticed:  \(s.tamperSuspected)")
    if s.pending.isEmpty {
        print("waiting:         nothing")
    } else {
        print("waiting (takes effect after its countdown; cancel with: focuslockctl cancel <id>):")
        for change in s.pending {
            print("  \(shortID(change.id))  \(hms(change.remaining))  \(change.summary)")
        }
    }
}

func parseMinutes(_ text: String) -> Int {
    let parts = text.split(separator: ":")
    guard parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]),
          (0..<24).contains(h), (0..<60).contains(m) else { fail("bad time '\(text)', use HH:MM") }
    return h * 60 + m
}

func updateConfig(_ change: (inout Config) -> Void) {
    var config: Config = call { client.getConfig($0) }
    change(&config)
    let _: Void = call { client.updateConfig(config, $0) }
    let after: EngineStatus = call { client.status($0) }
    let waiting = after.pending.count
    print(waiting == 0 ? "ok" : "ok (\(waiting) looser change(s) waiting for the delay, see: focuslockctl status)")
}

let usage = """
usage: focuslockctl <command>
  status                           what is locked and which looser changes are waiting
  start <minutes> [--full]         lock now (immediate). A running lock cannot be ended early.
  cancel <id>                      cancel a waiting change (immediate); ids are shown by `status`
  set-delay <tab> <seconds>        a tab's delay (tab: schedules, apps, websites, extensions, ai, downloads);
                                   longer = immediate, shorter = waits that tab's current delay; 0 = none
  ai                               show the AI filter; sub-commands:
    ai key <api-key>               save the key (instant); `ai remove-key` asks to remove it (waits the AI delay)
    ai on | ai off                 turn on (instant) / ask to turn off (waits the AI delay)
    ai criteria <text>             adding to the end of the text is instant, rewriting it waits the AI delay
    ai list                        every app and what the AI said
    ai allow <name-or-bundle-id>   allow an app the AI blocked (waits the AI delay)
    ai block <name-or-bundle-id>   block it again (instant)
  export-settings <file>           save schedules, apps, sites, extensions, item schedules and delays to a file
  import-settings <file>           add what is in the file to what you have (never removes or changes anything; a
                                   shorter delay in the file waits for its delay)
  downloads [on|off|add-rule <text>|remove-rule <text>|delete-rule <text>|add-window <HH:MM> <HH:MM> <days 1-7>|clear-windows]
                                   yt-dlp download guard: categories to block and when it applies (more is instant, less waits the Downloads delay)
  rules [list|add <rule>|remove <rule or number>|restore <rule>|delete <rule>] [--reason "why"]
                                   (--reason is needed to loosen a rule that ends in `friction`)
  report                           the last 7 days: screen time, what you tried to loosen, what was blocked
  blocks                           what is blocked now and why, and the last times something was stopped
  rules check                      read every rule and say what it does (or what is wrong with it)
  rules test <app:Name|site.com>   what the rules do to that app or site right now
  block <apps or sites...> for <time>   block them from now for 2h, 30m ... (a timed rule that removes itself)
                                   written rules (block / allow / unblock / limit / check ...). Stricter rules apply at once;
                                   allow, unblock, uncheck and removing a rule wait the Rules delay. `restore` switches a paused
                                   rule back on (instant), `delete` deletes a paused rule
  limits [add <app> <minutes>|remove <app>]
                                   daily time limits for apps (shortcuts for `limit` rules); no arguments shows today's use
  session [list|start <name>|end <name>]
                                   focus sessions (`session deep 50m ...` rule lines): start is instant, end early
                                   waits the Rules delay, a strict one can't be ended early
  streak                           days in a row without loosening
  sync [status|now|off]            gist sync with your other devices (set it up in the app: Settings > Sync);
                                   off waits the longest delay
  lock-everywhere <minutes> [why]  lock this Mac and every synced device (can't be ended early)
  end-downtime                     ask to end the downtime (schedule lock) that is running: waits the Schedules delay
  heartbeat [on|off]               Firefox must keep receiving a protected extension's heartbeat or it is closed: on is instant, off waits the Extensions delay
  protection [on|off]              show / set the always-on lock-down of FocusLock's own files: on is instant, off waits
                                   the longest tab delay. A running lock keeps it on anyway.
  uninstall                        ask to remove FocusLock; happens after the longest tab delay, never while locked
  log                              recent tamper / repair events
  config
  add-app <bundle-id> <name>       (immediate)
  remove-app <bundle-id>           (waits for the delay)
  add-script <text>                block command-line tools / scripts (like yt-dlp): any program whose name or first
                                   command words contain the text is closed. Schedules work on it like on an app.
  remove-script <text>             (waits for the delay)
  add-domain <domain>              (immediate)
  remove-domain <domain>           (waits for the delay)
  add-schedule <name> <HH:MM> <HH:MM> <days 1-7 comma separated> [--full]   (immediate)
                                   days: 1=Sunday ... 7=Saturday
  add-extension <addon-id> <name> <https-url-or-path-to-signed.xpi>   (immediate)
  remove-extension <addon-id>      (waits for the delay)
  windows                          list every app / website / extension's own schedules
  add-window <app|site|extension> <bundle-id | domain | addon-id | name:text> <name> <HH:MM> <HH:MM> <days 1-7>
                                   an app/site is also blocked in that window (immediate). An extension is then
                                   protected only in its windows, which narrows it, so its FIRST window waits the delay.
  remove-window <id>               id from `windows`. Waits the delay (except an extension's last window: instant)
  A removed app / website / extension is kept in a "paused" list (see `config`): add-* again restores it
  (instant); to delete it for good:
  forget-app <bundle-id>   forget-domain <domain>   forget-extension <addon-id>   (instant)
"""

switch arguments.first {
case "status":
    printStatus(call { client.status($0) })

case "start":
    guard arguments.count >= 2, let minutes = Int(arguments[1]) else { fail(usage) }
    let status: EngineStatus = call { client.startTimer(minutes: minutes, fullLock: arguments.contains("--full"), $0) }
    printStatus(status)

case "cancel":
    guard arguments.count >= 2 else { fail(usage) }
    let current: EngineStatus = call { client.status($0) }
    let wanted = arguments[1].lowercased()
    guard let match = current.pending.first(where: { $0.id.uuidString.lowercased().hasPrefix(wanted) }) else {
        fail("no waiting change with id '\(arguments[1])'")
    }
    printStatus(call { client.cancelPending(id: match.id, $0) })

case "set-delay":
    guard arguments.count >= 3, let area = LockArea(rawValue: arguments[1].lowercased()), area != .lock,
          let seconds = Int(arguments[2]) else { fail(usage) }
    printStatus(call { client.setDelay(area, seconds: seconds, $0) })

case "ai":
    let sub = arguments.count >= 2 ? arguments[1] : "status"
    func findApp(_ text: String) -> AIAppView {
        let apps: [AIAppView] = call { client.aiApps($0) }
        let needle = text.lowercased()
        if let exact = apps.first(where: { $0.key == needle || $0.name.lowercased() == needle }) { return exact }
        let matches = apps.filter { $0.key.contains(needle) || $0.name.lowercased().contains(needle) }
        guard matches.count == 1 else {
            fail(matches.isEmpty ? "no app matches '\(text)'" : "several apps match '\(text)': " + matches.map { $0.name }.joined(separator: ", "))
        }
        return matches[0]
    }
    switch sub {
    case "status":
        let s: EngineStatus = call { client.status($0) }
        printStatus(s)
        print("criteria:\n\(s.ai.criteria)")
    case "key":
        guard arguments.count >= 3 else { fail(usage) }
        printStatus(call { client.setAIKey(arguments[2], $0) })
    case "remove-key":
        printStatus(call { client.setAIKey("", $0) })
    case "on", "off":
        let s: EngineStatus = call { client.status($0) }
        printStatus(call { client.configureAI(enabled: sub == "on", criteria: s.ai.criteria, $0) })
    case "criteria":
        guard arguments.count >= 3 else { fail(usage) }
        let s: EngineStatus = call { client.status($0) }
        printStatus(call { client.configureAI(enabled: s.ai.enabled, criteria: arguments[2...].joined(separator: " "), $0) })
    case "list":
        let apps: [AIAppView] = call { client.aiApps($0) }
        for app in apps {
            print("\(app.status.rawValue.padding(toLength: 16, withPad: " ", startingAt: 0)) \(app.name)  [\(app.key)]  \(app.reason)\(app.approvalWaiting ? "  (allow waiting)" : "")")
        }
    case "allow":
        guard arguments.count >= 3 else { fail(usage) }
        printStatus(call { client.aiApprove(key: findApp(arguments[2...].joined(separator: " ")).key, $0) })
    case "block":
        guard arguments.count >= 3 else { fail(usage) }
        printStatus(call { client.aiUnapprove(key: findApp(arguments[2...].joined(separator: " ")).key, $0) })
    default:
        fail(usage)
    }

case "export-settings":
    guard arguments.count >= 2 else { fail(usage) }
    let config: Config = call { client.getConfig($0) }
    let current: EngineStatus = call { client.status($0) }
    do {
        let data = try SettingsBackup.make(config: config, status: current, at: Date()).encoded()
        try data.write(to: URL(fileURLWithPath: arguments[1]), options: .atomic)
    } catch {
        fail("error: \(error)")
    }
    print("exported to \(arguments[1])")

case "import-settings":
    guard arguments.count >= 2 else { fail(usage) }
    let backup: SettingsBackup
    do {
        backup = try SettingsBackup.decode(Data(contentsOf: URL(fileURLWithPath: arguments[1])))
    } catch {
        fail("error: \(error)")
    }
    let existing: Config = call { client.getConfig($0) }
    let merge = SettingsBackup.merged(current: existing, imported: backup.config)
    let _: Void = call { client.updateConfig(merge.config, $0) }
    var after: EngineStatus = call { client.status($0) }
    for area in LockArea.tabs {
        if let wanted = backup.delays[area.rawValue], wanted >= 0, wanted != Int(after.delay(for: area).rounded()) {
            after = call { client.setDelay(area, seconds: wanted, $0) }
        }
    }
    if let curfew = backup.curfew, curfew != after.curfew {
        after = call { client.setCurfew(curfew, $0) }
    }
    print("imported: \(merge.added) item(s) added, \(merge.skipped) skipped. \(after.pending.count) looser change(s) waiting.")

case "downloads":
    // downloads | on | off | add-rule <text> | remove-rule <text> | delete-rule <text> | add-window <HH:MM> <HH:MM> <days 1-7> | clear-windows
    let settings = (call { client.status($0) } as EngineStatus).downloadGuard
    var update = DownloadGuardUpdate()
    let sub = arguments.count >= 2 ? arguments[1] : "status"
    switch sub {
    case "status":
        let state = settings.enabled ? "on" : "off"
        print("download guard: \(state)")
        print("categories:     \(settings.rules.isEmpty ? "-" : settings.rules.joined(separator: "; "))")
        if !settings.ghosts.isEmpty { print("deactivated:    \(settings.ghosts.joined(separator: "; "))") }
        let working = settings.windows.filter { DownloadGuardRules.isEffective($0) }
        print("applies:        \(working.isEmpty ? "always" : working.map { ScheduleText.days($0.weekdays) + " " + ScheduleText.window(start: $0.startMinute, end: $0.endMinute) }.joined(separator: ", "))")
        exit(0)
    case "on": update.enabled = true
    case "off": update.enabled = false
    case "add-rule":        // a new category, or brings a deactivated one back (instant)
        guard arguments.count >= 3 else { fail(usage) }
        update.addRules = [arguments[2...].joined(separator: " ")]
    case "remove-rule":     // deactivates it (waits the Downloads delay); it stays listed
        guard arguments.count >= 3 else { fail(usage) }
        update.deactivateRules = [arguments[2...].joined(separator: " ")]
    case "delete-rule":     // deletes a deactivated category
        guard arguments.count >= 3 else { fail(usage) }
        update.deleteGhosts = [arguments[2...].joined(separator: " ")]
    case "add-window":
        guard arguments.count >= 5 else { fail(usage) }
        let days = Set(arguments[4].compactMap { Int(String($0)) }.filter { (1...7).contains($0) })
        guard !days.isEmpty else { fail("days are digits 1-7 (1 = Sunday)") }
        update.windows = settings.windows + [Schedule(name: "Downloads", weekdays: days, startMinute: parseMinutes(arguments[2]),
                                                      endMinute: parseMinutes(arguments[3]), mode: .fullLock)]
    case "clear-windows": update.windows = []
    default: fail(usage)
    }
    printStatus(call { client.updateDownloadGuard(update, $0) })

case "block":
    guard arguments.count >= 4, arguments[arguments.count - 2].lowercased() == "for",
          let minutes = RuleParser.parseDuration(arguments[arguments.count - 1]) else { fail(usage) }
    let what = arguments[1..<(arguments.count - 2)].joined(separator: " ")
    let end = Date().addingTimeInterval(TimeInterval(minutes * 60))
    let line = "block \(what) when until " + RuleParser.untilFormatter.string(from: end)
    printStatus(call { client.updateRules(RulesUpdate(add: [line]), $0) })

case "rules":
    let current = call { client.status($0) } as EngineStatus
    let sub = arguments.count >= 2 ? arguments[1] : "list"
    var ruleArgs = Array(arguments.dropFirst(2))
    var reason: String?
    if let flag = ruleArgs.firstIndex(of: "--reason") {
        reason = ruleArgs[(flag + 1)...].joined(separator: " ")
        ruleArgs = Array(ruleArgs[..<flag])
    }
    let text = ruleArgs.joined(separator: " ")
    var update = RulesUpdate()
    switch sub {
    case "list":
        if current.rules.lines.isEmpty { print("no rules") }
        for (index, line) in current.rules.lines.enumerated() { print("\(index + 1). \(line)") }
        if !current.rules.ghosts.isEmpty {
            print("paused:")
            for line in current.rules.ghosts { print("   \(line)") }
        }
        if !current.ruleBlocked.isEmpty { print("blocked by rules now: \(current.ruleBlocked.joined(separator: ", "))") }
        exit(0)
    case "check":
        for (index, line) in RuleParser.parseAll(current.rules.lines).enumerated() {
            let original = current.rules.lines[index]
            switch line {
            case .rule(let rule): print("ok     \(original)\n         -> \(RuleText.describe(rule))")
            case .define(let name, _): print("ok     \(original)\n         -> defines \(name)")
            case .elsewhere(let other): print("kept   \(original)\n         -> \(other.label)")
            case .error(let message): print("ERROR  \(original)\n         -> \(message)")
            case .blank, .comment: break
            }
        }
        exit(0)
    case "test":
        guard !text.isEmpty else { fail(usage) }
        let target: RuleTarget
        if text.lowercased().hasPrefix("script:") { target = .script(String(text.dropFirst(7))) }
        else if text.lowercased().hasPrefix("app:") { target = .app(String(text.dropFirst(4))) }
        else if text.contains(".") && !text.contains(" ") { target = .site(text.lowercased()) }
        else { target = .app(text) }
        var context = RuleContext(target: target, now: Date(), downtimeActive: current.scheduleEndsIn != nil,
                                  usageMinutes: { AppUsage.minutes(for: $0, in: current.usageToday) })
        context.lockActive = current.isLocked
        let outcome = RuleEngine.evaluate(RuleParser.parsedRules(current.rules.lines), context)
        switch outcome.decision {
        case .block?: print("blocked now by: \(outcome.decidingRule ?? "a rule")")
        case .allow?: print("allowed by: \(outcome.decidingRule ?? "a rule")")
        case nil:
            if outcome.checks.isEmpty { print("no rule blocks it right now") }
            else { print("the AI judges it against: \(outcome.checks.joined(separator: ", ")); blocked if it matches") }
        }
        exit(0)
    case "add":
        guard !text.isEmpty else { fail(usage) }
        update.add = [text]
    case "remove":
        guard !text.isEmpty else { fail(usage) }
        if let number = Int(text), (1...max(current.rules.lines.count, 1)).contains(number), number <= current.rules.lines.count {
            update.remove = [current.rules.lines[number - 1]]
        } else {
            update.remove = [text]
        }
    case "restore":
        guard !text.isEmpty else { fail(usage) }
        update.add = [text]
    case "delete":
        guard !text.isEmpty else { fail(usage) }
        update.deleteGhosts = [text]
    default: fail(usage)
    }
    if let reason = reason {
        var all: [String: String] = [:]
        for line in (update.add ?? []) + (update.remove ?? []) { all[line] = reason }
        update.reasons = all
    }
    printStatus(call { client.updateRules(update, $0) })

case "limits":
    let current = call { client.status($0) } as EngineStatus
    let sub = arguments.count >= 2 ? arguments[1] : "list"
    switch sub {
    case "list":
        let limits = current.rules.lines.compactMap { line -> (String, Int)? in
            guard case .rule(let rule) = RuleParser.parseLine(line, defs: RuleParser.buildDefs(current.rules.lines)),
                  rule.isLimit, case .app(let app)? = rule.targets?.first, let minutes = rule.limitMinutes else { return nil }
            return (app, minutes)
        }
        if limits.isEmpty { print("no limits") }
        for (app, minutes) in limits {
            let used = AppUsage.minutes(for: app, in: current.usageToday)
            print("\(app): \(RuleParser.formatDuration(minutes)) a day, \(Int(used.rounded())) min used today")
        }
        if !current.usageToday.isEmpty {
            print("used today: " + current.usageToday.prefix(8).map { "\($0.name) \(Int($0.minutes.rounded()))m" }.joined(separator: ", "))
        }
        exit(0)
    case "add":
        guard arguments.count >= 4, let minutes = Int(arguments[arguments.count - 1]) else { fail(usage) }
        let app = arguments[2..<(arguments.count - 1)].joined(separator: " ")
        printStatus(call { client.updateRules(RulesUpdate(add: [RuleText.limitLine(app: app, minutes: minutes)]), $0) })
    case "remove":
        guard arguments.count >= 3 else { fail(usage) }
        let app = arguments[2...].joined(separator: " ").lowercased()
        let lines = current.rules.lines.filter { line in
            guard case .rule(let rule) = RuleParser.parseLine(line, defs: RuleParser.buildDefs(current.rules.lines)),
                  rule.isLimit, case .app(let name)? = rule.targets?.first else { return false }
            return name.lowercased() == app
        }
        guard !lines.isEmpty else { fail("no limit for '\(app)'") }
        printStatus(call { client.updateRules(RulesUpdate(remove: lines), $0) })
    default: fail(usage)
    }

case "session":
    let action = arguments.count >= 2 ? arguments[1] : "list"
    switch action {
    case "start", "end":
        guard arguments.count >= 3 else { fail(usage) }
        let status: EngineStatus = call { client.request(action == "start" ? "startSession" : "endSession", body: ["name": arguments[2]], as: EngineStatus.self, $0) }
        printStatus(status)
    case "list":
        let status: EngineStatus = call { client.status($0) }
        let sessions = status.focusSessions ?? []
        if sessions.isEmpty { print("No focus sessions. Add one with: focuslockctl rules add \"session deep 50m block app:Steam\"") }
        for s in sessions {
            let state = s.endsAt.map { "running, \(hms($0.timeIntervalSince(status.now ?? Date()))) left" + (s.endingEarly ? " (ending early after the delay)" : "") } ?? "not running"
            print("\(s.name)  \(RuleParser.formatDuration(s.minutes))\(s.strict ? " strict" : "")  \(s.blocks.isEmpty ? "" : "blocks " + s.blocks + "  ")\(state)")
        }
    default: fail(usage)
    }

case "streak":
    let status: EngineStatus = call { client.status($0) }
    guard let streak = status.streak else { fail("error: the daemon is older than this command") }
    print("Streak: \(streak.current) day\(streak.current == 1 ? "" : "s") without loosening (best \(streak.best)).")
    print("\(streak.sessionsThisWeek) focus session(s) this week, \(streak.sessionMinutesThisWeek) minutes.")

case "sync":
    let action = arguments.count >= 2 ? arguments[1] : "status"
    switch action {
    case "off":
        let _: Void = call { client.command("disableSync", $0) }
        print("Sync turns off after its delay (see: focuslockctl status).")
    case "now", "status":
        let info: SyncInfo = call { client.request(action == "now" ? "syncNow" : "syncInfo", as: SyncInfo.self, $0) }
        print("Sync: \(info.enabled ? "on" : "off")\(info.disablePending ? " (turning off)" : "")  gist: \(info.gistID ?? "-")  this Mac: \(info.deviceID ?? "-")")
        if let last = info.lastSync { print("Last synced: \(last)") }
        if let error = info.lastError { print("Problem: \(error)") }
        for d in info.devices {
            print("  \(d.name) [\(d.kind)]  \(d.locked ? "locked" + (d.lockUntil.map { " until " + $0 } ?? "") : (d.downtime ? "downtime" : "fine"))  seen \(d.at)")
        }
    default: fail(usage)
    }

case "lock-everywhere":
    guard arguments.count >= 2, let minutes = Int(arguments[1]) else { fail(usage) }
    let reason = arguments.dropFirst(2).joined(separator: " ")
    let _: Void = call { client.command("lockEverywhere", body: ["minutes": String(minutes), "reason": reason], $0) }
    print("Locked everywhere for \(minutes) minutes.")

case "end-downtime":
    printStatus(call { client.requestEndDowntime($0) })

case "heartbeat":
    if arguments.count >= 2 {
        guard arguments[1] == "on" || arguments[1] == "off" else { fail(usage) }
        printStatus(call { client.setHeartbeatGuard(arguments[1] == "on", $0) })
    } else {
        printStatus(call { client.status($0) })
    }

case "protection":
    if arguments.count >= 2 {
        guard arguments[1] == "on" || arguments[1] == "off" else { fail(usage) }
        printStatus(call { client.setProtection(arguments[1] == "on", $0) })
    } else {
        printStatus(call { client.status($0) })
    }

case "uninstall":
    let _: Void = call { client.requestUninstall($0) }
    print("Uninstall requested. It happens after its delay (see: focuslockctl status). Cancel it with: focuslockctl cancel <id>")

case "report":
    let report: WeeklyReport = call { client.weeklyReport($0) }
    print(report.text())

case "blocks":
    let view: BlockLogView = call { client.blockLog($0) }
    print(view.text())

case "log":
    let events: [TamperEvent] = call { client.events($0) }
    if events.isEmpty { print("no events") }
    let formatter = DateFormatter()
    formatter.dateFormat = "yyyy-MM-dd HH:mm:ss"
    for event in events {
        print("\(formatter.string(from: event.at))  \(event.kind): \(event.detail)")
    }

case "config":
    let config: Config = call { client.getConfig($0) }
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
    if let data = try? encoder.encode(config), let text = String(data: data, encoding: .utf8) { print(text) }

case "add-extension":
    guard arguments.count >= 4 else { fail(usage) }
    guard FirefoxPolicy.isValidID(arguments[1]) else { fail("'\(arguments[1])' is not a valid add-on ID (like name@example.com or {uuid})") }
    updateConfig {
        $0.protectedExtensions.removeAll { $0.id == arguments[1] }
        $0.protectedExtensions.append(ProtectedExtension(id: arguments[1], name: arguments[2], source: arguments[3]))
    }

case "remove-extension":
    guard arguments.count >= 2 else { fail(usage) }
    updateConfig { $0.protectedExtensions.removeAll { $0.id == arguments[1] } }

case "windows":
    let config: Config = call { client.getConfig($0) }
    if config.windows.isEmpty { print("no item schedules") }
    for w in config.windows {
        let off = w.schedule.enabled ? "" : " (off)"
        print("\(w.id.uuidString.prefix(8).lowercased())  \(w.kind.title) \(w.key)  \(w.schedule.name): \(ItemSchedules.describe(w))\(off)")
    }

case "add-window":
    guard arguments.count >= 7 else { fail(usage) }
    let kind: ItemKind
    switch arguments[1] {
    case "app": kind = .app
    case "site", "website": kind = .website
    case "extension", "addon": kind = .addon
    default: fail(usage)
    }
    let days = Set(arguments[6].split(separator: ",").compactMap { Int($0) }.filter { (1...7).contains($0) })
    guard !days.isEmpty else { fail("no valid days in '\(arguments[6])'") }
    let schedule = Schedule(name: arguments[3], weekdays: days,
                            startMinute: parseMinutes(arguments[4]), endMinute: parseMinutes(arguments[5]))
    guard let item = ItemSchedules.normalize([ItemWindow(kind: kind, key: arguments[2], schedule: schedule)]).first else {
        fail("'\(arguments[2])' is not a valid \(kind.title)")
    }
    updateConfig { config in
        var probe = config
        probe.windows = [item]
        guard !ItemSchedules.prune(probe.windows, config: probe).isEmpty else {
            fail("no \(kind.title) '\(arguments[2])' is in the list yet. Add it first (a paused one counts).")
        }
        config.windows.append(item)
    }

case "remove-window":
    guard arguments.count >= 2 else { fail(usage) }
    updateConfig { config in
        let wanted = arguments[1].lowercased()
        let matches = config.windows.filter { $0.id.uuidString.lowercased().hasPrefix(wanted) }
        guard matches.count == 1 else { fail(matches.isEmpty ? "no schedule with id '\(arguments[1])'" : "several schedules match '\(arguments[1])'") }
        config.windows.removeAll { $0.id == matches[0].id }
    }

case "forget-app":
    guard arguments.count >= 2 else { fail(usage) }
    updateConfig { $0.pausedApps.removeAll { $0.bundleID?.lowercased() == arguments[1].lowercased() } }

case "forget-domain":
    guard arguments.count >= 2 else { fail(usage) }
    let gone = HostsFile.normalize(arguments[1])
    updateConfig { $0.pausedDomains.removeAll { $0 == gone } }

case "forget-extension":
    guard arguments.count >= 2 else { fail(usage) }
    updateConfig { $0.pausedExtensions.removeAll { $0.id == arguments[1] } }

case "remove-app":
    guard arguments.count >= 2 else { fail(usage) }
    updateConfig { $0.blockedApps.removeAll { $0.bundleID?.lowercased() == arguments[1].lowercased() } }

case "remove-domain":
    guard arguments.count >= 2 else { fail(usage) }
    let wanted = HostsFile.normalize(arguments[1])
    updateConfig { $0.blockedDomains.removeAll { $0 == wanted } }

case "add-script":
    guard arguments.count >= 2 else { fail(usage) }
    let text = arguments[1...].joined(separator: " ")
    guard text.count >= 3, !text.lowercased().contains("focuslock") else { fail("use at least 3 letters, and not 'focuslock'") }
    updateConfig {
        if !$0.blockedApps.contains(where: { $0.scriptContains?.lowercased() == text.lowercased() }) {
            $0.blockedApps.append(BlockedApp(scriptContains: text, displayName: text + " (command)"))
        }
    }

case "remove-script":
    guard arguments.count >= 2 else { fail(usage) }
    let wanted = arguments[1...].joined(separator: " ").lowercased()
    updateConfig { $0.blockedApps.removeAll { $0.scriptContains?.lowercased() == wanted } }

case "add-app":
    guard arguments.count >= 3 else { fail(usage) }
    updateConfig { $0.blockedApps.append(BlockedApp(bundleID: arguments[1], displayName: arguments[2])) }

case "add-domain":
    guard arguments.count >= 2 else { fail(usage) }
    updateConfig { $0.blockedDomains.append(arguments[1]) }

case "add-schedule":
    guard arguments.count >= 5 else { fail(usage) }
    let days = Set(arguments[4].split(separator: ",").compactMap { Int($0) }.filter { (1...7).contains($0) })
    guard !days.isEmpty else { fail("no valid days in '\(arguments[4])'") }
    let schedule = Schedule(
        name: arguments[1], weekdays: days,
        startMinute: parseMinutes(arguments[2]), endMinute: parseMinutes(arguments[3]),
        mode: arguments.contains("--full") ? .fullLock : .blockList
    )
    updateConfig { $0.schedules.append(schedule) }

default:
    fail(usage)
}
#endif
