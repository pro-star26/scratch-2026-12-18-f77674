import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// MARK: - Settings and records

/// The AI filter. When it is on, every installed app is judged against `criteria` by Claude.
/// Apps judged inappropriate are blocked all the time (not only during a lock). Allowing one
/// again is a looser change, so it waits the AI tab's delay.
public struct AISettings: Codable, Equatable {
    public static let defaultCriteria = """
    Block games, social media, video streaming and short-video apps, chat or messaging apps used for \
    idle chatting, and anything else mainly meant for entertainment or passing time. \
    Allow tools for study, maths, writing, programming, reference, productivity, system utilities, \
    web browsers and music players.
    """

    public var enabled: Bool
    public var criteria: String

    public init(enabled: Bool = false, criteria: String = AISettings.defaultCriteria) {
        self.enabled = enabled
        self.criteria = criteria
    }
}

public struct InstalledApp: Codable, Equatable, Hashable {
    /// Lower-cased bundle ID.
    public var key: String
    public var bundleID: String
    public var name: String
    public var path: String
    /// LSApplicationCategoryType, like "public.app-category.games".
    public var category: String?
    /// Lives in /System: not blocked just because the AI could not be asked.
    public var isSystem: Bool

    public init(bundleID: String, name: String, path: String, category: String? = nil, isSystem: Bool = false) {
        self.key = bundleID.lowercased()
        self.bundleID = bundleID
        self.name = name
        self.path = path
        self.category = category
        self.isSystem = isSystem
    }
}

public struct AIVerdict: Codable, Equatable {
    public var blocked: Bool
    public var reason: String
    /// Which criteria text produced this (see `AIPrompt.fingerprint`). A different text means "ask again".
    public var criteriaFingerprint: String
    public var at: Date

    public init(blocked: Bool, reason: String, criteriaFingerprint: String, at: Date) {
        self.blocked = blocked
        self.reason = reason
        self.criteriaFingerprint = criteriaFingerprint
        self.at = at
    }
}

public struct AIAppRecord: Codable, Equatable {
    public var app: InstalledApp
    public var verdict: AIVerdict?
    /// When FocusLock first saw it. New apps get a short window to be classified before they are blocked.
    public var firstSeen: Date
    public var present: Bool

    public init(app: InstalledApp, verdict: AIVerdict? = nil, firstSeen: Date, present: Bool = true) {
        self.app = app
        self.verdict = verdict
        self.firstSeen = firstSeen
        self.present = present
    }
}

/// What the UI shows for one app.
public struct AIAppView: Codable, Equatable, Identifiable {
    public enum Status: String, Codable {
        case checking          // not judged yet, still inside its grace window
        case blockedUnchecked  // not judged and the AI could not be reached: blocked
        case blocked           // the AI said no
        case allowed           // the AI said yes
        case approved          // the AI said no but you allowed it (after the delay)
        case exempt            // a system app that can't be judged yet: left alone
    }
    public var id: String { key }
    public var key: String
    public var name: String
    public var category: String?
    public var status: Status
    public var reason: String
    public var approvalWaiting: Bool

    public init(key: String, name: String, category: String?, status: Status, reason: String, approvalWaiting: Bool) {
        self.key = key
        self.name = name
        self.category = category
        self.status = status
        self.reason = reason
        self.approvalWaiting = approvalWaiting
    }
}

public struct AIJob {
    public var app: InstalledApp
    public var criteria: String
    public var apiKey: String
}

// MARK: - Inventory

public enum AppInventory {
    /// Where apps live. `/Users/*/Applications` is expanded when scanning.
    public static let defaultRoots = [
        "/Applications", "/System/Applications", "/Users/*/Applications",
    ]

    public static func scan(roots: [String] = defaultRoots, fileManager fm: FileManager = .default) -> [InstalledApp] {
        var found: [String: InstalledApp] = [:]
        for root in expand(roots, fm) {
            walk(root, depth: 0, fm, &found)
        }
        return found.values.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    private static func expand(_ roots: [String], _ fm: FileManager) -> [String] {
        var result: [String] = []
        for root in roots {
            if root.contains("*") {
                let parts = root.components(separatedBy: "*")
                guard parts.count == 2, let users = try? fm.contentsOfDirectory(atPath: parts[0]) else { continue }
                for user in users { result.append(parts[0] + user + parts[1]) }
            } else {
                result.append(root)
            }
        }
        return result
    }

    private static func walk(_ dir: String, depth: Int, _ fm: FileManager, _ found: inout [String: InstalledApp]) {
        guard let names = try? fm.contentsOfDirectory(atPath: dir) else { return }
        for name in names.sorted() where !name.hasPrefix(".") {
            let path = (dir as NSString).appendingPathComponent(name)
            if name.hasSuffix(".app") {
                if let app = read(appAt: path), found[app.key] == nil { found[app.key] = app }
            } else if depth < 1 {
                var isDir: ObjCBool = false
                if fm.fileExists(atPath: path, isDirectory: &isDir), isDir.boolValue {
                    walk(path, depth: depth + 1, fm, &found)   // Utilities, vendor folders
                }
            }
        }
    }

    /// Reads an app's Info.plist. Returns nil for things that should never be judged or blocked.
    public static func read(appAt path: String) -> InstalledApp? {
        let plistPath = path + "/Contents/Info.plist"
        guard let data = FileManager.default.contents(atPath: plistPath),
              let plist = (try? PropertyListSerialization.propertyList(from: data, options: [], format: nil)) as? [String: Any],
              let bundleID = plist["CFBundleIdentifier"] as? String, !bundleID.isEmpty else { return nil }
        if BlockMatcher.protectedBundleIDs.contains(bundleID.lowercased()) { return nil }
        if BlockMatcher.protectedPathPrefixes.contains(where: { path.hasPrefix($0) }) { return nil }
        let fileName = ((path as NSString).lastPathComponent as NSString).deletingPathExtension
        let name = (plist["CFBundleDisplayName"] as? String) ?? (plist["CFBundleName"] as? String) ?? fileName
        return InstalledApp(
            bundleID: bundleID, name: name, path: path,
            category: plist["LSApplicationCategoryType"] as? String,
            isSystem: path.hasPrefix("/System/")
        )
    }
}

// MARK: - Prompt and answer

public enum AIPrompt {
    public static let model = "claude-haiku-5-5"

    /// Same text -> same fingerprint, across launches (Swift's own hashValue changes every run).
    public static func fingerprint(_ text: String) -> String {
        var hash: UInt64 = 0xcbf29ce484222325
        for byte in text.utf8 {
            hash ^= UInt64(byte)
            hash = hash &* 0x100000001b3
        }
        return String(hash, radix: 16)
    }

    public static func build(app: InstalledApp, criteria: String) -> String {
        var lines = [
            "You decide whether a macOS app should be blocked on someone's computer, to help them avoid distractions.",
            "",
            "Their rules:",
            criteria,
            "",
            "The app:",
            "Name: \(app.name)",
            "Bundle ID: \(app.bundleID)",
        ]
        if let category = app.category, !category.isEmpty { lines.append("Category: \(category)") }
        lines += [
            "",
            "Judge by what the app is mainly for. If you do not recognise it, use its name, bundle ID and category.",
            "When it is genuinely unclear, prefer false (do not block), unless the rules clearly point the other way.",
            "Reply with ONE line of JSON and nothing else: {\"blocked\": true or false, \"reason\": \"under 15 words\"}",
        ]
        return lines.joined(separator: "\n")
    }

    /// Finds the JSON object in the model's reply.
    public static func parse(_ text: String) -> (blocked: Bool, reason: String)? {
        guard let open = text.firstIndex(of: "{"), let close = text.lastIndex(of: "}"), open < close,
              let data = String(text[open...close]).data(using: .utf8),
              let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let blocked = object["blocked"] as? Bool else { return nil }
        let reason = (object["reason"] as? String) ?? ""
        return (blocked, String(reason.prefix(200)))
    }
}

// MARK: - Talking to the AI

public enum AIError: Error, Equatable {
    case rejectedKey
    case rateLimited
    case unreachable(String)
    case badReply(String)

    /// Plain-language text for the UI.
    public var text: String {
        switch self {
        case .rejectedKey: return "The API key was rejected."
        case .rateLimited: return "The AI is busy right now."
        case .unreachable(let why): return "Can't reach the AI (\(why))."
        case .badReply(let why): return "The AI gave an answer I couldn't read (\(why))."
        }
    }

    /// Worth trying again later without bothering the user.
    public var isTemporary: Bool {
        switch self {
        case .rateLimited, .unreachable: return true
        case .rejectedKey, .badReply: return false
        }
    }
}

public protocol AIService {
    func classify(app: InstalledApp, criteria: String, apiKey: String) -> Result<(blocked: Bool, reason: String), AIError>
}

/// The real thing: one request per app to the Anthropic Messages API (same model as the extension).
public final class AnthropicService: AIService, VideoJudge {
    private let session: URLSession

    public init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 20
        configuration.timeoutIntervalForResource = 30
        session = URLSession(configuration: configuration)
    }

    public func classify(app: InstalledApp, criteria: String, apiKey: String) -> Result<(blocked: Bool, reason: String), AIError> {
        send(prompt: AIPrompt.build(app: app, criteria: criteria), apiKey: apiKey)
    }

    /// The same one-line JSON question, for a video (the download guard).
    public func classify(video: VideoInfo, rules: [String], apiKey: String) -> Result<(blocked: Bool, reason: String), AIError> {
        send(prompt: AIPrompt.buildVideo(info: video, rules: rules), apiKey: apiKey)
    }

    /// A model running on this Mac through Ollama's /api/generate (nothing leaves the Mac).
    func sendLocal(prompt: String, local: LocalModel) -> Result<(blocked: Bool, reason: String), AIError> {
        guard let url = URL(string: local.host + "/api/generate") else { return .failure(.unreachable("bad address")) }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 90
        configuration.timeoutIntervalForResource = 100
        let localSession = URLSession(configuration: configuration)
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "content-type")
        // Local first: an unsure reply isn't a readable verdict, so send() passes the question to Claude.
        let asked = local.first && local.fallbackKey != nil
            ? prompt + "\nIf you are not confident, reply with exactly {\"unsure\": true} instead."
            : prompt
        let body: [String: Any] = ["model": local.model, "prompt": asked, "stream": false, "format": "json",
                                   "options": ["temperature": 0]]
        guard let encoded = try? JSONSerialization.data(withJSONObject: body) else { return .failure(.badReply("request")) }
        request.httpBody = encoded
        let done = DispatchSemaphore(value: 0)
        var outcome: Result<(blocked: Bool, reason: String), AIError> = .failure(.unreachable("no answer"))
        let task = localSession.dataTask(with: request) { data, response, error in
            defer { done.signal() }
            if let error = error {
                outcome = .failure(.unreachable("is Ollama running? " + (error as NSError).localizedDescription))
                return
            }
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            if status == 404 { outcome = .failure(.unreachable("model not found: run `ollama pull \(local.model)`")); return }
            guard status == 200, let data = data,
                  let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
                  let text = json["response"] as? String else {
                outcome = .failure(.unreachable("HTTP \(status)"))
                return
            }
            if let answer = AIPrompt.parse(text) { outcome = .success(answer) } else { outcome = .failure(.badReply(String(text.prefix(60)))) }
        }
        task.resume()
        if done.wait(timeout: .now() + 100) == .timedOut {
            task.cancel()
            return .failure(.unreachable("timed out"))
        }
        return outcome
    }

    /// Told "local" or "claude" each time one of them answers.
    public static var onAnswer: ((String) -> Void)?

    /// Told what each Claude reply cost, in US dollars.
    public static var onCost: ((Double) -> Void)?

    func send(prompt: String, apiKey: String) -> Result<(blocked: Bool, reason: String), AIError> {
        if let local = LocalModel(credential: apiKey) {
            let result = sendLocal(prompt: prompt, local: local)
            if case .success = result {
                Self.onAnswer?("local")
                return result
            }
            // Off or broken: ask Claude instead, so stopping the server doesn't switch the filter off.
            guard let key = local.fallbackKey else { return result }
            return send(prompt: prompt, apiKey: key)
        }
        let result = sendCloud(prompt: prompt, apiKey: apiKey)
        if case .success = result { Self.onAnswer?("claude") }
        return result
    }

    private func sendCloud(prompt: String, apiKey: String) -> Result<(blocked: Bool, reason: String), AIError> {
        guard let url = URL(string: "https://api.anthropic.com/v1/messages") else { return .failure(.unreachable("bad URL")) }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue(apiKey, forHTTPHeaderField: "x-api-key")
        request.setValue("2023-06-01", forHTTPHeaderField: "anthropic-version")
        request.setValue("application/json", forHTTPHeaderField: "content-type")
        let body: [String: Any] = [
            "model": AIPrompt.model,
            // Haiku 5.5 thinks by default; a one-line yes/no verdict doesn't need it, and thinking would eat max_tokens.
            "thinking": ["type": "disabled"],
            // The newer tokenizer counts about 30% more tokens for the same text, so leave room for the JSON verdict.
            "max_tokens": 300,
            "messages": [["role": "user", "content": prompt]],
        ]
        guard let encoded = try? JSONSerialization.data(withJSONObject: body) else { return .failure(.badReply("request")) }
        request.httpBody = encoded

        let done = DispatchSemaphore(value: 0)
        var outcome: Result<(blocked: Bool, reason: String), AIError> = .failure(.unreachable("no answer"))
        let task = session.dataTask(with: request) { data, response, error in
            defer { done.signal() }
            if let error = error {
                outcome = .failure(.unreachable((error as NSError).localizedDescription))
                return
            }
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            switch status {
            case 200: break
            case 401, 403: outcome = .failure(.rejectedKey); return
            case 429, 529: outcome = .failure(.rateLimited); return
            default:
                var detail = "HTTP \(status)"
                if let data = data,
                   let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
                   let err = json["error"] as? [String: Any],
                   let message = err["message"] as? String, !message.isEmpty {
                    detail += ": " + String(message.prefix(140))
                }
                outcome = .failure(.unreachable(detail))
                return
            }
            guard let data = data,
                  let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
                  let content = json["content"] as? [[String: Any]] else {
                outcome = .failure(.badReply("no text"))
                return
            }
            if let use = json["usage"] as? [String: Any], let input = use["input_tokens"] as? Int {
                let output = use["output_tokens"] as? Int ?? 0
                // Haiku 5.5 list price for prompts under 100k tokens: $0.10 in, $0.50 out per million.
                Self.onCost?((Double(input) * 0.10 + Double(output) * 0.50) / 1_000_000)
            }
            if (json["stop_reason"] as? String) == "refusal" {
                outcome = .failure(.badReply("the model declined to answer"))
                return
            }
            // The answer is the first text block (any thinking block comes before it).
            guard let text = content.first(where: { ($0["type"] as? String) == "text" })?["text"] as? String else {
                outcome = .failure(.badReply("no text"))
                return
            }
            if let answer = AIPrompt.parse(text) {
                outcome = .success(answer)
            } else {
                outcome = .failure(.badReply(String(text.prefix(60))))
            }
        }
        task.resume()
        if done.wait(timeout: .now() + 35) == .timedOut {
            task.cancel()
            return .failure(.unreachable("timed out"))
        }
        return outcome
    }
}

// MARK: - Runner

/// One pass of "who still needs judging?". The daemon calls this every few seconds; it is also what
/// makes apps get re-evaluated the moment the AI becomes reachable again.
public final class AIRunner {
    public enum Outcome: Equatable {
        case idle                    // nothing to do (off, no key, or everything judged)
        case progress(Int)           // this many apps were judged
        case unreachable(String)     // try again later
        case failed(String)          // needs the user (bad key)
    }

    private let engine: LockEngine
    private let service: AIService
    private var retryAfter: [String: Date] = [:]
    private let now: () -> Date

    public init(engine: LockEngine, service: AIService, now: @escaping () -> Date = Date.init) {
        self.engine = engine
        self.service = service
        self.now = now
    }

    @discardableResult
    public func runOnce(batch: Int = 4) -> Outcome {
        let jobs = engine.aiJobs(limit: batch * 2).filter { (retryAfter[$0.app.key] ?? .distantPast) <= now() }
        if jobs.isEmpty {
            return .idle
        }
        var judged = 0
        for job in jobs.prefix(batch) {
            switch service.classify(app: job.app, criteria: job.criteria, apiKey: job.apiKey) {
            case .success(let answer):
                engine.aiRecord(key: job.app.key, blocked: answer.blocked, reason: answer.reason, criteria: job.criteria)
                retryAfter[job.app.key] = nil
                judged += 1
            case .failure(let error):
                switch error {
                case .rejectedKey:
                    engine.aiNote(problem: error.text)
                    return .failed(error.text)
                case .rateLimited, .unreachable:
                    engine.aiNote(problem: error.text)
                    return .unreachable(error.text)
                case .badReply:
                    retryAfter[job.app.key] = now().addingTimeInterval(120)
                }
            }
        }
        if judged > 0 { engine.aiNote(problem: nil) }
        return .progress(judged)
    }
}
