#if os(macOS)
import Foundation
import Security
import SystemConfiguration
import FocusLockCore

/// The gist token and id, in the Keychain (the daemon runs as root, so this is the System keychain, readable only by
/// root). They never go back to the app: it is only told whether they are set, and the gist id.
enum SyncKeychain {
    private static let service = "com.focuslock.sync"
    private static let account = "gist"

    struct Credentials: Codable, Equatable {
        var token: String
        var gistID: String
    }

    private static var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: account]
    }

    static func load() -> Credentials? {
        var q = query
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &item) == errSecSuccess, let data = item as? Data else { return nil }
        return try? JSONDecoder().decode(Credentials.self, from: data)
    }

    @discardableResult
    static func save(_ credentials: Credentials) -> OSStatus {
        guard let data = try? JSONEncoder().encode(credentials) else { return errSecParam }
        let update = SecItemUpdate(query as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        if update == errSecSuccess { return update }
        var add = query
        add[kSecValueData as String] = data
        add[kSecAttrLabel as String] = "Focus Filter Suite sync (GitHub gist)"
        return SecItemAdd(add as CFDictionary, nil)
    }

    static func clear() {
        SecItemDelete(query as CFDictionary)
    }
}

/// Syncs with the gist: reads and applies it every 5 minutes (and soon after anything here changes), writes this Mac's
/// device file, and sends "lock everywhere". Runs in the daemon because that is where locks are enforced; everything it
/// applies goes through the engine's normal commands.
final class SyncWorker {
    private let engine: LockEngine
    private let healthProvider: () -> ProtectionHealth
    private let queue = DispatchQueue(label: "com.focuslock.sync")
    private var timer: DispatchSourceTimer?
    private var lastFull = Date.distantPast
    private var failures = 0
    private var nextTry = Date.distantPast
    static let fullInterval: TimeInterval = 5 * 60

    init(engine: LockEngine, health: @escaping () -> ProtectionHealth) {
        self.engine = engine
        self.healthProvider = health
    }

    func start() {
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + 10, repeating: .seconds(30), leeway: .seconds(5))
        t.setEventHandler { [weak self] in self?.tick() }
        t.resume()
        timer = t
    }

    /// The Mac's name as the user set it (System Settings > General > About), for the device list.
    static func computerName() -> String {
        (SCDynamicStoreCopyComputerName(nil, nil) as String?) ?? Host.current().localizedName ?? "Mac"
    }

    /// The name chosen in guided setup, or the Mac's own.
    func deviceName() -> String { engine.chosenDeviceName ?? Self.computerName() }

    /// ok, warn or off, for the device file.
    func protectionLevel() -> String {
        let status = engine.status()
        if !status.protectionOn { return "off" }
        if status.tamperSuspected { return "warn" }
        return BrowserCheck.level(healthProvider().browsers)
    }

    private func tick() {
        guard engine.syncEnabled else {
            // Turned off (after its delay): forget the token too.
            if SyncKeychain.load() != nil { SyncKeychain.clear() }
            return
        }
        guard Date() >= nextTry else { return }
        let due = Date().timeIntervalSince(lastFull) >= Self.fullInterval
        guard due || engine.deviceChanged(name: deviceName(), protection: protectionLevel()) else { return }
        _ = runNow()
    }

    /// Reads, applies and writes once. Returns an error message, or nil.
    @discardableResult
    func runNow(force: Bool = false) -> String? {
        guard let credentials = SyncKeychain.load() else {
            let message = "Sync is on but no GitHub token is saved. Set it in Settings > Sync."
            engine.recordSyncError(message)
            return message
        }
        let client = GistClient(token: credentials.token, gistID: credentials.gistID)
        do {
            let files = try client.read()
            let out = engine.applyGist(files, deviceName: deviceName(), protection: protectionLevel(), force: force)
            try client.write(out)
            lastFull = Date()
            failures = 0
            nextTry = .distantPast
            return nil
        } catch {
            failures += 1
            // Back off: 1, 2, 4 ... up to 30 minutes, so a dead token doesn't hammer GitHub.
            nextTry = Date().addingTimeInterval(min(30 * 60, 60 * pow(2, Double(min(failures - 1, 5)))))
            let message = String(describing: error)
            engine.recordSyncError(message)
            return message
        }
    }

    /// Checks the token and gist by reading it, then saves them and switches sync on.
    func configure(token: String, gist: String) -> String? {
        guard let id = GistMerge.normaliseGistID(gist) else { return "That isn't a gist id (the last part of the gist's address)." }
        let current = SyncKeychain.load()
        let trimmed = token.trimmingCharacters(in: .whitespacesAndNewlines)
        let newToken = trimmed.isEmpty ? (current?.token ?? "") : trimmed
        guard GistMerge.validToken(newToken) else { return "Paste a GitHub token with the gist permission." }
        // Pointing sync at another gist would also stop locks from the current one, so that waits like turning it off.
        if engine.syncEnabled, let current = current, current.gistID != id {
            return "Sync is on with another gist. Turn sync off first (that waits your longest delay), then set the new one."
        }
        do { _ = try GistClient(token: newToken, gistID: id).read() } catch { return String(describing: error) }
        return queue.sync {
            let status = SyncKeychain.save(.init(token: newToken, gistID: id))
            guard status == errSecSuccess else { return "Couldn't save the token in the Keychain (error \(status))." }
            engine.enableSync()
            return runNow(force: true)
        }
    }

    func lockEverywhere(minutes: Int, reason: String, session: String? = nil) -> String? {
        let record: LockRecord
        do {
            record = try session.map { try engine.sessionEverywhere($0) } ?? engine.lockEverywhere(minutes: minutes, reason: reason)
        } catch { return String(describing: error) }
        guard engine.syncEnabled, let credentials = SyncKeychain.load() else {
            return "This Mac is locked. Set up sync (Settings > Sync) to lock your other devices too."
        }
        let json = String(decoding: (try? JSONEncoder().encode(record)) ?? Data(), as: UTF8.self)
        do {
            try GistClient(token: credentials.token, gistID: credentials.gistID).write([LockRecord.fileName: json])
        } catch {
            engine.recordSyncError(String(describing: error))
            return "This Mac is locked, but the other devices couldn't be told: \(error)"
        }
        queue.async { [weak self] in self?.runNow(force: true) }
        return nil
    }

    func info() -> SyncInfo {
        let credentials = SyncKeychain.load()
        return engine.syncInfo(hasCredentials: credentials != nil, gistID: credentials?.gistID)
    }

    func syncNow() -> String? { queue.sync { runNow(force: true) } }
}
#endif
