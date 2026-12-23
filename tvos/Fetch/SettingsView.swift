import FetchShared
import SwiftUI

/// The open profile, and the Fetch website this Apple TV syncs with. A kids profile, or one with
/// an age limit, opens it with the main profile's PIN, as on the Android TV ([ParentGated]).
struct SettingsView: View {
    @EnvironmentObject private var store: AddonStore

    var body: some View {
        ParentGated(tab: .settings) {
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
                    ProfileSettingsSection()
                    WebsiteSection()
                    Section {
                        // Unpaired, its switches are kept on this Apple TV (with its skip markers, always its own).
                        NavigationLink("Playback") { PlaybackSettingsView() }
                        NavigationLink("Layout") { SyncedSettingsView(page: "home", title: "Layout") }
                        // Essential mode leaves the pages for tuning out (docs/essential-mode.md).
                        if !store.isEssential {
                            NavigationLink("Details") { SyncedSettingsView(page: "details", title: "Details") }
                        }
                        NavigationLink("TMDB") { SyncedSettingsView(page: "tmdb", title: "TMDB") }
                        NavigationLink("MDBList ratings") { SyncedSettingsView(page: "mdblist", title: "MDBList ratings") }
                        if !store.isEssential {
                            NavigationLink("Anime Skip") { SyncedSettingsView(page: "animeskip", title: "Anime Skip") }
                        }
                        if store.isPaired && !store.isEssential {
                            NavigationLink("Tracking") { SyncedSettingsView(page: "tracking", title: "Tracking") }
                            NavigationLink("Home rows") { HomeRowsView() }
                            NavigationLink("Home folders") { CollectionsEditorView(store: store) }
                        }
                    } footer: {
                        if !store.isPaired {
                            Text("Kept on this Apple TV. Once you sign in to your Fetch website, its settings are used instead.")
                        }
                    }
                    // Kept on this Apple TV, as on the Android TV; never synced.
                    Section {
                        NavigationLink("Ambient Mode") { AmbientSettingsView() }
                        NavigationLink("Theme") { ThemeView() }
                        NavigationLink("App icon") { AppIconView() }
                        NavigationLink("Check everything") { CheckEverythingView() }
                        NavigationLink("Advanced") { AdvancedSettingsView() }
                    } header: {
                        Text("This Apple TV")
                    } footer: {
                        if store.isPaired {
                            Text("Check everything also has Get help, for someone you trust to fix things from the Fetch website.")
                        }
                    }
                    Section {
                        NavigationLink("Configure from phone") { PhoneSetupView() }
                        NavigationLink("Import") { ImportView() }
                    } footer: {
                        Text("Add or remove this profile's addons, or back up and restore this Apple TV.")
                    }
                    HiddenTitlesSection()
                    if !store.isEssential {
                        Section {
                            NavigationLink("Filter rows") { FilterRowsView() }
                        } footer: {
                            Text("Build Home rows like \"unwatched sci-fi from my Jellyfin\"")
                        }
                    }
                    MediaServersSection()
                    LiveTvSettingsSection()
                    // The profile's YouTube sign-in and settings (YouTubeSettingsView.swift); not offered to
                    // a kids profile or one with an age limit, which get no YouTube tab.
                    if store.kit.youTubeAllowed() && !store.isEssential {
                        Section {
                            NavigationLink(destination: YouTubeSettingsView()) { Text(verbatim: "YouTube") }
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
            }
        }
    }
}

/// The open profile, and leaving it. Leaving a restricted profile needs the parent PIN.
struct ProfileSettingsSection: View {
    @EnvironmentObject private var store: AddonStore

    var body: some View {
        Section("Profile") {
            if let profile = store.currentProfile {
                HStack(spacing: 30) {
                    ProfileAvatar(profile: profile, size: 80)
                    Text(profile.name).font(.title3)
                }
            }
            if store.profiles.count > 1 {
                Button("Switch profile") { store.runGuarded { store.switchProfile() } }
            }
            if store.isPaired {
                NavigationLink("Manage profiles") { ManageProfilesView() }
            }
        }
    }
}

/// The Fetch website this Apple TV syncs with: signing in, syncing now and signing out.
struct WebsiteSection: View {
    @EnvironmentObject private var store: AddonStore
    @State private var pairing = false
    @State private var syncing = false
    @State private var confirmSignOut = false

    var body: some View {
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
        .alert("Sign out of your Fetch website?", isPresented: $confirmSignOut) {
            Button("Sign out", role: .destructive) { store.runGuarded { store.signOut() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your profiles, addons and progress stay on this Apple TV but stop syncing.")
        }
        .fullScreenCover(isPresented: $pairing) {
            PairingView { Task { await store.didPair() } }
        }
    }
}

/// Settings › Live TV: not offered to a kids profile or one with an age limit, as on the Android TV.
struct LiveTvSettingsSection: View {
    @EnvironmentObject private var store: AddonStore

    var body: some View {
        if store.kit.liveTvAllowed() {
            Section {
                Toggle("Live TV", isOn: Binding(get: { store.liveTvEnabled }, set: store.setLiveTvEnabled))
                if store.liveTvEnabled {
                    LiveTvChoiceRows()
                    LiveTvGuideRows()
                }
            } footer: {
                Text(store.kit.liveTvSources().isEmpty
                    ? tr("Shows as a tab once you add an addon with live TV channels.")
                    : tr("Shows a Live TV tab, with a guide to your addons' live channels."))
            }
        }
    }
}

/// The profile's "Not interested" titles and its Hide watched choice, as the Android TV's
/// Hidden titles setting: they follow the profile through the website.
struct HiddenTitlesSection: View {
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
