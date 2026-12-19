import Foundation

// MARK: - Sync through the user's private gist (SUITE-SPEC.md §5 and §6)
//
// One gist, shared by every app of the suite. The Mac reads `focus-rules.json` (rules, tightening at once, anything
// looser waiting out the Rules delay), `settings.json` (delays, stricter wins), `lock.json` ("lock everywhere") and every
// `device-*.json`, and writes its own `device-<id>.json` every 5 minutes and on change, `settings.json` when one of its
// delays changed, and `lock.json` when "Lock everywhere" is pressed here. Nothing from the gist can loosen anything
// faster than the Mac's own delays: everything goes through the engine's normal paths.

public enum SuiteInfo {
    public static let appName = "Focus Filter Suite for Mac"
    public static let version = "0.4.0"
    /// The delay groups of settings.json. All but `protection` are tabs here (LockArea raw values).
    public static let delayGroups = ["schedules", "apps", "websites", "extensions", "curfew", "ai", "downloads", "rules", "protection"]
}

public enum SuiteTime {
    private static let withFraction: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()
    private static let plain: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    public static func string(_ date: Date) -> String { withFraction.string(from: date) }

    public static func date(_ text: String?) -> Date? {
        guard let text = text, !text.isEmpty else { return nil }
        return withFraction.date(from: text) ?? plain.date(from: text)
    }
}

/// `device-<id>.json`: what one device is doing, as every app writes it.
public struct DeviceRecord: Codable, Equatable, Identifiable {
    public var format = "ffs-device"
    public var version = 1
    public var id: String
    public var name: String
    /// mac, android, firefox, edge or chrome.
    public var kind: String
    public var app: String
    public var at: String
    public var locked: Bool
    public var lockUntil: String?
    public var reason: String
    public var downtime: Bool
    /// ok, warn or off.
    public var protection: String
    public var focusSession: String?
    /// The last 7 days, by local date (SUITE-SPEC.md §9). Missing in files from older apps.
    public var days: [String: DayStats]?

    public init(id: String, name: String, kind: String, app: String, at: String, locked: Bool, lockUntil: String?,
                reason: String, downtime: Bool, protection: String, focusSession: String?, days: [String: DayStats]? = nil) {
        self.days = days
        self.id = id; self.name = name; self.kind = kind; self.app = app; self.at = at; self.locked = locked
        self.lockUntil = lockUntil; self.reason = reason; self.downtime = downtime; self.protection = protection
        self.focusSession = focusSession
    }

    enum CodingKeys: String, CodingKey { case format, version, id, name, kind, app, at, locked, lockUntil, reason, downtime, protection, focusSession, days }

    // Lenient: a device file from a newer or older app with a field missing still shows up.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        format = (try? c.decode(String.self, forKey: .format)) ?? "ffs-device"
        version = (try? c.decode(Int.self, forKey: .version)) ?? 1
        id = try c.decode(String.self, forKey: .id)
        name = (try? c.decode(String.self, forKey: .name)) ?? id
        kind = (try? c.decode(String.self, forKey: .kind)) ?? "unknown"
        app = (try? c.decode(String.self, forKey: .app)) ?? ""
        at = (try? c.decode(String.self, forKey: .at)) ?? ""
        locked = (try? c.decode(Bool.self, forKey: .locked)) ?? false
        lockUntil = try? c.decodeIfPresent(String.self, forKey: .lockUntil)
        reason = (try? c.decode(String.self, forKey: .reason)) ?? ""
        downtime = (try? c.decode(Bool.self, forKey: .downtime)) ?? false
        protection = (try? c.decode(String.self, forKey: .protection)) ?? "ok"
        focusSession = try? c.decodeIfPresent(String.self, forKey: .focusSession)
        days = try? c.decodeIfPresent([String: DayStats].self, forKey: .days)
    }

    /// The same record without the time it was written (to tell whether anything changed).
    public var withoutTime: DeviceRecord { var copy = self; copy.at = ""; return copy }

    public static func fileName(_ id: String) -> String { "device-\(id).json" }
}

/// One day in a device file's `days`.
public struct DayStats: Codable, Equatable {
    public var focusMinutes: Int
    public var blocked: Int
    public var limitedMinutes: Int
    public init(focusMinutes: Int = 0, blocked: Int = 0, limitedMinutes: Int = 0) {
        self.focusMinutes = focusMinutes; self.blocked = blocked; self.limitedMinutes = limitedMinutes
    }
    enum CodingKeys: String, CodingKey { case focusMinutes, blocked, limitedMinutes }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        focusMinutes = (try? c.decode(Int.self, forKey: .focusMinutes)) ?? 0
        blocked = (try? c.decode(Int.self, forKey: .blocked)) ?? 0
        limitedMinutes = (try? c.decode(Int.self, forKey: .limitedMinutes)) ?? 0
    }
    public static func + (a: DayStats, b: DayStats) -> DayStats {
        DayStats(focusMinutes: a.focusMinutes + b.focusMinutes, blocked: a.blocked + b.blocked, limitedMinutes: a.limitedMinutes + b.limitedMinutes)
    }
}

/// History's "This week, all devices" card: every device file's `days` added up (SUITE-SPEC.md §9).
public struct WeekAcrossDevices: Equatable {
    public struct Row: Equatable, Identifiable {
        public var id: String
        public var name: String
        public var kind: String
        public var total: DayStats
    }
    public var total: DayStats
    public var rows: [Row]

    /// Only the 7 days ending `today` (a local date key) count, so a stale file doesn't add old days.
    public static func build(_ devices: [DeviceRecord], today: String) -> WeekAcrossDevices {
        let keys = Set(lastSevenDays(endingOn: today))
        var rows: [Row] = []
        for device in devices {
            let sum = (device.days ?? [:]).filter { keys.contains($0.key) }.values.reduce(DayStats(), +)
            rows.append(Row(id: device.id, name: device.name, kind: device.kind, total: sum))
        }
        return WeekAcrossDevices(total: rows.map { $0.total }.reduce(DayStats(), +), rows: rows)
    }

    public static func lastSevenDays(endingOn today: String) -> [String] {
        let f = DateFormatter()
        f.calendar = Calendar(identifier: .gregorian)
        f.timeZone = TimeZone(identifier: "UTC")
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        guard let day = f.date(from: today) else { return [today] }
        return (0..<7).reversed().map { f.string(from: day.addingTimeInterval(TimeInterval(-$0 * 86_400))) }
    }
}

/// The `session` part of `lock.json`.
public struct LockSession: Codable, Equatable {
    public var name: String
    public var minutes: Int
    public var strict: Bool
    public init(name: String, minutes: Int, strict: Bool) { self.name = name; self.minutes = minutes; self.strict = strict }
}

/// `lock.json`: "lock everywhere".
public struct LockRecord: Codable, Equatable {
    public var format = "ffs-lock"
    public var version = 1
    public var id: String
    public var from: String
    public var until: String
    public var reason: String
    /// Optional (SUITE-SPEC.md §9): a focus session to start everywhere. A device that has a session of this name
    /// starts it; one that doesn't applies a lock until `until` with the name as the reason. Tightening only.
    public var session: LockSession?

    public init(id: String, from: String, until: String, reason: String, session: LockSession? = nil) {
        self.id = id; self.from = from; self.until = until; self.reason = reason; self.session = session
    }

    public static let fileName = "lock.json"
}

/// What the engine keeps about sync (the token and gist id live in the Keychain, not here).
public struct SyncState: Codable, Equatable {
    /// Turned on by setting a token and gist; turning it off waits the longest delay (the gist can deliver locks).
    public var enabled = false
    public var deviceID: String?
    /// The gist's delays (minutes) last acted on, per group, so an unchanged file isn't applied again.
    public var seenDelays: [String: Int]?
    /// This Mac's delays (minutes) last written to settings.json.
    public var writtenDelays: [String: Int]?
    /// lock.json ids already applied (so the same lock isn't started twice).
    public var appliedLocks: [String]?
    /// Device files from the last read.
    public var devices: [DeviceRecord]?
    public var lastSync: Date?
    public var lastError: String?
    /// The device file last written, without its time, and when.
    public var lastDevice: DeviceRecord?
    public var lastDeviceWrite: Date?
    /// The name chosen in guided setup ("Name this device"); nil = the Mac's own name.
    public var deviceName: String?
    /// Other devices' partner requests from the last read of requests.json (SUITE-SPEC.md §10).
    public var remoteRequests: [PartnerRequest]?
    /// This Mac's request ids as last written to requests.json.
    public var writtenRequests: [String]?
    /// Approvals made here (a code typed for another device's request), kept until approvals.json has them.
    public var outgoingApprovals: [PartnerApproval]?
    public init() {}
}

/// What the app shows in Settings > Sync and on Today.
public struct SyncInfo: Codable, Equatable {
    public var enabled: Bool
    public var hasCredentials: Bool
    public var gistID: String?
    public var deviceID: String?
    public var lastSync: Date?
    public var lastError: String?
    public var devices: [DeviceRecord]
    /// The daemon's trusted time, to work out "last seen".
    public var now: Date
    public var disablePending: Bool
    /// The name chosen for this Mac in guided setup (nil = not named yet).
    public var deviceName: String?

    public init(enabled: Bool, hasCredentials: Bool, gistID: String?, deviceID: String?, lastSync: Date?, lastError: String?,
                devices: [DeviceRecord], now: Date, disablePending: Bool) {
        self.enabled = enabled; self.hasCredentials = hasCredentials; self.gistID = gistID; self.deviceID = deviceID
        self.lastSync = lastSync; self.lastError = lastError; self.devices = devices; self.now = now
        self.disablePending = disablePending
    }
}

/// The pure parts of sync, kept apart so they can be tested without a network.
public enum GistMerge {
    /// Groups whose delay in settings.json changed since it was last acted on (minutes; invalid values left out).
    public static func changedDelays(gist: [String: Int], seen: [String: Int]) -> [String: Int] {
        var out: [String: Int] = [:]
        for (group, minutes) in gist where SuiteInfo.delayGroups.contains(group) && minutes >= 0 && minutes <= LockEngine.maxDelaySeconds / 60 {
            if seen[group] != minutes { out[group] = minutes }
        }
        return out
    }

    /// Reads settings.json: the delays (minutes per group) and the whole object (kept when writing it back).
    public static func parseSettings(_ text: String) -> (delays: [String: Int], root: [String: Any])? {
        guard let object = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any],
              (object["format"] as? String) == "ffs-settings" else { return nil }
        var delays: [String: Int] = [:]
        for (group, value) in (object["delays"] as? [String: Any]) ?? [:] {
            if let number = value as? NSNumber, number.doubleValue.isFinite { delays[group] = Int(number.doubleValue.rounded()) }
        }
        return (delays, object)
    }

    /// settings.json with this Mac's delays written over the file's own, everything else kept.
    public static func settingsFile(existing: [String: Any]?, delays: [String: Int], now: Date) -> String {
        var root = existing ?? [:]
        root["format"] = "ffs-settings"
        root["version"] = 1
        root["updatedAt"] = SuiteTime.string(now)
        var merged = (root["delays"] as? [String: Any]) ?? [:]
        for (group, minutes) in delays { merged[group] = minutes }
        root["delays"] = merged
        if root["settings"] == nil { root["settings"] = [String: Any]() }
        let data = (try? JSONSerialization.data(withJSONObject: root, options: [.prettyPrinted, .sortedKeys])) ?? Data("{}".utf8)
        return String(decoding: data, as: UTF8.self)
    }

    /// How many minutes of lock a lock.json asks for, or nil when there is nothing to do: already applied, malformed,
    /// or its end is in the past by the trusted clock. Capped at the longest lock the engine allows.
    public static func lockMinutes(_ lock: LockRecord, now: Date, applied: [String]) -> Int? {
        guard lock.format == "ffs-lock", !lock.id.isEmpty, !applied.contains(lock.id),
              let until = SuiteTime.date(lock.until), until > now else { return nil }
        let minutes = Int((until.timeIntervalSince(now) / 60).rounded(.up))
        return min(max(minutes, 1), LockEngine.maxTimerMinutes)
    }

    /// Device files out of a gist's files, newest first, at most 50.
    public static func devices(in files: [String: String]) -> [DeviceRecord] {
        let decoder = JSONDecoder()
        var out: [DeviceRecord] = []
        for (name, text) in files where name.hasPrefix("device-") && name.hasSuffix(".json") {
            if let record = try? decoder.decode(DeviceRecord.self, from: Data(text.utf8)), record.format == "ffs-device" {
                out.append(record)
            }
        }
        out.sort { (SuiteTime.date($0.at) ?? .distantPast) > (SuiteTime.date($1.at) ?? .distantPast) }
        return Array(out.prefix(50))
    }

    /// A gist id is the hex string at the end of its address; a whole address is accepted too.
    public static func normaliseGistID(_ text: String) -> String? {
        var id = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if let slash = id.lastIndex(of: "/") { id = String(id[id.index(after: slash)...]) }
        if id.hasSuffix(".git") { id = String(id.dropLast(4)) }
        guard (16...64).contains(id.count), id.allSatisfy({ $0.isASCII && ($0.isHexDigit || $0.isLetter || $0.isNumber) }) else { return nil }
        return id
    }

    public static func validToken(_ token: String) -> Bool {
        (20...255).contains(token.count) && token.allSatisfy { $0.isASCII && !$0.isWhitespace && $0 != "\"" }
    }
}

// MARK: - GitHub

public struct GistError: Error, CustomStringConvertible {
    public var description: String
    public init(_ text: String) { description = text }
}

/// Reads and writes one gist through the GitHub API. Calls block (the daemon runs them on its own queue).
public final class GistClient {
    public let gistID: String
    private let token: String
    private let session: URLSession
    /// A gist is small; anything bigger than this is refused instead of read.
    public static let maxBytes = 4 * 1024 * 1024

    public init(token: String, gistID: String) {
        self.token = token
        self.gistID = gistID
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 40
        config.urlCache = nil
        session = URLSession(configuration: config)
    }

    private func request(_ url: URL, method: String = "GET", body: Data? = nil) -> URLRequest {
        var r = URLRequest(url: url)
        r.httpMethod = method
        r.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        r.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        r.setValue("2022-11-28", forHTTPHeaderField: "X-GitHub-Api-Version")
        r.setValue("FocusFilterSuite-Mac", forHTTPHeaderField: "User-Agent")
        if let body = body {
            r.httpBody = body
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        return r
    }

    private func send(_ request: URLRequest) throws -> Data {
        let done = DispatchSemaphore(value: 0)
        var result: Result<Data, GistError> = .failure(GistError("No answer from GitHub."))
        session.dataTask(with: request) { data, response, error in
            defer { done.signal() }
            if let error = error { result = .failure(GistError("Couldn't reach GitHub (\(error.localizedDescription)).")); return }
            guard let http = response as? HTTPURLResponse else { return }
            guard let data = data, data.count <= Self.maxBytes else { result = .failure(GistError("The gist is too big to read.")); return }
            switch http.statusCode {
            case 200...299: result = .success(data)
            case 401: result = .failure(GistError("GitHub refused the token (it may have expired). Set a new one in Settings > Sync."))
            case 403: result = .failure(GistError("GitHub said no (the token needs the gist permission, or the rate limit was hit)."))
            case 404: result = .failure(GistError("No gist with that id, or the token can't see it."))
            default: result = .failure(GistError("GitHub answered \(http.statusCode)."))
            }
        }.resume()
        if done.wait(timeout: .now() + 45) == .timedOut { throw GistError("GitHub took too long to answer.") }
        return try result.get()
    }

    /// Every file in the gist: name to text. Files GitHub cut short are read whole from their raw address.
    public func read() throws -> [String: String] {
        guard let url = URL(string: "https://api.github.com/gists/" + gistID) else { throw GistError("That gist id isn't valid.") }
        let data = try send(request(url))
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let files = root["files"] as? [String: Any] else { throw GistError("GitHub sent something that isn't a gist.") }
        var out: [String: String] = [:]
        for (name, value) in files {
            guard let file = value as? [String: Any] else { continue }
            if (file["truncated"] as? Bool) == true, let raw = file["raw_url"] as? String, let rawURL = URL(string: raw),
               rawURL.host?.hasSuffix("githubusercontent.com") == true {
                out[name] = String(decoding: try send(request(rawURL)), as: UTF8.self)
            } else if let content = file["content"] as? String {
                out[name] = content
            }
        }
        return out
    }

    /// Creates or replaces these files (other files in the gist are left alone).
    public func write(_ files: [String: String]) throws {
        guard !files.isEmpty else { return }
        guard let url = URL(string: "https://api.github.com/gists/" + gistID) else { throw GistError("That gist id isn't valid.") }
        var body: [String: Any] = [:]
        for (name, text) in files { body[name] = ["content": text] }
        let data = try JSONSerialization.data(withJSONObject: ["files": body])
        _ = try send(request(url, method: "PATCH", body: data))
    }
}
