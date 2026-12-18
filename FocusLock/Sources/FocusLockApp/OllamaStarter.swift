#if os(macOS)
import AppKit
import FocusLockCore

/// Starts Ollama when the local model is switched on but nothing answers, so there is no server to remember.
/// It runs in the menu bar app, as you: the background service runs as root and shouldn't start other apps.
final class OllamaStarter {
    private let daemon: DaemonClient
    private var timer: Timer?
    private var server: Process?

    init(daemon: DaemonClient) { self.daemon = daemon }

    func start() {
        timer = Timer.scheduledTimer(withTimeInterval: 60, repeats: true) { [weak self] _ in self?.check() }
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { [weak self] in self?.check() }
    }

    private func check() {
        daemon.request("localAIInfo", as: LocalAISettings.self) { [weak self] result in
            guard case .success(let local) = result, local.enabled, let url = URL(string: local.host),
                  ["localhost", "127.0.0.1"].contains(url.host ?? ""),   // only a server on this Mac can be started
                  let tags = URL(string: local.host + "/api/tags") else { return }
            URLSession.shared.dataTask(with: tags) { _, response, _ in
                if response == nil { DispatchQueue.main.async { self?.launch(port: url.port ?? 11434) } }
            }.resume()
        }
    }

    /// Both browser families, so starting Ollama from here never shuts out the other one.
    static let origins = "chrome-extension://*,moz-extension://*"

    private func launch(port: Int) {
        // The extension (Edge/Chrome and Firefox) may only talk to Ollama when this is set.
        run("/bin/launchctl", ["setenv", "OLLAMA_ORIGINS", Self.origins])?.waitUntilExit()
        if port == 11434, let app = NSWorkspace.shared.urlForApplication(withBundleIdentifier: "com.electron.ollama") {
            let configuration = NSWorkspace.OpenConfiguration()
            configuration.activates = false
            configuration.environment = ["OLLAMA_ORIGINS": Self.origins]
            NSWorkspace.shared.openApplication(at: app, configuration: configuration)
            return
        }
        // No Ollama app: run the command line one (Homebrew or the manual install).
        if server?.isRunning == true { return }
        let places = ["/opt/homebrew/bin/ollama", "/usr/local/bin/ollama"]
        guard let tool = places.first(where: { FileManager.default.isExecutableFile(atPath: $0) }) else { return }
        server = run(tool, ["serve"], extra: ["OLLAMA_ORIGINS": Self.origins, "OLLAMA_HOST": "127.0.0.1:\(port)"])
    }

    @discardableResult
    private func run(_ path: String, _ arguments: [String], extra: [String: String] = [:]) -> Process? {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: path)
        process.arguments = arguments
        process.environment = ProcessInfo.processInfo.environment.merging(extra) { _, new in new }
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        do { try process.run() } catch { return nil }
        return process
    }
}
#endif
