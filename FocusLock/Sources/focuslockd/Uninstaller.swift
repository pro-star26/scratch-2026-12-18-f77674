#if os(macOS)
import Foundation
import FocusLockCore

/// Runs after a requested uninstall has waited out the loosening delay.
///
/// Order matters: (1) clear the immutable flags, (2) write the stand-down marker so neither
/// the daemon nor the watchdog "repairs" anything, (3) hand a shell script to launchd as its own
/// job, because this daemon is about to be stopped and a child process would die with it.
enum Uninstaller {
    static let scriptPath = "/var/db/focuslock-uninstall.sh"

    /// Returns a problem description, or nil when the teardown job was started.
    static func begin(kit: GuardKit) -> String? {
        kit.applyProtection(false)
        guard UninstallMarker.write(at: kit.layout.markerPath) else {
            return "could not write the stand-down marker"
        }

        let script = UninstallScript.render(layout: kit.layout, consoleUID: consoleUserUID(), scriptPath: scriptPath)
        do {
            try script.write(toFile: scriptPath, atomically: true, encoding: .utf8)
            try FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: scriptPath)
        } catch {
            return "could not write the uninstall script: \(error)"
        }

        // Older, simpler, still-supported launchctl verb: runs the command as a job of its own.
        _ = SystemLaunchControl.run("/bin/launchctl", ["remove", UninstallScript.jobLabel])
        let submitted = SystemLaunchControl.run(
            "/bin/launchctl",
            ["submit", "-l", UninstallScript.jobLabel, "--", "/bin/sh", scriptPath]
        )
        if submitted.status != 0 {
            return "launchctl submit failed (\(submitted.status)). Run: sudo sh \(scriptPath)"
        }
        return nil
    }

    private static func consoleUserUID() -> UInt32? {
        guard let attributes = try? FileManager.default.attributesOfItem(atPath: "/dev/console"),
              let owner = attributes[.ownerAccountID] as? NSNumber else { return nil }
        return owner.uint32Value
    }
}
#endif
