import Foundation

public struct RunningProcess: Equatable {
    public var pid: Int32
    public var executablePath: String
    /// Bundle ID of the enclosing .app, if any (filled in by the daemon from Info.plist).
    public var bundleID: String?
    /// argv of the process (program name first). Only filled in when a script rule needs it.
    public var arguments: [String]

    public init(pid: Int32, executablePath: String, bundleID: String? = nil, arguments: [String] = []) {
        self.pid = pid
        self.executablePath = executablePath
        self.bundleID = bundleID
        self.arguments = arguments
    }

    public var name: String {
        (executablePath as NSString).lastPathComponent
    }

    /// Programs that run another program or script named in their arguments. For these a script rule looks at
    /// the first ten words, so flags in front of the script (`python3 -u -B yt-dlp`, `env X=1 python3 -W ignore yt-dlp`)
    /// don't hide it. Version suffixes are ignored (python3.12 counts as python).
    public static let launchers: Set<String> = [
        "python", "pypy", "node", "nodejs", "deno", "bun", "ruby", "perl", "php", "java",
        "bash", "sh", "zsh", "dash", "fish", "env", "uv", "uvx", "pipx", "poetry", "npx",
        "osascript", "xargs", "nohup", "caffeinate", "arch", "sudo", "time", "nice", "script",
    ]

    public var isLauncher: Bool {
        Self.launchers.contains(String(name.lowercased().prefix { $0.isLetter }))
    }

    /// What a script rule looks at: the program's own name and the first words of its command line.
    /// For an ordinary program that is argv[0...2] (so `python /opt/homebrew/bin/yt-dlp url` and
    /// `python -m yt_dlp url` show up); for a launcher (see `launchers`) the first ten. A plain word counts by
    /// its file name; a word with spaces in it (`sh -c "yt-dlp url"`) counts as a whole. For ordinary programs
    /// later arguments, like a URL or a file you are editing, are ignored.
    public func commandWords() -> [String] {
        var words = [name.lowercased()]
        for argument in arguments.prefix(isLauncher ? 10 : 3) {
            let lowered = argument.lowercased()
            if lowered.contains(" ") {
                words.append(lowered)
            } else {
                words.append((lowered as NSString).lastPathComponent)
            }
        }
        return words
    }

    /// "/Applications/Foo.app/Contents/MacOS/Foo" -> "Foo"
    public var appBundleName: String? {
        for component in executablePath.split(separator: "/") where component.hasSuffix(".app") {
            return String(component.dropLast(4))
        }
        return nil
    }

    /// Outermost .app that contains `path`, e.g. "/Applications/Foo.app".
    public static func appBundlePath(for path: String) -> String? {
        guard let r = path.range(of: ".app/") else { return nil }
        return String(path[..<r.upperBound].dropLast())
    }
}

public enum BlockMatcher {
    /// Things that must never be killed, whatever the block list says. Killing these can
    /// log you out, blank the screen, or break the lock itself.
    public static let protectedBundleIDs: Set<String> = [
        "com.apple.finder", "com.apple.loginwindow", "com.apple.dock",
        "com.apple.systemuiserver", "com.apple.controlcenter",
        "com.apple.notificationcenterui", "com.apple.coreservices.uiagent",
        "com.apple.securityagent", "com.focuslock.app",
    ]

    public static let protectedNames: Set<String> = [
        "finder", "loginwindow", "dock", "windowserver", "systemuiserver", "launchd",
        "kernel_task", "controlcenter", "focuslockd", "focuslockwatchdog", "focuslock-app", "focuslockapp", "focuslockctl",
    ]

    /// Note: /System/Applications and /System/Cryptexes are deliberately NOT protected,
    /// because Mail, Messages, Music and Safari live there and are common block targets.
    public static let protectedPathPrefixes: [String] = [
        "/System/Library/", "/usr/libexec/", "/usr/sbin/", "/usr/bin/", "/usr/lib/",
        "/sbin/", "/bin/", "/Library/Apple/",
        "/Applications/FocusLock.app/",
    ]

    /// Our programs outside the app bundle, by exact path: /usr/local is often writable by the user (Homebrew on
    /// Intel Macs), so a folder prefix there would shield anything copied next to them.
    public static let protectedExecutables: Set<String> = [
        "/usr/local/libexec/focuslockd", "/usr/local/libexec/focuslockwatchdog", "/usr/local/bin/focuslockctl",
        "/usr/local/libexec/focuslock-app",     // where the first version put the app
    ]

    public static func isProtected(_ p: RunningProcess) -> Bool {
        isProtectedIdentity(p) || isInProtectedPlace(p)
    }

    static func isInProtectedPlace(_ p: RunningProcess) -> Bool {
        protectedExecutables.contains(p.executablePath) || protectedPathPrefixes.contains { p.executablePath.hasPrefix($0) }
    }

    /// Protected by who it is: a protected name or bundle ID, but only where the real one lives. A name and an
    /// Info.plist are the user's to choose, so a blocked app copied to ~/Applications and renamed "Dock" (or given
    /// the bundle ID com.apple.finder) is not protected by it. Script rules use this one rather than `isProtected`,
    /// because a script is run BY an interpreter that may live in /usr/bin (the python3 of the developer tools).
    public static func isProtectedIdentity(_ p: RunningProcess) -> Bool {
        guard isInProtectedPlace(p) else { return false }
        if let id = p.bundleID?.lowercased(), protectedBundleIDs.contains(id) { return true }
        return protectedNames.contains(p.name.lowercased())
    }

    /// A launcher (sudo, sh -c, python...) running one of our own tools or scripts: the first word after its
    /// options names FocusLock. Only that word counts, so a FocusLock word further along (an output file called
    /// focuslock.mp4) does not shield a blocked command.
    static func launchesFocusLock(_ p: RunningProcess) -> Bool {
        guard p.isLauncher else { return false }
        for argument in p.arguments.dropFirst() {
            let lowered = argument.lowercased()
            if lowered.hasPrefix("-") || lowered.contains("=") { continue }          // options, env X=1
            let first = lowered.split(separator: " ").first.map(String.init) ?? lowered   // sh -c "focuslockctl status"
            let word = (first as NSString).lastPathComponent
            if RunningProcess.launchers.contains(String(word.prefix { $0.isLetter })) && word.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "." }) {
                continue                                                               // sudo env python3 ...
            }
            return word.contains("focuslock")
        }
        return false
    }

    /// A script / command rule: any of the program's name or its first words contains the text.
    public static func matchesScript(_ p: RunningProcess, _ app: BlockedApp) -> Bool {
        guard let needle = app.scriptContains?.lowercased(), needle.count >= 3 else { return false }
        return p.commandWords().contains { $0.contains(needle) }
    }

    public static func matches(_ p: RunningProcess, _ app: BlockedApp) -> Bool {
        if let wanted = app.bundleID?.lowercased(), !wanted.isEmpty,
           let have = p.bundleID?.lowercased(), wanted == have {
            return true
        }
        if let needle = app.nameContains?.lowercased(), needle.count >= 3 {
            if p.name.lowercased().contains(needle) { return true }
            if let bundleName = p.appBundleName?.lowercased(), bundleName.contains(needle) { return true }
        }
        return false
    }

    public static func shouldTerminate(_ p: RunningProcess, blocked: [BlockedApp]) -> Bool {
        if !isProtected(p), blocked.contains(where: { matches(p, $0) }) { return true }
        // Script rules: never touch FocusLock's own processes, or a launcher running one of them.
        guard !isProtectedIdentity(p), !launchesFocusLock(p) else { return false }
        return blocked.contains { matchesScript(p, $0) }
    }
}
