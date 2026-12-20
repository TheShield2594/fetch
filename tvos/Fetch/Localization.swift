import Foundation

/// [text], the app's English, in the Apple TV's language: the Android TV app's translation where
/// it has the same English, else the one in tvos/strings (tvos/scripts/make_strings.py writes both
/// into Localization/ at build time), else [text]. SwiftUI already does this for a literal in `Text("…")`, `Button("…")` and
/// the like; this is for English that reaches a view as a `String`, such as a row's title.
/// Not for content (titles, catalog and addon names), which stays as it came.
func tr(_ text: String) -> String {
    Bundle.main.localizedString(forKey: text, value: text, table: nil)
}

/// [format] in the Apple TV's language with each `%@` filled by the next of [arguments], in order
/// (a translation that reorders them writes `%1$@`, `%2$@`). For English built from parts, such
/// as "Remove %@?", whose key SwiftUI's own lookup can't be relied on to match.
func tr(_ format: String, _ arguments: String...) -> String {
    String(format: tr(format), arguments: arguments.map { $0 as CVarArg })
}

/// [key] with [count] in it, in the plural form the Apple TV's language takes for it ("1 source",
/// "12 sources"). [key] is the English plural with `%ld` for the count, as the Android TV's
/// `<plurals>` say it ("other"); make_strings.py writes each language's forms in
/// Localizable.stringsdict and stops the build on a key the Android TV has no plural for.
func trCount(_ key: String, _ count: Int) -> String {
    String.localizedStringWithFormat(tr(key), count)
}
