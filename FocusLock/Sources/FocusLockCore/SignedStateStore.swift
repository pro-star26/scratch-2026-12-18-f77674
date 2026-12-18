#if canImport(CryptoKit)
import Foundation
import CryptoKit

/// A state store that notices when the saved state was edited by hand or rolled back, and repairs it.
///
/// Every save writes the state inside a signed envelope (HMAC-SHA256 with a random key kept next to it,
/// root-only), in one atomic write, and every ~20 seconds also keeps a signed snapshot. On load:
///  - the main file is used if its signature is valid and no valid snapshot is newer;
///  - if it was edited, damaged, deleted or swapped for an older copy, the newest valid snapshot is used
///    instead, and a note is left for the event log ("stateRestored");
///  - an old unsigned state file (from before this existed) is accepted once and signed from then on;
///  - if nothing valid is left, the file is kept as it is (never lose the user's settings to a bug) and
///    a "stateTampered" note is left.
///
/// Honest limit: the key lives on the same Mac. Someone with root who finds and uses the key (or deletes
/// every snapshot along with the key) can still forge a state. This stops hand-editing and copying an old
/// file back; only a copy kept somewhere else would stop an administrator.
public final class SignedStateStore: StateStore {
    public static let envelopeFormat = "focuslock-state-1"
    public static let snapshotInterval: TimeInterval = 20
    public static let snapshotsKept = 6

    private struct Envelope: Codable {
        var format: String
        var revision: Int
        var payload: Data
        var mac: Data
    }

    public struct Note: Equatable {
        public var kind: String
        public var detail: String
    }

    private let directory: URL
    private let now: () -> Date
    private var lastRevision = 0
    private var lastSnapshot = Date.distantPast
    private var notes: [Note] = []

    private var mainURL: URL { directory.appendingPathComponent("state.json") }
    private var backupURL: URL { directory.appendingPathComponent("state.json.bak") }
    private var keyURL: URL { directory.appendingPathComponent("state.key") }
    private var snapshotsURL: URL { directory.appendingPathComponent("snapshots") }

    public init(directory: URL, now: @escaping () -> Date = { Date() }) {
        self.directory = directory
        self.now = now
    }

    /// Things the store noticed while loading or saving; the daemon copies them into the event log.
    public func drainNotes() -> [Note] {
        defer { notes.removeAll() }
        return notes
    }

    // MARK: - Key and signatures

    private func loadKey() throws -> (key: SymmetricKey, existed: Bool) {
        let fm = FileManager.default
        if let data = try? Data(contentsOf: keyURL), data.count == 32 {
            return (SymmetricKey(data: data), true)
        }
        let key = SymmetricKey(size: .bits256)
        let data = key.withUnsafeBytes { Data($0) }
        try data.write(to: keyURL, options: .atomic)
        try? fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: keyURL.path)
        return (key, false)
    }

    private func message(_ payload: Data, _ revision: Int) -> Data {
        var data = payload
        data.append(contentsOf: Array("|\(revision)".utf8))
        return data
    }

    private func sign(_ payload: Data, revision: Int, key: SymmetricKey) -> Data {
        Data(HMAC<SHA256>.authenticationCode(for: message(payload, revision), using: key))
    }

    private func isValid(_ envelope: Envelope, key: SymmetricKey) -> Bool {
        envelope.format == Self.envelopeFormat
            && HMAC<SHA256>.isValidAuthenticationCode(envelope.mac, authenticating: message(envelope.payload, envelope.revision), using: key)
    }

    private func readEnvelope(_ url: URL) -> Envelope? {
        guard let data = try? Data(contentsOf: url),
              let envelope = try? JSONDecoder().decode(Envelope.self, from: data),
              envelope.format == Self.envelopeFormat else { return nil }
        return envelope
    }

    private func snapshotFiles() -> [URL] {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: snapshotsURL.path)) ?? []
        return names.filter { $0.hasPrefix("state-") && $0.hasSuffix(".json") }
            .sorted(by: >)                                  // zero-padded revision: newest first
            .map { snapshotsURL.appendingPathComponent($0) }
    }

    // MARK: - Load

    public func load() throws -> PersistedState? {
        let fm = FileManager.default
        let mainExists = fm.fileExists(atPath: mainURL.path)
        let snapshotsExisted = !snapshotFiles().isEmpty
        let (key, keyExisted) = try loadKey()

        var good: [(revision: Int, state: PersistedState, isMain: Bool)] = []
        var sawEnvelope = false
        let sources: [(URL, Bool)] = [(mainURL, true), (backupURL, false)] + snapshotFiles().map { ($0, false) }
        for (url, isMain) in sources {
            guard let envelope = readEnvelope(url) else { continue }
            sawEnvelope = true
            guard isValid(envelope, key: key),
                  let state = try? JSONDecoder().decode(PersistedState.self, from: envelope.payload) else { continue }
            good.append((envelope.revision, state, isMain))
        }

        if let best = good.max(by: { $0.revision < $1.revision }) {
            lastRevision = best.revision
            if let main = good.first(where: { $0.isMain }), main.revision >= best.revision {
                return main.state
            }
            let why: String
            if !mainExists { why = "was missing" }
            else if good.contains(where: { $0.isMain }) { why = "had been replaced by an older copy" }
            else { why = "had been edited or damaged" }
            notes.append(Note(kind: "stateRestored", detail: "The saved state \(why); restored the last good copy (revision \(best.revision))."))
            return best.state
        }

        // Nothing carries a valid signature.
        let legacy = [mainURL, backupURL].compactMap { url -> PersistedState? in
            guard readEnvelope(url) == nil, let data = try? Data(contentsOf: url) else { return nil }
            return try? JSONDecoder().decode(PersistedState.self, from: data)
        }.first
        if let legacy = legacy {
            lastRevision = legacy.revision ?? 0
            if !keyExisted && !snapshotsExisted && !sawEnvelope {
                notes.append(Note(kind: "stateSigned", detail: "The saved state is now signed, so hand edits can be detected."))
            } else {
                notes.append(Note(kind: "stateTampered", detail: "The saved state is unsigned and no signed copy was left; kept it as it is."))
            }
            return legacy
        }
        // Signed files whose key no longer matches (the key was replaced or lost): keep the newest content.
        let unverified = ([mainURL, backupURL] + snapshotFiles()).compactMap { url -> (Int, PersistedState)? in
            guard let envelope = readEnvelope(url),
                  let state = try? JSONDecoder().decode(PersistedState.self, from: envelope.payload) else { return nil }
            return (envelope.revision, state)
        }.max(by: { $0.0 < $1.0 })
        if let unverified = unverified {
            lastRevision = unverified.0
            notes.append(Note(kind: "stateTampered", detail: "The saved state's signature doesn't match (the key was replaced or lost); kept the newest copy as it is."))
            return unverified.1
        }
        return nil
    }

    // MARK: - Save

    public func save(_ state: PersistedState) throws {
        let fm = FileManager.default
        let (key, _) = try loadKey()
        lastRevision += 1
        var copy = state
        copy.revision = lastRevision
        let payload = try JSONEncoder().encode(copy)
        let envelope = Envelope(
            format: Self.envelopeFormat, revision: lastRevision, payload: payload,
            mac: sign(payload, revision: lastRevision, key: key)
        )
        let data = try JSONEncoder().encode(envelope)

        if fm.fileExists(atPath: mainURL.path) {
            try? fm.removeItem(at: backupURL)
            try? fm.copyItem(at: mainURL, to: backupURL)
        }
        try data.write(to: mainURL, options: .atomic)
        try? fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: mainURL.path)

        if now().timeIntervalSince(lastSnapshot) >= Self.snapshotInterval {
            try writeSnapshot(data, revision: lastRevision)
            lastSnapshot = now()
        }
    }

    private func writeSnapshot(_ data: Data, revision: Int) throws {
        let fm = FileManager.default
        try fm.createDirectory(at: snapshotsURL, withIntermediateDirectories: true,
                               attributes: [.posixPermissions: 0o700])
        let name = String(format: "state-%012d.json", revision)
        let url = snapshotsURL.appendingPathComponent(name)
        try data.write(to: url, options: .atomic)
        try? fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
        for old in snapshotFiles().dropFirst(Self.snapshotsKept) {
            try? fm.removeItem(at: old)
        }
    }
}
#endif
