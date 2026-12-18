#if os(macOS)
import Foundation
import FocusLockCore

setvbuf(stdout, nil, _IOLBF, 0)

let supportDir = ProcessInfo.processInfo.environment["FOCUSLOCK_DIR"] ?? "/var/db/focuslock"
do {
    try FileManager.default.createDirectory(
        atPath: supportDir, withIntermediateDirectories: true,
        attributes: [.posixPermissions: 0o700]
    )
} catch {
    print("focuslockd: cannot create \(supportDir): \(error)")
    exit(1)
}

let engine: LockEngine
do {
    let store = SignedStateStore(directory: URL(fileURLWithPath: supportDir))
    engine = try LockEngine(source: SystemTimeSource(), network: SNTPTimeProvider(), store: store)
    for note in store.drainNotes() {
        print("focuslockd: \(note.kind): \(note.detail)")
        engine.recordEvent(note.kind, note.detail)
    }
} catch {
    print("focuslockd: cannot start engine: \(error)")
    exit(1)
}

engine.applyPinnedTimeZone()
let kit = GuardKit(layout: GuardLayout(root: "", supportDir: supportDir), control: SystemLaunchControl())
let enforcer = Enforcer(engine: engine, supportDir: supportDir, kit: kit)
AliveWatch.checkAtStart(engine: engine, kit: kit, supportDir: supportDir)
let service = DaemonService(engine: engine, kit: kit)
service.healthProvider = { enforcer.health() }

AnthropicService.onAnswer = { [engine] who in engine.noteAIAnswer(who) }
AnthropicService.onCost = { [engine] usd in engine.noteAICost(usd) }
let aiWorker = AIWorker(engine: engine)
let downloadWorker = DownloadGuardWorker(engine: engine)
let rulesWorker = RulesWorker(engine: engine)
let syncWorker = SyncWorker(engine: engine, health: { enforcer.health() })
service.sync = syncWorker

service.start()
enforcer.start()
aiWorker.start()
downloadWorker.start()
rulesWorker.start()
syncWorker.start()
print("focuslockd: running (state in \(supportDir))")
dispatchMain()
#endif
