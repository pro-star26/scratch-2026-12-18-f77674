import Foundation

/// Help text (SUITE-SPEC.md §8): one sentence of at most 140 characters, then "More" for the rest.
public enum HelpRule {
    public static let maxFirstSentence = 140

    /// The first sentence, and everything after it. A sentence ends at ". ", "? " or "! " (not inside `code`,
    /// and not after "e.g." or "i.e.").
    public static func split(_ text: String) -> (String, String) {
        let chars = Array(text)
        var inCode = false
        var i = 0
        while i < chars.count - 1 {
            if chars[i] == "`" { inCode.toggle() }
            if !inCode, ".?!".contains(chars[i]), chars[i + 1] == " ",
               !(i >= 3 && String(chars[(i - 3)...i]).lowercased().hasSuffix("e.g.")),
               !(i >= 3 && String(chars[(i - 3)...i]).lowercased().hasSuffix("i.e.")) {
                let head = String(chars[...i]).trimmingCharacters(in: .whitespaces)
                let tail = String(chars[(i + 1)...]).trimmingCharacters(in: .whitespaces)
                return (head, tail)
            }
            i += 1
        }
        return (text, "")
    }

    /// nil when the help is fine as shown with More; otherwise what is wrong.
    public static func problem(_ text: String) -> String? {
        let first = split(text).0
        return first.count > maxFirstSentence ? "first sentence is \(first.count) characters (at most \(maxFirstSentence))" : nil
    }
}
