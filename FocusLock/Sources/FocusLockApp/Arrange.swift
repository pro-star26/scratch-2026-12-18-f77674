#if os(macOS)
import SwiftUI
import Combine
import FocusLockCore

/// The order of the sections on one page. Kept on this Mac only: it is just how the window looks.
final class SectionOrder: ObservableObject {
    @Published private(set) var ids: [String]
    let titles: [(String, String)]
    private let key: String

    init(_ page: String, _ titles: [(String, String)]) {
        self.titles = titles
        key = "sections." + page
        ids = SectionOrder.merge(UserDefaults.standard.stringArray(forKey: "sections." + page) ?? [], titles.map { $0.0 })
    }

    /// The saved order, with any section added since in its usual place.
    static func merge(_ saved: [String], _ all: [String]) -> [String] {
        var result: [String] = []
        for id in saved where all.contains(id) && !result.contains(id) { result.append(id) }
        for (index, id) in all.enumerated() where !result.contains(id) { result.insert(id, at: min(index, result.count)) }
        return result
    }

    func title(_ id: String) -> String { titles.first { $0.0 == id }?.1 ?? id }

    func move(_ id: String, by offset: Int) {
        guard let index = ids.firstIndex(of: id) else { return }
        let target = index + offset
        guard target >= 0, target < ids.count else { return }
        ids.swapAt(index, target)
        UserDefaults.standard.set(ids, forKey: key)
    }

    func reset() {
        ids = titles.map { $0.0 }
        UserDefaults.standard.removeObject(forKey: key)
    }
}

/// "Arrange this page": a small list with up and down arrows.
struct ArrangeButton: View {
    @ObservedObject var order: SectionOrder
    @State private var open = false

    var body: some View {
        Button("Arrange this page...") { open = true }
            .buttonStyle(.link)
            .popover(isPresented: $open) {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(order.ids, id: \.self) { id in
                        HStack {
                            Text(order.title(id))
                            Spacer(minLength: 24)
                            Button { order.move(id, by: -1) } label: { Image(systemName: "arrow.up") }
                                .disabled(id == order.ids.first)
                                .accessibilityLabel("Move \(order.title(id)) up")
                            Button { order.move(id, by: 1) } label: { Image(systemName: "arrow.down") }
                                .disabled(id == order.ids.last)
                                .accessibilityLabel("Move \(order.title(id)) down")
                        }
                    }
                    Button("Usual order") { order.reset() }
                }
                .padding(14)
                .frame(minWidth: 280)
            }
    }
}

/// Says when the local model is switched on but not answering.
struct LocalModelWarning: View {
    @ObservedObject var model: SettingsModel
    @State private var message = ""
    private let again = Timer.publish(every: 30, on: .main, in: .common).autoconnect()

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if !message.isEmpty {
                Label(message, systemImage: "exclamationmark.triangle.fill")
                    .foregroundColor(Theme.orange)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .onAppear { check() }
        .onReceive(again) { _ in check() }
    }

    private func check() {
        model.daemon.request("localAIInfo", as: LocalAISettings.self) { result in
            DispatchQueue.main.async {
                guard case .success(let local) = result, local.enabled, let url = URL(string: local.host + "/api/tags") else {
                    message = ""
                    return
                }
                URLSession.shared.dataTask(with: url) { _, response, _ in
                    DispatchQueue.main.async {
                        message = response != nil ? "" : "The local model isn't running, so AI checks go to Claude (with a key) or are off. If this stays, check that Ollama is installed."
                    }
                }.resume()
            }
        }
    }
}

/// How many checks the local model and Claude each answered this week.
struct AIAnswersCard: View {
    @ObservedObject var model: SettingsModel
    @State private var answers: AIAnswers?
    private let again = Timer.publish(every: 30, on: .main, in: .common).autoconnect()

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let a = answers, a.local + a.claude > 0 {
                Text("Who checked, last 7 days").font(Theme.headline)
                HStack(spacing: 24) {
                    figure(a.local, "local model (free)")
                    figure(a.claude, "Claude (costs money)")
                }
                if let saved = a.saved, a.local > 0 {
                    Text(saved < 0.01 ? "Local saved under 1c (estimate)" : String(format: "Local saved about $%.2f (estimate)", saved))
                        .font(Theme.caption).foregroundColor(Theme.muted)
                }
                if let who = a.lastWho, let at = a.lastAt {
                    Text("Last check: " + (who == "local" ? "local model" : "Claude") + " at " + at.formatted(date: .omitted, time: .shortened))
                        .font(Theme.caption).foregroundColor(Theme.muted)
                }
            }
        }
        .onAppear { load() }
        .onReceive(again) { _ in load() }
    }

    private func figure(_ number: Int, _ what: String) -> some View {
        VStack(alignment: .leading) {
            Text("\(number)").font(Theme.title).bold()
            Text(what).font(Theme.caption).foregroundColor(Theme.muted)
        }
    }

    private func load() {
        model.daemon.request("aiAnswers", as: AIAnswers.self) { result in
            DispatchQueue.main.async { if case .success(let value) = result { answers = value } }
        }
    }
}
#endif
