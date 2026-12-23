import FetchShared
import SwiftUI

/// A page of the profile's synced settings, as the Android TV's Layout, Details, TMDB, MDBList,
/// Anime Skip, Tracking and Playback pages have them: each change is saved to the Fetch website, and the
/// other apps follow it. Without a website the change is kept on this Apple TV (Tracking isn't
/// offered then), as the Android TV keeps its settings until it pairs.
struct SyncedSettingsView: View {
    /// The kit's page: "home", "details", "tmdb", "mdblist", "animeskip", "tracking", "player",
    /// "subtitles" or "streams".
    let page: String
    let title: LocalizedStringKey
    @EnvironmentObject private var store: AddonStore
    @State private var sections: [SyncedSettingSectionSummary] = []
    @State private var saving = false
    @State private var saveFailed = false

    var body: some View {
        List {
            keySection
            ForEach(sections, id: \.title) { section in
                Section {
                    ForEach(section.rows, id: \.key) { row in
                        rowView(row)
                            .disabled(saving || !row.available)
                    }
                } header: {
                    Text(verbatim: tr(section.title))
                } footer: {
                    if page == "mdblist" && section.title == "Ratings" {
                        Text("The first 3 ratings that are on and available show in the hero. Hold Select on a rating to move it up or down.")
                    }
                }
            }
            if page == "home" && !store.isEssential {
                Section {
                    NavigationLink("Hidden from Up Next") { HiddenNextUpView() }
                } footer: {
                    Text("Shows you removed from Continue Watching. Ones removed from this version on come back on their own when you watch more or a new episode airs; ones removed before need Restore.")
                }
            }
            if page == "tmdb", !store.isEssential, let first = sections.first?.rows.first, first.isToggle, !first.on {
                Text("Turn on TMDB above to change these settings.").foregroundStyle(.secondary)
            }
            if page == "mdblist", !store.isEssential, let first = sections.first?.rows.first, first.isToggle, !first.on {
                Text("Turn on MDBList above to change these settings.").foregroundStyle(.secondary)
            }
        }
        .navigationTitle(title)
        .onAppear(perform: reload)
        .alert("Couldn’t save. Try again.", isPresented: $saveFailed) {
            Button("OK") {}
        }
    }

    /// The page's API key, typed on this Apple TV, as the Android TV's key row.
    @ViewBuilder
    private var keySection: some View {
        switch page {
        case "tmdb":
            Section {
                ProviderKeyRow(name: ProviderKeyNames.shared.TMDB, title: "TMDB API key", placeholder: "Enter TMDB API key", onSaved: keySaved)
            } footer: {
                Text("Get a free API key at themoviedb.org/settings/api. Signed in to your Fetch website, the key is saved there for this profile.")
            }
        case "mdblist":
            Section {
                ProviderKeyRow(name: ProviderKeyNames.shared.MDBLIST, title: "API key", placeholder: "Enter MDBList API key", onSaved: keySaved)
            } footer: {
                Text("Use your MDBList account connected in Tracking, or enter a separate API key for ratings.")
            }
        case "animeskip":
            Section {
                ProviderKeyRow(name: ProviderKeyNames.shared.ANIME_SKIP, title: "Client ID", placeholder: "Enter Client ID", onSaved: keySaved)
            } footer: {
                Text("Create your own Client ID at anime-skip.com/account/settings")
            }
        default:
            EmptyView()
        }
    }

    @ViewBuilder
    private func rowView(_ row: SyncedSettingSummary) -> some View {
        if row.isToggle {
            let toggle = Toggle(isOn: Binding(get: { row.on }, set: { on in save { try await store.kit.setSynced(feature: row.feature, key: row.key, on: on) } })) {
                label(row)
            }
            if let provider = mdbListProvider(row) {
                toggle.contextMenu {
                    Button("Move up") { save { try await store.kit.moveMdbListRatingAsync(provider: provider, by: -1) } }
                    Button("Move down") { save { try await store.kit.moveMdbListRatingAsync(provider: provider, by: 1) } }
                }
            } else {
                toggle
            }
        } else {
            Picker(selection: Binding(get: { row.value }, set: { value in
                save { try await store.kit.setSynced(feature: row.feature, key: row.key, choice: value) }
            })) {
                ForEach(row.options, id: \.value) { option in
                    Text(verbatim: Self.name(option, unit: row.unit)).tag(option.value)
                }
            } label: {
                label(row)
            }
        }
    }

    /// A choice's name: the Android TV's label, or a language, time or percentage in the app's language.
    private static func name(_ option: SettingOptionSummary, unit: String?) -> String {
        guard option.label.isEmpty else { return tr(option.label) }
        switch unit {
        case "language": return AudioLanguages.name(option.value)
        case "seconds": return tr("%@ s", option.value)
        case "percent": return option.value + "%"
        case "hours":
            let formatter = DateComponentsFormatter()
            formatter.unitsStyle = .full
            formatter.allowedUnits = [.day, .hour]
            return formatter.string(from: (Double(option.value) ?? 0) * 3600) ?? option.value
        default: return option.value
        }
    }

    /// The rating provider a row on the MDBList page switches (`mdblist_show_<provider>`), not the hero's switch.
    private func mdbListProvider(_ row: SyncedSettingSummary) -> String? {
        guard page == "mdblist", row.key.hasPrefix("mdblist_show_"), row.key != "mdblist_show_on_hero" else { return nil }
        return String(row.key.dropFirst("mdblist_show_".count))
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

    /// A key changed: Home, Continue Watching and the title pages read it again.
    private func keySaved() {
        reload()
        store.refreshProgress()
    }

    /// Saves one change; Home and Continue Watching follow it at once (Continue Watching reads
    /// its source again after a Tracking change).
    private func save(_ change: @escaping () async throws -> Bool) {
        saving = true
        Task {
            let saved = (try? await change()) ?? false
            saving = false
            if saved {
                reload()
                store.refreshProgress()
                if page == "tracking" { await store.refreshWatchState(force: true) }
            } else {
                saveFailed = true
            }
        }
    }
}
