#if os(macOS)
import Foundation
import Network
import FocusLockCore

/// A tiny HTTP listener on 127.0.0.1 that receives the Focus Filter Suite heartbeat.
/// The port and secret are made once, kept in `firefox-heartbeat.json` (root-only), and handed to the
/// extension through Firefox's policy file (managed storage). Only requests with the secret count.
final class HeartbeatListener {
    /// `secret` is Firefox's (older files only have this); the other families get their own.
    /// `chromiumSecret` is Chrome's (before 0.4 every Chromium browser shared it); Edge and the other Chromium browsers get their own.
    private struct Saved: Codable {
        var port: Int; var secret: String; var zenSecret: String?; var chromiumSecret: String?
        var edgeSecret: String?; var otherChromiumSecret: String?
    }

    private let queue = DispatchQueue(label: "com.focuslock.heartbeat")
    private let lock = NSLock()
    private let configPath: String
    private var listener: NWListener?
    private var beats: [HeartbeatFamily: Date] = [:]
    private var saved: Saved

    private let statePath: String
    private let rulesProvider: () -> Data

    /// `statePath` keeps the extension's own saved settings (root-only); `rules` gives the current rules as a focus-rules file.
    init(configPath: String, statePath: String, rules: @escaping () -> Data) {
        self.configPath = configPath
        self.statePath = statePath
        self.rulesProvider = rules
        if let data = FileManager.default.contents(atPath: configPath),
           let loaded = try? JSONDecoder().decode(Saved.self, from: data),
           (1024...65535).contains(loaded.port), !loaded.secret.isEmpty {
            saved = loaded
        } else {
            saved = Saved(port: FirefoxHeartbeat.randomPort(), secret: FirefoxHeartbeat.makeSecret())
        }
        if saved.zenSecret == nil { saved.zenSecret = FirefoxHeartbeat.makeSecret() }
        if saved.chromiumSecret == nil { saved.chromiumSecret = FirefoxHeartbeat.makeSecret() }
        if saved.edgeSecret == nil { saved.edgeSecret = FirefoxHeartbeat.makeSecret() }
        if saved.otherChromiumSecret == nil { saved.otherChromiumSecret = FirefoxHeartbeat.makeSecret() }
        persist()
    }

    var port: Int { lock.lock(); defer { lock.unlock() }; return saved.port }
    func secret(for family: HeartbeatFamily) -> String {
        lock.lock(); defer { lock.unlock() }
        switch family {
        case .firefox: return saved.secret
        case .zen: return saved.zenSecret ?? ""
        case .chrome: return saved.chromiumSecret ?? ""
        case .edge: return saved.edgeSecret ?? ""
        case .otherChromium: return saved.otherChromiumSecret ?? ""
        }
    }
    func lastBeat(for family: HeartbeatFamily) -> Date? { lock.lock(); defer { lock.unlock() }; return beats[family] }
    private func stateFile(for family: HeartbeatFamily) -> String {
        family == .firefox ? statePath : statePath.replacingOccurrences(of: ".json", with: "-\(family.rawValue).json")
    }

    private func persist() {
        guard let data = try? JSONEncoder().encode(saved) else { return }
        try? data.write(to: URL(fileURLWithPath: configPath), options: .atomic)
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: configPath)
    }

    /// Starts listening (again, if it stopped). If the port is taken, a new one is chosen; the policy file is
    /// refreshed every 30 seconds, so the extension picks the new port up at its next start.
    func ensureRunning() {
        lock.lock()
        let running = listener != nil
        lock.unlock()
        guard !running else { return }
        start(attempt: 0)
    }

    private func start(attempt: Int) {
        guard attempt < 5, let nwPort = NWEndpoint.Port(rawValue: UInt16(port)) else { return }
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = NWEndpoint.hostPort(host: "127.0.0.1", port: nwPort)
        guard let created = try? NWListener(using: parameters) else {
            changePort()
            start(attempt: attempt + 1)
            return
        }
        created.newConnectionHandler = { [weak self] connection in self?.handle(connection) }
        created.stateUpdateHandler = { [weak self, weak created] state in
            guard let self = self else { return }
            switch state {
            case .failed:
                created?.cancel()
                self.lock.lock(); self.listener = nil; self.lock.unlock()
                self.changePort()
            default:
                break
            }
        }
        lock.lock(); listener = created; lock.unlock()
        created.start(queue: queue)
    }

    private func changePort() {
        lock.lock()
        saved.port = FirefoxHeartbeat.randomPort()
        lock.unlock()
        persist()
    }

    private func handle(_ connection: NWConnection) {
        connection.start(queue: queue)
        receive(connection, collected: Data())
    }

    /// Reads until the whole request is here (a saved state can be bigger than one read).
    private func receive(_ connection: NWConnection, collected: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, finished, error in
            guard let self = self else { connection.cancel(); return }
            var buffer = collected
            if let data = data { buffer.append(data) }
            if buffer.count > LocalAPI.maxRequest || LocalAPI.declaresTooLarge(buffer) {
                self.reply(connection, status: "413 Payload Too Large")
                return
            }
            if let needed = LocalAPI.expectedLength(buffer), buffer.count >= needed {
                self.respond(to: buffer, on: connection)
            } else if finished || error != nil {
                self.respond(to: buffer, on: connection)
            } else {
                self.receive(connection, collected: buffer)
            }
        }
    }

    private func respond(to raw: Data, on connection: NWConnection) {
        guard let request = LocalAPI.parse(raw) else { reply(connection, status: "400 Bad Request"); return }
        if request.method == "OPTIONS" { reply(connection, status: "204 No Content"); return }     // CORS preflight carries no secret
        var secrets: [HeartbeatFamily: String] = [:]
        for family in HeartbeatFamily.allCases { secrets[family] = secret(for: family) }
        guard let family = LocalAPI.family(of: request, secrets: secrets) else { reply(connection, status: "403 Forbidden"); return }
        let stateFile = stateFile(for: family)
        switch (request.method, request.path) {
        case ("GET", "/beat"), ("POST", "/beat"):
            lock.lock(); beats[family] = Date(); lock.unlock()
            reply(connection, status: "204 No Content")
        case ("GET", "/rules"):
            reply(connection, status: "200 OK", body: rulesProvider())
        case ("GET", "/state"):
            // Before 0.4 every Chromium browser saved under Chrome's name, so a fresh Edge falls back to that copy.
            if let saved = FileManager.default.contents(atPath: stateFile)
                ?? (family == .edge || family == .otherChromium ? FileManager.default.contents(atPath: self.stateFile(for: .chrome)) : nil) {
                reply(connection, status: "200 OK", body: saved)
            } else {
                reply(connection, status: "204 No Content")
            }
        case ("PUT", "/state"), ("POST", "/state"):
            guard LocalAPI.isAcceptableState(request.body) else { reply(connection, status: "400 Bad Request"); return }
            do {
                try request.body.write(to: URL(fileURLWithPath: stateFile), options: .atomic)
                try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: stateFile)
                reply(connection, status: "204 No Content")
            } catch {
                reply(connection, status: "500 Internal Server Error")
            }
        default:
            reply(connection, status: "404 Not Found")
        }
    }

    private func reply(_ connection: NWConnection, status: String, body: Data = Data()) {
        var head = "HTTP/1.1 \(status)\r\n"
            + "Access-Control-Allow-Origin: *\r\n"
            + "Access-Control-Allow-Headers: x-focuslock-secret, content-type\r\n"
            + "Access-Control-Allow-Methods: GET, POST, PUT, OPTIONS\r\n"
            + "Cache-Control: no-store\r\n"
        if !body.isEmpty { head += "Content-Type: application/json\r\n" }
        head += "Content-Length: \(body.count)\r\nConnection: close\r\n\r\n"
        var out = Data(head.utf8)
        out.append(body)
        connection.send(content: out, completion: .contentProcessed { _ in connection.cancel() })
    }
}
#endif
