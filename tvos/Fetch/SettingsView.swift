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
                MediaServersSection()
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
