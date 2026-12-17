import Foundation

/// [text], the app's English, in the Apple TV's language: the Android TV app's translation where
/// it has the same English (tvos/scripts/make_strings.py writes them into Localization/ at build
/// time), else [text]. SwiftUI already does this for a literal in `Text("…")`, `Button("…")` and
/// the like; this is for English that reaches a view as a `String`, such as a row's title.
/// Not for content (titles, catalog and addon names), which stays as it came.
func tr(_ text: String) -> String {
    Bundle.main.localizedString(forKey: text, value: text, table: nil)
}
