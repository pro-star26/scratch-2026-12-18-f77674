#if os(macOS)
import Foundation

public let focusLockMachServiceName = "com.focuslock.daemon"

/// Code-signing requirement the daemon applies to XPC clients in release builds.
/// Replace REPLACE_TEAM_ID with your Apple Developer team ID once you sign the app + CLI.
/// (Debug builds accept any local client; the loosening delay still applies to every looser change.)
public let focusLockClientRequirement =
    "anchor apple generic and certificate leaf[subject.OU] = \"REPLACE_TEAM_ID\""

/// What the menu-bar app and the CLI can ask the root daemon to do. Payloads are JSON
/// (`Data`) so the wire format stays simple and Codable on both sides.
@objc public protocol FocusLockXPC {
    func status(reply: @escaping (Data?) -> Void)
    func getConfig(reply: @escaping (Data?) -> Void)
    /// Stricter, so immediate.
    func startTimer(minutes: Int, fullLock: Bool, reply: @escaping (Data?, String?) -> Void)
    func requestUninstall(reply: @escaping (String?) -> Void)
    /// Always-on protection of FocusLock's own files. On is instant, off waits the longest tab delay.
    func setDownloadGuard(json: Data, reply: @escaping (Data?, String?) -> Void)
    /// The app's buttons: a DownloadGuardUpdate (only what changed).
    func updateDownloadGuard(json: Data, reply: @escaping (Data?, String?) -> Void)
    /// Written rules: a RulesUpdate (what to add, remove or delete).
    func updateRules(json: Data, reply: @escaping (Data?, String?) -> Void)
    /// The app in front for a few more seconds (from the FocusLock app, which runs in the user's session).
    func reportUsage(bundleID: String, name: String, seconds: Double, reply: @escaping (Bool) -> Void)
    func requestEndDowntime(reply: @escaping (Data?, String?) -> Void)
    func setHeartbeatGuard(enabled: Bool, reply: @escaping (Data?, String?) -> Void)
    func setProtection(enabled: Bool, reply: @escaping (Data?, String?) -> Void)
    /// Stricter, so immediate: forget a waiting looser change.
    func cancelPending(id: String, reply: @escaping (Data?, String?) -> Void)
    /// One tab's delay (area = LockArea.rawValue). Longer is immediate, shorter waits that tab's current delay.
    func setDelay(area: String, seconds: Int, reply: @escaping (Data?, String?) -> Void)
    /// percent 0 = leave alone; delaySeconds -1 = leave alone.
    func setDelayReduction(percent: Int, delaySeconds: Int, reply: @escaping (Data?, String?) -> Void)
    /// Curfew settings as JSON (CurfewSettings). Stricter is instant, looser waits the Curfew delay.
    func setCurfew(json: Data, reply: @escaping (Data?, String?) -> Void)
    /// AI filter. Saving a key, turning it on or adding to the criteria is instant; the rest waits the AI delay.
    func setAIKey(key: String, reply: @escaping (Data?, String?) -> Void)
    func configureAI(enabled: Bool, criteria: String, reply: @escaping (Data?, String?) -> Void)
    func aiApps(reply: @escaping (Data?) -> Void)
    func aiApprove(key: String, reply: @escaping (Data?, String?) -> Void)
    func aiUnapprove(key: String, reply: @escaping (Data?, String?) -> Void)
    /// Additions apply at once, removals are queued.
    func updateConfig(json: Data, reply: @escaping (String?) -> Void)
    func events(reply: @escaping (Data?) -> Void)
    func weeklyReport(reply: @escaping (Data?) -> Void)
    func reportEnvironment(json: Data, reply: @escaping (Bool) -> Void)
    /// What is blocked now and why, and the last stops (a BlockLogView).
    func blockLog(reply: @escaping (Data?) -> Void)
    /// Apps waiting to be asked "what are you here for?", and open sessions (an IntentView).
    func intentView(reply: @escaping (Data?) -> Void)
    /// The answer: opens an `intent` session. Nil reply = done, otherwise the reason it was refused.
    func startIntent(spec: String, purpose: String, minutes: Int, reply: @escaping (String?) -> Void)
    /// Everything newer goes through one call: a name, a JSON body, and an answer (data, or the reason it was refused).
    func request(kind: String, json: Data, reply: @escaping (Data?, String?) -> Void)
}
#endif
