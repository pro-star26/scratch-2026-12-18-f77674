import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// MARK: - Settings

/// The download guard: when yt-dlp (or a look-alike) starts, FocusLock pauses it, looks up the video, asks the AI
/// whether it falls in one of your blocked categories, and then lets it carry on or stops it.
///
/// Rules:
///  - `rules` is its own list of plain-language categories ("gaming", "celebrity gossip"), separate from the AI
///    app filter's criteria.
///  - `windows` say WHEN it applies. No (working) window means always; with windows only while one is open
///    (and during any running lock).
///  - Stricter changes are instant: switching it on, adding a category, widening the windows.
///  - Looser changes wait the Downloads delay (its own, set in the AI tab): switching it off, removing a category, narrowing the windows.
public struct DownloadGuardSettings: Codable, Equatable {
    public var enabled: Bool
    public var rules: [String]
    public var windows: [Schedule]
    /// Deactivated categories ("ghosts"): still listed, greyed out, not checked. Re-activating one is instant;
    /// deleting one loosens nothing, so it is instant too.
    public var ghosts: [String]

    public init(enabled: Bool = false, rules: [String] = [], windows: [Schedule] = [], ghosts: [String] = []) {
        self.enabled = enabled
        self.rules = rules
        self.windows = windows
        self.ghosts = ghosts
    }

    private enum CodingKeys: String, CodingKey { case enabled, rules, windows, ghosts }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        enabled = try c.decode(Bool.self, forKey: .enabled)
        rules = try c.decode([String].self, forKey: .rules)
        windows = try c.decode([Schedule].self, forKey: .windows)
        ghosts = try c.decodeIfPresent([String].self, forKey: .ghosts) ?? []   // older saved files have none
    }

    public static let maxRules = 30
    public static let maxRuleLength = 120
}

/// A change to the download guard that only says what it wants to change; anything left nil is untouched
/// (so a waiting change in another part is not disturbed).
public struct DownloadGuardUpdate: Codable, Equatable {
    public var enabled: Bool?
    public var windows: [Schedule]?
    /// New categories, or ghosts to bring back. Instant. Adding one that is waiting to be deactivated cancels that.
    public var addRules: [String]?
    /// Categories to deactivate: they wait the Downloads delay, then stay listed as ghosts.
    public var deactivateRules: [String]?
    /// Ghosts to delete for good. Instant (a ghost is not checked, so nothing gets looser).
    public var deleteGhosts: [String]?

    public init(enabled: Bool? = nil, windows: [Schedule]? = nil, addRules: [String]? = nil,
                deactivateRules: [String]? = nil, deleteGhosts: [String]? = nil) {
        self.enabled = enabled
        self.windows = windows
        self.addRules = addRules
        self.deactivateRules = deactivateRules
        self.deleteGhosts = deleteGhosts
    }
}

public enum DownloadGuardRules {
    /// A window that is switched off, empty or on no day does nothing.
    public static func isEffective(_ s: Schedule) -> Bool {
        s.enabled && s.startMinute != s.endMinute && !s.weekdays.isEmpty
    }

    /// Trim, drop empties and (case-insensitive) duplicates, cut over-long text, keep at most `maxRules`.
    public static func normalize(_ rules: [String]) -> [String] {
        var seen = Set<String>()
        var result: [String] = []
        for raw in rules {
            let text = String(raw.trimmingCharacters(in: .whitespacesAndNewlines).prefix(DownloadGuardSettings.maxRuleLength))
            guard !text.isEmpty, seen.insert(text.lowercased()).inserted else { continue }
            result.append(text)
            if result.count == DownloadGuardSettings.maxRules { break }
        }
        return result
    }

    /// Is `new` at least as strict as `old`? No working window means "always", the strictest.
    public static func windowsAtLeastAsStrict(_ new: [Schedule], than old: [Schedule]) -> Bool {
        let n = new.filter(isEffective), o = old.filter(isEffective)
        if n.isEmpty { return true }
        if o.isEmpty { return false }
        return o.allSatisfy { oldWindow in n.contains { $0.isAtLeastAsStrict(as: oldWindow) } }
    }

    /// Does the guard apply right now?
    public static func isActive(_ settings: DownloadGuardSettings, locked: Bool, at date: Date) -> Bool {
        guard settings.enabled, !settings.rules.isEmpty else { return false }
        let working = settings.windows.filter(isEffective)
        if locked || working.isEmpty { return true }
        return working.contains { $0.isActive(at: date) }
    }
}

// MARK: - Reading a yt-dlp command line

public enum YtDlpCommand {
    public enum Targets: Equatable {
        case none                    // --version, --help ...: nothing to download
        case urls([String])
        case batchFile               // -a / --batch-file: can't be checked
        case search                  // ytsearch:...: can't be checked
    }

    public static let programWords = ["yt-dlp", "yt_dlp", "youtube-dl", "youtube_dl", "ytdl", "yt-dlp_macos", "yt-dlp_macos_legacy"]

    /// Is this process a yt-dlp / youtube-dl run? (Uses the same "first words of the command line" view as script rules.)
    public static func isDownloader(_ p: RunningProcess) -> Bool {
        guard !p.arguments.contains(where: { $0.lowercased().contains("focuslock") }) else { return false }
        return p.commandWords().contains { word in programWords.contains { word.contains($0) } }
    }

    /// Flags whose NEXT word is a value, not a video.
    static let valueFlags: Set<String> = [
        "--referer", "--proxy", "--add-header", "--user-agent", "-o", "--output", "--cookies",
        "--cookies-from-browser", "-f", "--format", "--exec", "--config-locations", "--download-archive",
        "--ffmpeg-location", "-P", "--paths", "-S", "--format-sort", "--sub-langs", "--merge-output-format",
        "-N", "--concurrent-fragments", "-r", "--limit-rate", "--cache-dir", "--convert-subs", "--remux-video",
    ]

    public static func targets(from arguments: [String]) -> Targets {
        var urls: [String] = []
        var skipNext = false
        // Drop the words that are the program itself (argv[0], and a script path after an interpreter).
        var index = 0
        while index < arguments.count {
            let word = arguments[index]
            index += 1
            let lower = word.lowercased()
            if skipNext { skipNext = false; continue }
            if lower == "-a" || lower == "--batch-file" || lower.hasPrefix("--batch-file=") { return .batchFile }
            if lower.hasPrefix("ytsearch") || lower.hasPrefix("gvsearch") || lower.hasPrefix("scsearch") { return .search }
            if valueFlags.contains(word) { skipNext = true; continue }
            if lower.hasPrefix("http://") || lower.hasPrefix("https://") {
                urls.append(word)
            } else if isBareYouTubeID(word) {
                urls.append("https://www.youtube.com/watch?v=" + word)
            }
        }
        return urls.isEmpty ? .none : .urls(urls)
    }

    static func isBareYouTubeID(_ word: String) -> Bool {
        guard word.count == 11, !word.hasPrefix("-") else { return false }
        return word.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "_" || $0 == "-") }
            && word.contains { $0.isNumber || $0 == "_" || $0.isUppercase }
    }
}

// MARK: - What we know about a video

public struct VideoInfo: Equatable {
    public var url: String
    public var title: String?
    public var channel: String?
    public var category: String?
    public var description: String?
    public var keywords: String?

    public init(url: String, title: String? = nil, channel: String? = nil, category: String? = nil,
                description: String? = nil, keywords: String? = nil) {
        self.url = url
        self.title = title
        self.channel = channel
        self.category = category
        self.description = description
        self.keywords = keywords
    }

    /// Enough to judge by? (A title or a description.)
    public var isUsable: Bool {
        !(title ?? "").isEmpty || !(description ?? "").isEmpty
    }

    /// Fills in what is missing from `other`.
    public func merged(with other: VideoInfo) -> VideoInfo {
        VideoInfo(url: url,
                  title: title ?? other.title, channel: channel ?? other.channel,
                  category: category ?? other.category, description: description ?? other.description,
                  keywords: keywords ?? other.keywords)
    }
}

public enum VideoInfoParser {
    /// YouTube's oEmbed answer: {"title": ..., "author_name": ...}
    public static func parseOEmbed(_ data: Data, url: String) -> VideoInfo? {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return nil }
        let title = object["title"] as? String
        let author = object["author_name"] as? String
        if title == nil && author == nil { return nil }
        return VideoInfo(url: url, title: title, channel: author)
    }

    /// Pulls the useful bits out of a web page.
    public static func parseHTML(_ html: String, url: String) -> VideoInfo {
        let head = String(html.prefix(600_000))
        func meta(_ names: [String]) -> String? {
            for name in names {
                let escaped = NSRegularExpression.escapedPattern(for: name)
                let patterns = [
                    "<meta[^>]+(?:property|name)=[\"']\(escaped)[\"'][^>]*content=[\"']([^\"']*)[\"']",
                    "<meta[^>]+content=[\"']([^\"']*)[\"'][^>]*(?:property|name)=[\"']\(escaped)[\"']",
                ]
                for pattern in patterns {
                    if let value = firstMatch(pattern, in: head), !value.isEmpty { return decodeEntities(value) }
                }
            }
            return nil
        }
        var title = meta(["og:title", "twitter:title", "title"])
        if title == nil, let raw = firstMatch("<title[^>]*>([^<]*)</title>", in: head) {
            title = decodeEntities(raw).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        let description = meta(["og:description", "description", "twitter:description"])
        let keywords = meta(["keywords"])
        // YouTube puts these in the page's JSON.
        let category = firstMatch("\"category\":\"([^\"]{2,40})\"", in: head).map(decodeEntities)
        let channel = firstMatch("\"ownerChannelName\":\"([^\"]{1,100})\"", in: head).map(decodeEntities)
            ?? meta(["og:site_name"])
        return VideoInfo(url: url, title: title, channel: channel, category: category,
                         description: description.map { String($0.prefix(800)) },
                         keywords: keywords.map { String($0.prefix(300)) })
    }

    /// Consent / bot-check pages have a title but say nothing about the video.
    public static func looksLikeInterstitial(_ html: String) -> Bool {
        let lower = html.prefix(4000).lowercased()
        return lower.contains("consent.youtube.com") || lower.contains("before you continue")
            || lower.contains("verify you are human") || lower.contains("are you a robot")
    }

    static func firstMatch(_ pattern: String, in text: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { return nil }
        let range = NSRange(text.startIndex..., in: text)
        guard let match = regex.firstMatch(in: text, options: [], range: range), match.numberOfRanges > 1,
              let r = Range(match.range(at: 1), in: text) else { return nil }
        return String(text[r])
    }

    static func decodeEntities(_ text: String) -> String {
        var s = text
        for (entity, char) in [("&amp;", "&"), ("&quot;", "\""), ("&#39;", "'"), ("&#x27;", "'"), ("&lt;", "<"), ("&gt;", ">"), ("\\u0026", "&")] {
            s = s.replacingOccurrences(of: entity, with: char)
        }
        return s
    }
}

public protocol VideoInfoFetching {
    /// nil when nothing useful could be found.
    func fetch(url: String) -> VideoInfo?
}

/// The real thing: YouTube's oEmbed first (title and channel, no consent page in the way), then the page
/// itself for the description and category. Any other site: the page.
public final class WebVideoInfoFetcher: VideoInfoFetching {
    private let session: URLSession

    public init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 10
        configuration.timeoutIntervalForResource = 15
        configuration.httpCookieStorage = nil
        session = URLSession(configuration: configuration)
    }

    public func fetch(url: String) -> VideoInfo? {
        guard let parsed = URL(string: url), let host = parsed.host?.lowercased(),
              parsed.scheme == "https" || parsed.scheme == "http" else { return nil }
        var info = VideoInfo(url: url)
        let isYouTube = host == "youtu.be" || host.hasSuffix("youtube.com") || host.hasSuffix("youtube-nocookie.com")
        if isYouTube,
           let encoded = url.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
           let oembed = get("https://www.youtube.com/oembed?format=json&url=" + encoded),
           let parsedInfo = VideoInfoParser.parseOEmbed(oembed.data, url: url) {
            info = info.merged(with: parsedInfo)
        }
        if let page = get(url), let html = String(data: page.data, encoding: .utf8) ?? String(data: page.data, encoding: .isoLatin1),
           !VideoInfoParser.looksLikeInterstitial(html) {
            info = info.merged(with: VideoInfoParser.parseHTML(html, url: url))
        }
        return info.isUsable ? info : nil
    }

    private func get(_ urlString: String) -> (data: Data, status: Int)? {
        guard let url = URL(string: urlString) else { return nil }
        var request = URLRequest(url: url)
        request.setValue("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15",
                         forHTTPHeaderField: "User-Agent")
        request.setValue("en-GB,en;q=0.9", forHTTPHeaderField: "Accept-Language")
        let done = DispatchSemaphore(value: 0)
        var result: (Data, Int)?
        let task = session.dataTask(with: request) { data, response, _ in
            defer { done.signal() }
            guard let data = data, let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else { return }
            result = (data, http.statusCode)
        }
        task.resume()
        if done.wait(timeout: .now() + 16) == .timedOut { task.cancel(); return nil }
        return result
    }
}

// MARK: - Asking the AI

public protocol VideoJudge {
    func classify(video: VideoInfo, rules: [String], apiKey: String) -> Result<(blocked: Bool, reason: String), AIError>
}

extension AIPrompt {
    public static func buildVideo(info: VideoInfo, rules: [String]) -> String {
        var lines = [
            "You decide whether someone should be stopped from downloading a video, to help them avoid distractions.",
            "",
            "The categories they want to block:",
        ]
        lines += rules.map { "- " + $0 }
        lines += ["", "The video:", "Link: \(info.url)"]
        if let title = info.title, !title.isEmpty { lines.append("Title: \(title)") }
        if let channel = info.channel, !channel.isEmpty { lines.append("Channel: \(channel)") }
        if let category = info.category, !category.isEmpty { lines.append("Site category: \(category)") }
        if let keywords = info.keywords, !keywords.isEmpty { lines.append("Keywords: \(keywords)") }
        if let description = info.description, !description.isEmpty { lines.append("Description: \(description)") }
        lines += [
            "",
            "Block it only if it clearly falls in one of those categories. A video about the subject (for example a lecture",
            "ABOUT games) is not the category itself unless the rules say so. When it is genuinely unclear, prefer false.",
            "Reply with ONE line of JSON and nothing else: {\"blocked\": true or false, \"reason\": \"under 15 words\"}",
        ]
        return lines.joined(separator: "\n")
    }
}

// MARK: - Deciding

public struct DownloadDecision: Equatable {
    public var allow: Bool
    public var reason: String
    public init(allow: Bool, reason: String) {
        self.allow = allow
        self.reason = reason
    }
}

/// Decides, for one yt-dlp command line, whether the download may go ahead. Anything that can't be checked
/// is blocked (no API key, offline, a page that says nothing, a batch file, a search).
public final class DownloadGuardRunner {
    public static let maxURLs = 5
    private let fetcher: VideoInfoFetching
    private let judge: VideoJudge
    private let now: () -> Date
    private var cache: [String: (decision: DownloadDecision, at: Date)] = [:]
    private let lock = NSLock()
    public static let cacheSeconds: TimeInterval = 600

    public init(fetcher: VideoInfoFetching, judge: VideoJudge, now: @escaping () -> Date = Date.init) {
        self.fetcher = fetcher
        self.judge = judge
        self.now = now
    }

    public func decide(arguments: [String], rules: [String], apiKey: String?) -> DownloadDecision {
        switch YtDlpCommand.targets(from: arguments) {
        case .none:
            return DownloadDecision(allow: true, reason: "nothing to download")
        case .batchFile:
            return DownloadDecision(allow: false, reason: "a batch file can't be checked")
        case .search:
            return DownloadDecision(allow: false, reason: "a search can't be checked")
        case .urls(let urls):
            guard let key = apiKey, !key.isEmpty else {
                return DownloadDecision(allow: false, reason: "no API key to check the video with")
            }
            guard urls.count <= Self.maxURLs else {
                return DownloadDecision(allow: false, reason: "too many videos to check (\(urls.count))")
            }
            for url in urls {
                let decision = decide(url: url, rules: rules, apiKey: key)
                if !decision.allow { return decision }
            }
            return DownloadDecision(allow: true, reason: "not in a blocked category")
        }
    }

    private func decide(url: String, rules: [String], apiKey: String) -> DownloadDecision {
        let cacheKey = AIPrompt.fingerprint(rules.joined(separator: "\n") + "\n" + url)
        lock.lock()
        if let hit = cache[cacheKey], now().timeIntervalSince(hit.at) < Self.cacheSeconds {
            lock.unlock()
            return hit.decision
        }
        lock.unlock()

        guard let info = fetcher.fetch(url: url) else {
            return DownloadDecision(allow: false, reason: "couldn't read the video's details to check it")
        }
        let name = info.title ?? url
        switch judge.classify(video: info, rules: rules, apiKey: apiKey) {
        case .success(let answer):
            let decision = DownloadDecision(
                allow: !answer.blocked,
                reason: answer.blocked ? "\(name): \(answer.reason)" : "\(name): allowed")
            lock.lock(); cache[cacheKey] = (decision, now()); lock.unlock()
            return decision
        case .failure(let error):
            // Never cached: the next try asks again.
            return DownloadDecision(allow: false, reason: "couldn't check \(name): \(error.text)")
        }
    }
}
