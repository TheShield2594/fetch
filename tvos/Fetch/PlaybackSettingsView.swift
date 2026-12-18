import FetchShared
import SwiftUI

/// Settings › Playback: the profile's skip, Up Next and post-play switches, as on the Android TV.
/// They live in the profile's settings on the website, so the Android TV and the phone hub see
/// each change too. Each change is saved at once; one that can't be saved is put back.
struct PlaybackSettingsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var choices = PlaybackChoices()
    @State private var loaded = false
    @State private var saveFailed = false
    /// Counts saves, so only the last one's answer puts the page back after a failure.
    @State private var saves = 0

    var body: some View {
        List {
            Section {
                Toggle("Skip intro", isOn: bind(\.skipButton))
            } footer: {
                Text("Use introdb.app to detect intros and recaps.")
            }
            Section {
                Toggle("Intro / Opening", isOn: bind(\.autoSkipIntro))
                Toggle("Recap", isOn: bind(\.autoSkipRecap))
                Toggle("Outro / Ending", isOn: bind(\.autoSkipOutro))
                Toggle("End Credits", isOn: bind(\.autoSkipMovieCredits))
            } header: {
                Text("Automatic skipping")
            } footer: {
                Text("Choose which segments skip automatically.")
            }
            Section {
                Toggle("Auto-play next episode", isOn: bind(\.autoPlayNextEpisode))
                Picker("Countdown", selection: bind(\.countdownSeconds)) {
                    ForEach(PlaybackChoices.countdownRange, id: \.self) { seconds in
                        Text(verbatim: "\(seconds)").tag(seconds)
                    }
                }
                .disabled(!choices.autoPlayNextEpisode)
                Toggle("Are You Still Watching?", isOn: bind(\.stillWatching))
                    .disabled(!choices.autoPlayNextEpisode)
                Picker("Episode Threshold", selection: bind(\.stillWatchingAfter)) {
                    ForEach(PlaybackChoices.stillWatchingRange, id: \.self) { episodes in
                        Text(verbatim: "\(episodes)").tag(episodes)
                    }
                }
                .disabled(!choices.autoPlayNextEpisode || !choices.stillWatching)
            } header: {
                Text("Up Next")
            } footer: {
                Text("Prompt after consecutive auto-played episodes.")
            }
            Section {
                Toggle("Post-play recommendations", isOn: bind(\.postPlay))
            } footer: {
                Text("Show recommendations near the end of movies and series.")
            }
            Section {
                Toggle("Show the pick on the Play button", isOn: bind(\.bestMatchPreview))
                Toggle("Check what’s ready in the background", isOn: bind(\.readyCheck))
                    .disabled(!choices.bestMatchPreview)
            } footer: {
                Text("Asks your stream addons about a title when you stay on it, so the Play button can name the file. The addons learn which title it is, and debrid services count the requests. Turn off to only ask after you press Play.")
            }
        }
        .navigationTitle("Playback")
        .onAppear {
            guard !loaded else { return }
            choices = PlaybackChoices(store.kit.playbackSettings())
            loaded = true
        }
        .alert("Couldn’t save. Try again.", isPresented: $saveFailed) {
            Button("OK") {}
        }
    }

    /// A switch on the page: changing it saves the page's choices.
    private func bind<Value: Equatable>(_ path: WritableKeyPath<PlaybackChoices, Value>) -> Binding<Value> {
        Binding(
            get: { choices[keyPath: path] },
            set: { value in
                guard choices[keyPath: path] != value else { return }
                choices[keyPath: path] = value
                save()
            }
        )
    }

    private func save() {
        saves += 1
        let attempt = saves
        let wanted = choices.summary
        Task {
            let saved = (try? await store.kit.savePlayback(wanted)) ?? false
            guard attempt == saves else { return }
            // What the kit holds now: the saved switches, or the last ones the website kept.
            choices = PlaybackChoices(store.kit.playbackSettings())
            if !saved { saveFailed = true }
        }
    }
}

/// The page's switches as Swift values, so a binding can change one at a time.
struct PlaybackChoices: Equatable {
    /// The Android TV's limits (`SyncedPlayerExtras`).
    static let countdownRange = Array(3...15)
    static let stillWatchingRange = Array(2...6)

    var skipButton = true
    var autoSkipIntro = false
    var autoSkipRecap = false
    var autoSkipOutro = false
    var autoSkipMovieCredits = false
    var autoPlayNextEpisode = true
    var countdownSeconds = 8
    var stillWatching = true
    var stillWatchingAfter = 3
    var postPlay = true
    var bestMatchPreview = true
    var readyCheck = true

    init() {}

    init(_ summary: PlaybackSettingsSummary) {
        skipButton = summary.skipButton
        autoSkipIntro = summary.autoSkipIntro
        autoSkipRecap = summary.autoSkipRecap
        autoSkipOutro = summary.autoSkipOutro
        autoSkipMovieCredits = summary.autoSkipMovieCredits
        autoPlayNextEpisode = summary.autoPlayNextEpisode
        countdownSeconds = Int(summary.countdownSeconds)
        stillWatching = summary.stillWatching
        stillWatchingAfter = Int(summary.stillWatchingAfter)
        postPlay = summary.postPlay
        bestMatchPreview = summary.bestMatchPreview
        readyCheck = summary.readyCheck
    }

    var summary: PlaybackSettingsSummary {
        PlaybackSettingsSummary(
            skipButton: skipButton,
            autoSkipIntro: autoSkipIntro,
            autoSkipRecap: autoSkipRecap,
            autoSkipOutro: autoSkipOutro,
            autoSkipMovieCredits: autoSkipMovieCredits,
            autoPlayNextEpisode: autoPlayNextEpisode,
            countdownSeconds: Int32(countdownSeconds),
            stillWatching: stillWatching,
            stillWatchingAfter: Int32(stillWatchingAfter),
            postPlay: postPlay,
            bestMatchPreview: bestMatchPreview,
            readyCheck: readyCheck
        )
    }
}
