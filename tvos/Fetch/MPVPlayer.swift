import AVKit
import Combine
import CoreMedia
import FetchShared
import Libmpv
import SwiftUI
import UIKit

/// Fetch's player for what Apple's can't open (MKV, AVI, WebM, most debrid links): libmpv
/// through MPVKit, drawing with Vulkan over MoltenVK into a Metal layer, decoding with
/// VideoToolbox where it can. The trial in #1543 decides whether it stays.
struct MPVPlayer: View {
    let url: URL
    let title: String
    let resume: ResumePoint
    /// Skip segments, Up Next and the sleep timer.
    @ObservedObject var extras: PlayerExtrasModel
    /// The addon's audio delay for this file, in milliseconds, on top of the device's own.
    var streamAudioDelayMs = 0
    let onProgress: (Int64, Int64) -> Void
    let onPlayback: (PlaybackEvent, Int64, Int64) -> Void
    let onFailure: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var sleepTimer = SleepTimer.shared
    @StateObject private var state = MPVState()
    @State private var controlsVisible = true
    @State private var hideTask: Task<Void, Never>?
    /// The audio and subtitle panel is open, with mpv's tracks (and a choice just made, until mpv's list shows it).
    @State private var tracks: [MPVTrack]?
    /// The Sources and Episodes panel is open (Up), as the Android TV's side panels.
    @State private var switching = false
    @FocusState private var focus: Focus?
    /// Scrubbing while paused: where playback will go on, until it is confirmed or cancelled.
    @State private var scrubTarget: Double?
    @State private var lastScrubAt = Date.distantPast
    @State private var scrubStreak = 0
    /// When a swipe last moved the scrub point: the move command the same swipe sends is skipped.
    @State private var lastSwipeAt = Date.distantPast
    /// A swipe's own left or right move command is still to come (tvOS sends one per swipe).
    @State private var swipeMoveOwed = false
    /// A frame at the scrub point, from a second mpv (not for live channels, HLS or DASH).
    @StateObject private var thumbnails = ScrubThumbnails()
    /// The subtitle style as changed in the panel during this video; the profile's until then.
    @State private var editedSubtitleStyle: SubtitleStyleSummary?
    /// The title and its details over the paused video (the profile's pause overlay).
    @State private var pauseOverlayShown = false
    @State private var pauseOverlayTask: Task<Void, Never>?
    /// The content advisory is up, as the video starts.
    @State private var parentalGuideShown = false
    /// The advisory has had its turn: it shows once.
    @State private var parentalGuideDone = false
    @State private var subtitleDelay = 0.0
    /// This Apple TV's audio delay for the sound system playing now, kept for every video, in milliseconds.
    @State private var deviceAudioDelayMs = AudioDelay.device
    @State private var speed = 1.0
    /// Addon subtitles already handed to mpv, by link: they show among the file's tracks from then on.
    @State private var addedAddonSubtitles: Set<String> = []
    /// Subtitles were chosen, automatically or by you: the automatic choice isn't made again.
    @State private var subtitlesChosen = false
    /// The addon subtitle last chosen, while it loads: shown when it arrives, unless something
    /// else was chosen meanwhile.
    @State private var wantedAddonSubtitle: String?
    /// An addon subtitle that couldn't be loaded, to say so in the panel.
    @State private var failedAddonSubtitle: String?
    /// The audio track was chosen by the profile's languages: not again for this file.
    @State private var audioChosen = false
    /// The language of the audio track chosen for the profile, until mpv's list shows it.
    @State private var chosenAudioLanguage: String?
    /// Night mode, this Apple TV's own (Settings › Playback, or the panel's switch).
    @AppStorage(MPVAudioOutput.nightModeKey) private var nightMode = false
    /// The volume boost, for what's being watched or kept (`AudioBoost`).
    @State private var boostDb = AudioBoost.db
    @State private var boostPersists = AudioBoost.persists
    /// Auto Sync for the addon subtitle showing, when it's on.
    @StateObject private var autoSync = AutoSyncRunner()
    /// The skip a press of Left or Right just made ("+0:30"), shown for the profile's
    /// "Keep the seek time up for".
    @State private var seekFeedback: String?
    @State private var seekFeedbackTask: Task<Void, Never>?
    /// Where the last skip lands and when it was made, for VoiceOver to say.
    @State private var lastSkipTarget = 0.0
    @State private var lastSkipAt = Date.distantPast
    /// What mpv says about the file playing, for the panel's Stream info, read as it opens.
    @State private var streamInfo: [MPVViewController.InfoRow] = []
    /// The sleep timer's custom lengths are listed.
    @State private var customSleepShown = false
    /// The aspect mode for this video ("Fit (Original)" until another is chosen), as the Android TV's.
    @State private var aspectMode = "ORIGINAL"
    /// "Prefer this next time?"'s choices are open (Up, as on the Android TV).
    @State private var preferChoosing = false
    /// Sync Line is open: Sync captures the moment a line is heard, then a line is picked.
    @State private var lineSync: LineSync?
    @State private var lineSyncTask: Task<Void, Never>?
    /// What Sync Line last set ("Sync applied: +1.700s"), shown for a moment.
    @State private var lineSyncNote: String?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// How a panel comes and goes: up from the bottom, or only a fade with Reduce Motion on.
    private var panelTransition: AnyTransition {
        reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity)
    }

    private enum Focus: Hashable {
        case player
        case track(String)
    }

    var body: some View {
        ZStack(alignment: .bottom) {
            MPVSurface(state: state, url: url, title: title, resume: resume,
                       audioDelayMs: AudioDelay.device + streamAudioDelayMs,
                       subtitleStyle: subtitleStyle, skipSilence: extras.display.skipSilence,
                       audio: MPVViewController.Audio(
                           languages: extras.audioLanguages,
                           channels: MPVAudioOutput.mpvChannels,
                           dynamics: NightModeAudio.isProcessing ? extras.audioDynamicsCommands(nightMode: nightMode, boostDb: boostDb) : []
                       ),
                       isLive: extras.isLive,
                       onProgress: onProgress, onPlayback: onPlayback, onFailure: onFailure) {
                // The end: the next episode, or close.
                if !extras.ended() { dismiss() }
            }
            .ignoresSafeArea()
            if !state.started && extras.display.loadingOverlay {
                // Until the first frame: the title's backdrop and logo (the profile's loading overlay).
                PlayerLoadingScreen(info: extras.info, fallbackTitle: title, status: loadingStatus)
                    .transition(.opacity)
            } else if state.buffering {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            if pauseOverlayShown, let info = extras.info {
                PauseInfoOverlay(info: info, showClock: extras.display.clock && !extras.isLive)
                    .transition(.opacity)
            } else if !panelOpen && (controlsVisible || state.paused) {
                controls
                    .transition(.opacity)
            }
            if let tracks {
                trackPanel(tracks)
                    .transition(panelTransition)
            }
            if switching {
                switchPanel
                    .transition(panelTransition)
            }
            if let lineSync {
                lineSyncPanel(lineSync)
                    .transition(panelTransition)
            }
        }
        .overlay(alignment: .bottomTrailing) {
            if !panelOpen && scrubTarget == nil {
                Group {
                    if let next = extras.next, let left = extras.stillWatching {
                        StillWatchingCard(episode: next, secondsLeft: left)
                    } else if let next = extras.upNext {
                        UpNextCard(episode: next, countdown: extras.countdown)
                    } else if extras.recommending, let first = extras.recommendations.first {
                        RecommendationCard(title: first)
                    } else if let skip = extras.skipButton {
                        SkipButtonView(button: skip)
                    } else if let suggestions = extras.preferSuggestions {
                        PreferNextTimeCard(suggestions: suggestions)
                    } else if let queued = queueCardItem {
                        QueueUpNextCard(item: queued)
                    }
                }
                .padding(.trailing, 80)
                // Above the controls while they show.
                .padding(.bottom, controlsVisible || state.paused ? 230 : 90)
                .transition(.opacity)
            }
        }
        .overlay(alignment: .topTrailing) {
            VStack(alignment: .trailing, spacing: 20) {
                // The time and when the video ends, while the controls show (the profile's clock).
                if showsClock {
                    PlayerClock(position: scrubTarget ?? state.position, duration: state.duration, speed: speed)
                        .transition(.opacity)
                }
                if let note = lineSyncNote ?? extras.note ?? ((controlsVisible || state.paused) && !pauseOverlayShown ? sleepTimer.status : nil) {
                    Text(note)
                        .padding(.horizontal, 24)
                        .padding(.vertical, 12)
                        .background(.regularMaterial, in: Capsule())
                        .transition(.opacity)
                }
            }
            .padding(60)
        }
        .overlay(alignment: .top) {
            if let seekFeedback {
                Text(seekFeedback)
                    .font(.title3.monospacedDigit().bold())
                    .padding(.horizontal, 28)
                    .padding(.vertical, 14)
                    .background(.regularMaterial, in: Capsule())
                    .padding(.top, 60)
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.2), value: seekFeedback)
        .overlay(alignment: .topLeading) {
            if parentalGuideShown && !extras.parentalLines.isEmpty {
                ParentalGuideView(lines: extras.parentalLines)
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.25), value: pauseOverlayShown)
        .animation(.easeInOut(duration: 0.25), value: parentalGuideShown)
        .animation(.easeInOut(duration: 0.3), value: state.started)
        .animation(.easeInOut(duration: 0.25), value: extras.skipButton)
        .animation(.easeInOut(duration: 0.25), value: extras.preferSuggestions == nil)
        .confirmationDialog(tr("Prefer this next time?"), isPresented: $preferChoosing, titleVisibility: .visible) {
            ForEach(Array((extras.preferSuggestions ?? []).enumerated()), id: \.offset) { index, suggestion in
                Button(PlayerExtrasModel.preferenceLabel(suggestion)) { extras.preferNextTime(index) }
            }
            Button(tr("Not now"), role: .cancel) { extras.dismissPreferNextTime() }
        }
        .onChange(of: preferChoosing) { _, open in
            if !open { focus = .player }
        }
        .animation(.easeInOut(duration: 0.25), value: extras.upNext?.id)
        .animation(.easeInOut(duration: 0.25), value: extras.stillWatching == nil)
        .animation(.easeInOut(duration: 0.25), value: extras.recommending)
        .animation(.easeInOut(duration: 0.25), value: queueCardItem?.videoId)
        .background(Color.black)
        .focusable(!panelOpen)
        .focused($focus, equals: .player)
        .modifier(voiceOver)
        .onPlayPauseCommand {
            hidePauseOverlay()
            playOrConfirm()
        }
        .onMoveCommand { direction in
            guard !panelOpen else { return }
            if hidePauseOverlay() {
                poke()
                return
            }
            // A swipe has moved the scrub point by its length already: skip the one move command
            // it brings, not a click that follows it.
            if state.paused, direction == .left || direction == .right, takeSwipeMove() { return }
            switch direction {
            // Paused, left and right scrub (further the faster they come); playing, they skip.
            // A Live TV channel that is playing changes channel instead, as Channel Down and Up do on the Android TV.
            case .left where !state.paused && extras.zap != nil: extras.zap?(-1)
            case .right where !state.paused && extras.zap != nil: extras.zap?(1)
            case .left: state.paused ? scrub(forward: false) : skip(by: -Double(extras.controls.seekBackSeconds))
            case .right: state.paused ? scrub(forward: true) : skip(by: Double(extras.controls.seekForwardSeconds))
            case .down:
                scrubTarget = nil
                openTracks()
            case .up where scrubTarget == nil && preferPromptShown:
                preferChoosing = true
            case .up:
                scrubTarget = nil
                openSwitcher()
            default: break
            }
            poke()
        }
        .onTapGesture {
            guard !panelOpen else { return }
            if hidePauseOverlay() {
                poke()
                return
            }
            // Select presses what's on screen: Up Next, then Skip; otherwise play and pause.
            if extras.stillWatching != nil {
                extras.keepWatching()
            } else if scrubTarget == nil, extras.upNext != nil {
                extras.playNextNow()
            } else if scrubTarget == nil, extras.recommending {
                extras.openRecommendations()
            } else if scrubTarget == nil, extras.skipButton != nil {
                extras.skip()
            } else {
                playOrConfirm()
            }
        }
        .onExitCommand {
            if hidePauseOverlay() {
                poke()
            } else if lineSync != nil {
                closeLineSync()
            } else if tracks != nil {
                closeTracks()
            } else if switching {
                closeSwitcher()
            } else if extras.stillWatching != nil {
                extras.stopWatching()
            } else if scrubTarget != nil {
                scrubTarget = nil
            } else if extras.upNext != nil {
                extras.dismissUpNext()
            } else if extras.recommending {
                extras.dismissRecommendations()
            } else if extras.skipButton != nil {
                extras.dismissSkip()
            } else if extras.preferSuggestions != nil {
                extras.dismissPreferNextTime()
            } else {
                dismiss()
            }
        }
        .onAppear {
            focus = .player
            // Asked early, so it's there when the video starts.
            extras.loadParentalGuide()
            extras.seek = { [state] seconds in state.seek(to: seconds) }
            state.onSwipe = { fraction in swipe(by: fraction) }
            poke()
        }
        .onDisappear {
            seekFeedbackTask?.cancel()
            state.onSwipe = nil
            thumbnails.close()
            pauseOverlayTask?.cancel()
            autoSync.close()
        }
        .onChange(of: scrubTarget) { _, target in
            // The profile's "Seek thumbnails" turns them off.
            guard let target, extras.display.seekThumbnails, ScrubThumbnails.supports(url, live: extras.isLive) else { return }
            thumbnails.request(target, of: url)
        }
        .onChange(of: state.chapters, initial: true) { _, chapters in extras.useChapters(chapters) }
        // Another sound system (headphones connected, AirPlay chosen) brings its own audio delay.
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification).receive(on: DispatchQueue.main)) { _ in
            let delay = AudioDelay.device
            guard delay != deviceAudioDelayMs else { return }
            deviceAudioDelayMs = delay
            state.controller?.setAudioDelay(ms: delay + streamAudioDelayMs)
        }
        .onChange(of: state.position) { _, position in
            extras.update(position: position, duration: state.duration, controlsVisible: controlsVisible || state.paused)
        }
        // The list arrives once the file is open, and changes as tracks are picked: the open panel follows.
        .onChange(of: state.tracks) { _, latest in
            if tracks != nil { tracks = latest }
            followAutoSync(latest)
        }
        // Subtitles in the profile's language, once the file's tracks are known; an addon still
        // answering can have them, so the choice may wait for it.
        .onChange(of: state.tracksLoaded) { _, _ in
            chooseAudio()
            chooseSubtitles()
        }
        .onChange(of: extras.addonSubtitlesLoaded) { _, _ in chooseSubtitles() }
        .onChange(of: state.lastSubtitleLoad) { _, load in
            if let load { subtitleLoaded(load) }
        }
        .onChange(of: state.started) { _, started in
            showParentalGuide()
            if started { extras.liveStarted?() }
        }
        .onChange(of: extras.parentalLines.count) { _, _ in showParentalGuide() }
        .onChange(of: state.paused) { _, paused in
            if paused { schedulePauseOverlay() } else { hidePauseOverlay() }
        }
        // A panel or a scrub held the overlay back: once it's done, the wait starts again.
        .onChange(of: panelOpen) { _, open in
            if !open, state.paused, !pauseOverlayShown { schedulePauseOverlay() }
        }
        .onChange(of: scrubTarget == nil) { _, done in
            if done, state.paused, !pauseOverlayShown { schedulePauseOverlay() }
        }
    }

    // MARK: - VoiceOver

    private var voiceOver: PlayerVoiceOver {
        PlayerVoiceOver(title: title, value: spokenState, hint: spokenHint, panelOpen: panelOpen,
                        prompt: spokenPrompt, note: lineSyncNote ?? extras.note, scrubTarget: scrubTarget)
    }

    /// "Paused, 12 minutes": in whole minutes, so it doesn't change every second. A channel has no place in it.
    private var spokenState: String {
        guard state.started else { return tr("Starting stream…") }
        var parts: [String] = []
        // For VoiceOver turned on, or moved here, after the card was announced.
        if let spokenPrompt { parts.append(spokenPrompt.text) }
        if state.paused { parts.append(tr("Paused")) }
        if let scrubTarget {
            parts.append(PlayerSpeech.time(scrubTarget, exact: true))
        } else if !extras.isLive {
            parts.append(PlayerSpeech.time(state.position, exact: false))
        }
        return parts.joined(separator: ", ")
    }

    private var spokenHint: String {
        // Any button only takes the overlay away.
        if pauseOverlayShown { return "" }
        if scrubTarget != nil { return tr("Play to go there · Menu to stay") }
        return spokenPrompt?.hint ?? tr("Select to play or pause. Press Down for audio and subtitles, Up for sources.")
    }

    /// The card on screen that the remote answers, in the order they're drawn.
    private var spokenPrompt: PlayerSpeech.Prompt? {
        guard !panelOpen, scrubTarget == nil else { return nil }
        if let next = extras.next, let left = extras.stillWatching {
            return PlayerSpeech.Prompt(text: tr("Are you still watching?") + " " + Self.spoken(next),
                                       hint: tr("Select to play · Menu to stop"),
                                       countdown: tr("Stopping in %@", String(left)))
        }
        if let next = extras.upNext {
            return PlayerSpeech.Prompt(text: tr("Up Next") + ". " + Self.spoken(next),
                                       hint: tr("Select to play now · Menu to keep watching"),
                                       countdown: extras.countdown.map { tr("Next episode in %@", String($0)) })
        }
        if extras.recommending, let first = extras.recommendations.first {
            return PlayerSpeech.Prompt(text: tr("Watch next: %@", first.name), hint: tr("Select for more · Menu to keep watching"))
        }
        if let skip = extras.skipButton {
            return PlayerSpeech.Prompt(text: tr(skip.label), hint: tr("Select to skip"))
        }
        if let suggestions = extras.preferSuggestions {
            let names = suggestions.map(PlayerExtrasModel.preferenceLabel).joined(separator: ", ")
            return PlayerSpeech.Prompt(text: tr("Prefer this next time?") + " " + names, hint: tr("Press Up to choose"))
        }
        return nil
    }

    private static func spoken(_ episode: EpisodeSummary) -> String {
        "S\(episode.season) E\(episode.episode), \(episode.title)"
    }

    // MARK: - Over the video: clock, pause overlay, advisory, loading

    /// The clock shows with the controls, not for a channel, nor over the pause overlay or a panel.
    private var showsClock: Bool {
        extras.display.clock && !extras.isLive && state.started && !panelOpen && !pauseOverlayShown
            && (controlsVisible || state.paused)
    }

    /// What the loading screen says the player is doing, when the profile shows it.
    private var loadingStatus: String? {
        guard extras.display.loadingStatus else { return nil }
        return state.tracksLoaded ? tr("Starting stream…") : tr("Preparing stream…")
    }

    /// A while after pausing (the profile's delay), the title's details cover the video, as on
    /// the Android TV: only once the video has started, and not while scrubbing or in a panel.
    private func schedulePauseOverlay() {
        pauseOverlayTask?.cancel()
        guard extras.display.pauseOverlay, extras.info != nil, state.started else { return }
        let delay = UInt64(max(extras.display.pauseOverlayDelaySeconds, 1)) * 1_000_000_000
        pauseOverlayTask = Task {
            try? await Task.sleep(nanoseconds: delay)
            guard !Task.isCancelled, state.paused, scrubTarget == nil, !panelOpen else { return }
            pauseOverlayShown = true
        }
    }

    /// Takes the pause overlay away (any button does); true when it was up.
    @discardableResult
    private func hidePauseOverlay() -> Bool {
        pauseOverlayTask?.cancel()
        guard pauseOverlayShown else { return false }
        pauseOverlayShown = false
        // Still paused: it comes back after the same wait.
        if state.paused { schedulePauseOverlay() }
        return true
    }

    /// The advisory, once, for a few seconds as the video starts (when it's known by then, or as
    /// soon as it arrives while the video plays).
    private func showParentalGuide() {
        guard !parentalGuideDone, state.started, !extras.parentalLines.isEmpty else { return }
        parentalGuideDone = true
        parentalGuideShown = true
        PlayerSpeech.announce(extras.parentalLines.map { tr($0.label) + ", " + tr($0.severity) }.joined(separator: ". "))
        Task {
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            parentalGuideShown = false
        }
    }

    // MARK: - Audio and subtitles

    private func openTracks() {
        let all = state.tracks
        withAnimation { tracks = all }
        state.controller?.readStreamInfo { streamInfo = $0 }
        let selected = all.first { $0.kind == .audio && $0.selected } ?? all.first
        DispatchQueue.main.async { focus = .track(selected?.key ?? MPVTrack.subtitlesOffKey) }
    }

    /// Whether a panel covers the video and has the remote.
    private var panelOpen: Bool { tracks != nil || switching || lineSync != nil }

    /// "Prefer this next time?" is the card on screen: nothing else that Select or Menu answers shows.
    private var preferPromptShown: Bool {
        extras.preferSuggestions != nil && extras.stillWatching == nil && extras.upNext == nil
            && !extras.recommending && extras.skipButton == nil
    }

    /// Up: the other sources of this video, and the show's episodes.
    /// The queue's next entry, while the controls show and no other card is up (the Android TV's
    /// "Up next in queue" card over the scrubber); Up opens the queue on it.
    private var queueCardItem: QueueSummary? {
        guard controlsVisible || state.paused, extras.stillWatching == nil, extras.upNext == nil,
              !extras.recommending, extras.skipButton == nil else { return nil }
        return extras.queue.first
    }

    private func openSwitcher() {
        let queued = queueCardItem
        extras.loadSources()
        extras.loadQueue()
        withAnimation { switching = true }
        let first = queued.map { Self.queueKey($0.videoId) }
            ?? (extras.tuneTo != nil ? Self.channelKey(0) : extras.seasons.isEmpty ? Self.sourceKey(0) : "episode:\(extras.videoId)")
        DispatchQueue.main.async { focus = .track(first) }
    }

    /// A queue row's focus key.
    private static func queueKey(_ id: String) -> String { "queue:\(id)" }
    /// Undo's (0) and Clear all's (1) focus keys.
    private static func queueActionKey(_ action: Int) -> String { "queue-action:\(action)" }

    /// The source chips' focus keys: Refresh (0), All (1), then each addon.
    private static func chipKey(_ index: Int) -> String { "source-chip:\(index)" }

    /// A source row's focus key.
    private static func sourceKey(_ index: Int) -> String { "source:\(index)" }

    /// A channel row's focus key: Last channel first, then the channels.
    private static func channelKey(_ index: Int) -> String { "channel:\(index)" }

    private func closeSwitcher() {
        withAnimation { switching = false }
        DispatchQueue.main.async { focus = .player }
    }

    /// The Sources column (this video's sources, best first, the playing one ticked; choosing
    /// another plays it from here) and, for a show, the Episodes column (its seasons in turn;
    /// choosing one starts it as Up Next would).
    private var switchPanel: some View {
        HStack(alignment: .top, spacing: 60) {
            if !extras.seasons.isEmpty {
                episodeColumn
            }
            // A live channel's own sources aren't asked for again: its panel changes channel instead.
            if let tuneTo = extras.tuneTo {
                channelColumn(tuneTo)
            } else {
                sourceColumn
            }
            if !extras.queue.isEmpty || !extras.removedFromQueue.isEmpty {
                queueColumn
            }
        }
        .frame(maxHeight: 620)
        .padding(.horizontal, 80)
        .padding(.vertical, 40)
        .background(.ultraThinMaterial)
        // A movie's panel has only sources, which come in after it opens: the first takes focus.
        .onChange(of: extras.sources.isEmpty) { _, empty in
            if !empty, extras.seasons.isEmpty, focus == nil || focus == .player {
                focus = .track(Self.sourceKey(0))
            }
        }
    }

    /// Live TV: Last channel, then the channels from the one playing on.
    private func channelColumn(_ tuneTo: @escaping (LiveChannelSummary) -> Void) -> some View {
        let first = extras.lastChannel == nil ? 0 : 1
        return VStack(alignment: .leading, spacing: 12) {
            Text("Channels").font(.headline).foregroundStyle(.secondary)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 8) {
                    if let last = extras.lastChannel {
                        Button { tuneTo(last) } label: {
                            Label(tr("Last channel") + " · " + last.name, systemImage: "arrow.uturn.backward")
                                .lineLimit(1)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .focused($focus, equals: .track(Self.channelKey(0)))
                    }
                    ForEach(Array(extras.channels.enumerated()), id: \.element.key) { index, channel in
                        PanelRow(on: index == 0) {
                            if index == 0 { closeSwitcher() } else { tuneTo(channel) }
                        } content: {
                            Text(verbatim: extras.channelLabel(channel)).lineLimit(1)
                        }
                        .focused($focus, equals: .track(Self.channelKey(index + first)))
                    }
                }
                .padding(.vertical, 8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var episodeColumn: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Episodes").font(.headline).foregroundStyle(.secondary)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 8) {
                    ForEach(extras.seasons, id: \.number) { season in
                        Text(season.name).font(.subheadline.bold()).foregroundStyle(.secondary).padding(.top, 8)
                        ForEach(season.episodes, id: \.id) { episode in
                            episodeButton(episode)
                        }
                    }
                }
                .padding(.vertical, 8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func episodeButton(_ episode: EpisodeSummary) -> some View {
        let playing = episode.id == extras.videoId
        return PanelRow(on: playing) {
            if playing {
                closeSwitcher()
            } else {
                extras.chooseEpisode(episode)
            }
        } content: {
            Text(verbatim: "\(episode.episode). \(episode.title)").lineLimit(1)
            Spacer(minLength: 0)
            if episode.watched {
                Image(systemName: "checkmark.circle.fill").foregroundStyle(.secondary)
                    .accessibilityLabel(Text("Watched"))
            }
        }
        .focused($focus, equals: .track("episode:\(episode.id)"))
    }

    /// The profile's play queue: Select plays an entry; holding Select moves or removes it.
    private var queueColumn: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Queue").font(.headline).foregroundStyle(.secondary)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 8) {
                    if !extras.removedFromQueue.isEmpty {
                        Button("Undo") { extras.undoQueueRemoval() }
                            .focused($focus, equals: .track(Self.queueActionKey(0)))
                    }
                    ForEach(Array(extras.queue.enumerated()), id: \.element.videoId) { index, item in
                        queueButton(item, index: index)
                    }
                    if extras.queue.count > 1 {
                        Button("Clear all", role: .destructive) { extras.clearQueue() }
                            .focused($focus, equals: .track(Self.queueActionKey(1)))
                    }
                }
                .padding(.vertical, 8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func queueButton(_ item: QueueSummary, index: Int) -> some View {
        Button {
            extras.chooseQueued(item)
        } label: {
            VStack(alignment: .leading, spacing: 4) {
                Text(verbatim: item.name).lineLimit(1)
                if let subtitle = item.subtitle {
                    Text(verbatim: subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .focused($focus, equals: .track(Self.queueKey(item.videoId)))
        .contextMenu {
            if index > 0 {
                Button("Move up") { extras.moveQueued(item, up: true) }
            }
            if index < extras.queue.count - 1 {
                Button("Move down") { extras.moveQueued(item, up: false) }
            }
            Button("Remove", role: .destructive) { extras.removeQueued(item) }
        }
    }

    private var sourceColumn: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Sources").font(.headline).foregroundStyle(.secondary)
            sourceChips
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 8) {
                    ForEach(Array(extras.shownSources.enumerated()), id: \.offset) { index, ranked in
                        sourceButton(ranked.source, index: index)
                    }
                    if !extras.sourcesLoaded {
                        ProgressView().padding(.top, 8)
                    } else if let addon = extras.sourceFilter, extras.shownSources.isEmpty {
                        Text(verbatim: addon + " · " + tr("No sources found"))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    // The addons that gave nothing to play, and why, as the Android TV's chips say.
                    if !extras.sourceNotes.isEmpty {
                        Text(verbatim: extras.sourceNotes.map { "\($0.name) · \(tr($0.status))" }.joined(separator: "   "))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .padding(.top, 8)
                    }
                }
                .padding(.vertical, 8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// Refresh, All, then a chip per addon with how it answered: one shows that addon's sources
    /// alone (the Android TV's chip row over its Sources panel).
    private var sourceChips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 12) {
                Button {
                    extras.refreshSources()
                } label: {
                    Label("Refresh", systemImage: "arrow.clockwise")
                }
                .disabled(!extras.sourcesLoaded)
                .focused($focus, equals: .track(Self.chipKey(0)))
                chipButton(tr("All"), selected: extras.sourceFilter == nil, key: Self.chipKey(1)) {
                    extras.sourceFilter = nil
                }
                ForEach(Array(extras.sourceAddons.enumerated()), id: \.element) { index, name in
                    let status = extras.sourceStatuses.first { $0.name == name }?.status ?? ""
                    chipButton(status.isEmpty ? name : name + " · " + tr(status),
                               selected: extras.sourceFilter == name,
                               key: Self.chipKey(index + 2)) {
                        extras.sourceFilter = extras.sourceFilter == name ? nil : name
                    }
                }
            }
            .padding(.vertical, 12)
            .padding(.horizontal, 4)
        }
        .font(.caption)
    }

    private func chipButton(_ title: String, selected: Bool, key: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Tick(shown: selected)
                Text(verbatim: title).lineLimit(1)
            }
        }
        .chosen(selected)
        .focused($focus, equals: .track(key))
    }

    private func sourceButton(_ source: StreamSummary, index: Int) -> some View {
        let playing = source.url == url.absoluteString
        return PanelRow(on: playing, alignment: .top) {
            if playing {
                closeSwitcher()
            } else {
                extras.chooseSource(source, at: state.position)
            }
        } content: {
            VStack(alignment: .leading, spacing: 4) {
                Text(verbatim: source.addonName + " · " + source.name).lineLimit(1)
                let chips = source.chips.prefix(5).joined(separator: " · ")
                if !chips.isEmpty {
                    Text(verbatim: chips).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
            }
        }
        .focused($focus, equals: .track(Self.sourceKey(index)))
    }

    private func closeTracks() {
        withAnimation { tracks = nil }
        DispatchQueue.main.async { focus = .player }
    }

    /// The Down panel. Its columns share the screen's width while each has room for a track's name;
    /// with more of them (chapters, Stream info) they keep that width and the panel scrolls sideways.
    private func trackPanel(_ tracks: [MPVTrack]) -> some View {
        GeometryReader { screen in
            ScrollView(.horizontal, showsIndicators: false) {
                trackColumns(tracks, width: panelColumnWidth(in: screen.size.width))
                    .padding(.horizontal, Self.panelMargin)
            }
            // The focused button's lift isn't cut at the panel's edge.
            .scrollClipDisabled()
        }
        .frame(height: 520)
        .padding(.vertical, 40)
        .background(.ultraThinMaterial)
    }

    private static let panelMargin: CGFloat = 80
    private static let panelGap: CGFloat = 60

    private func panelColumnWidth(in screenWidth: CGFloat) -> CGFloat {
        let columns = CGFloat(4 + (state.chapters.isEmpty ? 0 : 1) + (streamInfo.isEmpty ? 0 : 1))
        return max((screenWidth - 2 * Self.panelMargin - Self.panelGap * (columns - 1)) / columns, 355)
    }

    private func trackColumns(_ tracks: [MPVTrack], width: CGFloat) -> some View {
        let audio = tracks.filter { $0.kind == .audio }
        let subtitles = tracks.filter { $0.kind == .subtitle }
        return HStack(alignment: .top, spacing: Self.panelGap) {
            VStack(alignment: .leading, spacing: 12) {
                trackColumn("Audio", tracks: audio, empty: state.tracksLoaded ? "No audio tracks" : "Loading tracks…")
                audioDelayControls
                // Night mode, as in the Android TV's Audio panel; kept for every video.
                Button {
                    nightMode.toggle()
                    applyDynamics()
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(nightMode ? "Night mode: ON" : "Night mode: OFF")
                        Text("Quieter loud scenes, clearer dialogue").font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .focused($focus, equals: .track("audio:night"))
                boostControls
            }
            .frame(width: width, alignment: .leading)
            VStack(alignment: .leading, spacing: 12) {
                Text("Subtitles").font(.headline).foregroundStyle(.secondary)
                ScrollView {
                    VStack(alignment: .leading, spacing: 8) {
                        trackButton(label: tr("Off"), selected: !subtitles.contains { $0.selected }, key: MPVTrack.subtitlesOffKey) {
                            subtitlesChosen = true
                            extras.rememberSubtitlesOff()
                            wantedAddonSubtitle = nil
                            state.controller?.selectSubtitles(nil)
                        }
                        ForEach(subtitles, id: \.key) { track in
                            trackButton(label: track.label, selected: track.selected, key: track.key) {
                                subtitlesChosen = true
                                extras.rememberSubtitle(track)
                                wantedAddonSubtitle = nil
                                state.controller?.selectSubtitles(track.id)
                            }
                        }
                        addonSubtitleRows
                    }
                    .padding(.vertical, 8)
                }
            }
            .frame(width: width, alignment: .leading)
            styleColumn.frame(width: width)
            if !state.chapters.isEmpty {
                chapterColumn.frame(width: width)
            }
            sleepColumn.frame(width: width)
            if !streamInfo.isEmpty {
                streamInfoColumn.frame(width: width)
            }
        }
    }

    /// The addons' subtitles not yet loaded, the profile's languages first. Choosing one loads it
    /// into mpv, where it joins the file's tracks.
    @ViewBuilder private var addonSubtitleRows: some View {
        let waiting = extras.addonSubtitles.filter { !addedAddonSubtitles.contains($0.url) }
        if !extras.addonSubtitlesLoaded {
            Text("Asking your addons…").font(.caption).foregroundStyle(.secondary)
        } else if !waiting.isEmpty {
            Text("From your addons").font(.headline).foregroundStyle(.secondary).padding(.top, 12)
        }
        if let failed = failedAddonSubtitle {
            Text(failed).font(.caption).foregroundStyle(.secondary)
        }
        ForEach(waiting, id: \.url) { subtitle in
            trackButton(label: "\(subtitle.languageName) · \(subtitle.addonName)", selected: false, key: "addon:" + subtitle.url) {
                subtitlesChosen = true
                extras.rememberSubtitle(subtitle)
                load(subtitle)
            }
        }
    }

    /// The volume boost, as in the Android TV's Audio panel: a step quieter or louder, and whether it's kept.
    private var boostControls: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Amplification (PCM)").font(.headline).foregroundStyle(.secondary)
            HStack(spacing: 12) {
                Button { boost(by: -1) } label: { Image(systemName: "minus") }
                    .disabled(boostDb <= 0)
                    .accessibilityLabel(tr("Quieter"))
                    .focused($focus, equals: .track("audio:boost:down"))
                Text(AudioBoost.label(boostDb)).font(.callout.monospacedDigit())
                Button { boost(by: 1) } label: { Image(systemName: "plus") }
                    .disabled(boostDb >= AudioBoost.maxDb)
                    .accessibilityLabel(tr("Louder"))
                    .focused($focus, equals: .track("audio:boost:up"))
            }
            Button(boostPersists ? "Persist between sessions: ON" : "Persist between sessions: OFF") {
                boostPersists.toggle()
                AudioBoost.persists = boostPersists
            }
            .focused($focus, equals: .track("audio:boost:persist"))
        }
    }

    private func boost(by step: Int) {
        AudioBoost.set(boostDb + step)
        boostDb = AudioBoost.db
        applyDynamics()
    }

    private func applyDynamics() {
        state.controller?.setAudioDynamics(extras.audioDynamicsCommands(nightMode: nightMode, boostDb: boostDb))
    }

    // MARK: Auto Sync

    /// Another subtitle shows, or none: Auto Sync goes with it.
    private func followAutoSync(_ tracks: [MPVTrack]) {
        autoSync.follow(tracks, extras: extras, position: { [state] in state.position }, controller: state.controller,
                        resetDelay: { setSubtitleDelay(0) }, say: { noteSync($0) },
                        apply: { outcome, announce in applyAutoSync(outcome, announce: announce) })
    }

    /// Shows what Auto Sync found: a delay, or a copy of the subtitle with every line moved;
    /// for another subtitle in the language when the one chosen matched nothing.
    private func applyAutoSync(_ outcome: AutoSyncOutcome, announce: Bool) {
        let subtitle = extras.addonSubtitles.first { $0.url == outcome.url }
        if !outcome.retimed.isEmpty {
            guard let path = autoSync.writeCopy(of: outcome) else { return }
            setSubtitleDelay(0)
            wantedAddonSubtitle = path
            let name = [subtitle?.addonName, tr("Auto synced")].compactMap { $0 }.joined(separator: " · ")
            state.controller?.addSubtitle(url: path, title: name, language: subtitle?.language ?? "")
        } else {
            if outcome.switched {
                if let loaded = state.tracks.first(where: { $0.externalUrl == outcome.url }) {
                    state.controller?.selectSubtitles(loaded.id)
                } else if let subtitle {
                    load(subtitle)
                }
            }
            setSubtitleDelay(Double(outcome.delayMs) / 1000)
            autoSync.applied(delay: subtitleDelay)
        }
        guard announce else { return }
        noteSync(outcome.label.isEmpty ? tr("Auto synced") : tr("Sync applied: %@", outcome.label))
    }

    private func setSubtitleDelay(_ seconds: Double) {
        subtitleDelay = seconds
        state.controller?.setSubtitleDelay(seconds)
    }

    /// Says what Sync Line or Auto Sync did, for a moment.
    private func noteSync(_ text: String) {
        withAnimation { lineSyncNote = text }
        Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            if lineSyncNote == text { withAnimation { lineSyncNote = nil } }
        }
    }

    private func load(_ subtitle: AddonSubtitleSummary) {
        failedAddonSubtitle = nil
        wantedAddonSubtitle = subtitle.url
        addedAddonSubtitles.insert(subtitle.url)
        state.controller?.addSubtitle(url: subtitle.url, title: subtitle.addonName, language: subtitle.language)
    }

    /// mpv has loaded an addon subtitle, or couldn't: shown if it is still the one wanted; put
    /// back in the list to try again if it failed.
    private func subtitleLoaded(_ load: MPVState.SubtitleLoad) {
        let wanted = wantedAddonSubtitle == load.url
        if wanted { wantedAddonSubtitle = nil }
        guard let trackId = load.trackId else {
            addedAddonSubtitles.remove(load.url)
            if let subtitle = extras.addonSubtitles.first(where: { $0.url == load.url }) {
                failedAddonSubtitle = tr("Couldn't load %@ from %@.", subtitle.languageName, subtitle.addonName)
            }
            return
        }
        guard wanted else { return }
        state.controller?.selectSubtitles(trackId)
        guard autoSync.isCopy(load.url) else { return }
        // A better timing replaces the copy before it, and Auto Sync goes on comparing.
        let old = autoSync.copies(besides: load.url)
        for track in state.tracks where track.externalUrl.map(old.contains) == true {
            state.controller?.removeSubtitle(track.id)
        }
        autoSync.watch()
    }

    /// The Android TV's automatic choice: the file's track or an addon's in the profile's
    /// language, forced ones only when the audio is already in it, or none.
    /// What was chosen for this title's subtitles before, found again: true once chosen (or
    /// while the addons it came from are still answering).
    private func chooseRememberedSubtitles() -> Bool {
        switch extras.rememberedSubtitleKind {
        case "off":
            subtitlesChosen = true
            state.controller?.selectSubtitles(nil)
            return true
        case "file":
            let subtitles = state.tracks.filter { $0.kind == .subtitle && !$0.isExternal }
            let index = extras.rememberedSubtitleIndex(subtitles)
            guard subtitles.indices.contains(index) else { return false }
            subtitlesChosen = true
            state.controller?.selectSubtitles(subtitles[index].id)
            return true
        case "addon":
            guard extras.addonSubtitlesLoaded else { return true }
            let index = extras.rememberedAddonSubtitleIndex(extras.addonSubtitles)
            guard extras.addonSubtitles.indices.contains(index) else { return false }
            subtitlesChosen = true
            load(extras.addonSubtitles[index])
            state.controller?.selectSubtitles(nil)
            return true
        default:
            return false
        }
    }

    /// The audio track in the profile's languages ("Preferred" and "Secondary audio language"),
    /// once the file's tracks are known, as the Android TV picks it; the file's default when it
    /// has none of them. Once per file: a track chosen in the panel stays.
    private func chooseAudio() {
        guard !audioChosen, state.tracksLoaded else { return }
        audioChosen = true
        let audio = state.tracks.filter { $0.kind == .audio }
        // The track chosen for this title before comes first, as on the Android TV.
        var index = extras.rememberedAudioIndex(audio)
        if index < 0 {
            let languages = extras.audioLanguages
            guard !languages.isEmpty else { return }
            index = extras.audioTrackIndex(languages: languages, tracks: audio.map { $0.language ?? "" })
        }
        guard audio.indices.contains(index), !audio[index].selected else { return }
        chosenAudioLanguage = audio[index].language
        state.controller?.selectAudio(audio[index].id)
    }

    private func chooseSubtitles() {
        guard !subtitlesChosen, state.tracksLoaded else { return }
        if chooseRememberedSubtitles() { return }
        let fileTracks = state.tracks
            .filter { $0.kind == .subtitle && !$0.isExternal }
            .map { FileSubtitleTrack(id: Int32($0.id), language: $0.language, forced: $0.isForced) }
        let audio = chosenAudioLanguage ?? state.tracks.first { $0.kind == .audio && $0.selected }?.language
        let decision = extras.subtitles.decide(
            fileTracks: fileTracks, audioLanguage: audio,
            addons: extras.addonSubtitles, addonsLoaded: extras.addonSubtitlesLoaded
        )
        if decision.wait { return }
        subtitlesChosen = true
        if let addon = decision.addon {
            load(addon)
            // Until it arrives, none of the file's.
            state.controller?.selectSubtitles(nil)
        } else if decision.off {
            state.controller?.selectSubtitles(nil)
        } else {
            state.controller?.selectSubtitles(Int(decision.fileTrackId))
        }
    }

    /// The subtitle style: the profile's (synced with the Android TV), as changed here.
    private var subtitleStyle: SubtitleStyleSummary { editedSubtitleStyle ?? extras.display.subtitles }

    /// How text subtitles look, kept for every video (in the profile, or on this Apple TV while it
    /// isn't signed in); and their timing, for this one.
    private var styleColumn: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Subtitle style").font(.headline).foregroundStyle(.secondary)
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    styleButton("Size", "\(subtitleStyle.size)%", key: "size") { $0.nextSize() }
                    styleButton("Colour", tr(subtitleStyle.colourName), key: "colour") { $0.nextColour() }
                    styleButton("Background", tr(subtitleStyle.backgroundName), key: "background") { $0.nextBackground() }
                    styleButton("Position", "\(subtitleStyle.verticalOffset)%", key: "position") { $0.nextPosition() }
                    styleButton("Bold", subtitleStyle.bold ? tr("On") : tr("Off"), key: "bold") { $0.toggledBold() }
                    styleButton("Outline", subtitleStyle.outline ? tr("On") : tr("Off"), key: "outline") { $0.toggledOutline() }
                    let timing = subtitleDelay == 0 ? tr("In time with the video") : String(format: "%+.2f s", subtitleDelay)
                    HStack(spacing: 12) {
                        timingButton("Earlier", of: "Subtitles", timing: timing, key: "style:earlier") { shiftSubtitles(by: -0.25) }
                        timingButton("Later", of: "Subtitles", timing: timing, key: "style:later") { shiftSubtitles(by: 0.25) }
                    }
                    Text(verbatim: timing).font(.caption).foregroundStyle(.secondary)
                    // The Android TV's Sync Line: Sync when a line is heard, then pick that line.
                    Button("Sync Line") { openLineSync() }
                        .focused($focus, equals: .track("style:syncline"))
                }
                .padding(.vertical, 8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// Playback speed, for this video; and the sleep timer, which carries on into the next episode.
    private var sleepColumn: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Aspect ratio").font(.headline).foregroundStyle(.secondary)
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    // Above the speeds, so it's reached without scrolling past them.
                    aspectRows
                    ForEach(Self.speeds, id: \.self) { choice in
                        PanelRow(on: speed == choice) {
                            speed = choice
                            state.controller?.setSpeed(choice)
                        } content: {
                            Text(choice == 1 ? tr("Normal") : Self.speedLabel(choice)).lineLimit(1)
                        }
                        .focused($focus, equals: .track("speed:\(choice)"))
                    }
                    Text("Sleep timer").font(.headline).foregroundStyle(.secondary).padding(.top, 12)
                    sleepButton(nil, key: "sleep:off")
                    ForEach(SleepTimer.choices, id: \.self) { choice in
                        sleepButton(choice, key: "sleep:\(choice.label)")
                    }
                    // The Android TV's "Custom…": any length, every 5 minutes up to four hours.
                    PanelRow(on: sleepTimer.isCustom) {
                        customSleepShown.toggle()
                    } content: {
                        Text(sleepTimer.isCustom ? sleepTimer.choice?.label ?? tr("Custom…") : tr("Custom…")).lineLimit(1)
                    }
                    .focused($focus, equals: .track("sleep:custom"))
                    if customSleepShown {
                        ForEach(SleepTimer.customMinutes, id: \.self) { minutes in
                            sleepButton(.minutes(minutes), key: "sleep:custom:\(minutes)")
                                .padding(.leading, 40)
                        }
                    }
                    if let status = sleepTimer.status {
                        Text(status).font(.caption).foregroundStyle(.secondary)
                    }
                    SkipMarkerRows(extras: extras)
                }
                .padding(.vertical, 8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// The Android TV's speeds.
    static let speeds = [0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 2.5, 3]

    static func speedLabel(_ speed: Double) -> String {
        (speed == speed.rounded() ? String(Int(speed)) : String(speed)) + "×"
    }

    /// Audio earlier or later, as on the Android TV: in 25 ms steps, kept for this Apple TV, with
    /// the addon's delay for the file on top.
    private var audioDelayControls: some View {
        VStack(alignment: .leading, spacing: 8) {
            let total = deviceAudioDelayMs + streamAudioDelayMs
            let timing = total == 0 ? tr("In time with the video") : String(format: "%+d ms", total)
            Text("Audio timing").font(.headline).foregroundStyle(.secondary)
            HStack(spacing: 12) {
                timingButton("Earlier", of: "Audio timing", timing: timing, key: "audio:earlier") { shiftAudio(byMs: -AudioDelay.stepMs) }
                timingButton("Later", of: "Audio timing", timing: timing, key: "audio:later") { shiftAudio(byMs: AudioDelay.stepMs) }
            }
            Text(verbatim: timing).font(.caption).foregroundStyle(.secondary)
        }
    }

    /// "Earlier" or "Later". VoiceOver says what it moves too, and the [timing] it is at, which it
    /// says again as a press changes it.
    private func timingButton(_ title: String, of what: String, timing: String, key: String, action: @escaping () -> Void) -> some View {
        Button(tr(title), action: action)
            .accessibilityLabel(Text(verbatim: tr(what) + ", " + tr(title)))
            // A hyphen isn't read out; a minus sign is.
            .accessibilityValue(Text(verbatim: timing.replacingOccurrences(of: "-", with: "\u{2212}")))
            .focused($focus, equals: .track(key))
    }

    /// Stream info, as the Android TV's: the video's and the audio's format, the bitrate, how
    /// much is buffered and how mpv decodes it.
    private var streamInfoColumn: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Stream info").font(.headline).foregroundStyle(.secondary)
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(Array(streamInfo.enumerated()), id: \.offset) { _, row in
                        if row.value.isEmpty {
                            Text(tr(row.label)).font(.caption.bold()).foregroundStyle(.secondary).padding(.top, 8)
                        } else {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(tr(row.label)).font(.caption).foregroundStyle(.secondary)
                                Text(verbatim: row.value).font(.callout.monospacedDigit())
                            }
                            // Focusable, so the column scrolls with the remote.
                            .focusableText()
                        }
                    }
                }
                .padding(8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// The Android TV's aspect modes: Fit, Crop, Stretch, the two zooms and the two fits.
    @ViewBuilder private var aspectRows: some View {
        ForEach(MPVViewController.aspectModes.modes, id: \.self) { mode in
            PanelRow(on: aspectMode == mode) {
                aspectMode = mode
                state.controller?.setAspect(mode)
            } content: {
                Text(Self.aspectLabel(mode)).lineLimit(1)
            }
            .focused($focus, equals: .track("aspect:\(mode)"))
        }
        Text("Playback speed").font(.headline).foregroundStyle(.secondary).padding(.top, 12)
    }

    static func aspectLabel(_ mode: String) -> String {
        switch mode {
        case "FULL_SCREEN": return tr("Crop")
        case "STRETCH": return tr("Stretch")
        case "SLIGHT_ZOOM": return tr("Slight Zoom")
        case "CINEMA_ZOOM": return tr("Cinema Zoom")
        case "VERTICAL_STRETCH": return tr("Fit Height")
        case "HORIZONTAL_STRETCH": return tr("Fit Width")
        default: return tr("Fit (Original)")
        }
    }

    private func shiftAudio(byMs step: Int) {
        // From the output playing now, read afresh: the route may have changed since the last notice.
        deviceAudioDelayMs = AudioDelay.shifted(by: step)
        state.controller?.setAudioDelay(ms: deviceAudioDelayMs + streamAudioDelayMs)
    }

    /// The file's chapters: choosing one goes there and closes the panel.
    private var chapterColumn: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Chapters").font(.headline).foregroundStyle(.secondary)
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(Array(state.chapters.enumerated()), id: \.offset) { index, chapter in
                        let current = state.chapters.lastIndex { $0.time <= state.position + 0.5 } == index
                        PanelRow(on: current) {
                            state.seek(to: chapter.time)
                            closeTracks()
                        } content: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(chapter.title ?? tr("Chapter %@", String(index + 1)))
                                Text(Self.clock(chapter.time)).font(.caption).foregroundStyle(.secondary).monospacedDigit()
                            }
                        }
                        .focused($focus, equals: .track("chapter:\(index)"))
                    }
                }
                .padding(.vertical, 8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func sleepButton(_ choice: SleepTimer.Choice?, key: String) -> some View {
        PanelRow(on: sleepTimer.choice == choice) {
            sleepTimer.set(choice)
        } content: {
            Text(choice?.label ?? tr("Off")).lineLimit(1)
        }
        .focused($focus, equals: .track(key))
    }

    private func styleButton(_ name: String, _ value: String, key: String, change: @escaping (SubtitleStyleSummary) -> SubtitleStyleSummary) -> some View {
        Button {
            let style = change(subtitleStyle)
            editedSubtitleStyle = style
            extras.saveSubtitleStyle(style)
            state.controller?.apply(style)
        } label: {
            HStack {
                Text(tr(name))
                Spacer()
                Text(verbatim: value).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity)
        }
        .focused($focus, equals: .track("style:" + key))
    }

    /// Sync Line's two steps, as the Android TV's: waiting for Sync while the video plays, then
    /// the file's lines around the moment captured.
    struct LineSync {
        /// The addon subtitle file being synced; nil when the track showing isn't one.
        let url: String?
        var lines: [SubtitleLineSummary] = []
        var loading = true
        var failure: String?
        /// The video's time when Sync was pressed, in milliseconds.
        var capturedMs: Int64?
    }

    /// Opens Sync Line for the subtitle track showing: only an addon's file can be read for its lines.
    private func openLineSync() {
        let selected = state.tracks.first { $0.kind == .subtitle && $0.selected }
        let url = selected.flatMap { $0.isExternal ? $0.externalUrl : nil }.flatMap { link in
            link.hasPrefix("http://") || link.hasPrefix("https://") ? link : nil
        }
        withAnimation {
            tracks = nil
            lineSync = LineSync(url: url, loading: url != nil)
        }
        DispatchQueue.main.async { focus = .track(url == nil ? "sync:close" : "sync:capture") }
        guard let url else { return }
        lineSyncTask?.cancel()
        lineSyncTask = Task {
            do {
                let lines = try await extras.subtitleLines(url: url)
                guard lineSync?.url == url else { return }
                lineSync?.lines = lines
                lineSync?.loading = false
                // Sync was pressed while the lines loaded: the nearest one takes the focus now.
                if lineSync?.capturedMs != nil {
                    DispatchQueue.main.async { focus = .track(visibleLines.isEmpty ? "sync:close" : "sync:line:\(nearestLineIndex)") }
                }
            } catch is CancellationError {
                return
            } catch {
                guard lineSync?.url == url else { return }
                lineSync?.loading = false
                lineSync?.failure = error.localizedDescription
                if lineSync?.capturedMs != nil {
                    DispatchQueue.main.async { focus = .track("sync:close") }
                }
            }
        }
    }

    private func closeLineSync() {
        lineSyncTask?.cancel()
        withAnimation { lineSync = nil }
        DispatchQueue.main.async { focus = .player }
    }

    /// Sync pressed: the moment the line was heard, as the video's time.
    private func captureLine() {
        guard lineSync != nil else { return }
        let captured = Int64(state.position * 1000)
        lineSync?.capturedMs = captured
        DispatchQueue.main.async {
            guard let sync = lineSync, !sync.loading else { return }
            focus = .track(sync.failure != nil || visibleLines.isEmpty ? "sync:close" : "sync:line:\(nearestLineIndex)")
        }
    }

    /// The lines listed: those around the moment captured (or now), as the Android TV lists them.
    private var visibleLines: [SubtitleLineSummary] {
        guard let lineSync, !lineSync.lines.isEmpty else { return [] }
        let anchor = LineSyncs.shared.anchorMs(
            captureMs: lineSync.capturedMs ?? Int64(state.position * 1000),
            currentDelayMs: Int64((subtitleDelay * 1000).rounded())
        )
        return LineSyncs.shared.visibleLines(lines: lineSync.lines, anchorMs: anchor)
    }

    private var nearestLineIndex: Int {
        guard let lineSync else { return 0 }
        let lines = visibleLines
        let anchor = LineSyncs.shared.anchorMs(
            captureMs: lineSync.capturedMs ?? Int64(state.position * 1000),
            currentDelayMs: Int64((subtitleDelay * 1000).rounded())
        )
        return lines.indices.min { abs(lines[$0].startTimeMs - anchor) < abs(lines[$1].startTimeMs - anchor) } ?? 0
    }

    /// The line heard picked: the delay that shows it at the moment captured.
    private func pickLine(_ line: SubtitleLineSummary) {
        guard let captured = lineSync?.capturedMs else { return }
        let delayMs = LineSyncs.shared.delayForLine(captureMs: captured, cueStartTimeMs: line.startTimeMs)
        autoSync.delayChosenByHand()
        setSubtitleDelay(Double(delayMs) / 1000)
        closeLineSync()
        let sign = delayMs >= 0 ? "+" : "-"
        let magnitude = abs(Int(delayMs))
        let applied = "\(sign)\(magnitude / 1000).\(String(format: "%03d", magnitude % 1000))s"
        noteSync(tr("Sync applied: %@", applied))
    }

    private func lineSyncPanel(_ sync: LineSync) -> some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("Sync Line").font(.title3.bold())
            if sync.url == nil {
                Text("Select an addon subtitle track first.").foregroundStyle(.secondary)
                Button("Close") { closeLineSync() }
                    .focused($focus, equals: .track("sync:close"))
            } else if sync.capturedMs == nil {
                Text("Press Sync when you hear a dialog line.").foregroundStyle(.secondary)
                HStack(spacing: 24) {
                    Button("Sync") { captureLine() }
                        .focused($focus, equals: .track("sync:capture"))
                    Text("Press Back to cancel").font(.caption).foregroundStyle(.secondary)
                }
            } else {
                Text(tr("Captured at %@", Self.lineTime(sync.capturedMs ?? 0))).foregroundStyle(.secondary)
                if sync.loading {
                    HStack(spacing: 16) {
                        ProgressView()
                        Text("Loading subtitle lines…").foregroundStyle(.secondary)
                    }
                } else if sync.failure != nil || visibleLines.isEmpty {
                    Text(sync.failure ?? tr("No subtitle lines were found around this moment.")).foregroundStyle(.secondary)
                    Button("Close") { closeLineSync() }
                        .focused($focus, equals: .track("sync:close"))
                } else {
                    ScrollViewReader { proxy in
                        ScrollView {
                            VStack(alignment: .leading, spacing: 8) {
                                ForEach(Array(visibleLines.enumerated()), id: \.offset) { index, line in
                                    Button { pickLine(line) } label: {
                                        HStack(alignment: .firstTextBaseline, spacing: 24) {
                                            Text(verbatim: Self.lineTime(line.startTimeMs))
                                                .font(.callout.monospacedDigit())
                                                .foregroundStyle(.secondary)
                                            Text(verbatim: line.text.replacingOccurrences(of: "\n", with: " "))
                                                .lineLimit(2)
                                        }
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                    }
                                    .focused($focus, equals: .track("sync:line:\(index)"))
                                    .id(index)
                                }
                            }
                            .padding(.vertical, 8)
                        }
                        .onAppear { proxy.scrollTo(nearestLineIndex, anchor: .center) }
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: 520, alignment: .topLeading)
        .padding(.horizontal, 80)
        .padding(.vertical, 40)
        .background(.ultraThinMaterial)
    }

    /// "12:34", or "1:02:03" past an hour, as the Android TV writes Sync Line's times.
    private static func lineTime(_ ms: Int64) -> String {
        let total = max(ms / 1000, 0)
        let hours = total / 3600, minutes = (total % 3600) / 60, seconds = total % 60
        return hours > 0
            ? String(format: "%d:%02d:%02d", hours, minutes, seconds)
            : String(format: "%02d:%02d", minutes, seconds)
    }

    private func shiftSubtitles(by seconds: Double) {
        autoSync.delayChosenByHand()
        setSubtitleDelay((subtitleDelay + seconds).rounded(toPlaces: 2))
    }

    private func trackColumn(_ heading: String, tracks: [MPVTrack], empty: String) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(tr(heading)).font(.headline).foregroundStyle(.secondary)
            if tracks.isEmpty {
                Text(tr(empty)).foregroundStyle(.secondary)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(tracks, id: \.key) { track in
                        trackButton(label: track.label, selected: track.selected, key: track.key) {
                            extras.rememberAudio(track)
                            state.controller?.selectAudio(track.id)
                        }
                    }
                }
                .padding(.vertical, 8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func trackButton(label: String, selected: Bool, key: String, select: @escaping () -> Void) -> some View {
        PanelRow(on: selected) {
            select()
            // Show the choice at once; mpv's own list follows a moment later.
            if let current = self.tracks {
                self.tracks = current.map { $0.choosing(key: key) }
            }
        } content: {
            Text(label)
        }
        .focused($focus, equals: .track(key))
    }

    private var controls: some View {
        VStack(alignment: .leading, spacing: 16) {
            if let scrubTarget, let image = thumbnails.image {
                thumbnail(image, at: scrubTarget)
            }
            Text(title).font(.title3.bold()).lineLimit(1)
            ProgressView(value: state.duration > 0 ? min((scrubTarget ?? state.position) / state.duration, 1) : 0)
            HStack {
                if let scrubTarget {
                    Text(Self.clock(scrubTarget)).bold()
                    Text(Self.offset(scrubTarget - state.position)).foregroundStyle(.secondary)
                } else {
                    Text(Self.clock(state.position))
                }
                Spacer()
                Text(hint).foregroundStyle(.secondary)
                Spacer()
                // The time left ("-12:34") with the profile's "Show time remaining", else the length.
                Text(extras.display.showTimeRemaining
                     ? "-" + Self.clock(max(state.duration - (scrubTarget ?? state.position), 0))
                     : Self.clock(state.duration))
            }
            .font(.callout.monospacedDigit())
        }
        .padding(.horizontal, 80)
        .padding(.vertical, 40)
        .background(LinearGradient(colors: [.clear, .black.opacity(0.8)], startPoint: .top, endPoint: .bottom))
    }

    private var hint: String {
        if scrubTarget != nil { return tr("Play to go there · Menu to stay") }
        if state.paused { return tr("Paused · ◀︎ ▶︎ scrub  ▼ Audio & subtitles") }
        let up = extras.seasons.isEmpty ? tr("▲ Sources") : tr("▲ Sources & episodes")
        let back = String(extras.controls.seekBackSeconds)
        let forward = String(extras.controls.seekForwardSeconds)
        return tr("◀︎ %@ s  ▶︎ %@ s  ▼ Audio, subtitles & sleep timer", back, forward) + "  " + up
    }

    // MARK: - Scrubbing

    /// The frame at the scrub point, over its place on the bar; dimmed while the one for a
    /// newer point is drawn.
    private func thumbnail(_ image: CGImage, at target: Double) -> some View {
        GeometryReader { geometry in
            let width = CGFloat(MPVThumbnailer.width)
            let fraction = state.duration > 0 ? min(max(target / state.duration, 0), 1) : 0
            let x = min(max(geometry.size.width * fraction - width / 2, 0), max(geometry.size.width - width, 0))
            Image(decorative: image, scale: 1)
                .resizable()
                .frame(width: width, height: CGFloat(MPVThumbnailer.height))
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .overlay(RoundedRectangle(cornerRadius: 8).stroke(.white.opacity(0.6), lineWidth: 2))
                .opacity(thumbnails.imageTime.map { abs($0 - target) < 1 } ?? false ? 1 : 0.6)
                .offset(x: x)
        }
        .frame(height: CGFloat(MPVThumbnailer.height))
    }

    /// Whether this left or right move is the one a swipe just brought; uses it up.
    private func takeSwipeMove() -> Bool {
        guard swipeMoveOwed else { return false }
        swipeMoveOwed = false
        return Date().timeIntervalSince(lastSwipeAt) < 0.4
    }

    /// Paused, a swipe on the remote moves the scrub point by how far it goes: across the whole
    /// touch surface, a tenth of the video (one to ten minutes).
    private func swipe(by fraction: Double) {
        guard !panelOpen, state.paused, state.duration > 0 else { return }
        // Only a swipe's first pan update owes a move command: later updates of the same swipe
        // must not owe it again once the command has come.
        let now = Date()
        if now.timeIntervalSince(lastSwipeAt) >= 0.4 { swipeMoveOwed = true }
        lastSwipeAt = now
        let span = min(max(state.duration / 10, 60), 600)
        let from = scrubTarget ?? state.position
        scrubTarget = min(max(from + fraction * span, 0), max(state.duration - 1, 0))
        poke()
    }

    /// Moves the scrub point; presses (or swipes) in quick succession move it further each time.
    private func scrub(forward: Bool) {
        guard state.duration > 0 else { return }
        let now = Date()
        scrubStreak = now.timeIntervalSince(lastScrubAt) < 0.7 ? scrubStreak + 1 : 0
        lastScrubAt = now
        let steps: [Double] = [10, 10, 30, 30, 60, 60, 120, 300]
        let step = steps[min(scrubStreak, steps.count - 1)]
        let from = scrubTarget ?? state.position
        scrubTarget = min(max(from + (forward ? step : -step), 0), max(state.duration - 1, 0))
    }

    /// Play/pause, or, while scrubbing, go to the scrub point and play from there.
    private func playOrConfirm() {
        if let target = scrubTarget {
            state.seek(to: target)
            PlayerSpeech.announce(PlayerSpeech.time(target, exact: true))
            scrubTarget = nil
            state.controller?.setPaused(false)
        } else {
            state.togglePause()
        }
        poke()
    }

    static func offset(_ seconds: Double) -> String {
        (seconds < 0 ? "−" : "+") + clock(abs(seconds))
    }

    /// Skips [seconds] (back below 0), the profile's step, and shows how far for a moment.
    private func skip(by seconds: Double) {
        state.seek(by: seconds)
        seekFeedback = Self.offset(seconds)
        if state.duration > 0 {
            // Presses in quick succession add up before mpv reports the new position.
            let from = Date().timeIntervalSince(lastSkipAt) < 1.5 ? lastSkipTarget : state.position
            lastSkipTarget = min(max(from + seconds, 0), state.duration)
            lastSkipAt = Date()
            PlayerSpeech.announce(PlayerSpeech.time(lastSkipTarget, exact: true))
        }
        seekFeedbackTask?.cancel()
        let linger = UInt64(max(Int(extras.controls.seekFeedbackLingerMs), 0)) * 1_000_000
        seekFeedbackTask = Task {
            try? await Task.sleep(nanoseconds: linger)
            guard !Task.isCancelled else { return }
            seekFeedback = nil
        }
    }

    /// Shows the controls, and hides them again after the profile's "Hide controls after" (later with VoiceOver).
    private func poke() {
        withAnimation { controlsVisible = true }
        hideTask?.cancel()
        let wait = UInt64(PlayerSpeech.linger(max(Int(extras.controls.controlsAutoHideSeconds), 1))) * 1_000_000_000
        hideTask = Task {
            try? await Task.sleep(nanoseconds: wait)
            guard !Task.isCancelled else { return }
            withAnimation { controlsVisible = false }
        }
    }

    static func clock(_ seconds: Double) -> String {
        guard seconds.isFinite else { return "0:00" }
        let total = Int(seconds)
        let (h, m, s) = (total / 3600, total / 60 % 60, total % 60)
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
    }
}

/// The sound mpv gives, as this Apple TV keeps it (as each Android TV keeps its own): Night
/// mode, and the speaker layout mpv mixes to ("Number of channels").
enum MPVAudioOutput {
    static let nightModeKey = "mpv.nightMode"
    static let channelsKey = "mpv.audioChannels"
    /// The Android TV's choices; 7.1 (its default) leaves the layout to mpv and the TV.
    static let channelChoices = ["2.0", "2.1", "3.0", "3.1", "4.0", "4.1", "5.0", "5.1", "7.0", "7.1"]
    static let defaultChannels = "7.1"

    /// mpv's `audio-channels` for the chosen layout ("stereo" for 2.0), nil for its own.
    static var mpvChannels: String? {
        let chosen = UserDefaults.standard.string(forKey: channelsKey) ?? defaultChannels
        guard chosen != defaultChannels, channelChoices.contains(chosen) else { return nil }
        return chosen == "2.0" ? "stereo" : chosen
    }
}

/// HDR output from mpv, a choice kept on this Apple TV while it is tried on real TVs (#1543).
enum MPVHDROutput {
    static let key = "mpv.hdrOutput"
    static var isOn: Bool { UserDefaults.standard.bool(forKey: key) }
}

/// What the player shows: where it is, and whether it is paused or waiting on the network.
@MainActor
final class MPVState: ObservableObject {
    @Published var position: Double = 0
    @Published var duration: Double = 0
    @Published var paused = false
    @Published var buffering = true
    /// Playback has begun (the first frame is up): the loading screen goes.
    @Published var started = false
    /// The file's audio and subtitle tracks, as mpv last listed them.
    @Published var tracks: [MPVTrack] = []
    /// mpv has listed the tracks at least once (the file is open).
    @Published var tracksLoaded = false
    /// The last subtitle file loaded (or not), for whoever asked for it.
    struct SubtitleLoad: Equatable {
        let id: Int
        let url: String
        let trackId: Int?
    }
    @Published var lastSubtitleLoad: SubtitleLoad?
    var subtitleLoads = 0
    /// The file's chapters, as mpv lists them; empty without any.
    @Published var chapters: [MPVChapter] = []
    weak var controller: MPVViewController?
    /// A swipe on the remote's touch surface, as a share of its width (negative to the left).
    var onSwipe: ((Double) -> Void)?

    func togglePause() { controller?.setPaused(!paused) }
    func seek(by seconds: Double) { controller?.command("seek \(Int(seconds)) relative") }
    func seek(to seconds: Double) { controller?.command(String(format: "seek %.1f absolute", seconds)) }
}

extension CaseIterable where Self: Equatable, AllCases: BidirectionalCollection, AllCases.Index == Int {
    /// The next choice, round to the first after the last.
    var next: Self {
        let all = Self.allCases
        let index = all.firstIndex(of: self)!
        return all[(index + 1) % all.count]
    }
}

extension Double {
    func rounded(toPlaces places: Int) -> Double {
        let factor = pow(10, Double(places))
        return (self * factor).rounded() / factor
    }
}

/// An audio or subtitle track in the playing file, as mpv lists it.
/// A chapter of the file: its name, when it has one, and where it starts in seconds.
struct MPVChapter: Equatable {
    let title: String?
    let time: Double
}

/// This Apple TV's audio delay, for the sound system playing now, kept for every video. Each
/// output (HDMI, an AirPlay speaker, Bluetooth headphones) keeps its own, as the Android TV's
/// "Remember audio delay per device" does: a soundbar's delay doesn't follow you to headphones.
enum AudioDelay {
    static let stepMs = 25
    /// mpv's and the Android TV's limit for an addon's delay, ±60 s, is far past any sound system's.
    static let limitMs = 10_000
    /// The one delay kept before outputs had their own: what an output starts from until one is set.
    private static let key = "mpvAudioDelayMs"
    private static let byOutputKey = "\(key).byOutput"

    /// The delay of the output playing now.
    static var device: Int { delay(for: currentOutput) }

    /// [step] ms added to the delay of the output playing now, and saved to that same output (looked
    /// up once, so a route change meanwhile can't move one output's delay onto another): the new delay.
    static func shifted(by step: Int) -> Int {
        let output = currentOutput
        let value = clamped(delay(for: output) + step)
        save(value, for: output)
        return value
    }

    /// An output not given its own yet, or none known, keeps the one delay kept before.
    private static func delay(for output: String?) -> Int {
        clamped(output.flatMap { byOutput[$0] } ?? UserDefaults.standard.integer(forKey: key))
    }

    private static func save(_ value: Int, for output: String?) {
        guard let output else {
            UserDefaults.standard.set(value, forKey: key)
            return
        }
        var saved = byOutput
        saved[output] = value
        UserDefaults.standard.set(saved, forKey: byOutputKey)
    }

    private static var byOutput: [String: Int] {
        (UserDefaults.standard.dictionary(forKey: byOutputKey) as? [String: Int]) ?? [:]
    }

    /// The output playing now, by its kind and the system's id for it; nil when there is none.
    private static var currentOutput: String? {
        AVAudioSession.sharedInstance().currentRoute.outputs.first.map { "\($0.portType.rawValue)|\($0.uid)" }
    }

    static func clamped(_ ms: Int) -> Int { min(max(ms, -limitMs), limitMs) }
}

struct MPVTrack: Equatable {
    enum Kind {
        case audio, subtitle
    }

    static let subtitlesOffKey = "sub:off"

    let kind: Kind
    /// mpv's id for it, for `aid` or `sid`.
    let id: Int
    let title: String?
    let language: String?
    let codec: String?
    let channels: Int?
    let isDefault: Bool
    let isForced: Bool
    let isExternal: Bool
    var selected: Bool
    /// The file an external track was loaded from (an addon's subtitle link), for Sync Line.
    var externalUrl: String? = nil

    var key: String { "\(kind == .audio ? "audio" : "sub"):\(id)" }

    /// "English · E-AC3 5.1 · Director's commentary", from what the file says about it.
    var label: String {
        var parts: [String] = []
        if let language, !language.isEmpty {
            parts.append(Locale.current.localizedString(forLanguageCode: language) ?? language.uppercased())
        }
        if let title, !title.isEmpty, !parts.contains(title) {
            parts.append(title)
        }
        if let codec, !codec.isEmpty {
            var format = Self.codecName(codec)
            if let channels, channels > 0 { format += " " + Self.layout(channels) }
            parts.append(format)
        }
        if isForced { parts.append(tr("Forced")) }
        if isExternal { parts.append(tr("External")) }
        return parts.isEmpty ? tr("Track %@", String(id)) : parts.joined(separator: " · ")
    }

    /// The track as the title's track memory keeps it, the same in every language: its title,
    /// format and layout ("Commentary E-AC3 5.1"), which a new release's tracks are matched on.
    var memoryName: String {
        var parts: [String] = []
        if let title, !title.isEmpty { parts.append(title) }
        if let codec, !codec.isEmpty {
            var format = Self.codecName(codec)
            if let channels, channels > 0 { format += " " + Self.layout(channels) }
            parts.append(format)
        }
        return parts.joined(separator: " ")
    }

    /// The same track with [key]'s choice applied in its own column.
    func choosing(key: String) -> MPVTrack {
        var copy = self
        let column = kind == .audio ? "audio:" : "sub:"
        if key.hasPrefix(column) { copy.selected = key == self.key }
        return copy
    }

    private static func codecName(_ codec: String) -> String {
        switch codec.lowercased() {
        case "eac3": return "E-AC3"
        case "ac3": return "AC3"
        case "truehd": return "TrueHD"
        case "dts": return "DTS"
        case "aac": return "AAC"
        case "flac": return "FLAC"
        case "opus": return "Opus"
        case "subrip": return "SRT"
        case "ass", "ssa": return "ASS"
        case "hdmv_pgs_subtitle": return "PGS"
        case "dvd_subtitle": return "VobSub"
        case "mov_text": return "Text"
        case "webvtt": return "WebVTT"
        default: return codec.uppercased()
        }
    }

    private static func layout(_ channels: Int) -> String {
        switch channels {
        case 1: return tr("Mono")
        case 2: return tr("Stereo")
        case 6: return "5.1"
        case 8: return "7.1"
        default: return "\(channels) ch"
        }
    }
}

private struct MPVSurface: UIViewControllerRepresentable {
    let state: MPVState
    let url: URL
    let title: String
    let resume: ResumePoint
    let audioDelayMs: Int
    /// The subtitle style the file opens with.
    let subtitleStyle: SubtitleStyleSummary
    /// The profile's skip silence.
    let skipSilence: Bool
    /// What the player asks mpv for at the start: the audio languages, the speaker layout and
    /// Night mode's filter ([MPVAudioOutput]), and whether it's a live channel (no stall check
    /// after the start, as on the Android TV).
    let audio: MPVViewController.Audio
    let isLive: Bool
    let onProgress: (Int64, Int64) -> Void
    let onPlayback: (PlaybackEvent, Int64, Int64) -> Void
    let onFailure: (String) -> Void
    let onFinished: () -> Void

    func makeUIViewController(context: Context) -> MPVViewController {
        let controller = MPVViewController(
            state: state, url: url, title: title, resume: resume, audioDelayMs: audioDelayMs,
            subtitleStyle: subtitleStyle, skipSilence: skipSilence, audio: audio, isLive: isLive,
            onProgress: onProgress, onPlayback: onPlayback, onFailure: onFailure, onFinished: onFinished
        )
        state.controller = controller
        return controller
    }

    func updateUIViewController(_ controller: MPVViewController, context: Context) {}

    static func dismantleUIViewController(_ controller: MPVViewController, coordinator: ()) {
        controller.close()
    }
}

/// A Metal layer that ignores the 1×1 sizes MoltenVK sometimes asks for while laying out.
final class MPVMetalLayer: CAMetalLayer {
    override var drawableSize: CGSize {
        get { super.drawableSize }
        set {
            if Int(newValue.width) > 1 && Int(newValue.height) > 1 {
                super.drawableSize = newValue
            }
        }
    }
}

/// One mpv instance playing one file. Not tied to the main actor: mpv wakes it on any thread,
/// and it reads mpv's events on its own queue, then hands them to [onEvent] on the main actor.
final class MPVEngine {
    enum Event {
        case position(Double)
        case duration(Double)
        case paused(Bool)
        case buffering(Bool)
        case tracks([MPVTrack])
        /// The file is open, with its tracks.
        case fileLoaded([MPVTrack])
        /// A subtitle file from [url] was loaded as track [trackId], or failed (nil).
        case subtitleAdded(url: String, trackId: Int?)
        /// The video's frame rate and colour, once its first frame is decoded.
        case videoFormat(DisplayMatch.Format)
        case chapters([MPVChapter])
        case ended
        case failed(String)
    }

    /// Read on mpv's queue and written on main, so behind [handleLock], which is only ever held
    /// for the pointer itself, never across an mpv call: main never waits on mpv's queue.
    private var storedHandle: OpaquePointer?
    private let handleLock = NSLock()
    private var handle: OpaquePointer? {
        get { handleLock.withLock { storedHandle } }
        set { handleLock.withLock { storedHandle = newValue } }
    }
    private let queue = DispatchQueue(label: "mpv", qos: .userInitiated)
    private let onEvent: @MainActor (Event) -> Void

    init(onEvent: @escaping @MainActor (Event) -> Void) {
        self.onEvent = onEvent
    }

    /// Starts mpv drawing into [layer] and loads [url], from [resume]: its seconds, else its
    /// percentage (mpv turns "42%" into a time once it knows the length).
    func start(layer: CAMetalLayer, url: URL, title: String, resume: ResumePoint, subtitleProperties: [MpvProperty], audioDelayMs: Int, hdrOutput: Bool, audioLanguages: [String], audioChannels: String?) -> Bool {
        guard let mpv = mpv_create() else { return false }
        handle = mpv
        var target = layer
        mpv_set_option(mpv, "wid", MPV_FORMAT_INT64, &target)
        mpv_set_option_string(mpv, "vo", "gpu-next")
        mpv_set_option_string(mpv, "gpu-api", "vulkan")
        mpv_set_option_string(mpv, "gpu-context", "moltenvk")
        mpv_set_option_string(mpv, "hwdec", "videotoolbox")
        // Off: mpv tone-maps HDR to SDR. On: it asks for an HDR swapchain and sends HDR10 as is,
        // for the TV to show in its HDR mode (Match Content switches it there).
        mpv_set_option_string(mpv, "target-colorspace-hint", hdrOutput ? "yes" : "no")
        // Stay on the last frame at the end, so the end is seen and reported, not a closed file.
        mpv_set_option_string(mpv, "keep-open", "yes")
        mpv_set_option_string(mpv, "force-media-title", title)
        // Fetch chooses the subtitles itself once the tracks are known (the profile's languages,
        // the addons' subtitles, forced ones), as the Android TV does: mpv shows none until then,
        // so it never puts up a track of its own choosing first.
        mpv_set_option_string(mpv, "sid", "no")
        mpv_set_option_string(mpv, "subs-fallback-forced", "no")
        // The profile's audio languages, best first, so mpv opens on that track; the player
        // checks the choice once the tracks are listed ([AudioLanguagePreference.pickTrack]).
        if !audioLanguages.isEmpty {
            mpv_set_option_string(mpv, "alang", audioLanguages.joined(separator: ","))
        }
        // The speaker layout chosen in Settings › Playback (a downmix); mpv's own when not set.
        if let audioChannels {
            mpv_set_option_string(mpv, "audio-channels", audioChannels)
        }
        for property in subtitleProperties {
            mpv_set_option_string(mpv, property.name, property.value)
        }
        if audioDelayMs != 0 {
            mpv_set_option_string(mpv, "audio-delay", String(format: "%.3f", Double(audioDelayMs) / 1000))
        }
        mpv_set_option_string(mpv, "cache", "yes")
        mpv_set_option_string(mpv, "demuxer-max-bytes", "150MiB")
        mpv_set_option_string(mpv, "demuxer-readahead-secs", "20")
        if resume.seconds > 0 {
            mpv_set_option_string(mpv, "start", String(format: "%.1f", resume.seconds))
        } else if resume.percent > 0 {
            mpv_set_option_string(mpv, "start", String(format: "%.1f%%", resume.percent))
        }
        guard mpv_initialize(mpv) >= 0 else {
            mpv_terminate_destroy(mpv)
            handle = nil
            return false
        }
        mpv_observe_property(mpv, 0, "time-pos", MPV_FORMAT_DOUBLE)
        mpv_observe_property(mpv, 0, "duration", MPV_FORMAT_DOUBLE)
        mpv_observe_property(mpv, 0, "pause", MPV_FORMAT_FLAG)
        mpv_observe_property(mpv, 0, "paused-for-cache", MPV_FORMAT_FLAG)
        mpv_observe_property(mpv, 0, "eof-reached", MPV_FORMAT_FLAG)
        // A change notice only: the list is read on mpv's queue when it comes ([convert]).
        mpv_observe_property(mpv, 0, "track-list", MPV_FORMAT_NONE)
        // Known once a frame is decoded; read on mpv's queue when it comes ([convert]).
        mpv_observe_property(mpv, 0, "video-params", MPV_FORMAT_NONE)
        mpv_observe_property(mpv, 0, "chapter-list", MPV_FORMAT_NONE)
        mpv_set_wakeup_callback(mpv, { context in
            guard let context else { return }
            Unmanaged<MPVEngine>.fromOpaque(context).takeUnretainedValue().readEvents()
        }, Unmanaged.passUnretained(self).toOpaque())
        command(["loadfile", url.absoluteString, "replace"])
        return true
    }

    // Commands and property changes from the main thread are asynchronous: mpv copies them and
    // carries them out in its own time, so a core busy with a slow source never blocks the UI.

    func command(_ text: String) {
        command(text.split(separator: " ").map(String.init))
    }

    /// Subtitle files being loaded, by the reply id of their `sub-add`. Behind [handleLock]:
    /// written on main, read on mpv's queue.
    private var subtitleRequests: [UInt64: String] = [:]
    private var nextRequest: UInt64 = 1

    /// Loads a subtitle file from [url] as a track of its own, without showing it: whoever asked
    /// decides when the answer ([Event.subtitleAdded]) comes, as a later choice may have replaced it.
    func addSubtitle(url: String, title: String, language: String) {
        let request: UInt64 = handleLock.withLock {
            let id = nextRequest
            nextRequest += 1
            subtitleRequests[id] = url
            return id
        }
        command(["sub-add", url, "auto", title, language], reply: request)
    }

    private func takeSubtitleRequest(_ id: UInt64) -> String? {
        handleLock.withLock { subtitleRequests.removeValue(forKey: id) }
    }

    /// The newest subtitle track mpv loaded from [url]. Only on [queue].
    private func externalTrack(url: String) -> Int? {
        let count = Int(get("track-list/count") ?? "") ?? 0
        return (0..<count).compactMap { index -> Int? in
            let prefix = "track-list/\(index)/"
            guard get(prefix + "type") == "sub", get(prefix + "external-filename") == url else { return nil }
            return Int(get(prefix + "id") ?? "")
        }.max()
    }

    func set(_ name: String, _ value: String) {
        guard let handle else { return }
        var text: UnsafePointer<CChar>? = nil
        value.withCString { pointer in
            text = pointer
            _ = mpv_set_property_async(handle, 0, name, MPV_FORMAT_STRING, &text)
        }
    }

    /// Reads a property on mpv's queue and hands it to [completion] on the main actor.
    func read(_ name: String, completion: @escaping @MainActor (String?) -> Void) {
        queue.async { [self] in
            let value = get(name)
            DispatchQueue.main.async { MainActor.assumeIsolated { completion(value) } }
        }
    }

    /// Reads several properties at once on mpv's queue, in the order asked.
    func read(_ names: [String], completion: @escaping @MainActor ([String?]) -> Void) {
        queue.async { [self] in
            let values = names.map { get($0) }
            DispatchQueue.main.async { MainActor.assumeIsolated { completion(values) } }
        }
    }

    /// A property as text; nil when mpv doesn't have it. Blocks until mpv answers: only on [queue].
    private func get(_ name: String) -> String? {
        guard let handle, let value = mpv_get_property_string(handle, name) else { return nil }
        defer { mpv_free(value) }
        return String(cString: value)
    }

    /// The video's frame rate and colour, from the file and its decoded frames; nil before the
    /// first frame. Only on [queue].
    private func videoFormat() -> DisplayMatch.Format? {
        guard let width = Int(get("video-params/w") ?? ""), width > 0,
              let height = Int(get("video-params/h") ?? ""), height > 0 else { return nil }
        let fps = Double(get("container-fps") ?? "") ?? Double(get("estimated-vf-fps") ?? "") ?? 0
        return DisplayMatch.Format(
            width: width, height: height, fps: fps,
            gamma: get("video-params/gamma"), primaries: get("video-params/primaries")
        )
    }

    /// The file's chapters, in order. Only on [queue].
    private func chapters() -> [MPVChapter] {
        let count = Int(get("chapter-list/count") ?? "") ?? 0
        return (0..<count).compactMap { index in
            let prefix = "chapter-list/\(index)/"
            guard let time = Double(get(prefix + "time") ?? ""), time.isFinite else { return nil }
            let title = get(prefix + "title")?.trimmingCharacters(in: .whitespaces)
            return MPVChapter(title: title?.isEmpty == false ? title : nil, time: max(time, 0))
        }
    }

    /// The file's audio and subtitle tracks, in mpv's order. Only on [queue].
    private func tracks() -> [MPVTrack] {
        let count = Int(get("track-list/count") ?? "") ?? 0
        return (0..<count).compactMap { index in
            let prefix = "track-list/\(index)/"
            let kind: MPVTrack.Kind
            switch get(prefix + "type") {
            case "audio": kind = .audio
            case "sub": kind = .subtitle
            default: return nil
            }
            guard let id = Int(get(prefix + "id") ?? "") else { return nil }
            return MPVTrack(
                kind: kind,
                id: id,
                title: get(prefix + "title"),
                language: get(prefix + "lang"),
                codec: get(prefix + "codec"),
                channels: Int(get(prefix + "demux-channel-count") ?? ""),
                isDefault: get(prefix + "default") == "yes",
                isForced: get(prefix + "forced") == "yes",
                isExternal: get(prefix + "external") == "yes",
                // Not the second subtitle, which Auto Sync has mpv play hidden.
                selected: get(prefix + "selected") == "yes" && get(prefix + "main-selection") != "1",
                externalUrl: get(prefix + "external-filename")
            )
        }
    }

    func command(_ args: [String], reply: UInt64 = 0) {
        guard let handle else { return }
        var cArgs: [UnsafeMutablePointer<CChar>?] = args.map { strdup($0) }
        cArgs.append(nil)
        defer { cArgs.forEach { free($0) } }
        cArgs.withUnsafeMutableBufferPointer { buffer in
            buffer.baseAddress!.withMemoryRebound(to: UnsafePointer<CChar>?.self, capacity: buffer.count) {
                _ = mpv_command_async(handle, reply, $0)
            }
        }
    }

    /// Shuts mpv down. The engine stays alive until its queue has finished with it.
    func stop() {
        guard let mpv = handle else { return }
        handle = nil
        queue.async {
            mpv_set_wakeup_callback(mpv, nil, nil)
            mpv_terminate_destroy(mpv)
            _ = self
        }
    }

    private func readEvents() {
        queue.async { [self] in
            guard let mpv = handle else { return }
            while let event = mpv_wait_event(mpv, 0) {
                let id = event.pointee.event_id
                if id == MPV_EVENT_NONE || id == MPV_EVENT_SHUTDOWN { break }
                if let converted = convert(event.pointee, id: id) {
                    let deliver = onEvent
                    DispatchQueue.main.async { MainActor.assumeIsolated { deliver(converted) } }
                }
            }
        }
    }

    private func convert(_ event: mpv_event, id: mpv_event_id) -> Event? {
        if id == MPV_EVENT_FILE_LOADED { return .fileLoaded(tracks()) }
        if id == MPV_EVENT_COMMAND_REPLY {
            guard let url = takeSubtitleRequest(event.reply_userdata) else { return nil }
            guard event.error >= 0 else { return .subtitleAdded(url: url, trackId: nil) }
            return .subtitleAdded(url: url, trackId: externalTrack(url: url))
        }
        if id == MPV_EVENT_END_FILE {
            guard let data = event.data else { return nil }
            let end = data.assumingMemoryBound(to: mpv_event_end_file.self).pointee
            guard end.reason == MPV_END_FILE_REASON_ERROR else { return nil }
            return .failed(String(cString: mpv_error_string(end.error)))
        }
        guard id == MPV_EVENT_PROPERTY_CHANGE, let data = event.data else { return nil }
        let property = data.assumingMemoryBound(to: mpv_event_property.self).pointee
        let name = String(cString: property.name)
        if name == "track-list" { return .tracks(tracks()) }
        if name == "video-params" { return videoFormat().map(Event.videoFormat) }
        if name == "chapter-list" { return .chapters(chapters()) }
        guard let value = property.data else { return nil }
        if property.format == MPV_FORMAT_DOUBLE {
            let number = value.assumingMemoryBound(to: Double.self).pointee
            switch name {
            case "time-pos": return .position(number)
            case "duration": return .duration(number)
            default: return nil
            }
        }
        guard property.format == MPV_FORMAT_FLAG else { return nil }
        let flag = value.assumingMemoryBound(to: Int32.self).pointee != 0
        switch name {
        case "pause": return .paused(flag)
        case "paused-for-cache": return .buffering(flag)
        case "eof-reached": return flag ? .ended : nil
        default: return nil
        }
    }
}

/// Shows one [MPVEngine], and turns its events into the app's progress and playback reports.
final class MPVViewController: UIViewController {
    private let state: MPVState
    private let url: URL
    private let titleText: String
    private let resume: ResumePoint
    /// Where the audio starts, in milliseconds: the device's delay and the file's.
    private let audioDelayMs: Int
    private let onProgress: (Int64, Int64) -> Void
    private let onPlayback: (PlaybackEvent, Int64, Int64) -> Void
    private let onFailure: (String) -> Void
    private let onFinished: () -> Void
    /// The subtitle style, drawn for the video playing: its HDR colours on HDR video, an ASS
    /// track's outline on an ASS track (the Android TV's rules, [SubtitleStyleSummary.mpvProperties]).
    private var subtitleStyle: SubtitleStyleSummary
    private var isHdrVideo = false
    private var assSelected = false
    /// The profile's skip silence: quiet stretches play faster ([SilenceSkipperSession]).
    private let skipSilence: Bool
    private var silence: SilenceSkipperSession?
    private var silenceTimer: Timer?
    /// The speed chosen in the panel, and skip silence's hurry on top of it.
    private var chosenSpeed = 1.0
    private var silenceFactor = 1.0

    /// The audio mpv starts with.
    struct Audio {
        var languages: [String] = []
        /// mpv's `audio-channels`, or nil for its own.
        var channels: String?
        /// Night mode's and the boost's `af` commands ([PlayerExtrasModel.audioDynamicsCommands]), when either is on.
        var dynamics: [[String]] = []
    }
    private let audio: Audio
    private let isLive: Bool
    /// The Android TV's startup and stall watchdogs, polled while the source plays.
    private let watchdog = PlayerWatchdog()
    private var watchdogTimer: Timer?
    private var watchdogReading = false
    private var fileLoaded = false
    private var inBackground = false
    /// A stall mid-way reopens the source where it was once, as the Android TV's retry does;
    /// a second one gives up on it.
    private var reopened = false

    private var engine: MPVEngine?
    private let metalLayer = MPVMetalLayer()
    private var progressTimer: Timer?
    private var lastEvent: PlaybackEvent?
    /// mpv has said where playback is: until then a save would write 0 over the resume point.
    private var hasPosition = false
    private var observers: [NSObjectProtocol] = []
    /// The window whose display mode was asked for this file: once is enough, and it is put
    /// back on close (the view may have left the window by then).
    private weak var matchedWindow: UIWindow?
    private var matchedDisplay = false
    /// Swipes on the remote's touch surface, for scrubbing by distance. On the window, which
    /// every touch from the remote reaches, without taking them from the focus engine.
    private lazy var swipeRecognizer: UIPanGestureRecognizer = {
        let pan = UIPanGestureRecognizer(target: self, action: #selector(swiped(_:)))
        pan.allowedTouchTypes = [NSNumber(value: UITouch.TouchType.indirect.rawValue)]
        pan.cancelsTouchesInView = false
        return pan
    }()

    init(
        state: MPVState, url: URL, title: String, resume: ResumePoint, audioDelayMs: Int,
        subtitleStyle: SubtitleStyleSummary, skipSilence: Bool, audio: Audio, isLive: Bool,
        onProgress: @escaping (Int64, Int64) -> Void,
        onPlayback: @escaping (PlaybackEvent, Int64, Int64) -> Void,
        onFailure: @escaping (String) -> Void,
        onFinished: @escaping () -> Void
    ) {
        self.state = state
        self.url = url
        self.titleText = title
        self.resume = resume
        self.audioDelayMs = audioDelayMs
        self.subtitleStyle = subtitleStyle
        self.skipSilence = skipSilence
        self.audio = audio
        self.isLive = isLive
        self.onProgress = onProgress
        self.onPlayback = onPlayback
        self.onFailure = onFailure
        self.onFinished = onFinished
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        metalLayer.bounds = view.bounds
        metalLayer.position = CGPoint(x: view.bounds.midX, y: view.bounds.midY)
        metalLayer.contentsScale = UIScreen.main.nativeScale
        metalLayer.framebufferOnly = true
        metalLayer.backgroundColor = UIColor.black.cgColor
        // HDR output needs no layer flag on tvOS (wantsExtendedDynamicRangeContent is macOS and
        // iOS only): with target-colorspace-hint mpv sets the swapchain's HDR colour space through
        // MoltenVK, and the TV's mode follows Match Content.
        view.layer.addSublayer(metalLayer)

        let engine = MPVEngine { [weak self] event in self?.handle(event) }
        self.engine = engine
        let subtitles = subtitleStyle.mpvProperties(isHdr: false, assSelected: false)
        guard engine.start(layer: metalLayer, url: url, title: titleText, resume: resume, subtitleProperties: subtitles, audioDelayMs: audioDelayMs, hdrOutput: MPVHDROutput.isOn,
                           audioLanguages: audio.languages, audioChannels: audio.channels) else {
            onFailure("The player couldn't start.")
            return
        }
        audio.dynamics.forEach { engine.command($0) }
        if skipSilence { startSkippingSilence() }
        watchdogTimer = Timer.scheduledTimer(withTimeInterval: Double(watchdog.pollIntervalMs) / 1000, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.checkWatchdog() }
        }
        progressTimer = Timer.scheduledTimer(withTimeInterval: 10, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.saveProgress() }
        }
        // Coming back from the background with video on leaves a frozen picture.
        observers.append(NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self, weak engine] _ in
            engine?.set("pause", "yes")
            engine?.set("vid", "no")
            MainActor.assumeIsolated { self?.inBackground = true }
        })
        observers.append(NotificationCenter.default.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self, weak engine] _ in
            engine?.set("vid", "auto")
            MainActor.assumeIsolated {
                self?.inBackground = false
                self?.watchdog.reset()
            }
        })
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        // Bounds and position, not frame: the aspect mode may have scaled the layer.
        metalLayer.bounds = view.bounds
        metalLayer.position = CGPoint(x: view.bounds.midX, y: view.bounds.midY)
        applyAspect()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        if swipeRecognizer.view == nil { view.window?.addGestureRecognizer(swipeRecognizer) }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        swipeRecognizer.view?.removeGestureRecognizer(swipeRecognizer)
    }

    @objc private func swiped(_ pan: UIPanGestureRecognizer) {
        guard pan.state == .changed, let surface = pan.view else { return }
        let moved = pan.translation(in: surface).x
        pan.setTranslation(.zero, in: surface)
        guard moved != 0, surface.bounds.width > 0 else { return }
        state.onSwipe?(Double(moved / surface.bounds.width))
    }

    func command(_ text: String) {
        // A seek lands somewhere else: skip silence starts listening afresh.
        if text.hasPrefix("seek") { resetSilence() }
        engine?.command(text)
    }

    func setPaused(_ paused: Bool) { engine?.set("pause", paused ? "yes" : "no") }

    /// One line of the panel's Stream info: a heading when [value] is empty.
    struct InfoRow: Equatable {
        let label: String
        let value: String
    }

    /// What mpv says about the file playing, as the Android TV's Stream info lists it.
    func readStreamInfo(completion: @escaping ([InfoRow]) -> Void) {
        let names = [
            "video-codec", "video-params/w", "video-params/h", "container-fps", "video-bitrate",
            "audio-codec-name", "audio-params/channel-count", "audio-params/samplerate", "audio-bitrate",
            "hwdec-current", "demuxer-cache-duration",
        ]
        engine?.read(names) { values in
            func value(_ index: Int) -> String? { values[index].flatMap { $0.isEmpty ? nil : $0 } }
            func kbps(_ index: Int) -> String? { value(index).flatMap { Double($0) }.map { String(format: "%.0f kb/s", $0 / 1000) } }
            var rows: [InfoRow] = [InfoRow(label: "VIDEO", value: "")]
            if let codec = value(0) { rows.append(InfoRow(label: "Codec", value: codec)) }
            if let width = value(1), let height = value(2) { rows.append(InfoRow(label: "Resolution", value: "\(width)×\(height)")) }
            if let fps = value(3).flatMap { Double($0) } { rows.append(InfoRow(label: "Frame Rate", value: String(format: "%.3g fps", fps))) }
            if let bitrate = kbps(4) { rows.append(InfoRow(label: "Bitrate", value: bitrate)) }
            rows.append(InfoRow(label: "AUDIO", value: ""))
            if let codec = value(5) { rows.append(InfoRow(label: "Codec", value: codec)) }
            if let channels = value(6) { rows.append(InfoRow(label: "Channels", value: channels)) }
            if let rate = value(7).flatMap { Double($0) } { rows.append(InfoRow(label: "Sample Rate", value: String(format: "%.0f Hz", rate))) }
            if let bitrate = kbps(8) { rows.append(InfoRow(label: "Bitrate", value: bitrate)) }
            let decoder = value(9).map { $0 == "no" ? "mpv · software" : "mpv · \($0)" } ?? "mpv"
            rows.append(InfoRow(label: "Player Engine", value: decoder))
            if let buffered = value(10).flatMap { Double($0) } { rows.append(InfoRow(label: "Buffer", value: String(format: "%.0f s", buffered))) }
            completion(rows)
        }
    }

    /// The aspect modes and their scales (shared with the Android TV's).
    static let aspectModes = AspectModes()
    private var aspectMode = "ORIGINAL"
    /// The video's width for each unit of height, once its first frame is decoded; 0 until then.
    private var videoAspect = 0.0

    /// Scales the video's surface for [mode], as the Android TV scales its player's.
    func setAspect(_ mode: String) {
        aspectMode = mode
        applyAspect()
    }

    private func applyAspect() {
        let size = view.bounds.size
        guard size.height > 0 else { return }
        let viewAspect = Double(size.width / size.height)
        let x = Self.aspectModes.scaleX(mode: aspectMode, viewAspect: viewAspect, videoAspect: videoAspect)
        let y = Self.aspectModes.scaleY(mode: aspectMode, viewAspect: viewAspect, videoAspect: videoAspect)
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        metalLayer.setAffineTransform(CGAffineTransform(scaleX: CGFloat(x), y: CGFloat(y)))
        CATransaction.commit()
    }

    /// Night mode or the volume boost changed in the player's panel.
    func setAudioDynamics(_ commands: [[String]]) { commands.forEach { engine?.command($0) } }

    // MARK: Watchdog

    /// Every half second, as on the Android TV: before the first frame, a source that mpv gave up
    /// on, that stops loading or never starts is left for the next one; after it, an end well
    /// short of the length or a wait on the network that never moves reopens the source where
    /// it was, once, then gives up on it ([PlayerWatchdog]).
    private func checkWatchdog() {
        guard let engine, !watchdogReading, !inBackground else { return }
        let started = state.started
        // Paused by you is never a stall; a live channel has no length to end short of.
        if started && isLive { return }
        if !started && state.paused && hasPosition { return }
        watchdogReading = true
        engine.read(["idle-active", "demuxer-cache-duration", "demuxer-cache-idle", "paused-for-cache", "eof-reached"]) { [weak self] values in
            guard let self else { return }
            self.watchdogReading = false
            guard self.engine != nil else { return }
            let cache = Double(values[1] ?? "") ?? -1
            if !self.state.started {
                guard let reason = self.watchdog.startup(
                    idleActive: values[0] == "yes", cacheSec: cache,
                    cacheIdle: values[2] == "yes", fileLoaded: self.fileLoaded
                ) else { return }
                self.stopWatchdog()
                self.onFailure(reason == "idle" ? "This stream couldn't be played." : "The source took too long to respond.")
            } else {
                let now = self.times()
                guard let reason = self.watchdog.midPlayback(
                    userPaused: self.state.paused && values[3] != "yes",
                    pausedForCache: values[3] == "yes",
                    eofReached: values[4] == "yes",
                    cacheSec: cache,
                    positionMs: now?.position ?? 0,
                    durationMs: now?.duration ?? 0
                ) else { return }
                self.recoverFromStall(reason)
            }
        }
    }

    /// The source stopped mid-way: reopened where it was, the first time.
    private func recoverFromStall(_ reason: String) {
        guard !reopened, let engine else {
            stopWatchdog()
            onFailure(reason == "early-end" ? "Fetch couldn't reach the source." : "The source took too long to respond.")
            return
        }
        reopened = true
        saveProgress()
        watchdog.reset()
        state.buffering = true
        engine.set("start", String(format: "%.1f", state.position))
        engine.command(["loadfile", url.absoluteString, "replace"])
        // An end short of the length left mpv paused on its last frame (keep-open).
        engine.set("pause", "no")
    }

    private func stopWatchdog() {
        watchdogTimer?.invalidate()
        watchdogTimer = nil
    }

    func selectAudio(_ id: Int) { engine?.set("aid", String(id)) }

    /// Shows subtitle track [id], or none.
    func selectSubtitles(_ id: Int?) {
        // mpv won't show a track that Auto Sync has it playing hidden.
        engine?.set("secondary-sid", "no")
        engine?.set("sid", id.map(String.init) ?? "no")
    }

    func removeSubtitle(_ id: Int) { engine?.command(["sub-remove", String(id)]) }

    /// Plays subtitle track [id] of the file without showing it, for Auto Sync to read; nil ends that.
    func setHiddenSubtitle(_ id: Int?) {
        engine?.set("secondary-sub-visibility", "no")
        engine?.set("secondary-sid", id.map(String.init) ?? "no")
    }

    /// What the hidden subtitle track says now: when its line starts and ends, and its text ("" for none).
    func readHiddenSubtitle() async -> (start: String, end: String, text: String) {
        guard let engine else { return ("", "", "") }
        return await withCheckedContinuation { continuation in
            engine.read(["secondary-sub-start", "secondary-sub-end", "secondary-sub-text"]) { values in
                continuation.resume(returning: (values[0] ?? "", values[1] ?? "", values[2] ?? ""))
            }
        }
    }

    func apply(_ style: SubtitleStyleSummary) {
        subtitleStyle = style
        applySubtitleStyle()
    }

    private func applySubtitleStyle() {
        subtitleStyle.mpvProperties(isHdr: isHdrVideo, assSelected: assSelected).forEach { engine?.set($0.name, $0.value) }
    }

    func setSubtitleDelay(_ seconds: Double) { engine?.set("sub-delay", String(format: "%.2f", seconds)) }

    /// Audio [ms] milliseconds later (earlier below 0).
    func setAudioDelay(ms: Int) { engine?.set("audio-delay", String(format: "%.3f", Double(ms) / 1000)) }

    func setSpeed(_ speed: Double) {
        chosenSpeed = speed
        applySpeed()
    }

    private func applySpeed() {
        engine?.set("speed", String(format: "%.2f", chosenSpeed * silenceFactor))
    }

    // MARK: Skip silence

    /// The level meter goes on the audio, and its level is read a few times a second: a quiet
    /// stretch that lasts plays faster until there's sound again, as the Android TV's skip silence.
    private func startSkippingSilence() {
        let session = SilenceSkipperSession()
        silence = session
        engine?.command(["af", "add", session.filter])
        let interval = Double(session.pollMs) / 1000
        silenceTimer = Timer.scheduledTimer(withTimeInterval: interval, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.readSilence() }
        }
    }

    private func readSilence() {
        guard let silence, let engine, !state.paused, state.started else { return }
        engine.read(silence.metadataProperty) { [weak self] metadata in
            guard let self, let factor = self.silence?.sample(metadata: metadata, nowSec: Date().timeIntervalSince1970) else { return }
            self.silenceFactor = factor.doubleValue
            self.applySpeed()
        }
    }

    private func resetSilence() {
        guard let factor = silence?.reset() else { return }
        silenceFactor = factor.doubleValue
        applySpeed()
    }

    /// Loads a subtitle file from [url]; [MPVState.lastSubtitleLoad] says how it went.
    func addSubtitle(url: String, title: String, language: String) {
        engine?.addSubtitle(url: url, title: title, language: language)
    }

    /// The player is going away: report where it stopped, then shut mpv down.
    func close() {
        saveProgress()
        if lastEvent != nil { report(.stopped) }
        progressTimer?.invalidate()
        progressTimer = nil
        stopWatchdog()
        silenceTimer?.invalidate()
        silenceTimer = nil
        silence = nil
        swipeRecognizer.view?.removeGestureRecognizer(swipeRecognizer)
        observers.forEach(NotificationCenter.default.removeObserver)
        observers = []
        engine?.stop()
        engine = nil
        if matchedDisplay {
            (matchedWindow ?? view.window)?.avDisplayManager.preferredDisplayCriteria = nil
            matchedWindow = nil
        }
    }

    private func handle(_ event: MPVEngine.Event) {
        switch event {
        case .position(let seconds):
            state.position = seconds
            hasPosition = true
            if !state.paused && seconds > 0 {
                // Playing: the loading screen goes, also for a channel with no length to report.
                state.started = true
                report(.started)
            }
        case .duration(let seconds):
            state.duration = seconds
        case .paused(let paused):
            state.paused = paused
            if paused { resetSilence() }
            report(paused ? .paused : .started)
        case .buffering(let buffering):
            state.buffering = buffering
        case .tracks(let tracks):
            state.tracks = tracks
            followSubtitleTrack(tracks)
        case .fileLoaded(let tracks):
            fileLoaded = true
            // mpv lists tracks before the file is open too (an empty list): only now are they all known.
            state.tracks = tracks
            state.tracksLoaded = true
            followSubtitleTrack(tracks)
        case .subtitleAdded(let url, let trackId):
            state.subtitleLoads += 1
            state.lastSubtitleLoad = MPVState.SubtitleLoad(id: state.subtitleLoads, url: url, trackId: trackId)
        case .chapters(let chapters):
            state.chapters = chapters
        case .videoFormat(let format):
            if format.height > 0 {
                videoAspect = Double(format.width) / Double(format.height)
                applyAspect()
            }
            // HDR video takes the profile's HDR subtitle colours.
            let hdr = DisplayMatch.dynamicRange(of: format) != .sdr
            if hdr != isHdrVideo {
                isHdrVideo = hdr
                applySubtitleStyle()
            }
            guard !matchedDisplay, let criteria = DisplayMatch.criteria(for: format), let window = view.window else { return }
            // Switches only when Match Content is on (Settings › Video and Audio), as for Apple's player.
            window.avDisplayManager.preferredDisplayCriteria = criteria
            matchedWindow = window
            matchedDisplay = true
        case .ended:
            // Well short of the length it's a dropped connection, not the end: the watchdog
            // reopens the source there ([checkWatchdog]) rather than closing it as watched.
            if !isLive, let now = times(), watchdog.isEarlyEnd(positionMs: now.position, durationMs: now.duration) { return }
            // The end: recorded as finished, and the player closes.
            saveProgress()
            report(.stopped)
            onFinished()
        case .failed(let message):
            onFailure("The player couldn't open it (\(message)).")
        }
    }

    /// An ASS track gets a thicker outline, as on the Android TV: drawn again when that changes.
    private func followSubtitleTrack(_ tracks: [MPVTrack]) {
        let ass = tracks.contains { $0.kind == .subtitle && $0.selected && ["ass", "ssa"].contains($0.codec?.lowercased() ?? "") }
        guard ass != assSelected else { return }
        assSelected = ass
        applySubtitleStyle()
    }

    /// Tells the app once per change: started (or carried on), paused, stopped.
    private func report(_ event: PlaybackEvent) {
        guard event != lastEvent, lastEvent != .stopped, let now = times() else { return }
        if event == .paused && lastEvent == nil { return }
        if event == .started { state.buffering = false }
        lastEvent = event
        onPlayback(event, now.position, now.duration)
    }

    private func saveProgress() {
        guard hasPosition, let now = times() else { return }
        onProgress(now.position, now.duration)
    }

    private func times() -> (position: Int64, duration: Int64)? {
        let duration = state.duration
        let position = state.position
        guard duration.isFinite, duration > 0, position.isFinite else { return nil }
        return (position: Int64(position * 1000), duration: Int64(duration * 1000))
    }
}

/// The TV's frame rate and dynamic range for a video mpv plays, as Apple's player asks for its
/// own: tvOS switches to them when the viewer turned on Match Content (Settings › Video and
/// Audio), and the app puts the TV back when the player closes. The Android TV's frame-rate
/// matching, which on Apple TV the system setting turns on and off.
enum DisplayMatch {
    struct Format: Equatable {
        let width: Int
        let height: Int
        /// Frames per second; 0 when the file doesn't say.
        let fps: Double
        /// mpv's `video-params/gamma`: "pq" (HDR10, Dolby Vision's base), "hlg", "bt.1886"...
        let gamma: String?
        /// mpv's `video-params/primaries`: "bt.2020", "bt.709"...
        let primaries: String?
    }

    enum DynamicRange: Equatable {
        case sdr, hdr10, hlg
    }

    static func dynamicRange(of format: Format) -> DynamicRange {
        switch format.gamma?.lowercased() {
        case "pq": return .hdr10
        case "hlg": return .hlg
        default: return .sdr
        }
    }

    /// The refresh rate to ask for: the file's frame rate when it is a real one (a TV has
    /// nothing below 23.976 or above 60), else nil, leaving the rate as it is.
    static func refreshRate(of format: Format) -> Float? {
        guard format.fps.isFinite, format.fps >= 23, format.fps <= 61 else { return nil }
        return Float(format.fps)
    }

    static func criteria(for format: Format) -> AVDisplayCriteria? {
        let range = dynamicRange(of: format)
        guard let rate = refreshRate(of: format) else { return nil }
        let transfer: CFString
        let primaries: CFString
        let matrix: CFString
        switch range {
        case .hdr10:
            transfer = kCMFormatDescriptionTransferFunction_SMPTE_ST_2084_PQ
            primaries = kCMFormatDescriptionColorPrimaries_ITU_R_2020
            matrix = kCMFormatDescriptionYCbCrMatrix_ITU_R_2020
        case .hlg:
            transfer = kCMFormatDescriptionTransferFunction_ITU_R_2100_HLG
            primaries = kCMFormatDescriptionColorPrimaries_ITU_R_2020
            matrix = kCMFormatDescriptionYCbCrMatrix_ITU_R_2020
        case .sdr:
            transfer = kCMFormatDescriptionTransferFunction_ITU_R_709_2
            primaries = format.primaries?.lowercased() == "bt.2020"
                ? kCMFormatDescriptionColorPrimaries_ITU_R_2020 : kCMFormatDescriptionColorPrimaries_ITU_R_709_2
            matrix = kCMFormatDescriptionYCbCrMatrix_ITU_R_709_2
        }
        let extensions: [CFString: Any] = [
            kCMFormatDescriptionExtension_TransferFunction: transfer,
            kCMFormatDescriptionExtension_ColorPrimaries: primaries,
            kCMFormatDescriptionExtension_YCbCrMatrix: matrix,
        ]
        var description: CMVideoFormatDescription?
        let status = CMVideoFormatDescriptionCreate(
            allocator: kCFAllocatorDefault,
            codecType: range == .sdr ? kCMVideoCodecType_H264 : kCMVideoCodecType_HEVC,
            width: Int32(clamping: format.width),
            height: Int32(clamping: format.height),
            extensions: extensions as CFDictionary,
            formatDescriptionOut: &description
        )
        guard status == noErr, let description else { return nil }
        return AVDisplayCriteria(refreshRate: rate, formatDescription: description)
    }
}
