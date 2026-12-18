#if os(macOS)
import Foundation
import Darwin
import FocusLockCore

/// The download guard. Once a second it looks for a yt-dlp (or look-alike) process it has not seen before.
/// A new one is paused at once (SIGSTOP), the video is looked up and judged against your categories, and
/// then the process is let go (SIGCONT) or stopped for good (SIGKILL). Anything that can't be checked is
/// stopped. A paused process is never left paused: after 40 seconds, or when the guard stops applying, it is
/// either stopped (not checked) or let go.
final class DownloadGuardWorker {
    private struct Held {
        var since: Date
        var arguments: [String]
    }

    private let engine: LockEngine
    private let runner: DownloadGuardRunner
    private let timerQueue = DispatchQueue(label: "com.focuslock.downloads.tick")
    private let judgeQueue = DispatchQueue(label: "com.focuslock.downloads.judge", attributes: .concurrent)
    private let lock = NSLock()
    private var timer: DispatchSourceTimer?
    private var handled: [String: Date] = [:]      // "pid:path" -> when it was dealt with
    private var held: [Int32: Held] = [:]

    init(engine: LockEngine, service: AnthropicService = AnthropicService(),
         fetcher: VideoInfoFetching = WebVideoInfoFetcher()) {
        self.engine = engine
        self.runner = DownloadGuardRunner(fetcher: fetcher, judge: service)
    }

    func start() {
        let t = DispatchSource.makeTimerSource(queue: timerQueue)
        t.schedule(deadline: .now() + 2, repeating: .seconds(1), leeway: .milliseconds(200))
        t.setEventHandler { [weak self] in self?.tick() }
        t.resume()
        timer = t
    }

    private func tick() {
        guard let job = engine.downloadGuardJob() else {
            releaseAll()                       // the guard doesn't apply now: nobody stays paused
            return
        }
        let candidates = candidateProcesses()
        var seenKeys = Set<String>()
        for process in candidates {
            let key = "\(process.pid):\(process.executablePath)"
            seenKeys.insert(key)
            lock.lock()
            let known = handled[key] != nil
            lock.unlock()
            if known { continue }
            guard YtDlpCommand.isDownloader(process) else {
                lock.lock(); handled[key] = Date(); lock.unlock()      // not one of ours: don't look again
                continue
            }
            // Pause it first, think afterwards.
            kill(process.pid, SIGSTOP)
            lock.lock()
            handled[key] = Date()
            held[process.pid] = Held(since: Date(), arguments: process.arguments)
            lock.unlock()
            let pid = process.pid
            let arguments = process.arguments
            judgeQueue.async { [weak self] in
                guard let self = self else { return }
                let decision = self.runner.decide(arguments: arguments, rules: job.rules, apiKey: job.apiKey)
                self.finish(pid: pid, decision: decision)
            }
        }
        forgetGone(currentKeys: seenKeys)
        stopOverdue()
    }

    private func finish(pid: Int32, decision: DownloadDecision) {
        lock.lock()
        let wasHeld = held.removeValue(forKey: pid) != nil
        lock.unlock()
        guard wasHeld else { return }                  // already dealt with (timed out)
        if decision.allow {
            kill(pid, SIGCONT)
        } else {
            kill(pid, SIGKILL)
            engine.recordEvent("downloadBlocked", decision.reason)
            print("focuslockd: downloadBlocked: \(decision.reason)")
        }
    }

    /// A check that takes too long counts as "couldn't check".
    private func stopOverdue() {
        lock.lock()
        let overdue = held.filter { Date().timeIntervalSince($0.value.since) > 40 }.map { $0.key }
        for pid in overdue { held.removeValue(forKey: pid) }
        lock.unlock()
        for pid in overdue {
            kill(pid, SIGKILL)
            engine.recordEvent("downloadBlocked", "The check took too long, so the download was stopped")
        }
    }

    private func releaseAll() {
        lock.lock()
        let pids = Array(held.keys)
        held.removeAll()
        lock.unlock()
        for pid in pids { kill(pid, SIGCONT) }
    }

    private func forgetGone(currentKeys: Set<String>) {
        lock.lock()
        handled = handled.filter { currentKeys.contains($0.key) }
        lock.unlock()
    }

    // MARK: - Looking at processes

    /// Processes worth reading the command line of: interpreters and anything that already looks like a downloader.
    private func candidateProcesses() -> [RunningProcess] {
        let count = Int(proc_listallpids(nil, 0))
        guard count > 0 else { return [] }
        var pids = [pid_t](repeating: 0, count: count + 64)
        let got = Int(proc_listallpids(&pids, Int32(pids.count * MemoryLayout<pid_t>.stride)))
        guard got > 0 else { return [] }

        var result: [RunningProcess] = []
        var pathBuffer = [CChar](repeating: 0, count: 4096)
        for pid in pids.prefix(got) where pid > 1 {
            let length = proc_pidpath(pid, &pathBuffer, UInt32(pathBuffer.count))
            guard length > 0 else { continue }
            let path = String(cString: pathBuffer)
            let bare = RunningProcess(pid: pid, executablePath: path)
            // Only interpreters and downloader-looking programs get their command line read.
            let name = bare.name.lowercased()
            let looksLikeDownloader = YtDlpCommand.programWords.contains { name.contains($0) }
            guard bare.isLauncher || looksLikeDownloader else { continue }
            let key = "\(pid):\(path)"
            lock.lock()
            let known = handled[key] != nil
            lock.unlock()
            if known { result.append(bare); continue }       // keep the key alive without reading argv again
            result.append(RunningProcess(pid: pid, executablePath: path, arguments: commandLine(of: pid)))
        }
        return result
    }

    /// The command line (KERN_PROCARGS2), up to 60 words, so a video link after many flags is still found.
    private func commandLine(of pid: pid_t) -> [String] {
        var mib: [Int32] = [CTL_KERN, KERN_PROCARGS2, pid]
        var size = 0
        guard sysctl(&mib, 3, nil, &size, nil, 0) == 0, size > MemoryLayout<Int32>.size else { return [] }
        var buffer = [UInt8](repeating: 0, count: size)
        guard sysctl(&mib, 3, &buffer, &size, nil, 0) == 0, size > MemoryLayout<Int32>.size else { return [] }

        var argc: Int32 = 0
        memcpy(&argc, buffer, MemoryLayout<Int32>.size)
        var index = MemoryLayout<Int32>.size
        while index < size && buffer[index] != 0 { index += 1 }
        while index < size && buffer[index] == 0 { index += 1 }

        var words: [String] = []
        while index < size && words.count < min(Int(argc), 60) {
            var end = index
            while end < size && buffer[end] != 0 { end += 1 }
            words.append(String(decoding: buffer[index..<end], as: UTF8.self))
            index = end + 1
        }
        return words
    }
}
#endif
