import Foundation
#if canImport(Darwin)
import Darwin
import Security
#endif

public protocol NetworkTimeProvider {
    /// Authoritative current time from the network, or nil when offline / unreachable.
    /// May block for a few seconds, so never call it from a latency-sensitive path.
    func fetchTime() -> Date?

    /// A second, independent reading used to confirm a big forward jump before it is believed (nil when it can't be
    /// had). SNTP is unauthenticated and its server names can be pointed anywhere with /etc/hosts, so a large jump
    /// forward (which would end delays and locks early) has to be backed by a source that can't be faked that way.
    func confirmTime() -> Date?
}

extension NetworkTimeProvider {
    /// Providers that are already trustworthy (and test doubles) confirm themselves.
    public func confirmTime() -> Date? { fetchTime() }
}

/// Reads the `Date` header of a few well-known HTTPS sites. TLS means a hosts-file redirect or a fake server on the
/// local network can't answer for them (only a root certificate the user installed on purpose could).
/// The header has one-second resolution, which is plenty for confirming a jump.
public enum HTTPSDate {
    public static let defaultURLs = ["https://www.apple.com/", "https://www.cloudflare.com/", "https://www.google.com/"]

    /// Parses an HTTP date such as "Fri, 18 Dec 2026 10:00:00 GMT".
    public static func parse(_ header: String) -> Date? {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: "GMT")
        formatter.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        return formatter.date(from: header.trimmingCharacters(in: .whitespaces))
    }

    /// The median of the answers that came back, or nil if none did. Blocks for up to `timeout` per site.
    public static func fetch(urls: [String] = defaultURLs, timeout: TimeInterval = 5) -> Date? {
        #if canImport(Darwin)
        let config = URLSessionConfiguration.ephemeral
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        config.urlCache = nil
        config.timeoutIntervalForRequest = timeout
        config.timeoutIntervalForResource = timeout
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }

        var samples: [TimeInterval] = []
        for string in urls {
            guard let url = URL(string: string), url.scheme == "https" else { continue }
            var request = URLRequest(url: url)
            request.httpMethod = "HEAD"
            let done = DispatchSemaphore(value: 0)
            var answer: Date?
            session.dataTask(with: request) { _, response, _ in
                if let http = response as? HTTPURLResponse, let header = http.value(forHTTPHeaderField: "Date") {
                    answer = parse(header)
                }
                done.signal()
            }.resume()
            if done.wait(timeout: .now() + timeout + 1) == .timedOut { continue }
            if let answer = answer { samples.append(answer.timeIntervalSince1970) }
        }
        guard !samples.isEmpty else { return nil }
        samples.sort()
        return Date(timeIntervalSince1970: samples[samples.count / 2])
        #else
        return nil
        #endif
    }
}

/// Minimal SNTP client (RFC 4330). Asks several servers and takes the median so that one
/// bad answer cannot move the trusted clock. SNTP is unauthenticated, so this stops the
/// casual "change the date" bypass, not a determined attacker on your network.
public final class SNTPTimeProvider: NetworkTimeProvider {
    private let servers: [String]
    private let timeout: TimeInterval

    public init(
        servers: [String] = ["time.apple.com", "time.cloudflare.com", "time.google.com"],
        timeout: TimeInterval = 2
    ) {
        self.servers = servers
        self.timeout = timeout
    }

    public func fetchTime() -> Date? {
        #if canImport(Darwin)
        var samples: [TimeInterval] = []
        for host in servers {
            if let date = Self.query(host: host, timeout: timeout) {
                samples.append(date.timeIntervalSince1970)
            }
        }
        guard !samples.isEmpty else { return nil }
        samples.sort()
        return Date(timeIntervalSince1970: samples[samples.count / 2])
        #else
        return nil
        #endif
    }

    /// SNTP answers are confirmed over HTTPS (see `NetworkTimeProvider.confirmTime`).
    public func confirmTime() -> Date? { HTTPSDate.fetch() }

    #if canImport(Darwin)
    private static func be32(_ bytes: [UInt8], _ offset: Int) -> UInt32 {
        var value: UInt32 = 0
        for i in 0..<4 {
            value = (value << 8) | UInt32(bytes[offset + i])
        }
        return value
    }

    /// Asks one server. Every address the name resolves to is tried in turn, IPv6 and IPv4 (an IPv6-only network,
    /// or one where IPv4 time is blocked, still gets an answer).
    static func query(host: String, timeout: TimeInterval) -> Date? {
        var hints = addrinfo()
        hints.ai_family = AF_UNSPEC
        hints.ai_socktype = SOCK_DGRAM
        hints.ai_protocol = IPPROTO_UDP
        var result: UnsafeMutablePointer<addrinfo>?
        guard getaddrinfo(host, "123", &hints, &result) == 0, let first = result else { return nil }
        defer { freeaddrinfo(result) }

        var node: UnsafeMutablePointer<addrinfo>? = first
        var tried = 0
        while let info = node, tried < 4 {
            node = info.pointee.ai_next
            let family = info.pointee.ai_family
            guard family == AF_INET || family == AF_INET6 else { continue }
            tried += 1
            if let date = query(address: info.pointee.ai_addr, length: info.pointee.ai_addrlen, family: family,
                                type: info.pointee.ai_socktype, proto: info.pointee.ai_protocol, timeout: timeout) {
                return date
            }
        }
        return nil
    }

    private static func query(address: UnsafeMutablePointer<sockaddr>, length: socklen_t, family: Int32, type: Int32,
                              proto: Int32, timeout: TimeInterval) -> Date? {
        let fd = socket(family, type, proto)
        guard fd >= 0 else { return nil }
        defer { close(fd) }

        var tv = timeval(tv_sec: Int(timeout), tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
        // A connected UDP socket only receives datagrams from that server, so a reply from anyone else is dropped.
        guard connect(fd, address, length) == 0 else { return nil }

        var request = [UInt8](repeating: 0, count: 48)
        request[0] = 0x1B   // LI = 0, version 3, mode 3 (client)
        // A random transmit timestamp: the server copies it into "originate", so an answer that doesn't echo it was
        // not an answer to this request.
        var nonce = [UInt8](repeating: 0, count: 8)
        _ = SecRandomCopyBytes(kSecRandomDefault, nonce.count, &nonce)
        request.replaceSubrange(40..<48, with: nonce)
        let sent = request.withUnsafeBytes { raw -> Int in send(fd, raw.baseAddress, 48, 0) }
        guard sent == 48 else { return nil }

        var reply = [UInt8](repeating: 0, count: 48)
        let got = reply.withUnsafeMutableBytes { raw -> Int in recv(fd, raw.baseAddress, 48, 0) }
        guard got >= 48 else { return nil }
        return parseReply(reply, nonce: nonce)
    }

    /// The server's transmit time from a reply, or nil if it isn't a usable answer to the request with this nonce.
    static func parseReply(_ reply: [UInt8], nonce: [UInt8]) -> Date? {
        guard reply.count >= 48 else { return nil }
        let leap = reply[0] >> 6
        let mode = reply[0] & 0x07
        let stratum = reply[1]
        guard mode == 4, leap != 3, stratum != 0, stratum < 16 else { return nil }
        guard Array(reply[24..<32]) == nonce else { return nil }

        let seconds = Double(be32(reply, 40))
        let fraction = Double(be32(reply, 44)) / 4_294_967_296.0
        let ntpToUnixEpoch = 2_208_988_800.0
        return Date(timeIntervalSince1970: seconds - ntpToUnixEpoch + fraction)
    }
    #endif
}
