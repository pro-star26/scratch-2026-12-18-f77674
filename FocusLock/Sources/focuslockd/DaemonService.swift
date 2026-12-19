#if os(macOS)
import Foundation
import FocusLockCore

/// The XPC front door. Every mutating call is checked by the engine (loosening delay,
/// "cannot shorten a running lock"); this layer only translates between JSON and the engine.
final class DaemonService: NSObject, NSXPCListenerDelegate, FocusLockXPC {
    private let engine: LockEngine
    /// Set by main.swift: what the browser guard knows, for the health panel.
    var healthProvider: (() -> ProtectionHealth)?
    /// Set by main.swift: gist sync with the user's other devices.
    var sync: SyncWorker?
    private let kit: GuardKit
    private var listener: NSXPCListener?

    init(engine: LockEngine, kit: GuardKit) {
        self.engine = engine
        self.kit = kit
        super.init()
    }

    func start() {
        let l = NSXPCListener(machServiceName: focusLockMachServiceName)
        l.delegate = self
        // Checked on every build, debug included: the dev install script builds debug, and before this the check was
        // compiled out there (and never configured in release), so any local process could drive the root daemon.
        let (requirement, pinned) = clientRequirements.current()
        if requirement == nil {
            print("focuslockd: WARNING - no signed, root-owned Focus Filter Suite client found to pin (\(ClientRequirement.clientPaths().joined(separator: ", "))); accepting any local client until one is installed.")
        } else {
            print("focuslockd: XPC clients pinned to \(pinned.joined(separator: ", "))")
        }
        l.resume()
        listener = l
    }

    /// Re-read about every 10 s, so a reinstalled app or CLI is accepted without restarting the daemon.
    private let clientRequirements = ClientRequirementCache()
    private var warnedUnpinned = false
    private let warnLock = NSLock()

    func listener(_ listener: NSXPCListener, shouldAcceptNewConnection connection: NSXPCConnection) -> Bool {
        if let requirement = clientRequirements.current().requirement {
            // Checked by the system against the connecting process's audit token on every message; a client whose
            // code doesn't match gets its connection invalidated and is never served.
            connection.setCodeSigningRequirement(requirement)
        } else {
            warnLock.lock()
            let first = !warnedUnpinned
            warnedUnpinned = true
            warnLock.unlock()
            if first { engine.recordEvent("xpcUnpinned", "No installed Focus Filter Suite client could be pinned; any local process can talk to the daemon") }
        }
        connection.exportedInterface = NSXPCInterface(with: FocusLockXPC.self)
        connection.exportedObject = self
        connection.resume()
        return true
    }

    // MARK: - FocusLockXPC

    func status(reply: @escaping (Data?) -> Void) {
        reply(encode(engine.status()))
    }

    func getConfig(reply: @escaping (Data?) -> Void) {
        reply(encode(engine.config()))
    }

    func startTimer(minutes: Int, fullLock: Bool, reply: @escaping (Data?, String?) -> Void) {
        do {
            let status = try engine.startTimer(minutes: minutes, mode: fullLock ? .fullLock : .blockList)
            reply(encode(status), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func requestUninstall(reply: @escaping (String?) -> Void) {
        do {
            try engine.requestUninstall()
            reply(nil)
        } catch {
            reply(describe(error))
        }
    }

    func setDownloadGuard(json: Data, reply: @escaping (Data?, String?) -> Void) {
        guard let settings = try? JSONDecoder().decode(DownloadGuardSettings.self, from: json) else {
            reply(nil, "Malformed download guard settings.")
            return
        }
        do {
            reply(encode(try engine.updateDownloadGuard(settings)), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func updateDownloadGuard(json: Data, reply: @escaping (Data?, String?) -> Void) {
        guard let update = try? JSONDecoder().decode(DownloadGuardUpdate.self, from: json) else {
            reply(nil, "Malformed download guard update.")
            return
        }
        do {
            reply(encode(try engine.updateDownloadGuard(update)), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func updateRules(json: Data, reply: @escaping (Data?, String?) -> Void) {
        guard let update = try? JSONDecoder().decode(RulesUpdate.self, from: json) else {
            reply(nil, "Malformed rules update.")
            return
        }
        do {
            reply(encode(try engine.updateRules(update)), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func reportUsage(bundleID: String, name: String, seconds: Double, reply: @escaping (Bool) -> Void) {
        engine.recordUsage(bundleID: bundleID.isEmpty ? nil : bundleID, name: name, seconds: seconds)
        reply(true)
    }

    func requestEndDowntime(reply: @escaping (Data?, String?) -> Void) {
        do {
            reply(encode(try engine.requestEndDowntime()), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func setHeartbeatGuard(enabled: Bool, reply: @escaping (Data?, String?) -> Void) {
        do {
            reply(encode(try engine.setHeartbeatGuard(enabled)), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func setProtection(enabled: Bool, reply: @escaping (Data?, String?) -> Void) {
        do {
            reply(encode(try engine.setProtection(enabled)), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func cancelPending(id: String, reply: @escaping (Data?, String?) -> Void) {
        guard let uuid = UUID(uuidString: id) else {
            reply(nil, "Unknown change.")
            return
        }
        do {
            reply(encode(try engine.cancelPending(id: uuid)), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func setDelay(area: String, seconds: Int, reply: @escaping (Data?, String?) -> Void) {
        guard let lockArea = LockArea(rawValue: area) else {
            reply(nil, "Unknown tab.")
            return
        }
        do {
            reply(encode(try engine.setDelay(lockArea, seconds: seconds)), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func setDelayReduction(percent: Int, delaySeconds: Int, reply: @escaping (Data?, String?) -> Void) {
        do {
            reply(encode(try engine.setDelayReduction(percent: percent > 0 ? percent : nil,
                                                      delaySeconds: delaySeconds >= 0 ? delaySeconds : nil)), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func setCurfew(json: Data, reply: @escaping (Data?, String?) -> Void) {
        guard let settings = try? JSONDecoder().decode(CurfewSettings.self, from: json) else {
            reply(nil, "Malformed curfew settings.")
            return
        }
        do {
            reply(encode(try engine.setCurfew(settings)), nil)
        } catch {
            reply(nil, describe(error))
        }
    }

    func setAIKey(key: String, reply: @escaping (Data?, String?) -> Void) {
        do { reply(encode(try engine.aiSetAPIKey(key)), nil) } catch { reply(nil, describe(error)) }
    }

    func configureAI(enabled: Bool, criteria: String, reply: @escaping (Data?, String?) -> Void) {
        do { reply(encode(try engine.aiConfigure(enabled: enabled, criteria: criteria)), nil) } catch { reply(nil, describe(error)) }
    }

    func aiApps(reply: @escaping (Data?) -> Void) {
        reply(encode(engine.aiAppViews()))
    }

    func aiApprove(key: String, reply: @escaping (Data?, String?) -> Void) {
        do { reply(encode(try engine.aiApprove(key: key)), nil) } catch { reply(nil, describe(error)) }
    }

    func aiUnapprove(key: String, reply: @escaping (Data?, String?) -> Void) {
        do { reply(encode(try engine.aiUnapprove(key: key)), nil) } catch { reply(nil, describe(error)) }
    }

    func updateConfig(json: Data, reply: @escaping (String?) -> Void) {
        guard let config = try? JSONDecoder().decode(Config.self, from: json) else {
            reply("Malformed configuration.")
            return
        }
        if engine.updateConfig(config) {
            reply(nil)
        } else {
            reply("Part of that change loosens Focus Filter Suite, which can't be started during curfew hours. The stricter parts were saved.")
        }
    }

    func reportEnvironment(json: Data, reply: @escaping (Bool) -> Void) {
        guard let report = try? JSONDecoder().decode(EnvironmentReport.self, from: json) else { reply(false); return }
        engine.reportEnvironment(report)
        reply(true)
    }

    func blockLog(reply: @escaping (Data?) -> Void) {
        reply(encode(engine.blockLogView()))
    }

    func intentView(reply: @escaping (Data?) -> Void) {
        reply(encode(engine.intentView()))
    }

    func startIntent(spec: String, purpose: String, minutes: Int, reply: @escaping (String?) -> Void) {
        do {
            try engine.startIntent(spec: spec, purpose: purpose, minutes: minutes)
            reply(nil)
        } catch {
            reply(describe(error))
        }
    }

    func request(kind: String, json: Data, reply: @escaping (Data?, String?) -> Void) {
        let body = (try? JSONSerialization.jsonObject(with: json)) as? [String: String] ?? [:]
        func text(_ key: String) -> String { body[key] ?? "" }
        let done = Data("{}".utf8)
        do {
            switch kind {
            case "health":
                reply(encode(healthProvider?() ?? ProtectionHealth()), nil)
            case "ruleHistory":
                reply(encode(engine.ruleHistory()), nil)
            case "undoRule":
                guard let id = UUID(uuidString: text("id")) else { throw EngineError.badRule("Unknown change.") }
                try engine.undoRuleChange(id: id)
                reply(done, nil)
            case "partnerInfo":
                reply(encode(engine.partnerInfo()), nil)
            case "setPartner":
                try engine.setPartnerPassword(text("password"), email: text("email"), current: text("current"))
                reply(done, nil)
            case "removePartner":
                try engine.removePartnerPassword(current: text("current"))
                reply(done, nil)
            case "forgotPartner":
                try engine.forgotPartnerPassword()
                reply(done, nil)
            case "approvePending":
                guard let id = UUID(uuidString: text("id")) else { throw EngineError.badRule("Unknown change.") }
                if !text("code").isEmpty { try engine.approvePending(id: id, code: text("code")) }
                else { try engine.approvePending(id: id, password: text("password")) }
                reply(done, nil)
            case "setPartnerCode":
                reply(encode(try engine.setPartnerCodeKey(text("key"), password: text("password"))), nil)
            case "removePartnerCode":
                try engine.removePartnerCodeKey(password: text("password"))
                reply(done, nil)
            case "approveRemote":
                try engine.approveRemoteRequest(text("id"), code: text("code"))
                _ = sync?.syncNow()          // send the approval at once
                reply(done, nil)
            case "importShared":
                reply(encode(try engine.importSharedRules(Data(text("json").utf8))), nil)
            case "exportShared":
                let existing = text("existing")
                reply(encode(engine.exportSharedRules(merging: existing.isEmpty ? nil : Data(existing.utf8))), nil)
            case "localAIInfo":
                reply(encode(engine.localAISettings()), nil)
            case "aiAnswers":
                reply(encode(engine.aiAnswers()), nil)
            case "syncInfo":
                guard let sync = sync else { throw EngineError.badRule("Sync isn't available.") }
                reply(encode(sync.info()), nil)
            case "setSync":
                guard let sync = sync else { throw EngineError.badRule("Sync isn't available.") }
                if let problem = sync.configure(token: text("token"), gist: text("gist")) { throw EngineError.badRule(problem) }
                reply(encode(sync.info()), nil)
            case "setDeviceName":
                try engine.setDeviceName(text("name"))
                reply(done, nil)
            case "disableSync":
                try engine.requestDisableSync()
                reply(done, nil)
            case "syncNow":
                guard let sync = sync else { throw EngineError.badRule("Sync isn't available.") }
                if let problem = sync.syncNow() { throw EngineError.badRule(problem) }
                reply(encode(sync.info()), nil)
            case "lockEverywhere":
                guard let sync = sync, let minutes = Int(text("minutes")) else { throw EngineError.invalidDuration }
                let session = text("session").trimmingCharacters(in: .whitespaces)
                if let problem = sync.lockEverywhere(minutes: minutes, reason: text("reason"), session: session.isEmpty ? nil : session) { throw EngineError.badRule(problem) }
                reply(done, nil)
            case "startSession":
                reply(encode(try engine.startFocusSession(text("name"))), nil)
            case "endSession":
                reply(encode(try engine.endFocusSession(text("name"))), nil)
            case "setLocalAI":
                try engine.configureLocalAI(enabled: text("enabled") == "true", host: text("host"), model: text("model"), first: text("first") == "true")
                reply(done, nil)
            default:
                reply(nil, "Unknown request.")
            }
        } catch {
            reply(nil, describe(error))
        }
    }

    func weeklyReport(reply: @escaping (Data?) -> Void) {
        reply(encode(engine.weeklyReport()))
    }

    func events(reply: @escaping (Data?) -> Void) {
        var all = engine.recentEvents() + GuardLog.read(path: kit.layout.eventLogPath)
        all.sort { $0.at < $1.at }
        reply(encode(Array(all.suffix(50))))
    }

    // MARK: - Helpers

    private func encode<T: Encodable>(_ value: T) -> Data? {
        try? JSONEncoder().encode(value)
    }

    private func describe(_ error: Error) -> String {
        if let engineError = error as? EngineError { return engineError.description }
        return String(describing: error)
    }
}
#endif
