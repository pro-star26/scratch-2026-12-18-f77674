import Foundation

/// The pure parts of the Firefox heartbeat: the extension sends a small request to FocusLock about once
/// a minute, and FocusLock closes Firefox if it is running and the beats stop (extension removed or
/// disabled, safe mode, a profile without the extension, anything else). No sockets or files here.
public enum FirefoxHeartbeat {
    /// After Firefox starts, the extension has this long to send its first beat.
    public static let startupGrace: TimeInterval = 60
    /// Once beats are flowing, silence for this long counts as "the extension stopped".
    public static let staleAfter: TimeInterval = 90

    /// Is Firefox, which started at `firefoxStarted`, overdue a heartbeat at `now`?
    /// Beats from before this Firefox started don't count (they came from an earlier run).
    public static func isOverdue(lastBeat: Date?, firefoxStarted: Date, now: Date) -> Bool {
        if let beat = lastBeat, beat >= firefoxStarted {
            return now.timeIntervalSince(beat) > staleAfter
        }
        return now.timeIntervalSince(firefoxStarted) > startupGrace
    }

    /// A random secret the extension must send with every beat.
    public static func makeSecret() -> String {
        var generator = SystemRandomNumberGenerator()
        return (0..<32).map { _ in String(format: "%x", Int.random(in: 0..<16, using: &generator)) }.joined()
    }

    /// A random port above the usual service range.
    public static func randomPort() -> Int {
        Int.random(in: 49_200...64_900)
    }

    /// Is this raw HTTP request a valid beat? Accepts `GET`/`POST /beat?s=<secret>` and a
    /// `X-FocusLock-Secret: <secret>` header. The secret is compared in constant time.
    public static func isValidBeat(request: String, secret: String) -> Bool {
        guard !secret.isEmpty else { return false }
        let lines = request.components(separatedBy: "\r\n")
        guard let first = lines.first else { return false }
        let parts = first.split(separator: " ")
        guard parts.count >= 2, parts[0] == "GET" || parts[0] == "POST" else { return false }
        let target = String(parts[1])
        guard target == "/beat" || target.hasPrefix("/beat?") else { return false }

        var offered: [String] = []
        if let query = target.split(separator: "?", maxSplits: 1).dropFirst().first {
            for pair in query.split(separator: "&") {
                let kv = pair.split(separator: "=", maxSplits: 1).map(String.init)
                if kv.count == 2, kv[0] == "s" { offered.append(kv[1]) }
            }
        }
        for line in lines.dropFirst() {
            let lower = line.lowercased()
            if lower.hasPrefix("x-focuslock-secret:") {
                offered.append(String(line.dropFirst("x-focuslock-secret:".count)).trimmingCharacters(in: .whitespaces))
            }
        }
        return offered.contains { constantTimeEqual($0, secret) }
    }

    /// Is this a CORS preflight for the beat?
    public static func isPreflight(request: String) -> Bool {
        request.hasPrefix("OPTIONS /beat")
    }

    public static func constantTimeEqual(_ a: String, _ b: String) -> Bool {
        let x = Array(a.utf8), y = Array(b.utf8)
        guard x.count == y.count else { return false }
        var difference: UInt8 = 0
        for index in 0..<x.count { difference |= x[index] ^ y[index] }
        return difference == 0
    }

    /// What goes into the Firefox policy so the extension can read it from `browser.storage.managed`:
    /// `3rdparty` > `Extensions` > <id> > `heartbeat` > { port, secret }.
    public static func managedStorage(port: Int, secret: String) -> [String: Any] {
        ["heartbeat": ["port": port, "secret": secret] as [String: Any]]
    }
}
