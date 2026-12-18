import Foundation

public protocol StateStore: AnyObject {
    func load() throws -> PersistedState?
    func save(_ state: PersistedState) throws
}

public final class InMemoryStateStore: StateStore {
    public var state: PersistedState?
    public init() {}
    public func load() throws -> PersistedState? { state }
    public func save(_ state: PersistedState) throws { self.state = state }
}

/// JSON file store. The daemon keeps it in a root-only directory, written atomically,
/// with one backup copy so a half-written file never loses the lock.
public final class FileStateStore: StateStore {
    private let url: URL
    private var backupURL: URL { url.appendingPathExtension("bak") }

    public init(url: URL) {
        self.url = url
    }

    public func load() throws -> PersistedState? {
        let fm = FileManager.default
        for candidate in [url, backupURL] where fm.fileExists(atPath: candidate.path) {
            if let data = try? Data(contentsOf: candidate),
               let state = try? JSONDecoder().decode(PersistedState.self, from: data) {
                return state
            }
        }
        return nil
    }

    public func save(_ state: PersistedState) throws {
        let data = try JSONEncoder().encode(state)
        let fm = FileManager.default
        if fm.fileExists(atPath: url.path) {
            try? fm.removeItem(at: backupURL)
            try? fm.copyItem(at: url, to: backupURL)
        }
        try data.write(to: url, options: .atomic)
        try? fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
    }
}
