import Foundation

/// One request to the small localhost listener the extension talks to (see docs/extension-heartbeat.md).
public struct LocalRequest: Equatable {
    public var method: String
    public var path: String
    public var query: [String: String]
    /// Header names in lower case.
    public var headers: [String: String]
    public var body: Data
}

/// The pure parts of that listener: reading a request that may arrive in several pieces, and checking the secret.
/// Endpoints (all need the secret, except the CORS preflight):
///   POST /beat    the heartbeat
///   GET  /rules   the current rules as a focus-rules v1 file (sites, downtime, Mac apps)
///   GET  /state   whatever the extension last saved with PUT /state (204 if nothing)
///   PUT  /state   the extension's own settings as one JSON object, kept so a reinstalled extension can be filled in again
public enum LocalAPI {
    public static let maxRequest = 1_600_000
    public static let maxState = 1_500_000

    static let separator = Data("\r\n\r\n".utf8)

    /// The number of bytes the whole request will have, once the header has arrived (nil before that).
    public static func expectedLength(_ data: Data) -> Int? {
        guard let end = data.range(of: separator) else { return nil }
        let head = String(decoding: data[data.startIndex..<end.lowerBound], as: UTF8.self)
        var length = 0
        for line in head.components(separatedBy: "\r\n").dropFirst() where line.lowercased().hasPrefix("content-length:") {
            length = Int(line.dropFirst("content-length:".count).trimmingCharacters(in: .whitespaces)) ?? 0
        }
        return data.distance(from: data.startIndex, to: end.upperBound) + max(0, length)
    }

    public static func parse(_ data: Data) -> LocalRequest? {
        guard let end = data.range(of: separator) else { return nil }
        let head = String(decoding: data[data.startIndex..<end.lowerBound], as: UTF8.self)
        let lines = head.components(separatedBy: "\r\n")
        let first = (lines.first ?? "").split(separator: " ")
        guard first.count >= 2 else { return nil }
        let target = String(first[1])
        let pieces = target.split(separator: "?", maxSplits: 1).map(String.init)
        var query: [String: String] = [:]
        if pieces.count == 2 {
            for pair in pieces[1].split(separator: "&") {
                let kv = pair.split(separator: "=", maxSplits: 1).map(String.init)
                if kv.count == 2 { query[kv[0]] = kv[1].removingPercentEncoding ?? kv[1] }
            }
        }
        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            guard let colon = line.firstIndex(of: ":") else { continue }
            headers[line[..<colon].lowercased()] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
        }
        let body = Data(data[end.upperBound...])
        return LocalRequest(method: String(first[0]).uppercased(), path: pieces.first ?? "", query: query, headers: headers, body: body)
    }

    public static func isAuthorized(_ request: LocalRequest, secret: String) -> Bool {
        guard !secret.isEmpty else { return false }
        let offered = [request.headers["x-focuslock-secret"], request.query["s"]].compactMap { $0 }
        return offered.contains { FirefoxHeartbeat.constantTimeEqual($0, secret) }
    }

    /// Which family's secret the request carries (nil if none of them).
    public static func family(of request: LocalRequest, secrets: [HeartbeatFamily: String]) -> HeartbeatFamily? {
        HeartbeatFamily.allCases.first { family in
            guard let secret = secrets[family] else { return false }
            return isAuthorized(request, secret: secret)
        }
    }

    /// A saved state has to be one JSON object of a sensible size; anything else is refused.
    public static func isAcceptableState(_ body: Data) -> Bool {
        guard !body.isEmpty, body.count <= maxState else { return false }
        return (try? JSONSerialization.jsonObject(with: body)) is [String: Any]
    }
}
