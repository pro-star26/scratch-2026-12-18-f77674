import Foundation

/// Works out an extension's ID and install address from the address of its store page, so nobody has to dig for them.
public enum ExtensionLookup {
    public enum Page: Equatable {
        /// addons.mozilla.org: the name in the page address, which the public API turns into an ID and a file.
        case firefox(slug: String)
        /// The Chrome Web Store: the ID is in the address already.
        case chrome(id: String, name: String?)
        /// The Edge Add-ons website (microsoftedge.microsoft.com): the ID is in the address too.
        case edge(id: String, name: String?)
    }

    public struct Found: Equatable {
        public var id: String
        public var name: String
        /// Empty for Chrome (the Web Store is used). For Edge it is the Edge Add-ons install address.
        public var source: String
        public init(id: String, name: String, source: String) { self.id = id; self.name = name; self.source = source }
    }

    public static func parse(_ text: String) -> Page? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed), let host = url.host?.lowercased(), url.scheme?.lowercased() == "https" else { return nil }
        let parts = url.pathComponents.filter { $0 != "/" }

        if host == "addons.mozilla.org" || host == "addons.allizom.org" {
            guard let index = parts.firstIndex(of: "addon"), parts.count > index + 1 else { return nil }
            let slug = parts[index + 1]
            return slug.isEmpty ? nil : .firefox(slug: slug)
        }
        if host == "chromewebstore.google.com" || host == "chrome.google.com" {
            guard let index = parts.firstIndex(of: "detail") else { return nil }
            let rest = Array(parts[(index + 1)...])
            guard let id = rest.last(where: { ChromiumPolicy.isChromiumID($0) }) else { return nil }
            let name = rest.count > 1 ? rest[0].replacingOccurrences(of: "-", with: " ") : nil
            return .chrome(id: id, name: name)
        }
        if host == "microsoftedge.microsoft.com" {
            guard let index = parts.firstIndex(of: "detail") else { return nil }
            let rest = Array(parts[(index + 1)...])
            guard let id = rest.last(where: { ChromiumPolicy.isChromiumID($0) }) else { return nil }
            let name = rest.count > 1 ? rest[0].replacingOccurrences(of: "-", with: " ") : nil
            return .edge(id: id, name: name)
        }
        return nil
    }

    public static func apiURL(slug: String) -> URL? {
        var components = URLComponents(string: "https://addons.mozilla.org/api/v5/addons/addon/")
        components?.path += slug.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed).map { $0 + "/" } ?? ""
        components?.queryItems = [URLQueryItem(name: "lang", value: "en-US")]
        return components?.url
    }

    /// Reads the answer of the AMO API. The install address is the "latest" one, so new versions are picked up.
    public static func parseAMO(_ data: Data, slug: String) -> Found? {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let guid = object["guid"] as? String, FirefoxPolicy.isValidID(guid) else { return nil }
        var name = slug
        if let text = object["name"] as? String {
            name = text
        } else if let names = object["name"] as? [String: Any] {
            name = (names["en-US"] as? String) ?? (names.values.compactMap { $0 as? String }.first ?? slug)
        }
        let resolvedSlug = (object["slug"] as? String) ?? slug
        let encoded = resolvedSlug.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? resolvedSlug
        return Found(id: guid, name: name, source: "https://addons.mozilla.org/firefox/downloads/latest/\(encoded)/latest.xpi")
    }
}
