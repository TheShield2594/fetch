import FetchShared
import SwiftUI

/// Settings › Playback: the profile's skip, Up Next and post-play settings, their timings
/// included, as on the Android TV.
/// They live in the profile's settings on the website, so the Android TV and the phone hub see
/// each change too. Each change is saved at once; one that can't be saved is put back.
struct PlaybackSettingsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var choices = PlaybackChoices()
    @State private var loaded = false
    @State private var saveFailed = false
    /// Counts saves, so only the last one's answer puts the page back after a failure.
    @State private var saves = 0
    /// "Auto stream selection" and the player's controls and audio, synced as the switches above.
    @State private var autoPlay = AutoPlayChoices()
    @State private var controls = ControlsChoices()
    /// The Regex match pattern as typed, saved once it can run.
    @State private var regexDraft = ""
    @State private var regexInvalid = false
    /// Night mode and the speaker layout are this Apple TV's own, as they are each Android TV's.
    @AppStorage(MPVAudioOutput.nightModeKey) private var nightMode = false
    /// Auto Sync too (`AutoSyncRunner`).
    @AppStorage(AutoSyncRunner.enabledKey) private var autoSync = false
    @AppStorage(AutoSyncRunner.toleranceKey) private var autoSyncTolerance = 0
    @AppStorage(AutoSyncRunner.thoroughKey) private var autoSyncThorough = true
    @AppStorage(MPVAudioOutput.channelsKey) private var outputChannels = MPVAudioOutput.defaultChannels

    var body: some View {
        List {
            if store.isEssential { essentialSections } else { advancedSections }
        }
        .navigationTitle("Playback")
        .onAppear {
            guard !loaded else { return }
            choices = PlaybackChoices(store.kit.playbackSettings())
            autoPlay = AutoPlayChoices(store.kit.autoPlaySettings())
            regexDraft = autoPlay.regex
            controls = ControlsChoices(store.kit.playerControls())
            loaded = true
        }
        .alert("Couldn’t save. Try again.", isPresented: $saveFailed) {
            Button("OK") {}
        }
    }

    // MARK: Essential mode

    /// Essential mode's Playback basics, as the Android TV's: Manual or Best match, what plays next,
    /// and the languages. Anything set in Advanced stays as it is.
    @ViewBuilder
    private var essentialSections: some View {
        let mode = autoPlay.mode
        let other = mode != AutoPlayChoices.manualMode && mode != AutoPlayChoices.bestMode
        Section {
            Picker("Stream selection", selection: autoBind(\.mode)) {
                Text("Manual (choose stream)").tag(AutoPlayChoices.manualMode)
                Text("Best match").tag(AutoPlayChoices.bestMode)
                // Shown while it's the one in use, not to be picked again.
                if other {
                    Text(mode == AutoPlayChoices.firstMode ? tr("Auto-play first source") : tr("Auto-play regex match")).tag(mode)
                }
            }
        } header: {
            Text("Playback basics")
        } footer: {
            if other {
                Text("Set on the Advanced page. Pick another option to replace it.")
            } else {
                Text("Pick a source yourself, or start the best match automatically.")
            }
        }
        Section {
            Toggle("Auto-play next episode", isOn: bind(\.autoPlayNextEpisode))
        } footer: {
            Text("Continue to the next episode after a stream finishes.")
        }
        Section {
            Toggle("Post-play recommendations", isOn: bind(\.postPlay))
        } footer: {
            Text("Show recommendations near the end of movies and series.")
        }
        Section {
            // The kit gives Essential's rows: when they show, their language and the forced ones.
            NavigationLink("Subtitles") { SyncedSettingsView(page: "subtitles", title: "Subtitles") }
            preferredAudioPicker(title: "Audio language")
        } header: {
            Text("Subtitles and audio")
        }
    }

    @ViewBuilder
    private var advancedSections: some View {
        autoPlaySection
        Section {
            Toggle("Skip intro", isOn: bind(\.skipButton))
        } footer: {
            Text("Use introdb.app to detect intros and recaps.")
        }
        // This Apple TV's IntroDB server and key, under the skip settings as on the Android TV.
        Section {
            SkipMarkerSettingsLink()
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
        // Shown with auto-play off too, as on the Android TV: it also decides when the Up Next card appears.
        Section {
            Picker("Next episode threshold mode", selection: bind(\.thresholdByPercent)) {
                Text("Percentage").tag(true)
                Text("Minutes before end").tag(false)
            }
            if choices.thresholdByPercent {
                Picker("Threshold percentage", selection: bind(\.thresholdPercent)) {
                    ForEach(PlaybackChoices.thresholdPercentRange, id: \.self) { percent in
                        Text(verbatim: PlaybackChoices.format(percent) + "%").tag(percent)
                    }
                }
            } else {
                Picker("Threshold minutes", selection: bind(\.thresholdMinutes)) {
                    ForEach(PlaybackChoices.thresholdMinutesRange, id: \.self) { minutes in
                        Text(verbatim: PlaybackChoices.format(minutes) + " min").tag(minutes)
                    }
                }
            }
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                Text("When the Up Next card appears.")
                Text("Fallback when no outro timestamp exists.")
            }
        }
        Section {
            Toggle("Post-play recommendations", isOn: bind(\.postPlay))
            if choices.postPlay {
                Picker("Movie recommendation timing", selection: bind(\.postPlayMovieThresholdPercent)) {
                    ForEach(PlaybackChoices.movieThresholdRange, id: \.self) { percent in
                        Text(verbatim: "\(percent)%").tag(percent)
                    }
                }
            }
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                Text("Show recommendations near the end of movies and series.")
                Text("Choose when movie recommendations appear. Episodes follow the Next Episode Threshold setting.")
            }
        }
        Section {
            Toggle("Show the pick on the Play button", isOn: bind(\.bestMatchPreview))
            Toggle("Check what’s ready in the background", isOn: bind(\.readyCheck))
                .disabled(!choices.bestMatchPreview)
        } footer: {
            Text("Asks your stream addons about a title when you stay on it, so the Play button can name the file. The addons learn which title it is, and debrid services count the requests. Turn off to only ask after you press Play.")
        }
        controlsSection
        Section {
            NavigationLink("Player interface") { SyncedSettingsView(page: "player", title: "Player interface") }
            NavigationLink("Subtitles") { SyncedSettingsView(page: "subtitles", title: "Subtitles") }
            NavigationLink("Streams") { SyncedSettingsView(page: "streams", title: "Streams") }
            NavigationLink("Stream ranking") { RankingRulesView() }
        }
        autoSyncSection
        audioSection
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

    // MARK: Auto stream selection

    /// What Play does: show the sources, or start one by itself (the Android TV's direct auto-play).
    private var autoPlaySection: some View {
        Section {
            Picker("Auto stream selection", selection: autoBind(\.mode)) {
                Text("Manual (choose stream)").tag(AutoPlayChoices.manualMode)
                Text("Auto-play first source").tag(AutoPlayChoices.firstMode)
                Text("Best match").tag(AutoPlayChoices.bestMode)
                Text("Auto-play regex match").tag(AutoPlayChoices.regexMode)
            }
            if autoPlay.mode == AutoPlayChoices.bestMode {
                Toggle("Start without waiting for every addon", isOn: autoBind(\.startEarly))
            }
            if autoPlay.mode == AutoPlayChoices.regexMode {
                TextField("Regex pattern", text: $regexDraft, prompt: Text("No pattern set. Example: 4K|2160p|Remux"))
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .onSubmit { saveRegex(regexDraft) }
                Menu("Presets") {
                    ForEach(store.kit.autoPlayRegexPresets(), id: \.pattern) { preset in
                        Button(tr(preset.name)) {
                            regexDraft = preset.pattern
                            saveRegex(preset.pattern)
                        }
                    }
                }
            }
            if autoPlay.mode != AutoPlayChoices.manualMode {
                Picker("Stream selection timeout", selection: autoBind(\.timeoutSeconds)) {
                    ForEach(AutoPlayChoices.timeoutValues, id: \.self) { seconds in
                        Text(AutoPlayChoices.timeoutLabel(seconds)).tag(seconds)
                    }
                }
                NavigationLink {
                    AllowedAddonsView(names: store.kit.streamAddonNames(), selected: autoBind(\.selectedAddons))
                } label: {
                    HStack {
                        Text("Allowed addons")
                        Spacer()
                        Text(autoPlay.selectedAddons.isEmpty ? tr("All installed addons") : tr("%@ selected", String(autoPlay.selectedAddons.count)))
                            .foregroundStyle(.secondary)
                    }
                }
            }
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                switch autoPlay.mode {
                case AutoPlayChoices.manualMode: Text("Always show source list and let me choose.")
                case AutoPlayChoices.firstMode: Text("Play the first available source automatically.")
                case AutoPlayChoices.regexMode:
                    Text("Matches against stream name/title/description/addon/url. Example: 4K|2160p|Remux")
                    if regexInvalid {
                        Text("That pattern can’t be used. Check it, and leave out lookbehind, backreferences and any lookahead other than a leading “not these words” one.")
                            .foregroundStyle(.red)
                    }
                default:
                    Text("Ranks every result by quality, your rules and what this device can play, then starts the winner. Other sources stay one press away.")
                    if autoPlay.startEarly {
                        Text("Plays the best stream so far as soon as it reaches your preferred quality, and is cached when you prefer cached streams. A slower addon may have had a better one. Peer-to-peer torrents never start early.")
                    }
                }
                if autoPlay.mode != AutoPlayChoices.manualMode {
                    Text("Wait time for addons before selecting.")
                }
            }
        }
    }

    /// Saves a typed or picked pattern, once it is one Regex match can run.
    private func saveRegex(_ pattern: String) {
        let trimmed = pattern.trimmingCharacters(in: .whitespacesAndNewlines)
        regexInvalid = !trimmed.isEmpty && !store.kit.isUsableAutoPlayRegex(pattern: trimmed)
        guard !regexInvalid, trimmed != autoPlay.regex else { return }
        autoPlay.regex = trimmed
        saveAutoPlay()
    }

    private func autoBind<Value: Equatable>(_ path: WritableKeyPath<AutoPlayChoices, Value>) -> Binding<Value> {
        Binding(
            get: { autoPlay[keyPath: path] },
            set: { value in
                guard autoPlay[keyPath: path] != value else { return }
                autoPlay[keyPath: path] = value
                saveAutoPlay()
            }
        )
    }

    private func saveAutoPlay() {
        saves += 1
        let attempt = saves
        let wanted = autoPlay.summary
        Task {
            let saved = (try? await store.kit.saveAutoPlay(wanted)) ?? false
            guard attempt == saves else { return }
            autoPlay = AutoPlayChoices(store.kit.autoPlaySettings())
            if !saved { saveFailed = true }
        }
    }

    // MARK: The player's controls

    private var controlsSection: some View {
        Section {
            Picker("Skip back", selection: controlsBind(\.seekBackSeconds)) {
                ForEach(ControlsChoices.seekBackValues, id: \.self) { Text(tr("%@ s", String($0))).tag($0) }
            }
            Picker("Skip forward", selection: controlsBind(\.seekForwardSeconds)) {
                ForEach(ControlsChoices.seekForwardValues, id: \.self) { Text(tr("%@ s", String($0))).tag($0) }
            }
            Picker("Hide controls after", selection: controlsBind(\.controlsAutoHideSeconds)) {
                ForEach(ControlsChoices.autoHideValues, id: \.self) { Text(tr("%@ s", String($0))).tag($0) }
            }
            Picker("Keep the seek time up for", selection: controlsBind(\.seekFeedbackLingerMs)) {
                ForEach(ControlsChoices.lingerValues, id: \.self) { ms in
                    Text(tr("%@ s", PlaybackChoices.format(Float(ms) / 1000))).tag(ms)
                }
            }
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                Text("One press of the remote's arrows, its rewind and fast-forward keys, or the on-screen buttons.")
                Text("How long the player's controls stay on screen with no button pressed.")
                Text("How long the time bubble stays on screen after a seek lands.")
            }
        }
    }

    // MARK: Auto Sync

    private var autoSyncSection: some View {
        Section {
            Toggle("Auto Sync Subtitles", isOn: $autoSync)
            if autoSync {
                Picker("Auto Sync Tolerance", selection: $autoSyncTolerance) {
                    ForEach(AutoSyncs.shared.tolerancesMs.map(\.intValue), id: \.self) { ms in
                        Text(ms == 0 ? tr("Off") : tr("%@ ms", String(ms))).tag(ms)
                    }
                }
                Toggle("Thorough Auto Sync Search", isOn: $autoSyncThorough)
            }
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                Text("Match the selected addon subtitle to the timing of the subtitles embedded in the video.")
                if autoSync {
                    Text("Keep the original timing when the correction needed is this small or smaller.")
                    Text("Keep comparing other subtitles and embedded tracks for a closer match before syncing. When off, the first strong match is used sooner. Only confident matches are ever applied.")
                }
            }
        }
    }

    // MARK: Audio

    private func preferredAudioPicker(title: LocalizedStringKey) -> some View {
        Picker(title, selection: controlsBind(\.preferredAudioLanguage)) {
            Text("Device language").tag(ControlsChoices.audioDevice)
            Text("Default (media file)").tag(ControlsChoices.audioDefault)
            Text("Original language").tag(ControlsChoices.audioOriginal)
            ForEach(AudioLanguages.codes, id: \.self) { code in
                Text(AudioLanguages.name(code)).tag(code)
            }
        }
    }

    private var audioSection: some View {
        Section {
            preferredAudioPicker(title: "Preferred audio language")
            Picker("Secondary audio language", selection: controlsBind(\.secondaryAudioLanguage)) {
                Text("None").tag(String?.none)
                Text("Original language").tag(String?.some(ControlsChoices.audioOriginal))
                ForEach(AudioLanguages.codes, id: \.self) { code in
                    Text(AudioLanguages.name(code)).tag(String?.some(code))
                }
            }
            Toggle("Night mode", isOn: $nightMode)
            Picker("Number of channels", selection: $outputChannels) {
                ForEach(MPVAudioOutput.channelChoices, id: \.self) { Text(verbatim: $0).tag($0) }
            }
        } header: {
            Text("Audio")
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                if controls.preferredAudioLanguage == ControlsChoices.audioOriginal
                    || controls.secondaryAudioLanguage == ControlsChoices.audioOriginal {
                    Text("Requires TMDB enrichment to be enabled")
                }
                Text("Evens out loud and quiet scenes so dialogue stays clear and explosions stay down. Also in the player's Audio panel.")
                Text("Works in both players. With it on, an HLS stream plays in mpv: Apple’s player can’t compress its sound.")
                Text("Sets the speaker layout used for FFmpeg downmix.")
            }
        }
    }

    private func controlsBind<Value: Equatable>(_ path: WritableKeyPath<ControlsChoices, Value>) -> Binding<Value> {
        Binding(
            get: { controls[keyPath: path] },
            set: { value in
                guard controls[keyPath: path] != value else { return }
                controls[keyPath: path] = value
                saveControls()
            }
        )
    }

    private func saveControls() {
        saves += 1
        let attempt = saves
        let wanted = controls.summary
        Task {
            let saved = (try? await store.kit.saveControls(wanted)) ?? false
            guard attempt == saves else { return }
            controls = ControlsChoices(store.kit.playerControls())
            if !saved { saveFailed = true }
        }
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
    /// 97 to 100 and 0 to 3.5, in half steps, as the Android TV's sliders.
    static let thresholdPercentRange: [Float] = (194...200).map { Float($0) / 2 }
    static let thresholdMinutesRange: [Float] = (0...7).map { Float($0) / 2 }
    static let movieThresholdRange = Array(80...100)

    /// "99" or "98.5".
    static func format(_ value: Float) -> String {
        value == value.rounded() ? String(Int(value)) : String(format: "%.1f", value)
    }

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
    var thresholdByPercent = false
    var thresholdPercent: Float = 99
    var thresholdMinutes: Float = 2
    var postPlayMovieThresholdPercent = 96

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
        thresholdByPercent = summary.thresholdByPercent
        thresholdPercent = summary.thresholdPercent
        thresholdMinutes = summary.thresholdMinutes
        postPlayMovieThresholdPercent = Int(summary.postPlayMovieThresholdPercent)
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
            readyCheck: readyCheck,
            thresholdByPercent: thresholdByPercent,
            thresholdPercent: thresholdPercent,
            thresholdMinutes: thresholdMinutes,
            postPlayMovieThresholdPercent: Int32(postPlayMovieThresholdPercent)
        )
    }
}

/// "Auto stream selection" as Swift values, so a binding can change one at a time.
struct AutoPlayChoices: Equatable {
    /// The Android TV's stops: Instant, 1 to 10 s, then 15 to 30 s, and Unlimited.
    static let timeoutValues: [Int] = Array(0...10) + [15, 20, 25, 30, Int(Int32.max)]

    static func timeoutLabel(_ seconds: Int) -> String {
        if seconds == 0 { return tr("Instant") }
        if seconds == Int(Int32.max) { return tr("Unlimited") }
        return tr("%@ s", String(seconds))
    }

    /// The kit's names for the modes (`AutoPlaySettingsSummary.mode`).
    static let manualMode = "manual"
    static let firstMode = "first"
    static let bestMode = "best"
    static let regexMode = "regex"

    var mode = AutoPlayChoices.bestMode
    var regex = ""
    var selectedAddons: Set<String> = []
    var timeoutSeconds = 3
    var startEarly = false

    init() {}

    init(_ summary: AutoPlaySettingsSummary) {
        mode = summary.mode
        regex = summary.regex
        selectedAddons = Set(summary.selectedAddons)
        timeoutSeconds = Int(summary.timeoutSeconds)
        startEarly = summary.startEarly
    }

    var summary: AutoPlaySettingsSummary {
        AutoPlaySettingsSummary(
            mode: mode,
            regex: regex,
            selectedAddons: selectedAddons.sorted(),
            timeoutSeconds: Int32(clamping: timeoutSeconds),
            startEarly: startEarly
        )
    }
}

/// The player's controls and audio languages as Swift values.
struct ControlsChoices: Equatable {
    /// The Android TV's choices (`PlayerControlSettings`).
    static let seekBackValues = [5, 10, 15, 20, 30, 45, 60]
    static let seekForwardValues = [5, 10, 15, 20, 30, 45, 60, 90, 120]
    static let autoHideValues = [2, 3, 4, 5, 6, 8, 10, 15, 20, 30]
    static let lingerValues = [500, 1000, 1500, 2000, 3000, 5000]

    /// The kit's names for the special audio choices (`PlayerControlsSummary.preferredAudioLanguage`).
    static let audioDevice = "device"
    static let audioDefault = "default"
    static let audioOriginal = "original"

    var seekBackSeconds = 10
    var seekForwardSeconds = 30
    var controlsAutoHideSeconds = 4
    var seekFeedbackLingerMs = 1500
    var preferredAudioLanguage = "device"
    var secondaryAudioLanguage: String?

    init() {}

    init(_ summary: PlayerControlsSummary) {
        seekBackSeconds = Int(summary.seekBackSeconds)
        seekForwardSeconds = Int(summary.seekForwardSeconds)
        controlsAutoHideSeconds = Int(summary.controlsAutoHideSeconds)
        seekFeedbackLingerMs = Int(summary.seekFeedbackLingerMs)
        preferredAudioLanguage = summary.preferredAudioLanguage
        secondaryAudioLanguage = summary.secondaryAudioLanguage
    }

    var summary: PlayerControlsSummary {
        PlayerControlsSummary(
            seekBackSeconds: Int32(seekBackSeconds),
            seekForwardSeconds: Int32(seekForwardSeconds),
            controlsAutoHideSeconds: Int32(controlsAutoHideSeconds),
            seekFeedbackLingerMs: Int32(seekFeedbackLingerMs),
            preferredAudioLanguage: preferredAudioLanguage,
            secondaryAudioLanguage: secondaryAudioLanguage
        )
    }
}

/// The languages the Android TV offers for audio (`AVAILABLE_SUBTITLE_LANGUAGES`), named in the
/// Apple TV's own language.
enum AudioLanguages {
    static let codes = [
        "af", "sq", "am", "ar", "hy", "az", "eu", "be", "bn", "bs", "bg", "my", "ca", "zh", "zh-CN", "zh-TW",
        "hr", "cs", "da", "nl", "en", "et", "tl", "fi", "fr", "gl", "ka", "de", "el", "gu", "he", "hi", "hu",
        "is", "id", "ga", "it", "ja", "kn", "kk", "km", "ko", "lo", "lv", "lt", "mk", "ms", "ml", "mt", "mr",
        "mn", "ne", "no", "pa", "fa", "pl", "pt", "pt-br", "ro", "ru", "sr", "si", "sk", "sl", "es", "es-419",
        "sw", "sv", "ta", "te", "th", "tr", "uk", "ur", "uz", "vi", "cy", "zu", "en-AU", "en-CA", "en-GB",
    ]

    static func name(_ code: String) -> String {
        Locale.current.localizedString(forIdentifier: code.replacingOccurrences(of: "-", with: "_")) ?? code
    }
}

/// "Allowed addons": the stream addons Play may pick from; none ticked is every installed addon.
private struct AllowedAddonsView: View {
    let names: [String]
    @Binding var selected: Set<String>

    var body: some View {
        List {
            Section {
                Button {
                    selected = []
                } label: {
                    HStack {
                        Text("All installed addons")
                        Spacer()
                        if selected.isEmpty { Image(systemName: "checkmark") }
                    }
                }
                ForEach(names, id: \.self) { name in
                    Button {
                        if selected.contains(name) { selected.remove(name) } else { selected.insert(name) }
                    } label: {
                        HStack {
                            Text(verbatim: name)
                            Spacer()
                            if selected.contains(name) { Image(systemName: "checkmark") }
                        }
                    }
                }
            } footer: {
                Text("Auto-play starts as soon as these addons answer instead of waiting for every addon.")
            }
        }
        .navigationTitle("Allowed addons")
    }
}
