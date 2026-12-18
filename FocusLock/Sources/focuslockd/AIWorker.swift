#if os(macOS)
import Foundation
import FocusLockCore

/// Keeps the AI filter's verdicts up to date: re-scans the installed apps once a minute and asks the AI
/// about anything not judged yet. If the AI can't be reached it just tries again, so apps that were
/// blocked for want of an answer are judged properly as soon as it is reachable.
final class AIWorker {
    private let engine: LockEngine
    private let runner: AIRunner
    private let queue = DispatchQueue(label: "com.focuslock.ai")
    private var timer: DispatchSourceTimer?
    private var lastScan = Date.distantPast
    private var nextAttempt = Date.distantPast

    init(engine: LockEngine, service: AIService = AnthropicService()) {
        self.engine = engine
        self.runner = AIRunner(engine: engine, service: service)
    }

    func start() {
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + 3, repeating: .seconds(5), leeway: .seconds(1))
        t.setEventHandler { [weak self] in self?.tick() }
        t.resume()
        timer = t
    }

    private func tick() {
        let status = engine.status()
        guard status.ai.enabled else {
            lastScan = .distantPast       // scan straight away when it is switched on
            return
        }
        if Date().timeIntervalSince(lastScan) > 60 {
            lastScan = Date()
            engine.aiRegister(AppInventory.scan())
        }
        guard status.aiHasKey, Date() >= nextAttempt else { return }
        switch runner.runOnce() {
        case .unreachable:
            nextAttempt = Date().addingTimeInterval(20)
        case .failed:
            nextAttempt = Date().addingTimeInterval(120)
        case .progress(let judged) where judged > 0:
            nextAttempt = Date()                      // more may be waiting
        case .progress, .idle:
            nextAttempt = Date().addingTimeInterval(5)
        }
    }
}
#endif
