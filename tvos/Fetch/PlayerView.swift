import AVKit
import SwiftUI

/// Plays one source in the system player, resuming where it was left, and saves the position
/// every few seconds and on the way out.
///
/// AVPlayer opens HLS, MP4 and MOV only. Most debrid links are MKV, which it can't open; the
/// FFmpeg-based player that will (plans/026, phase 6; the trial is #1543) replaces this.
struct PlayerView: View {
    let link: String
    let title: String
    let resumeSeconds: Double
    /// Position and duration in milliseconds, every few seconds and on the way out.
    let onProgress: (Int64, Int64) -> Void
    /// Playback started or carried on, paused, or ended (the player closed); with position and duration.
    var onPlayback: (PlaybackEvent, Int64, Int64) -> Void = { _, _, _ in }

    @Environment(\.dismiss) private var dismiss
    @State private var failure: String?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let failure = failure ?? (URL(string: link) == nil ? "The link isn't a valid address." : nil) {
                VStack(spacing: 24) {
                    Text("This source can't be played").font(.title2.bold())
                    Text(failure).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    Text("The Apple TV app plays MP4 and HLS sources for now. MKV support comes with the new player.")
                        .font(.caption).foregroundStyle(.secondary).multilineTextAlignment(.center)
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
            } else {
                SystemPlayer(url: URL(string: link)!, title: title, resumeSeconds: resumeSeconds, onProgress: onProgress, onPlayback: onPlayback) { message in
                    failure = message
                }
                .ignoresSafeArea()
            }
        }
    }
}

enum PlaybackEvent {
    case started, paused, stopped
}

private struct SystemPlayer: UIViewControllerRepresentable {
    let url: URL
    let title: String
    let resumeSeconds: Double
    let onProgress: (Int64, Int64) -> Void
    let onPlayback: (PlaybackEvent, Int64, Int64) -> Void
    let onFailure: (String) -> Void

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
        context.coordinator.attach(player: player, item: item, resumeSeconds: resumeSeconds)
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
        private let onFailure: (String) -> Void
        private var player: AVPlayer?
        private var timeObserver: Any?
        private var statusObservation: NSKeyValueObservation?
        private var rateObservation: NSKeyValueObservation?
        private var endObserver: NSObjectProtocol?
        /// What the website was last told, so a stall or a seek isn't reported as a pause.
        private var lastEvent: PlaybackEvent?

        init(
            onProgress: @escaping (Int64, Int64) -> Void,
            onPlayback: @escaping (PlaybackEvent, Int64, Int64) -> Void,
            onFailure: @escaping (String) -> Void
        ) {
            self.onProgress = onProgress
            self.onPlayback = onPlayback
            self.onFailure = onFailure
        }

        func attach(player: AVPlayer, item: AVPlayerItem, resumeSeconds: Double) {
            self.player = player
            statusObservation = item.observe(\.status, options: [.new]) { [weak self] item, _ in
                DispatchQueue.main.async {
                    switch item.status {
                    case .readyToPlay:
                        if resumeSeconds > 0, player.currentTime().seconds < 1 {
                            player.seek(to: CMTime(seconds: resumeSeconds, preferredTimescale: 600))
                        }
                        player.play()
                    case .failed:
                        self?.onFailure(item.error?.localizedDescription ?? "The player couldn't open it.")
                    default:
                        break
                    }
                }
            }
            rateObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
                DispatchQueue.main.async {
                    switch player.timeControlStatus {
                    case .playing: self?.report(.started)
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
