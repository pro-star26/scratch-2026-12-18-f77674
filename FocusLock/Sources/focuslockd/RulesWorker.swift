#if os(macOS)
import Foundation
import FocusLockCore

/// Asks the AI about the apps that `check` rules name ("check gaming on app:Steam"). The answer is kept per
/// app and category list, so each is only asked once. If the AI can't be reached the engine blocks the app
/// after a short grace window and this keeps trying.
final class RulesWorker {
    private let engine: LockEngine
    private let service: AIService
    private let queue = DispatchQueue(label: "com.focuslock.rules")
    private var timer: DispatchSourceTimer?
    private var installed: [InstalledApp] = []
    private var lastScan = Date.distantPast
    private var nextAttempt = Date.distantPast

    init(engine: LockEngine, service: AIService = AnthropicService()) {
        self.engine = engine
        self.service = service
    }

    func start() {
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + 4, repeating: .seconds(5), leeway: .seconds(1))
        t.setEventHandler { [weak self] in self?.tick() }
        t.resume()
        timer = t
    }

    /// The installed app a rule means: by bundle ID, or by a name that contains the text.
    private func find(_ spec: String) -> InstalledApp? {
        let wanted = spec.lowercased()
        if let exact = installed.first(where: { $0.key == wanted || $0.name.lowercased() == wanted }) { return exact }
        guard wanted.count >= 3, !wanted.contains(".") else { return nil }
        return installed.first { $0.name.lowercased().contains(wanted) }
    }

    private func tick() {
        if engine.ruleWantsInventory(), Date().timeIntervalSince(lastScan) > 60 || installed.isEmpty {
            lastScan = Date()
            installed = AppInventory.scan()
            engine.ruleRegisterInstalled(installed)
        }
        guard Date() >= nextAttempt else { return }
        let jobs = engine.ruleCheckJobs(limit: 12)
        guard !jobs.isEmpty else { return }
        if Date().timeIntervalSince(lastScan) > 60 || installed.isEmpty {
            lastScan = Date()
            installed = AppInventory.scan()
        }
        var judged = 0
        for job in jobs {
            guard let app = find(job.spec) else { continue }       // not installed (yet): nothing to judge
            switch service.classify(app: app, criteria: job.criteria, apiKey: job.apiKey) {
            case .success(let answer):
                engine.ruleAI(reachable: true)
                engine.ruleRecord(key: job.key, blocked: answer.blocked, reason: "\(app.name): \(answer.reason)")
                judged += 1
            case .failure(let error):
                switch error {
                case .rejectedKey:
                    engine.ruleAI(reachable: false)
                    engine.aiNote(problem: error.text)
                    nextAttempt = Date().addingTimeInterval(120)
                    return
                case .rateLimited, .unreachable:
                    if case .unreachable = error { engine.ruleAI(reachable: false) }
                    engine.aiNote(problem: error.text)
                    nextAttempt = Date().addingTimeInterval(20)
                    return
                case .badReply:
                    break
                }
            }
            if judged >= 3 { break }
        }
        nextAttempt = Date().addingTimeInterval(judged > 0 ? 1 : 10)
    }
}
#endif
