import Foundation
import CryptoKit

/// Time-based one-time codes (RFC 6238, the kind any authenticator app makes), the same as the Pixel app's `Totp`: the
/// partner keeps the key in their authenticator and reads out a code when they agree to let something loosen.
public enum PartnerTOTP {
    public static let stepSeconds: Int64 = 30
    static let alphabet = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567")

    public static func validSecret(_ s: String) -> Bool {
        (16...64).contains(s.count) && s.allSatisfy { alphabet.contains($0) }
    }

    public static func base32(_ bytes: [UInt8]) -> String {
        var out = "", buffer = 0, bits = 0
        for b in bytes {
            buffer = (buffer << 8) | Int(b); bits += 8
            while bits >= 5 { out.append(alphabet[(buffer >> (bits - 5)) & 31]); bits -= 5 }
            buffer &= (1 << bits) - 1
        }
        if bits > 0 { out.append(alphabet[(buffer << (5 - bits)) & 31]) }
        return out
    }

    public static func decode(_ s: String) -> [UInt8]? {
        var out: [UInt8] = [], buffer = 0, bits = 0
        for ch in s.uppercased() where ch != " " && ch != "=" {
            guard let v = alphabet.firstIndex(of: ch) else { return nil }
            buffer = (buffer << 5) | v; bits += 5
            if bits >= 8 { out.append(UInt8((buffer >> (bits - 8)) & 0xff)); bits -= 8; buffer &= (1 << bits) - 1 }
        }
        return out
    }

    /// A new random key: 20 bytes as base32 (32 characters).
    public static func newSecret() -> String {
        var generator = SystemRandomNumberGenerator()
        return base32((0..<20).map { _ in UInt8.random(in: 0...255, using: &generator) })
    }

    public static func code(key: [UInt8], counter: Int64, digits: Int = 6) -> String {
        var big = counter.bigEndian
        let message = withUnsafeBytes(of: &big) { Data($0) }
        let mac = Array(HMAC<Insecure.SHA1>.authenticationCode(for: message, using: SymmetricKey(data: key)))
        let offset = Int(mac[mac.count - 1] & 0x0f)
        let bin = (Int(mac[offset] & 0x7f) << 24) | (Int(mac[offset + 1]) << 16) | (Int(mac[offset + 2]) << 8) | Int(mac[offset + 3])
        var modulo = 1
        for _ in 0..<digits { modulo *= 10 }
        let text = String(bin % modulo)
        return String(repeating: "0", count: max(0, digits - text.count)) + text
    }

    public static func step(_ now: Date) -> Int64 { Int64(floor(now.timeIntervalSince1970)) / stepSeconds }

    public static func code(secret: String, at now: Date) -> String? {
        decode(secret).map { code(key: $0, counter: step(now)) }
    }

    /// The time step `entered` is the code for (now, or one step either side), if later than `lastStep`; nil otherwise.
    /// Storing the result and passing it back refuses a replayed code.
    public static func acceptStep(secret: String, entered: String, now: Date, lastStep: Int64) -> Int64? {
        let digits = entered.filter { $0.isNumber }
        guard digits.count == 6, let key = decode(secret), !key.isEmpty else { return nil }
        let current = step(now)
        for d in -1...1 {
            let s = current + Int64(d)
            if s > lastStep, code(key: key, counter: s) == digits { return s }
        }
        return nil
    }

    /// The link an authenticator app reads (shown as text to send to the partner).
    public static func uri(secret: String, label: String = "Focus Filter Suite") -> String {
        let l = label.replacingOccurrences(of: " ", with: "%20")
        return "otpauth://totp/\(l)?secret=\(secret)&issuer=\(l)"
    }
}

/// A waiting change that needs the partner, in the gist's `requests.json` (SUITE-SPEC.md §10).
public struct PartnerRequest: Codable, Equatable, Identifiable {
    /// `<device-id>:<pending-id>`.
    public var id: String
    public var from: String
    /// What it changes, in plain words.
    public var change: String
    public var at: String
    public init(id: String, from: String, change: String, at: String) { self.id = id; self.from = from; self.change = change; self.at = at }
}

/// One approval in `approvals.json`. `proof` stands in for the code, which is never written.
public struct PartnerApproval: Codable, Equatable {
    public var id: String
    public var by: String
    public var at: String
    public var step: Int64
    public var proof: String
    public init(id: String, by: String, at: String, step: Int64, proof: String) {
        self.id = id; self.by = by; self.at = at; self.step = step; self.proof = proof
    }
}

/// Partner approval from any device, the same as the Pixel app's `Partner`. A code typed on any device that is valid
/// there approves a request: that device writes `{id, by, at, step, proof}`. The device that asked accepts it only if the
/// request is still its own waiting change, the step is later than any it has used, and the proof checks out with its
/// own key. `proof` = hex HMAC-SHA256 under the key of `ffs-approval|1|ID|STEP|CODE`: only someone with the key can make
/// one, it names one request (no reuse for another), and its step is used up once accepted (no replay).
public enum PartnerApprovals {
    public static let requestsFile = "requests.json"
    public static let approvalsFile = "approvals.json"
    /// How far behind the clock an approval's step may be when read (sync runs every few minutes).
    public static let maxAge: TimeInterval = 7 * 86_400
    public static let maxItems = 200

    public static func requestID(device: String, pending: UUID) -> String { device + ":" + pending.uuidString.lowercased() }

    public static func proof(secret: String, id: String, step: Int64) -> String? {
        guard let key = PartnerTOTP.decode(secret), !key.isEmpty else { return nil }
        let code = PartnerTOTP.code(key: key, counter: step)
        let mac = HMAC<SHA256>.authenticationCode(for: Data("ffs-approval|1|\(id)|\(step)|\(code)".utf8), using: SymmetricKey(data: key))
        return mac.map { String(format: "%02x", $0) }.joined()
    }

    /// Where the partner typed the code: an approval for request `id`, or nil when the code isn't valid here.
    public static func approve(secret: String, code: String, id: String, by: String, now: Date, lastStep: Int64) -> PartnerApproval? {
        guard let step = PartnerTOTP.acceptStep(secret: secret, entered: code, now: now, lastStep: lastStep),
              let proof = proof(secret: secret, id: id, step: step) else { return nil }
        return PartnerApproval(id: id, by: by, at: SuiteTime.string(now), step: step, proof: proof)
    }

    /// On the device that asked: the step to record if `a` approves one of `mine`, or nil (someone else's or an unknown
    /// request, a used or future step, an old one, or a proof that doesn't match this device's key).
    public static func accept(secret: String, _ a: PartnerApproval, mine: Set<String>, lastStep: Int64, now: Date) -> Int64? {
        guard !secret.isEmpty, mine.contains(a.id) else { return nil }
        let current = PartnerTOTP.step(now)
        guard a.step > lastStep, a.step <= current + 1 else { return nil }
        guard TimeInterval((current - a.step) * PartnerTOTP.stepSeconds) <= maxAge else { return nil }
        guard let want = proof(secret: secret, id: a.id, step: a.step) else { return nil }
        let given = a.proof.lowercased()
        guard given.count == want.count else { return nil }
        return FirefoxHeartbeat.constantTimeEqual(want, given) ? a.step : nil
    }

    /// A list, or one object, or `{"requests": [...]}` / `{"approvals": [...]}`.
    static func list(_ text: String?) -> [[String: Any]] {
        guard let text = text, let value = try? JSONSerialization.jsonObject(with: Data(text.utf8)) else { return [] }
        var items: [[String: Any]]
        if let array = value as? [Any] { items = array.compactMap { $0 as? [String: Any] } }
        else if let object = value as? [String: Any] {
            items = ((object["approvals"] ?? object["requests"]) as? [Any])?.compactMap { $0 as? [String: Any] } ?? [object]
        } else { items = [] }
        return Array(items.prefix(maxItems))
    }

    public static func parseRequests(_ text: String?) -> [PartnerRequest] {
        list(text).compactMap { m in
            guard let id = m["id"] as? String, (1...120).contains(id.count) else { return nil }
            return PartnerRequest(id: id, from: String((m["from"] as? String ?? "").prefix(80)),
                                  change: String((m["change"] as? String ?? "").prefix(300)), at: m["at"] as? String ?? "")
        }
    }

    public static func parseApprovals(_ text: String?) -> [PartnerApproval] {
        list(text).compactMap { m in
            guard let id = m["id"] as? String, (1...120).contains(id.count) else { return nil }
            let step: Int64? = (m["step"] as? NSNumber)?.int64Value ?? (m["step"] as? String).flatMap { Int64($0) }
            guard let s = step, let proof = m["proof"] as? String, proof.count == 64,
                  proof.allSatisfy({ $0.isHexDigit }) else { return nil }
            return PartnerApproval(id: id, by: String((m["by"] as? String ?? "").prefix(80)), at: m["at"] as? String ?? "", step: s, proof: proof)
        }
    }

    /// requests.json after this device's turn: every other device's requests as they were, and this device's now.
    public static func mergeRequests(remote: [PartnerRequest], device: String, mine: [PartnerRequest]) -> [PartnerRequest] {
        var seen = Set<String>()
        return (remote.filter { !$0.id.hasPrefix(device + ":") } + mine).filter { seen.insert($0.id).inserted }.prefix(maxItems).map { $0 }
    }

    /// approvals.json, tidied: approvals for requests still in the file, or written in the last day.
    public static func pruneApprovals(_ list: [PartnerApproval], requestIDs: Set<String>, now: Date) -> [PartnerApproval] {
        var seen = Set<String>()
        let kept = list.filter { a in
            requestIDs.contains(a.id) || SuiteTime.date(a.at).map { now.timeIntervalSince($0) < 86_400 } ?? false
        }.filter { seen.insert($0.id + "|" + String($0.step)).inserted }
        return Array(kept.suffix(maxItems))
    }

    static func encode<T: Encodable>(_ value: T) -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return String(decoding: (try? encoder.encode(value)) ?? Data("[]".utf8), as: UTF8.self)
    }
}
