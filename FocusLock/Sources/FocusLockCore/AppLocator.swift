import Foundation

/// Finds the .app bundle a `protect` line means.
public enum AppLocator {
    /// Where apps normally live: /Applications (and its Utilities folder), and each user's own Applications folder.
    public static func defaultRoots(fileManager: FileManager = .default) -> [String] {
        var roots = ["/Applications", "/Applications/Utilities"]
        if let users = try? fileManager.contentsOfDirectory(atPath: "/Users") {
            for user in users.sorted() where !user.hasPrefix(".") && user != "Shared" {
                roots.append("/Users/\(user)/Applications")
            }
        }
        return roots
    }

    /// The bundle whose file name (without ".app") or bundle ID is `spec`, compared without regard to case.
    /// Nothing is guessed: "fire" does not find Firefox.
    public static func find(_ spec: String, roots: [String]? = nil) -> String? {
        var wanted = spec.trimmingCharacters(in: .whitespaces).lowercased()
        if wanted.hasSuffix(".app") { wanted = String(wanted.dropLast(4)) }
        guard !wanted.isEmpty else { return nil }
        let looksLikeBundleID = wanted.contains(".") && !wanted.contains(" ")
        let fileManager = FileManager.default
        for root in roots ?? defaultRoots() {
            guard let names = try? fileManager.contentsOfDirectory(atPath: root) else { continue }
            for name in names.sorted() where name.hasSuffix(".app") {
                let path = root + "/" + name
                if String(name.dropLast(4)).lowercased() == wanted { return path }
                if looksLikeBundleID,
                   let id = NSDictionary(contentsOfFile: path + "/Contents/Info.plist")?["CFBundleIdentifier"] as? String,
                   id.lowercased() == wanted {
                    return path
                }
            }
        }
        return nil
    }
}
