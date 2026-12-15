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
    /// Position and duration in milliseconds.
    let onProgress: (Int64, Int64) -> Void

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
                SystemPlayer(url: URL(string: link)!, title: title, resumeSeconds: resumeSeconds, onProgress: onProgress) { message in
                    failure = message
                }
                .ignoresSafeArea()
            }
        }
    }
}

private struct SystemPlayer: UIViewControllerRepresentable {
    let url: URL
    let title: String
    let resumeSeconds: Double
    let onProgress: (Int64, Int64) -> Void
    let onFailure: (String) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onProgress: onProgress, onFailure: onFailure)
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
        controller.player?.pause()
        coordinator.detach()
    }

    final class Coordinator {
        private let onProgress: (Int64, Int64) -> Void
        private let onFailure: (String) -> Void
        private var player: AVPlayer?
        private var timeObserver: Any?
        private var statusObservation: NSKeyValueObservation?

        init(onProgress: @escaping (Int64, Int64) -> Void, onFailure: @escaping (String) -> Void) {
            self.onProgress = onProgress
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
            timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 10, preferredTimescale: 1), queue: .main) { [weak self] _ in
                self?.saveNow()
            }
        }

        func saveNow() {
            guard let player, let item = player.currentItem else { return }
            let duration = item.duration.seconds
            let position = player.currentTime().seconds
            guard duration.isFinite, duration > 0, position.isFinite else { return }
            onProgress(Int64(position * 1000), Int64(duration * 1000))
        }

        func detach() {
            if let timeObserver { player?.removeTimeObserver(timeObserver) }
            timeObserver = nil
            statusObservation = nil
            player = nil
        }
    }
}
