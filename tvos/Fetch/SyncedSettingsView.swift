import FetchShared
import SwiftUI

/// A page of the profile's synced settings, as the Android TV's Layout, Details and TMDB pages
/// have them: each change is saved to the Fetch website, and the other apps follow it.
struct SyncedSettingsView: View {
    /// The kit's page: "home", "details" or "tmdb".
    let page: String
    let title: LocalizedStringKey
    @EnvironmentObject private var store: AddonStore
    @State private var sections: [SyncedSettingSectionSummary] = []
    @State private var saving = false
    @State private var saveFailed = false

    var body: some View {
        List {
            ForEach(sections, id: \.title) { section in
                Section {
                    ForEach(section.rows, id: \.key) { row in
                        rowView(row)
                            .disabled(saving || !row.available)
                    }
                } header: {
                    Text(verbatim: tr(section.title))
                }
            }
            if page == "tmdb", let first = sections.first?.rows.first, first.isToggle, !first.on {
                Text("Turn on TMDB above to change these settings.").foregroundStyle(.secondary)
            }
        }
        .navigationTitle(title)
        .onAppear(perform: reload)
        .alert("Couldn’t save. Try again.", isPresented: $saveFailed) {
            Button("OK") {}
        }
    }

    @ViewBuilder
    private func rowView(_ row: SyncedSettingSummary) -> some View {
        if row.isToggle {
            Toggle(isOn: Binding(get: { row.on }, set: { on in save { try await store.kit.setSynced(feature: row.feature, key: row.key, on: on) } })) {
                label(row)
            }
        } else {
            Picker(selection: Binding(get: { row.value }, set: { value in
                save { try await store.kit.setSynced(feature: row.feature, key: row.key, choice: value) }
            })) {
                ForEach(row.options, id: \.value) { option in
                    Text(verbatim: tr(option.label)).tag(option.value)
                }
            } label: {
                label(row)
            }
        }
    }

    private func label(_ row: SyncedSettingSummary) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(verbatim: tr(row.title))
            if let subtitle = row.subtitle {
                Text(verbatim: tr(subtitle)).font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private func reload() {
        sections = store.kit.syncedSettings(page: page)
    }

    /// Saves one change; Home and Continue Watching follow it at once.
    private func save(_ change: @escaping () async throws -> Bool) {
        saving = true
        Task {
            let saved = (try? await change()) ?? false
            saving = false
            if saved {
                reload()
                store.refreshProgress()
            } else {
                saveFailed = true
            }
        }
    }
}
