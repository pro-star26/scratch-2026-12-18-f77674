import XCTest
@testable import FocusLockCore

final class BlockMatcherTests: XCTestCase {

    private func process(_ path: String, bundleID: String? = nil, pid: Int32 = 100) -> RunningProcess {
        RunningProcess(pid: pid, executablePath: path, bundleID: bundleID)
    }

    func testMatchesByBundleIDCaseInsensitively() {
        let app = BlockedApp(bundleID: "com.hnc.Discord", displayName: "Discord")
        let p = process("/Applications/Discord.app/Contents/MacOS/Discord", bundleID: "com.hnc.discord")
        XCTAssertTrue(BlockMatcher.shouldTerminate(p, blocked: [app]))
    }

    func testHelperProcessesInsideTheAppMatchToo() {
        let app = BlockedApp(bundleID: "com.hnc.Discord", displayName: "Discord")
        let helper = process("/Applications/Discord.app/Contents/Frameworks/Discord Helper.app/Contents/MacOS/Discord Helper",
                             bundleID: "com.hnc.Discord")
        XCTAssertTrue(BlockMatcher.shouldTerminate(helper, blocked: [app]))
    }

    func testMatchesByNameFragment() {
        let app = BlockedApp(nameContains: "steam", displayName: "Steam")
        XCTAssertTrue(BlockMatcher.shouldTerminate(process("/Applications/Steam.app/Contents/MacOS/steam_osx"), blocked: [app]))
        XCTAssertFalse(BlockMatcher.shouldTerminate(process("/Applications/Safari.app/Contents/MacOS/Safari"), blocked: [app]))
    }

    func testTooShortNameFragmentsMatchNothing() {
        let app = BlockedApp(nameContains: "a", displayName: "Everything")
        XCTAssertFalse(BlockMatcher.shouldTerminate(process("/Applications/Anything.app/Contents/MacOS/Anything"), blocked: [app]))
    }

    func testSystemEssentialsAreNeverKilled() {
        let everything = BlockedApp(nameContains: "ind", displayName: "greedy rule")   // would match Finder, WindowServer...
        let finder = process("/System/Library/CoreServices/Finder.app/Contents/MacOS/Finder", bundleID: "com.apple.finder")
        let windowServer = process("/System/Library/PrivateFrameworks/SkyLight.framework/Resources/WindowServer")
        let loginwindow = process("/System/Library/CoreServices/loginwindow.app/Contents/MacOS/loginwindow", bundleID: "com.apple.loginwindow")
        for p in [finder, windowServer, loginwindow] {
            XCTAssertTrue(BlockMatcher.isProtected(p), p.executablePath)
            XCTAssertFalse(BlockMatcher.shouldTerminate(p, blocked: [everything]), p.executablePath)
        }
    }

    func testFocusLockCannotBlockItself() {
        let rule = BlockedApp(nameContains: "focuslock", displayName: "self")
        XCTAssertFalse(BlockMatcher.shouldTerminate(process("/usr/local/libexec/focuslockd"), blocked: [rule]))
        XCTAssertFalse(BlockMatcher.shouldTerminate(process("/usr/local/libexec/focuslock-app", bundleID: "com.focuslock.app"), blocked: [rule]))
    }

    func testTheWatchdogCannotBeBlocked() {
        let rule = BlockedApp(nameContains: "watchdog", displayName: "greedy rule")
        let watchdog = process("/usr/local/libexec/focuslockwatchdog")
        XCTAssertTrue(BlockMatcher.isProtected(watchdog))
        XCTAssertFalse(BlockMatcher.shouldTerminate(watchdog, blocked: [rule]))
    }

    func testTheInstalledAppBundleIsProtected() {
        let rule = BlockedApp(nameContains: "focus", displayName: "greedy rule")
        let exe = process("/Applications/FocusLock.app/Contents/MacOS/FocusLockApp", bundleID: "com.focuslock.app")
        XCTAssertTrue(BlockMatcher.isProtected(exe))
        XCTAssertFalse(BlockMatcher.shouldTerminate(exe, blocked: [rule]))
    }

    func testBundledAppleAppsCanBeBlocked() {
        let app = BlockedApp(bundleID: "com.apple.MobileSMS", displayName: "Messages")
        let messages = process("/System/Applications/Messages.app/Contents/MacOS/Messages", bundleID: "com.apple.MobileSMS")
        XCTAssertFalse(BlockMatcher.isProtected(messages))
        XCTAssertTrue(BlockMatcher.shouldTerminate(messages, blocked: [app]))
    }

    func testAppBundlePathExtraction() {
        XCTAssertEqual(RunningProcess.appBundlePath(for: "/Applications/Foo.app/Contents/MacOS/Foo"), "/Applications/Foo.app")
        XCTAssertEqual(
            RunningProcess.appBundlePath(for: "/Applications/Foo.app/Contents/Frameworks/Bar.app/Contents/MacOS/Bar"),
            "/Applications/Foo.app"
        )
        XCTAssertNil(RunningProcess.appBundlePath(for: "/usr/local/bin/tool"))
        XCTAssertEqual(process("/Applications/Foo.app/Contents/MacOS/Foo").appBundleName, "Foo")
    }

    // MARK: Script / command rules

    private func command(_ exe: String, _ args: [String], pid: Int32 = 200) -> RunningProcess {
        RunningProcess(pid: pid, executablePath: exe, arguments: args)
    }

    func testScriptRuleCatchesAHomebrewPythonScript() {
        let rule = BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp (command)")
        let p = command("/opt/homebrew/Cellar/yt-dlp/2026/libexec/bin/python",
                        ["python", "/opt/homebrew/bin/yt-dlp", "https://example.com/watch"])
        XCTAssertTrue(BlockMatcher.shouldTerminate(p, blocked: [rule]))
    }

    func testScriptRuleCatchesTheModuleForm() {
        let rule = BlockedApp(scriptContains: "yt_dlp", displayName: "yt_dlp (command)")
        let p = command("/opt/homebrew/bin/python3", ["python3", "-m", "yt_dlp", "https://example.com"])
        XCTAssertTrue(BlockMatcher.shouldTerminate(p, blocked: [rule]))
    }

    func testScriptRuleCatchesAStandaloneBinaryAndAShellWrapper() {
        let rule = BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp (command)")
        XCTAssertTrue(BlockMatcher.shouldTerminate(command("/usr/local/bin/yt-dlp_macos", ["yt-dlp_macos", "url"]), blocked: [rule]))
        XCTAssertTrue(BlockMatcher.shouldTerminate(command("/bin/zsh", ["zsh", "-c", "yt-dlp https://example.com/x"]), blocked: [rule]))
    }

    func testScriptRuleWorksWithTheDeveloperToolsPythonInUsrBin() {
        let rule = BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp (command)")
        let p = command("/usr/bin/python3", ["python3", "/Users/me/bin/yt-dlp", "url"])
        XCTAssertTrue(BlockMatcher.shouldTerminate(p, blocked: [rule]))
    }

    func testScriptRuleIgnoresLaterArgumentsAndUnrelatedProcesses() {
        let rule = BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp (command)")
        XCTAssertFalse(BlockMatcher.shouldTerminate(command("/usr/bin/curl", ["curl", "-s", "-o", "out", "https://x.com/yt-dlp"]), blocked: [rule]))
        XCTAssertFalse(BlockMatcher.shouldTerminate(command("/opt/homebrew/bin/python3", ["python3", "manage.py", "runserver"]), blocked: [rule]))
    }

    func testScriptRuleNeverTouchesFocusLockOrProtectedProcesses() {
        let rule = BlockedApp(scriptContains: "lock", displayName: "lock (command)")
        XCTAssertFalse(BlockMatcher.shouldTerminate(command("/usr/local/libexec/focuslockd", ["focuslockd"]), blocked: [rule]))
        XCTAssertFalse(BlockMatcher.shouldTerminate(command("/usr/local/bin/focuslockctl", ["focuslockctl", "status"]), blocked: [rule]))
        XCTAssertFalse(BlockMatcher.shouldTerminate(command("/usr/bin/python3", ["python3", "/x/focuslock-helper.py"]), blocked: [rule]))
        let loginwindow = RunningProcess(pid: 1, executablePath: "/System/Library/CoreServices/loginwindow.app/Contents/MacOS/loginwindow",
                                         bundleID: "com.apple.loginwindow", arguments: ["loginwindow", "lock"])
        XCTAssertFalse(BlockMatcher.shouldTerminate(loginwindow, blocked: [rule]))
    }

    func testAProtectedNameOrBundleIDOutsideItsRealPlaceProtectsNothing() {
        let rule = BlockedApp(bundleID: "com.hnc.Discord", nameContains: "discord", displayName: "Discord")
        // A copy of a blocked app renamed to Dock, or claiming Finder's bundle ID, is still blocked.
        let renamed = process("/Users/me/Applications/Discord.app/Contents/MacOS/Dock", bundleID: "com.hnc.Discord")
        let posing = process("/Users/me/Applications/Discord.app/Contents/MacOS/Discord", bundleID: "com.apple.finder")
        for p in [renamed, posing] {
            XCTAssertFalse(BlockMatcher.isProtected(p), p.executablePath)
            XCTAssertTrue(BlockMatcher.shouldTerminate(p, blocked: [rule]), p.executablePath)
        }
        // The same goes for script rules: an interpreter copied to ~/bin/focuslockd is not FocusLock.
        let script = BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp (command)")
        XCTAssertTrue(BlockMatcher.shouldTerminate(command("/Users/me/bin/focuslockd", ["focuslockd", "/opt/homebrew/bin/yt-dlp"]), blocked: [script]))
        // Nor is a copy next to our programs in /usr/local, which Homebrew can leave writable.
        XCTAssertTrue(BlockMatcher.shouldTerminate(process("/usr/local/libexec/focuslock-x/Discord.app/Contents/MacOS/Discord"), blocked: [rule]))
    }

    func testAFocusLockWordLaterInTheCommandDoesNotShieldIt() {
        let rule = BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp (command)")
        XCTAssertTrue(BlockMatcher.shouldTerminate(command("/opt/homebrew/bin/yt-dlp", ["yt-dlp", "-o", "focuslock.mp4", "url"]), blocked: [rule]))
        XCTAssertTrue(BlockMatcher.shouldTerminate(command("/usr/bin/python3", ["python3", "/opt/homebrew/bin/yt-dlp", "focuslock"]), blocked: [rule]))
        // ...while a launcher running FocusLock's own tool is left alone.
        let lock = BlockedApp(scriptContains: "lock", displayName: "lock (command)")
        XCTAssertFalse(BlockMatcher.shouldTerminate(command("/usr/bin/sudo", ["sudo", "focuslockctl", "status"]), blocked: [lock]))
        XCTAssertFalse(BlockMatcher.shouldTerminate(command("/bin/zsh", ["zsh", "-c", "/usr/local/bin/focuslockctl status"]), blocked: [lock]))
    }

    func testScriptRuleSeesThroughFlagsInFrontOfTheScript() {
        let rule = BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp (command)")
        let flagged = command("/opt/homebrew/bin/python3.12", ["python3.12", "-u", "-B", "-W", "ignore", "/Users/me/bin/yt-dlp", "url"])
        XCTAssertTrue(BlockMatcher.shouldTerminate(flagged, blocked: [rule]))
        let viaEnv = command("/opt/homebrew/bin/python3", ["python3", "-X", "utf8", "-O", "/opt/homebrew/bin/yt-dlp", "url"])
        XCTAssertTrue(BlockMatcher.shouldTerminate(viaEnv, blocked: [rule]))
        let uv = command("/opt/homebrew/bin/uv", ["uv", "run", "--quiet", "--no-project", "yt-dlp", "url"])
        XCTAssertTrue(BlockMatcher.shouldTerminate(uv, blocked: [rule]))
    }

    func testOrdinaryProgramsStillOnlyShowTheirFirstWords() {
        let rule = BlockedApp(scriptContains: "yt-dlp", displayName: "yt-dlp (command)")
        let editor = command("/usr/bin/vim", ["vim", "-u", "NONE", "-N", "notes.txt", "yt-dlp.conf"])
        XCTAssertFalse(BlockMatcher.shouldTerminate(editor, blocked: [rule]))
        XCTAssertTrue(command("/opt/homebrew/bin/python3.12", []).isLauncher)
        XCTAssertFalse(command("/usr/bin/curl", []).isLauncher)
    }

    func testTooShortScriptRulesMatchNothing() {
        let rule = BlockedApp(scriptContains: "yt", displayName: "yt")
        XCTAssertFalse(BlockMatcher.shouldTerminate(command("/opt/homebrew/bin/yt-dlp_macos", ["yt-dlp_macos"]), blocked: [rule]))
    }

    func testScriptRulesHaveTheirOwnScheduleKeyAndLoadFromOldFiles() throws {
        XCTAssertEqual(BlockedApp(scriptContains: "YT-DLP", displayName: "x").scheduleKey, "script:yt-dlp")
        let old = #"{"bundleID":"com.a.b","displayName":"A"}"#
        let app = try JSONDecoder().decode(BlockedApp.self, from: Data(old.utf8))
        XCTAssertNil(app.scriptContains)
    }
}
