import AVKit
import Combine
import CoreMedia
import FetchShared
import SwiftUI

/// Plays one source, resuming where it was left, saving the position every few seconds and on
/// the way out, and reporting start, pause and stop for watch sync.
///
/// Two engines (plans/026, phase 6): Apple's AVPlayer for HLS and MP4/MOV, where it does Dolby
/// Vision and Atmos best, and mpv (MPVKit, `MPVPlayer.swift`) for everything else, MKV
/// included. A source AVPlayer can't open is tried in mpv before giving up. Which engine stays
/// for which format is decided on a real Apple TV in #1543.
struct PlayerView: View {
    let link: String
    let title: String
    /// Where to start: a position kept here, or Trakt's percentage.
    let resume: ResumePoint
    /// Position and duration in milliseconds, every few seconds and on the way out.
    let onProgress: (Int64, Int64) -> Void
    /// Playback started or carried on, paused, or ended (the player closed); with position and duration.
    var onPlayback: (PlaybackEvent, Int64, Int64) -> Void = { _, _, _ in }
    /// Skip segments, Up Next and the sleep timer, for both engines.
    let extras: PlayerExtrasModel
    /// The addon's audio delay for this file, in milliseconds (mpv only).
    var audioDelayMs = 0

    enum Engine {
        case apple, mpv
    }

    @Environment(\.dismiss) private var dismiss
    @State private var failure: String?
    /// The source had played before it failed.
    @State private var failedAfterStarting = false
    @State private var engine: Engine?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
                // Nothing idles over a video: Ambient Mode waits until the player closes.
                .ambientSuspended()
            if let failure = failure ?? (URL(string: link) == nil ? "The link isn't a valid address." : nil) {
                VStack(spacing: 24) {
                    Text("This source can't be played").font(.title2.bold())
                    Text(tr(failure)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    HStack(spacing: 30) {
                        ForEach(ExternalPlayer.installed) { player in
                            Button(tr("Open in %@", player.name)) {
                                Task {
                                    if await player.open(link, subtitle: extras.externalSubtitleUrl) { dismiss() }
                                }
                            }
                        }
                        if let recover = extras.recoverFromFailure {
                            Button("Choose another source") { _ = recover(failedAfterStarting, true) }
                        }
                        Button("Back") { dismiss() }
                    }
                }
                .padding(80)
            } else if let url = URL(string: link) {
                switch engine ?? Self.engine(for: link) {
                case .apple:
                    SystemPlayer(url: url, title: title, resume: resume, extras: extras, onProgress: recordProgress, onPlayback: onPlayback,
                                 onEnded: { if !extras.ended() { dismiss() } }) { message, started in
                        if started {
                            // Failed mid-way: mpv would start again from the old resume point.
                            fail(message, started: true)
                        } else {
                            // Not something AVPlayer opens after all (a debrid link without an extension).
                            engine = .mpv
                        }
                    }
                    .ignoresSafeArea()
                case .mpv:
                    MPVPlayer(url: url, title: title, resume: resume, extras: extras, streamAudioDelayMs: audioDelayMs, onProgress: recordProgress, onPlayback: onPlayback) { message in
                        fail(message, started: extras.hasPlayed)
                    }
                }
            }
        }
        .onAppear {
            if LastPlayedStream.link != link {
                LastPlayedStream.link = link
                LastPlayedStream.durationMs = 0
            }
        }
    }

    /// Passes progress on, keeping the length for Settings › Advanced's speed test.
    private func recordProgress(_ position: Int64, _ duration: Int64) {
        if duration > 0 { LastPlayedStream.durationMs = duration }
        onProgress(position, duration)
    }

    /// Shows why the source failed, unless the profile's "Try the next stream when one fails"
    /// already has another one opening in its place.
    private func fail(_ message: String, started: Bool) {
        failedAfterStarting = started
        if extras.recoverFromFailure?(started, false) == true { return }
        failure = message
    }

    /// AVPlayer for HLS and MP4/MOV, judged from the address (an HLS playlist named anywhere in
    /// it, as in `play?file=index.m3u8`); mpv for the rest, which plays HLS too, and for HLS
    /// while Night mode or a volume boost is on.
    static func engine(for link: String) -> Engine {
        let path = (URL(string: link)?.path ?? link).lowercased()
        // Apple's player gives an HLS stream's sound no way in for either; mpv's filters have both.
        if link.lowercased().contains(".m3u8") { return NightModeAudio.isProcessing ? .mpv : .apple }
        return [".mp4", ".m4v", ".mov"].contains { path.hasSuffix($0) } ? .apple : .mpv
    }
}

enum PlaybackEvent {
    case started, paused, stopped
}

private struct SystemPlayer: UIViewControllerRepresentable {
    let url: URL
    let title: String
    let resume: ResumePoint
    let extras: PlayerExtrasModel
    let onProgress: (Int64, Int64) -> Void
    let onPlayback: (PlaybackEvent, Int64, Int64) -> Void
    /// Played to the end.
    let onEnded: () -> Void
    /// Why it failed, and whether it had started playing.
    let onFailure: (String, Bool) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onProgress: onProgress, onPlayback: onPlayback, onFailure: onFailure)
    }

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let item = AVPlayerItem(url: url)
        let titleItem = AVMutableMetadataItem()
        titleItem.identifier = .commonIdentifierTitle
        titleItem.value = title as NSString
        item.externalMetadata = [titleItem]
        // The profile's resolution cap for adaptive streams (an HLS stream's variants), as the Android TV's.
        let maxHeight = Int(extras.display.maxVideoHeight)
        if maxHeight > 0 {
            item.preferredMaximumResolution = CGSize(width: (Double(maxHeight) * 16 / 9).rounded(.up), height: Double(maxHeight))
        }
        item.textStyleRules = SubtitleTextStyle.rules(for: extras.display.subtitles)

        let player = AVPlayer(playerItem: item)
        // Night mode and the volume boost: the Android TV's compressor and limiter on the file's
        // audio (a file Apple's player reads itself).
        if NightModeAudio.isProcessing {
            Task { @MainActor in await NightModeAudio.apply(to: item) }
        }
        // The profile's audio languages, best first ("Preferred" and "Secondary audio language"),
        // as the Android TV asks its player for them; none leaves the file's default track.
        let languages = extras.audioLanguages
        if !languages.isEmpty {
            let criteria = AVPlayerMediaSelectionCriteria(preferredLanguages: languages, preferredMediaCharacteristics: nil)
            player.setMediaSelectionCriteria(criteria, forMediaCharacteristic: .audible)
        }
        let controller = AVPlayerViewController()
        controller.player = player
        context.coordinator.attach(player: player, item: item, resume: resume)
        context.coordinator.attach(extras: extras, to: controller, onEnded: onEnded)
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {}

    static func dismantleUIViewController(_ controller: AVPlayerViewController, coordinator: Coordinator) {
        coordinator.saveNow()
        coordinator.stopped()
        controller.player?.pause()
        coordinator.detach()
    }

    final class Coordinator {
        private let onProgress: (Int64, Int64) -> Void
        private let onPlayback: (PlaybackEvent, Int64, Int64) -> Void
        private let onFailure: (String, Bool) -> Void
        private var player: AVPlayer?
        private var timeObserver: Any?
        private var statusObservation: NSKeyValueObservation?
        private var rateObservation: NSKeyValueObservation?
        private var endObserver: NSObjectProtocol?
        /// What the website was last told, so a stall or a seek isn't reported as a pause.
        private var lastEvent: PlaybackEvent?
        /// It has played, even if no report went out (duration not known yet): a failure now
        /// shows the error rather than starting again in mpv from the old resume point.
        private var started = false
        private var extrasObserver: Any?
        private var extrasChanges: Set<AnyCancellable> = []
        /// The Android TV's startup and stall watchdogs ([PlayerWatchdog]), on what Apple's player
        /// has buffered ahead: a source that never starts, or stops mid-way and doesn't recover.
        private let watchdog = PlayerWatchdog()
        private var watchdogTimer: Timer?
        private var failedObserver: NSObjectProtocol?
        private var gaveUp = false
        private var onEnded: () -> Void = {}
        private weak var extras: PlayerExtrasModel?
        /// Track memory in Apple's player: the file's audio and subtitle groups, what was last
        /// selected in them (by Fetch or by you), and the notice that a selection changed.
        private var tracksRestored = false
        private var audibleGroup: AVMediaSelectionGroup?
        private var legibleGroup: AVMediaSelectionGroup?
        private var lastAudio: AVMediaSelectionOption?
        private var lastLegible: AVMediaSelectionOption?
        private var selectionObserver: NSObjectProtocol?

        init(
            onProgress: @escaping (Int64, Int64) -> Void,
            onPlayback: @escaping (PlaybackEvent, Int64, Int64) -> Void,
            onFailure: @escaping (String, Bool) -> Void
        ) {
            self.onProgress = onProgress
            self.onPlayback = onPlayback
            self.onFailure = onFailure
        }

        func attach(player: AVPlayer, item: AVPlayerItem, resume: ResumePoint) {
            self.player = player
            statusObservation = item.observe(\.status, options: [.new]) { [weak self] item, _ in
                DispatchQueue.main.async {
                    switch item.status {
                    case .readyToPlay:
                        if player.currentTime().seconds < 1 {
                            // Trakt's percentage once the length is known; a live stream has none.
                            let length = item.duration.isNumeric ? item.duration.seconds : 0
                            let start = resume.seconds > 0 ? resume.seconds : resume.percent / 100 * length
                            if start > 0 {
                                player.seek(to: CMTime(seconds: start, preferredTimescale: 600))
                            }
                        }
                        player.play()
                        self?.restoreTracks(item)
                    case .failed:
                        self?.giveUp(item.error?.localizedDescription ?? "The player couldn't open it.")
                    default:
                        break
                    }
                }
            }
            rateObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
                DispatchQueue.main.async {
                    switch player.timeControlStatus {
                    case .playing:
                        if let self, !self.started {
                            self.started = true
                            MainActor.assumeIsolated { self.extras?.liveStarted?() }
                        }
                        self?.report(.started)
                    case .paused: self?.report(.paused)
                    default: break
                    }
                }
            }
            // Played to the end: the watch is recorded now, not when the player closes.
            endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
                DispatchQueue.main.async {
                    self?.report(.stopped)
                    self?.onEnded()
                }
            }
            timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 10, preferredTimescale: 1), queue: .main) { [weak self] _ in
                self?.saveNow()
            }
            // Stopped mid-way (the connection dropped): Apple's player says so with this.
            failedObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main) { [weak self] note in
                let error = note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error
                self?.giveUp(error?.localizedDescription ?? "Fetch couldn't reach the source.")
            }
            watchdogTimer = Timer.scheduledTimer(withTimeInterval: Double(watchdog.pollIntervalMs) / 1000, repeats: true) { [weak self] _ in
                self?.checkWatchdog()
            }
        }

        /// Every half second: before the first frame, a source that doesn't open or stops
        /// loading; after it, a wait on the network that doesn't move (not a live stream, nor a
        /// pause of yours). Not while the app is in the background.
        private func checkWatchdog() {
            guard !gaveUp, let player, let item = player.currentItem, item.status != .failed,
                  UIApplication.shared.applicationState == .active else { return }
            let ahead = Self.bufferedAhead(item, at: player.currentTime())
            if !started {
                // Paused by you before it started: nothing to time.
                if item.status == .readyToPlay && player.timeControlStatus == .paused { return }
                let ready = item.status == .readyToPlay
                guard let reason = watchdog.startup(
                    idleActive: false, cacheSec: ready ? ahead : -1,
                    cacheIdle: item.isPlaybackBufferFull, fileLoaded: ready
                ) else { return }
                giveUp(reason == "idle" ? "This stream couldn't be played." : "The source took too long to respond.")
            } else {
                guard item.duration.isNumeric, let now = times() else { return }
                guard let reason = watchdog.midPlayback(
                    userPaused: player.timeControlStatus == .paused,
                    pausedForCache: player.timeControlStatus == .waitingToPlayAtSpecifiedRate,
                    eofReached: false,
                    cacheSec: ahead,
                    positionMs: now.position,
                    durationMs: now.duration
                ) else { return }
                giveUp(reason == "early-end" ? "Fetch couldn't reach the source." : "The source took too long to respond.")
            }
        }

        /// Seconds loaded ahead of [time]; 0 when nothing past it is.
        private static func bufferedAhead(_ item: AVPlayerItem, at time: CMTime) -> Double {
            for value in item.loadedTimeRanges {
                let range = value.timeRangeValue
                if range.containsTime(time) { return max(range.end.seconds - time.seconds, 0) }
            }
            return 0
        }

        /// Gives up on this source once: the player shows why, or moves on to another.
        private func giveUp(_ message: String) {
            guard !gaveUp else { return }
            gaveUp = true
            watchdogTimer?.invalidate()
            watchdogTimer = nil
            saveNow()
            onFailure(message, started)
        }

        /// Skip and Up Next as Apple's player offers them: buttons over the video (its contextual
        /// actions); the sources, the show's episodes and the sleep timer in the transport bar's menus.
        func attach(extras: PlayerExtrasModel, to controller: AVPlayerViewController, onEnded: @escaping () -> Void) {
            self.onEnded = onEnded
            self.extras = extras
            // Built on the main thread (makeUIViewController), as every callback below runs.
            MainActor.assumeIsolated {
                extras.seek = { [weak self] seconds in
                    self?.player?.seek(to: CMTime(seconds: seconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
                }
                extrasObserver = player?.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main) { [weak self] time in
                    // A live stream behind its window's edge offers Go live, as on the Android TV.
                    if let item = self?.player?.currentItem {
                        let behind = (Self.secondsBehindLive(item, at: time) ?? 0) > Self.liveEdgeTolerance
                        MainActor.assumeIsolated {
                            if extras.behindLive != behind { extras.behindLive = behind }
                        }
                    }
                    guard let now = self?.times() else { return }
                    MainActor.assumeIsolated {
                        extras.update(position: Double(now.position) / 1000, duration: Double(now.duration) / 1000, controlsVisible: false)
                    }
                }
                extras.goLive = { [weak self] in
                    guard let player = self?.player, let item = player.currentItem,
                          let edge = Self.liveEdge(item) else { return }
                    player.seek(to: edge)
                    player.play()
                }
                // Aspect modes: Fit, Crop and Stretch by the controller's video gravity; the zooms and
                // the two fits scale its video layer, when one can be found, as mpv scales its own.
                extras.aspectZooms = Self.playerLayer(in: controller.view.layer) != nil
                extras.applyAspect = { [weak controller] mode in
                    guard let controller else { return }
                    MainActor.assumeIsolated { Self.applyAspect(mode, to: controller) }
                }
                // Video quality: the HLS master playlist's sizes, held as a cap on Apple's player.
                extras.applyMaxHeight = { [weak self] height in
                    guard let item = self?.player?.currentItem else { return }
                    item.preferredMaximumResolution = height > 0
                        ? CGSize(width: (Double(height) * 16 / 9).rounded(.up), height: Double(height))
                        : .zero
                }
                // Why the channel before is back, once the player is on screen to say it.
                if let text = extras.openingAlert {
                    extras.openingAlert = nil
                    Task { @MainActor [weak extras] in
                        try? await Task.sleep(nanoseconds: 1_000_000_000)
                        extras?.announce?(text)
                    }
                }
                if let asset = player?.currentItem?.asset as? AVURLAsset { extras.loadQualities(of: asset.url) }
                // The Sources menu fills in as the addons answer.
                extras.loadSources()
                extras.loadQueue()
                extras.queueSaveFailed = { [weak controller] in
                    guard let controller, controller.presentedViewController == nil else { return }
                    let alert = UIAlertController(title: tr("Couldn't save the queue. Try again."), message: nil, preferredStyle: .alert)
                    alert.addAction(UIAlertAction(title: tr("OK"), style: .default))
                    controller.present(alert, animated: true)
                }
                // How a marker report or submission went, as Apple's player draws no notes. Once
                // this player has gone (mpv took over after it failed to open), mpv's note says it.
                extras.announce = { [weak controller, weak extras] text in
                    guard let controller, controller.viewIfLoaded?.window != nil else {
                        extras?.show(note: text)
                        return
                    }
                    guard controller.presentedViewController == nil else { return }
                    let alert = UIAlertController(title: text, message: nil, preferredStyle: .alert)
                    alert.addAction(UIAlertAction(title: tr("OK"), style: .default))
                    controller.present(alert, animated: true)
                }
                extras.objectWillChange.merge(with: SleepTimer.shared.objectWillChange)
                    .receive(on: DispatchQueue.main)
                    .sink { [weak controller] _ in
                        guard let controller else { return }
                        MainActor.assumeIsolated { Self.showExtras(extras, on: controller) }
                    }
                    .store(in: &extrasChanges)
                Self.showExtras(extras, on: controller)
            }
        }

        @MainActor
        private static func showExtras(_ extras: PlayerExtrasModel, on controller: AVPlayerViewController) {
            var actions: [UIAction] = []
            if let left = extras.stillWatching {
                // "Are you still watching?": Menu leaves Apple's player, so both answers are buttons.
                actions.append(UIAction(title: tr("Keep Watching"), image: UIImage(systemName: "play.fill")) { _ in extras.keepWatching() })
                actions.append(UIAction(title: tr("Stopping in %@", String(left))) { _ in extras.stopWatching() })
            } else if let next = extras.upNext {
                let title = extras.countdown.map { tr("Next Episode in %@", String($0)) } ?? tr("Next Episode · %@", "S\(next.season) E\(next.episode)")
                actions.append(UIAction(title: title, image: UIImage(systemName: "forward.end.fill")) { _ in extras.playNextNow() })
                // Menu leaves Apple's player, so keeping on watching is a button of its own.
                actions.append(UIAction(title: tr("Keep Watching")) { _ in extras.dismissUpNext() })
            } else if extras.recommending, let first = extras.recommendations.first {
                actions.append(UIAction(title: tr("Watch next: %@", first.name), image: UIImage(systemName: "sparkles")) { _ in extras.openRecommendations() })
                actions.append(UIAction(title: tr("Keep Watching")) { _ in extras.dismissRecommendations() })
            } else if let skip = extras.skipButton {
                actions.append(UIAction(title: tr(skip.label), image: UIImage(systemName: "forward.end.fill")) { _ in extras.skip() })
            } else if extras.behindLive {
                // Back to now after pausing or rewinding a live stream, as on the Android TV.
                actions.append(UIAction(title: tr("Go live"), image: UIImage(systemName: "dot.radiowaves.left.and.right")) { _ in extras.goLive() })
            } else if let suggestions = extras.preferSuggestions {
                // "Prefer this next time?": a button for each, and Not now, as on the Android TV.
                for (index, suggestion) in suggestions.enumerated() {
                    let label = PlayerExtrasModel.preferenceLabel(suggestion)
                    actions.append(UIAction(title: tr("Prefer %@", label), image: UIImage(systemName: "star")) { _ in extras.preferNextTime(index) })
                }
                actions.append(UIAction(title: tr("Not now")) { _ in extras.dismissPreferNextTime() })
            }
            if controller.contextualActions.map(\.title) != actions.map(\.title) {
                controller.contextualActions = actions
            }
            let timer = SleepTimer.shared
            let rows: [UIAction] = [UIAction(title: tr("Off"), state: timer.choice == nil ? .on : .off) { _ in timer.set(nil) }] +
                SleepTimer.choices.map { choice in
                    UIAction(title: choice.label, state: timer.choice == choice ? .on : .off) { _ in timer.set(choice) }
                }
            // The Android TV's "Custom…": any length, every 5 minutes up to four hours.
            let custom = UIMenu(title: timer.isCustom ? timer.choice?.label ?? tr("Custom…") : tr("Custom…"), options: .singleSelection,
                                children: SleepTimer.customMinutes.map { minutes in
                                    let choice = SleepTimer.Choice.minutes(minutes)
                                    return UIAction(title: choice.label, state: timer.choice == choice ? .on : .off) { _ in timer.set(choice) }
                                })
            let menu = UIMenu(title: timer.status ?? tr("Sleep timer"), image: UIImage(systemName: "moon.zzz"), options: .singleSelection, children: rows + [custom])
            var menus: [UIMenuElement] = channelMenus(extras)
            if let sources = sourcesMenu(extras, on: controller) { menus.append(sources) }
            if let episodes = episodesMenu(extras) { menus.append(episodes) }
            if let queue = queueMenu(extras) { menus.append(queue) }
            if let markers = SkipMarkerMenu.make(extras) { menus.append(markers) }
            if let quality = qualityMenu(extras) { menus.append(quality) }
            menus.append(aspectMenu(extras))
            if let night = nightModeAction(extras, on: controller) { menus.append(night) }
            if let boost = boostMenu(extras, on: controller) { menus.append(boost) }
            menus.append(menu)
            controller.transportBarCustomMenuItems = menus
        }

        /// Most channels the Channels menu lists, from the one playing on.
        private static let menuChannels = 60

        /// A Live TV channel's: the channel before and after, Last channel, and the channels from
        /// this one on. Apple's player keeps left and right for itself, so they are on its bar.
        @MainActor
        private static func channelMenus(_ extras: PlayerExtrasModel) -> [UIMenuElement] {
            guard let tuneTo = extras.tuneTo else { return [] }
            var items: [UIMenuElement] = []
            if let zap = extras.zap {
                items.append(UIAction(title: tr("Previous channel"), image: UIImage(systemName: "chevron.down")) { _ in zap(-1) })
                items.append(UIAction(title: tr("Next channel"), image: UIImage(systemName: "chevron.up")) { _ in zap(1) })
            }
            if let last = extras.lastChannel {
                items.append(UIAction(title: tr("Last channel"), subtitle: last.name, image: UIImage(systemName: "arrow.uturn.backward")) { _ in tuneTo(last) })
            }
            if !extras.channels.isEmpty {
                let rows = extras.channels.prefix(menuChannels).enumerated().map { index, channel in
                    UIAction(title: extras.channelLabel(channel), state: index == 0 ? .on : .off) { _ in
                        if index > 0 { tuneTo(channel) }
                    }
                }
                items.append(UIMenu(title: tr("Channels"), image: UIImage(systemName: "list.bullet"), children: rows))
            }
            return items
        }

        /// Night mode, as in the Android TV's Audio panel and mpv's: kept for every video. Not for
        /// an HLS stream, which Apple's player gives no audio to compress (with Night mode on, one
        /// opens in mpv instead).
        @MainActor
        private static func nightModeAction(_ extras: PlayerExtrasModel, on controller: AVPlayerViewController) -> UIAction? {
            guard let item = controller.player?.currentItem, let asset = item.asset as? AVURLAsset,
                  NightModeAudio.supports(asset.url.absoluteString) else { return nil }
            let on = NightModeAudio.isOn
            return UIAction(
                title: tr(on ? "Night mode: ON" : "Night mode: OFF"),
                subtitle: tr("Quieter loud scenes, clearer dialogue"),
                image: UIImage(systemName: "moon.stars"),
                state: on ? .on : .off
            ) { [weak controller, weak item] _ in
                NightModeAudio.setOn(!on)
                Task { @MainActor in
                    if let item { await NightModeAudio.apply(to: item) }
                    if let controller { showExtras(extras, on: controller) }
                }
            }
        }

        /// The volume boost, as in mpv's Audio column: 0 to 10 dB, and whether it's kept. Not for
        /// an HLS stream, as Night mode.
        @MainActor
        private static func boostMenu(_ extras: PlayerExtrasModel, on controller: AVPlayerViewController) -> UIMenu? {
            guard let item = controller.player?.currentItem, let asset = item.asset as? AVURLAsset,
                  NightModeAudio.supports(asset.url.absoluteString) else { return nil }
            let rows: [UIAction] = (0...AudioBoost.maxDb).map { db in
                UIAction(title: AudioBoost.label(db), state: AudioBoost.db == db ? .on : .off) { [weak controller, weak item] _ in
                    AudioBoost.set(db)
                    Task { @MainActor in
                        if let item { await NightModeAudio.apply(to: item) }
                        if let controller { showExtras(extras, on: controller) }
                    }
                }
            }
            let persists = AudioBoost.persists
            let keep = UIAction(title: tr(persists ? "Persist between sessions: ON" : "Persist between sessions: OFF"),
                                state: persists ? .on : .off) { [weak controller] _ in
                AudioBoost.persists = !persists
                if let controller { showExtras(extras, on: controller) }
            }
            let choices = UIMenu(title: "", options: [.displayInline, .singleSelection], children: rows)
            return UIMenu(title: tr("Amplification (PCM)"), image: UIImage(systemName: "speaker.wave.3"), children: [keep, choices])
        }

        /// Video quality for an HLS stream: Auto, then its sizes highest first (the Android TV's
        /// picker). A size holds Apple's player under it; it may still drop lower on a slow link.
        @MainActor
        private static func qualityMenu(_ extras: PlayerExtrasModel) -> UIMenu? {
            guard !extras.qualityOptions.isEmpty else { return nil }
            let choice = extras.qualityChoice
            let rows: [UIAction] = [UIAction(title: tr("Auto"), state: choice == 0 ? .on : .off) { _ in extras.chooseQuality(0) }] +
                extras.qualityOptions.map { height in
                    UIAction(title: "\(height)p", state: choice == height ? .on : .off) { _ in extras.chooseQuality(height) }
                }
            return UIMenu(title: tr("Video quality"), image: UIImage(systemName: "slider.horizontal.3"), options: .singleSelection, children: rows)
        }

        /// The Android TV's aspect modes, as mpv offers them; without a video layer to scale, only
        /// those the video gravity does.
        @MainActor
        private static func aspectMenu(_ extras: PlayerExtrasModel) -> UIMenu {
            let gravityOnly: Set<String> = ["ORIGINAL", "FULL_SCREEN", "STRETCH"]
            let modes = MPVViewController.aspectModes.modes.filter { extras.aspectZooms || gravityOnly.contains($0) }
            let rows: [UIAction] = modes.map { mode in
                UIAction(title: MPVPlayer.aspectLabel(mode), state: extras.aspectMode == mode ? .on : .off) { _ in extras.chooseAspect(mode) }
            }
            return UIMenu(title: tr("Aspect ratio"), image: UIImage(systemName: "aspectratio"), options: .singleSelection, children: rows)
        }

        @MainActor
        static func applyAspect(_ mode: String, to controller: AVPlayerViewController) {
            switch mode {
            case "FULL_SCREEN": controller.videoGravity = .resizeAspectFill
            case "STRETCH": controller.videoGravity = .resize
            default: controller.videoGravity = .resizeAspect
            }
            guard let layer = playerLayer(in: controller.view.layer) else { return }
            var transform = CGAffineTransform.identity
            let bounds = controller.view.bounds.size
            let video = controller.player?.currentItem?.presentationSize ?? .zero
            if !["ORIGINAL", "FULL_SCREEN", "STRETCH"].contains(mode), bounds.height > 0, video.height > 0 {
                let viewAspect = Double(bounds.width / bounds.height)
                let videoAspect = Double(video.width / video.height)
                let x = MPVViewController.aspectModes.scaleX(mode: mode, viewAspect: viewAspect, videoAspect: videoAspect)
                let y = MPVViewController.aspectModes.scaleY(mode: mode, viewAspect: viewAspect, videoAspect: videoAspect)
                transform = CGAffineTransform(scaleX: CGFloat(x), y: CGFloat(y))
            }
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            layer.setAffineTransform(transform)
            CATransaction.commit()
        }

        /// The layer Apple's player draws the video in, found among its view's layers.
        static func playerLayer(in layer: CALayer) -> AVPlayerLayer? {
            if let found = layer as? AVPlayerLayer { return found }
            for sublayer in layer.sublayers ?? [] {
                if let found = playerLayer(in: sublayer) { return found }
            }
            return nil
        }

        // MARK: Track memory (the Android TV's, per title, as mpv keeps it)

        /// Once the file is open: the audio and subtitles chosen for this title before, found
        /// again among its options; then each change you make is kept.
        private func restoreTracks(_ item: AVPlayerItem) {
            guard !tracksRestored, let extras else { return }
            tracksRestored = true
            let asset = item.asset
            Task { @MainActor [weak self] in
                let audible = try? await asset.loadMediaSelectionGroup(for: .audible)
                let legible = try? await asset.loadMediaSelectionGroup(for: .legible)
                guard let self else { return }
                var chosenAudio: AVMediaSelectionOption?
                var chosenLegible: AVMediaSelectionOption?
                var legibleChosen = false
                if let audible {
                    let options = audible.options
                    let index = extras.rememberedAudioIndex(languages: options.map(Self.language), names: options.map(\.displayName))
                    if options.indices.contains(index) {
                        chosenAudio = options[index]
                        item.select(options[index], in: audible)
                    }
                }
                if let legible {
                    let options = legible.options
                    switch extras.rememberedSubtitleKind {
                    case "off" where legible.allowsEmptySelection:
                        item.select(nil, in: legible)
                        legibleChosen = true
                    case "file":
                        let index = extras.rememberedSubtitleIndex(
                            languages: options.map(Self.language), names: options.map(\.displayName), forced: options.map(Self.isForced)
                        )
                        if options.indices.contains(index) {
                            chosenLegible = options[index]
                            legibleChosen = true
                            item.select(options[index], in: legible)
                        }
                    default:
                        break
                    }
                }
                self.audibleGroup = audible
                self.legibleGroup = legible
                // What Fetch selected (or the file's own choice) isn't yours: only a change from it is kept.
                self.lastAudio = chosenAudio ?? audible.flatMap { item.currentMediaSelection.selectedMediaOption(in: $0) }
                self.lastLegible = legibleChosen ? chosenLegible : legible.flatMap { item.currentMediaSelection.selectedMediaOption(in: $0) }
                self.selectionObserver = NotificationCenter.default.addObserver(
                    forName: AVPlayerItem.mediaSelectionDidChangeNotification, object: item, queue: .main
                ) { [weak self] _ in
                    MainActor.assumeIsolated { self?.selectionChanged(item) }
                }
            }
        }

        /// A track picked in Apple's player: kept for this title, as mpv's panel keeps it.
        @MainActor
        private func selectionChanged(_ item: AVPlayerItem) {
            guard let extras else { return }
            if let audibleGroup {
                let current = item.currentMediaSelection.selectedMediaOption(in: audibleGroup)
                if current != lastAudio {
                    lastAudio = current
                    if let current { extras.rememberAudio(language: Self.language(current), name: current.displayName) }
                }
            }
            if let legibleGroup {
                let current = item.currentMediaSelection.selectedMediaOption(in: legibleGroup)
                if current != lastLegible {
                    lastLegible = current
                    if let current {
                        extras.rememberFileSubtitle(language: Self.language(current), name: current.displayName, forced: Self.isForced(current))
                    } else {
                        extras.rememberSubtitlesOff()
                    }
                }
            }
        }

        /// An option's language as the track memory compares it ("en" of "en-US"); "" for none.
        static func language(_ option: AVMediaSelectionOption) -> String {
            let tag = option.extendedLanguageTag ?? option.locale?.identifier ?? ""
            return String(tag.split(whereSeparator: { $0 == "-" || $0 == "_" }).first ?? "")
        }

        static func isForced(_ option: AVMediaSelectionOption) -> Bool {
            option.hasMediaCharacteristic(.containsOnlyForcedSubtitles)
        }

        /// Closer to the live edge than this counts as live: Go live hides (the Android TV's 10 seconds).
        static let liveEdgeTolerance = 10.0

        /// Where a live stream plays at its edge: the end of its seekable window, less the offset
        /// Apple recommends for it; nil for a stream with an end, or no window yet.
        static func liveEdge(_ item: AVPlayerItem) -> CMTime? {
            guard item.duration.isIndefinite, let range = item.seekableTimeRanges.last?.timeRangeValue,
                  range.duration.seconds > 0 else { return nil }
            let offset = item.recommendedTimeOffsetFromLive
            let edge = offset.isNumeric ? CMTimeSubtract(range.end, offset) : range.end
            return CMTimeMaximum(edge, range.start)
        }

        /// How far [time] is behind [item]'s live edge, in seconds; nil when it isn't live.
        static func secondsBehindLive(_ item: AVPlayerItem, at time: CMTime) -> Double? {
            guard let edge = liveEdge(item) else { return nil }
            return max(edge.seconds - time.seconds, 0)
        }

        /// This video's other sources, best first: one plays from where this one is. A Show menu
        /// narrows them to one addon and Refresh asks every addon again (the Android TV's chips).
        @MainActor
        private static func sourcesMenu(_ extras: PlayerExtrasModel, on controller: AVPlayerViewController) -> UIMenu? {
            guard !extras.sources.isEmpty || !extras.sourceStatuses.isEmpty else { return nil }
            let playing = (controller.player?.currentItem?.asset as? AVURLAsset)?.url.absoluteString
            let rows: [UIAction] = extras.shownSources.map { ranked in
                let source = ranked.source
                return UIAction(title: source.addonName + " · " + source.name, state: source.url == playing ? .on : .off) { [weak controller] _ in
                    guard source.url != playing else { return }
                    let seconds = controller?.player?.currentTime().seconds ?? 0
                    extras.chooseSource(source, at: seconds.isFinite ? seconds : 0)
                }
            }
            // The addons that gave nothing to play, and why, below the sources (the Android TV's chips).
            let notes: [UIMenuElement] = extras.sourceNotes.map { note in
                UIAction(title: note.name, subtitle: tr(note.status), attributes: .disabled) { _ in }
            }
            let filters: [UIAction] = [UIAction(title: tr("All"), state: extras.sourceFilter == nil ? .on : .off) { _ in extras.sourceFilter = nil }] +
                extras.sourceAddons.map { name in
                    UIAction(title: name, state: extras.sourceFilter == name ? .on : .off) { _ in extras.sourceFilter = name }
                }
            let refresh = UIAction(title: tr("Refresh"), image: UIImage(systemName: "arrow.clockwise"),
                                   attributes: extras.sourcesLoaded ? [] : .disabled) { _ in extras.refreshSources() }
            let tools = UIMenu(title: "", options: .displayInline, children: [
                UIMenu(title: extras.sourceFilter ?? tr("All"), image: UIImage(systemName: "line.3.horizontal.decrease"),
                       options: .singleSelection, children: filters),
                refresh
            ])
            var children: [UIMenuElement] = [tools] + rows
            if !notes.isEmpty { children.append(UIMenu(title: "", options: .displayInline, children: notes)) }
            return UIMenu(title: tr("Sources"), image: UIImage(systemName: "list.bullet"), children: children)
        }

        /// The show's episodes, a menu per season: one starts as Up Next would.
        @MainActor
        private static func episodesMenu(_ extras: PlayerExtrasModel) -> UIMenu? {
            guard !extras.seasons.isEmpty else { return nil }
            let seasons: [UIMenu] = extras.seasons.map { season in
                let rows: [UIAction] = season.episodes.map { episode in
                    UIAction(title: extras.episodeName(episode), state: episode.id == extras.videoId ? .on : .off) { _ in
                        extras.chooseEpisode(episode)
                    }
                }
                return UIMenu(title: season.name, children: rows)
            }
            return UIMenu(title: tr("Episodes"), image: UIImage(systemName: "list.bullet.rectangle"), children: seasons)
        }

        /// The profile's play queue: an entry plays, as the Android TV's Queue panel plays it.
        @MainActor
        private static func queueMenu(_ extras: PlayerExtrasModel) -> UIMenu? {
            guard !extras.queue.isEmpty else { return nil }
            let rows: [UIAction] = extras.queue.map { item in
                let title = [item.name, item.subtitle].compactMap { $0 }.joined(separator: " · ")
                return UIAction(title: title) { _ in extras.chooseQueued(item) }
            }
            let clear = UIAction(title: tr("Clear all"), attributes: .destructive) { _ in extras.clearQueue() }
            return UIMenu(title: tr("Queue"), image: UIImage(systemName: "forward.end.fill"), children: rows + [clear])
        }

        func saveNow() {
            guard let now = times() else { return }
            onProgress(now.position, now.duration)
        }

        /// The player is closing: the website records the watch if it got far enough.
        func stopped() {
            guard lastEvent != nil else { return }
            report(.stopped)
        }

        private func report(_ event: PlaybackEvent) {
            // After the end only a replay counts; closing then sends nothing more.
            guard event != lastEvent, lastEvent != .stopped || event == .started, let now = times() else { return }
            // Nothing to pause before it ever played.
            if event == .paused && lastEvent == nil { return }
            lastEvent = event
            onPlayback(event, now.position, now.duration)
        }

        private func times() -> (position: Int64, duration: Int64)? {
            guard let player, let item = player.currentItem else { return nil }
            let duration = item.duration.seconds
            let position = player.currentTime().seconds
            guard duration.isFinite, duration > 0, position.isFinite else { return nil }
            return (position: Int64(position * 1000), duration: Int64(duration * 1000))
        }

        func detach() {
            watchdogTimer?.invalidate()
            watchdogTimer = nil
            if let failedObserver { NotificationCenter.default.removeObserver(failedObserver) }
            failedObserver = nil
            if let extrasObserver { player?.removeTimeObserver(extrasObserver) }
            extrasObserver = nil
            extrasChanges.removeAll()
            if let selectionObserver { NotificationCenter.default.removeObserver(selectionObserver) }
            selectionObserver = nil
            if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
            endObserver = nil
            if let timeObserver { player?.removeTimeObserver(timeObserver) }
            timeObserver = nil
            statusObservation = nil
            rateObservation = nil
            player = nil
        }
    }
}

/// The profile's subtitle style for Apple's player, which draws subtitles itself: size, bold and
/// the text and background colours (position and outline are mpv's only).
enum SubtitleTextStyle {
    static func rules(for style: SubtitleStyleSummary) -> [AVTextStyleRule] {
        var attributes: [String: Any] = [
            kCMTextMarkupAttribute_RelativeFontSize as String: Double(style.size),
            kCMTextMarkupAttribute_BoldStyle as String: style.bold,
            kCMTextMarkupAttribute_ForegroundColorARGB as String: argb(style.textColour),
        ]
        if (UInt32(bitPattern: style.backgroundColour) >> 24) > 0 {
            attributes[kCMTextMarkupAttribute_CharacterBackgroundColorARGB as String] = argb(style.backgroundColour)
        }
        return AVTextStyleRule(textMarkupAttributes: attributes).map { [$0] } ?? []
    }

    /// AVFoundation's colour: alpha, red, green and blue from 0 to 1.
    private static func argb(_ colour: Int32) -> [Double] {
        let value = UInt32(bitPattern: colour)
        return [24, 16, 8, 0].map { Double((value >> $0) & 0xFF) / 255 }
    }
}
