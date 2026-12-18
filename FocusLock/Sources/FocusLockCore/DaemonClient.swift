#if os(macOS)
import Foundation

public enum ClientError: Error, CustomStringConvertible {
    case unreachable(String)
    case daemon(String)
    case badReply

    public var description: String {
        switch self {
        case .unreachable(let why): return "Cannot reach the Focus Filter Suite daemon (\(why))."
        case .daemon(let message): return message
        case .badReply: return "Unexpected reply from the daemon."
        }
    }
}

/// Thin async wrapper over the XPC connection, shared by the app and the CLI.
/// Every completion handler is called exactly once, on an arbitrary queue.
public final class DaemonClient {
    private let lock = NSRecursiveLock()
    private var connection: NSXPCConnection?

    public init() {}

    private func reset() {
        lock.lock()
        connection = nil
        lock.unlock()
    }

    private func proxy(onError: @escaping (ClientError) -> Void) -> FocusLockXPC? {
        lock.lock()
        defer { lock.unlock() }
        if connection == nil {
            let c = NSXPCConnection(machServiceName: focusLockMachServiceName, options: .privileged)
            c.remoteObjectInterface = NSXPCInterface(with: FocusLockXPC.self)
            c.invalidationHandler = { [weak self] in self?.reset() }
            c.interruptionHandler = { [weak self] in self?.reset() }
            c.resume()
            connection = c
        }
        let object = connection?.remoteObjectProxyWithErrorHandler { error in
            onError(.unreachable(error.localizedDescription))
        }
        return object as? FocusLockXPC
    }

    private static func decode<T: Decodable>(_ type: T.Type, data: Data?, error: String?) -> Result<T, ClientError> {
        if let message = error { return .failure(.daemon(message)) }
        guard let data = data, let value = try? JSONDecoder().decode(T.self, from: data) else {
            return .failure(.badReply)
        }
        return .success(value)
    }

    private static func voidResult(_ error: String?) -> Result<Void, ClientError> {
        if let message = error {
            return .failure(.daemon(message))
        }
        return .success(Void())
    }

    public func status(_ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.status { data in done(Self.decode(EngineStatus.self, data: data, error: nil)) }
    }

    public func getConfig(_ done: @escaping (Result<Config, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.getConfig { data in done(Self.decode(Config.self, data: data, error: nil)) }
    }

    public func startTimer(minutes: Int, fullLock: Bool, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.startTimer(minutes: minutes, fullLock: fullLock) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func requestUninstall(_ done: @escaping (Result<Void, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.requestUninstall { error in
            done(Self.voidResult(error))
        }
    }

    public func setDownloadGuard(_ settings: DownloadGuardSettings, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let json = try? JSONEncoder().encode(settings) else {
            done(.failure(.badReply))
            return
        }
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.setDownloadGuard(json: json) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func updateDownloadGuard(_ update: DownloadGuardUpdate, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let json = try? JSONEncoder().encode(update) else {
            done(.failure(.badReply))
            return
        }
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.updateDownloadGuard(json: json) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func updateRules(_ update: RulesUpdate, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let json = try? JSONEncoder().encode(update) else {
            done(.failure(.badReply))
            return
        }
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.updateRules(json: json) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    /// Fire and forget: tells the daemon which app has been in front.
    public func reportUsage(bundleID: String, name: String, seconds: Double) {
        guard let p = proxy(onError: { _ in }) else { return }
        p.reportUsage(bundleID: bundleID, name: name, seconds: seconds) { _ in }
    }

    public func requestEndDowntime(_ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.requestEndDowntime { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func setHeartbeatGuard(_ enabled: Bool, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.setHeartbeatGuard(enabled: enabled) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func setProtection(_ enabled: Bool, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.setProtection(enabled: enabled) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func cancelPending(id: UUID, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.cancelPending(id: id.uuidString) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func setDelay(_ area: LockArea, seconds: Int, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.setDelay(area: area.rawValue, seconds: seconds) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func setDelayReduction(percent: Int?, delaySeconds: Int?, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.setDelayReduction(percent: percent ?? 0, delaySeconds: delaySeconds ?? -1) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func setCurfew(_ settings: CurfewSettings, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let json = try? JSONEncoder().encode(settings) else {
            done(.failure(.badReply))
            return
        }
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.setCurfew(json: json) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func setAIKey(_ key: String, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.setAIKey(key: key) { data, error in done(Self.decode(EngineStatus.self, data: data, error: error)) }
    }

    public func configureAI(enabled: Bool, criteria: String, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.configureAI(enabled: enabled, criteria: criteria) { data, error in
            done(Self.decode(EngineStatus.self, data: data, error: error))
        }
    }

    public func aiApps(_ done: @escaping (Result<[AIAppView], ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.aiApps { data in done(Self.decode([AIAppView].self, data: data, error: nil)) }
    }

    public func aiApprove(key: String, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.aiApprove(key: key) { data, error in done(Self.decode(EngineStatus.self, data: data, error: error)) }
    }

    public func aiUnapprove(key: String, _ done: @escaping (Result<EngineStatus, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.aiUnapprove(key: key) { data, error in done(Self.decode(EngineStatus.self, data: data, error: error)) }
    }

    public func updateConfig(_ config: Config, _ done: @escaping (Result<Void, ClientError>) -> Void) {
        guard let json = try? JSONEncoder().encode(config) else {
            done(.failure(.badReply))
            return
        }
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.updateConfig(json: json) { error in
            done(Self.voidResult(error))
        }
    }

    public func reportEnvironment(_ report: EnvironmentReport) {
        guard let json = try? JSONEncoder().encode(report),
              let p = proxy(onError: { _ in }) else { return }
        p.reportEnvironment(json: json) { _ in }
    }

    public func weeklyReport(_ done: @escaping (Result<WeeklyReport, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.weeklyReport { data in done(Self.decode(WeeklyReport.self, data: data, error: nil)) }
    }

    public func blockLog(_ done: @escaping (Result<BlockLogView, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.blockLog { data in done(Self.decode(BlockLogView.self, data: data, error: nil)) }
    }

    public func intentView(_ done: @escaping (Result<IntentView, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.intentView { data in done(Self.decode(IntentView.self, data: data, error: nil)) }
    }

    public func startIntent(spec: String, purpose: String, minutes: Int, _ done: @escaping (Result<Void, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.startIntent(spec: spec, purpose: purpose, minutes: minutes) { error in done(Self.voidResult(error)) }
    }

    /// A call by name (ruleHistory, undoRule, partnerInfo, setPartner, ...). `body` is encoded as JSON.
    public func request<T: Decodable>(_ kind: String, body: [String: String] = [:], as type: T.Type,
                                      _ done: @escaping (Result<T, ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        let json = (try? JSONSerialization.data(withJSONObject: body)) ?? Data("{}".utf8)
        p.request(kind: kind, json: json) { data, error in done(Self.decode(T.self, data: data, error: error)) }
    }

    /// The same, for calls that only say "done".
    public func command(_ kind: String, body: [String: String] = [:], _ done: @escaping (Result<Void, ClientError>) -> Void) {
        request(kind, body: body, as: Empty.self) { result in
            switch result {
            case .success: done(.success(()))
            case .failure(let error): done(.failure(error))
            }
        }
    }

    public struct Empty: Decodable {}

    public func events(_ done: @escaping (Result<[TamperEvent], ClientError>) -> Void) {
        guard let p = proxy(onError: { done(.failure($0)) }) else {
            done(.failure(.unreachable("no connection")))
            return
        }
        p.events { data in done(Self.decode([TamperEvent].self, data: data, error: nil)) }
    }
}
#endif
