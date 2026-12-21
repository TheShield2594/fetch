import FetchShared
import SwiftUI

@MainActor
extension FetchKit {
    /// Sets the open profile's API key [name] (blank clears it); true once saved.
    func saveProviderKey(name: String, value: String) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.setProviderKey(name: name, value: value, completion: completion) }
        return saved.boolValue
    }

    /// Moves one of MDBList's ratings up (-1) or down (+1) in the profile's order; true once saved.
    func moveMdbListRatingAsync(provider: String, by offset: Int) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in
            self.moveMdbListRating(provider: provider, by: Int32(offset), completion: completion)
        }
        return saved.boolValue
    }
}

/// An API key typed on this Apple TV (TMDB, MDBList, Anime Skip), as the Android TV's key rows:
/// saved for the profile on the Fetch website when signed in to one, else kept here. Without
/// one, an Apple TV that isn't signed in has no TMDB features.
struct ProviderKeyRow: View {
    /// The key's name, one of `ProviderKeyNames`.
    let name: String
    let title: LocalizedStringKey
    let placeholder: LocalizedStringKey
    /// Called once a key is saved, so the page and the app read it again.
    var onSaved: () -> Void = {}

    @EnvironmentObject private var store: AddonStore
    @State private var draft = ""
    @State private var current: String?
    @State private var saving = false
    @State private var saveFailed = false

    var body: some View {
        Group {
            LabeledContent(title, value: current.map(Self.masked) ?? tr("Not set"))
            TextField(placeholder, text: $draft)
                .autocorrectionDisabled()
                .onSubmit { save(draft) }
                .disabled(saving)
            if current != nil {
                Button("Clear", role: .destructive) { save("") }
                    .disabled(saving)
            }
        }
        .onAppear { current = store.kit.providerKeyValue(name: name) }
        .alert("Couldn’t save. Try again.", isPresented: $saveFailed) {
            Button("OK") {}
        }
    }

    private func save(_ value: String) {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !(trimmed.isEmpty && current == nil) else { return }
        saving = true
        Task {
            let saved = (try? await store.kit.saveProviderKey(name: name, value: trimmed)) ?? false
            saving = false
            current = store.kit.providerKeyValue(name: name)
            if saved {
                draft = ""
                onSaved()
            } else {
                saveFailed = true
            }
        }
    }

    /// The key's last four characters, the rest hidden.
    static func masked(_ key: String) -> String {
        key.count <= 4 ? String(repeating: "•", count: key.count) : String(repeating: "•", count: 8) + key.suffix(4)
    }
}
