import AVKit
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

    enum Engine {
        case apple, mpv
    }

    @Environment(\.dismiss) private var dismiss
    @State private var failure: String?
    @State private var engine: Engine?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let failure = failure ?? (URL(string: link) == nil ? "The link isn't a valid address." : nil) {
                VStack(spacing: 24) {
                    Text("This source can't be played").font(.title2.bold())
                    Text(failure).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    HStack(spacing: 30) {
                        ForEach(ExternalPlayer.installed) { player in
                            Button("Open in \(player.name)") {
                                Task {
                                    if await player.open(link) { dismiss() }
                                }
                            }
                        }
                        Button("Back") { dismiss() }
                    }
                }
                .padding(80)
            } else if let url = URL(string: link) {
                switch engine ?? Self.engine(for: link) {
                case .apple:
                    SystemPlayer(url: url, title: title, resume: resume, onProgress: onProgress, onPlayback: onPlayback) { message, started in
                        if started {
                            // Failed mid-way: mpv would start again from the old resume point.
                            failure = message
                        } else {
                            // Not something AVPlayer opens after all (a debrid link without an extension).
                            engine = .mpv
                        }
                    }
                    .ignoresSafeArea()
                case .mpv:
                    MPVPlayer(url: url, title: title, resume: resume, onProgress: onProgress, onPlayback: onPlayback) { message in
                        failure = message
                    }
                }
            }
        }
    }

    /// AVPlayer for HLS and MP4/MOV, judged from the address (an HLS playlist named anywhere in
    /// it, as in `play?file=index.m3u8`); mpv for the rest, which plays HLS too.
    static func engine(for link: String) -> Engine {
        let path = (URL(string: link)?.path ?? link).lowercased()
        if link.lowercased().contains(".m3u8") { return .apple }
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
    let onProgress: (Int64, Int64) -> Void
    let onPlayback: (PlaybackEvent, Int64, Int64) -> Void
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

        let player = AVPlayer(playerItem: item)
        let controller = AVPlayerViewController()
        controller.player = player
        context.coordinator.attach(player: player, item: item, resume: resume)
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
                    case .failed:
                        self?.onFailure(item.error?.localizedDescription ?? "The player couldn't open it.", self?.started == true)
                    default:
                        break
                    }
                }
            }
            rateObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
                DispatchQueue.main.async {
                    switch player.timeControlStatus {
                    case .playing:
                        self?.started = true
                        self?.report(.started)
                    case .paused: self?.report(.paused)
                    default: break
                    }
                }
            }
            // Played to the end: the watch is recorded now, not when the player closes.
            endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
                DispatchQueue.main.async { self?.report(.stopped) }
            }
            timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 10, preferredTimescale: 1), queue: .main) { [weak self] _ in
                self?.saveNow()
            }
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
