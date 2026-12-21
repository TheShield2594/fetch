import FetchShared
import SwiftUI

/// The open profile, and the Fetch website this Apple TV syncs with.
struct SettingsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var pairing = false
    @State private var syncing = false
    @State private var confirmSignOut = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    NavigationLink {
                        SettingsSearchView()
                    } label: {
                        Label("Search", systemImage: "magnifyingglass")
                    }
                } footer: {
                    Text("Find a setting by name, then open the page that has it.")
                }
                Section("Profile") {
                    if let profile = store.currentProfile {
                        HStack(spacing: 30) {
                            ProfileAvatar(profile: profile, size: 80)
                            Text(profile.name).font(.title3)
                        }
                    }
                    if store.profiles.count > 1 {
                        Button("Switch profile") { store.switchProfile() }
                    }
                }
                Section {
                    if store.isPaired {
                        LabeledContent("Website", value: store.serverAddress ?? "")
                        LabeledContent("This Apple TV", value: store.pairedDeviceName ?? "")
                        Button(syncing ? tr("Syncing…") : tr("Sync now")) {
                            syncing = true
                            Task {
                                await store.syncAccount()
                                if store.phase == .ready {
                                    await store.refreshWatchState(force: true)
                                }
                                syncing = false
                            }
                        }
                        .disabled(syncing)
                        Button("Sign out", role: .destructive) { confirmSignOut = true }
                    } else {
                        Button("Sign in to your Fetch website") { pairing = true }
                    }
                    if let error = store.syncError {
                        Text(tr("Last sync failed: %@", error)).foregroundStyle(.secondary)
                    }
                } header: {
                    Text("Fetch website")
                } footer: {
                    Text(store.isPaired
                        ? tr("Profiles, addons, Home layout and watch progress follow your website. Continue Watching checks it every minute.")
                        : tr("Sign in to bring your profiles, addons, Home layout and watch progress from your Fetch website."))
                }
                if store.isPaired {
                    Section {
                        NavigationLink("Playback") { PlaybackSettingsView() }
                        NavigationLink("Layout") { SyncedSettingsView(page: "home", title: "Layout") }
                        NavigationLink("Details") { SyncedSettingsView(page: "details", title: "Details") }
                        NavigationLink("TMDB") { SyncedSettingsView(page: "tmdb", title: "TMDB") }
                        NavigationLink("Home rows") { HomeRowsView() }
                        NavigationLink("Home folders") { CollectionsEditorView(store: store) }
                    }
                }
                // Kept on this Apple TV, as on the Android TV; never synced.
                Section {
                    NavigationLink("Ambient Mode") { AmbientSettingsView() }
                    NavigationLink("Theme") { ThemeView() }
                    NavigationLink("App icon") { AppIconView() }
                    NavigationLink("Check everything") { CheckEverythingView() }
                } header: {
                    Text("This Apple TV")
                } footer: {
                    if store.isPaired {
                        Text("Check everything also has Get help, for someone you trust to fix things from the Fetch website.")
                    }
                }
                Section {
                    NavigationLink("Configure from phone") { PhoneSetupView() }
                } footer: {
                    Text("Add or remove this profile's addons, or back up and restore this Apple TV.")
                }
                HiddenTitlesSection()
                Section {
                    NavigationLink("Filter rows") { FilterRowsView() }
                } footer: {
                    Text("Build Home rows like \"unwatched sci-fi from my Jellyfin\"")
                }
                MediaServersSection()
                // Not offered to a kids profile or one with an age limit, as on the Android TV.
                if store.kit.liveTvAllowed() {
                    Section {
                        Toggle("Live TV", isOn: Binding(get: { store.liveTvEnabled }, set: store.setLiveTvEnabled))
                        if store.liveTvEnabled {
                            LiveTvGuideRows()
                        }
                    } footer: {
                        Text(store.kit.liveTvSources().isEmpty
                            ? tr("Shows as a tab once you add an addon with live TV channels.")
                            : tr("Shows a Live TV tab, with a guide to your addons' live channels."))
                    }
                }
                TrackerSection(tracker: .trakt)
                TrackerSection(tracker: .simkl)
                TrackerSection(tracker: .mdblist)
                TrackerSection(tracker: .anilist)
                TrackerSection(tracker: .mal)
                Section("About") {
                    LabeledContent("Version", value: AddonStore.appVersion)
                    NavigationLink("Open-source licenses") { LicensesView() }
                }
            }
            .alert("Sign out of your Fetch website?", isPresented: $confirmSignOut) {
                Button("Sign out", role: .destructive) { store.signOut() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Your profiles, addons and progress stay on this Apple TV but stop syncing.")
            }
            .fullScreenCover(isPresented: $pairing) {
                PairingView { Task { await store.didPair() } }
            }
        }
    }
}

/// The profile's "Not interested" titles and its Hide watched choice, as the Android TV's
/// Hidden titles setting: they follow the profile through the website.
private struct HiddenTitlesSection: View {
    @EnvironmentObject private var store: AddonStore

    var body: some View {
        let _ = store.hiddenVersion
        let titles = store.kit.hiddenTitles()
        Section {
            Toggle("Hide watched titles", isOn: Binding(get: { store.kit.hideWatched() }, set: store.setHideWatched))
            if titles.isEmpty {
                Text("Nothing hidden").foregroundStyle(.secondary)
            }
            // A movie and a series can share ids: the kind keeps their rows apart.
            ForEach(titles.map { ($0.type + " " + $0.ids.joined(separator: ","), $0) }, id: \.0) { _, title in
                Button {
                    store.restore(title)
                } label: {
                    HStack(spacing: 24) {
                        Text(verbatim: title.name)
                        Spacer()
                        Text(title.type == "movie" ? tr("Movie") : tr("Series")).foregroundStyle(.secondary)
                    }
                }
            }
        } header: {
            Text("Hidden titles")
        } footer: {
            Text(titles.isEmpty
                ? tr("Hold OK on a poster and choose Not interested to stop a title coming back")
                : tr("Select a title to bring it back"))
        }
    }
}
