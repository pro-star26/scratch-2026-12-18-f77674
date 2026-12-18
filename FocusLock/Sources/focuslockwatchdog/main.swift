#if os(macOS)
import Foundation
import FocusLockCore

// focuslockwatchdog: a second, tiny root service. Every 5 seconds it checks that the main
// daemon's files exist and that the daemon is loaded and running, and repairs whatever it finds
// missing. The daemon does the same for this watchdog, so removing either one alone gets undone.
// Both stand down while the install/uninstall marker is fresh.

setvbuf(stdout, nil, _IOLBF, 0)

let supportDir = ProcessInfo.processInfo.environment["FOCUSLOCK_DIR"] ?? "/var/db/focuslock"
let layout = GuardLayout(root: "", supportDir: supportDir)
let kit = GuardKit(layout: layout, control: SystemLaunchControl())

/// `--once` is how the sentinel runs it: one repair pass over all three services, then exit.
func repairAll() {
    for service in [GuardedService.daemon, .watchdog, .sentinel] {
        for action in kit.reconcile(service) {
            print("focuslockwatchdog: \(action.kind): \(action.detail)")
            GuardLog.append(path: layout.eventLogPath, kind: action.kind, detail: action.detail)
        }
    }
}

if CommandLine.arguments.contains("--once") {
    repairAll()
    exit(0)
}

let timer = DispatchSource.makeTimerSource(queue: DispatchQueue(label: "com.focuslock.watchdog"))
timer.schedule(deadline: .now() + 2, repeating: .seconds(5), leeway: .seconds(1))
timer.setEventHandler {
    for service in [GuardedService.daemon, .sentinel] {
        for action in kit.reconcile(service) {
            print("focuslockwatchdog: \(action.kind): \(action.detail)")
            GuardLog.append(path: layout.eventLogPath, kind: action.kind, detail: action.detail)
        }
    }
}
timer.resume()

print("focuslockwatchdog: running")
dispatchMain()
#endif
