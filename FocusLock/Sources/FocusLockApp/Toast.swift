#if os(macOS)
import AppKit

/// Messages that used to float in the corner. There are no toasts any more (SUITE-SPEC.md §8): a message goes to the
/// window's one status bar, and to a macOS notification so it is seen while the window is closed or behind.
final class Toast {
    /// Set by the app delegate: shows the text in the status bar.
    var onShow: ((String) -> Void)?
    /// Set by the app delegate: posts a macOS notification.
    var onNotify: ((String, String) -> Void)?

    func show(title: String, message: String, notify: Bool = true) {
        let text = message.isEmpty ? title : title + ". " + message
        if Thread.isMainThread { onShow?(text) } else { DispatchQueue.main.async { self.onShow?(text) } }
        if notify { onNotify?(title, message) }
    }
}
#endif
