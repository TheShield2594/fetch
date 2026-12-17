import AVKit
import FetchShared
import SwiftUI

/// A title's YouTube trailer, full screen in Apple's player: found through YouTube's own Apple
/// clients (`FetchKit.trailer`), which answer with an HLS stream AVPlayer plays as it is. A
/// trailer is not watched: nothing here reaches watch progress, Continue Watching or a tracker.
/// It closes by itself at the end, or with Back.
struct TrailerPlayer: View {
    let ytId: String
    let title: String

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var url: URL?
    @State private var failure: String?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let url {
                TrailerSurface(url: url, title: title) { dismiss() }
                    .ignoresSafeArea()
            } else if let failure {
                VStack(spacing: 30) {
                    Text(tr(failure)).font(.title3).multilineTextAlignment(.center)
                    Button("Close") { dismiss() }
                }
                .padding(80)
            } else {
                ProgressView("Finding the trailer…")
            }
        }
        .task { await resolve() }
    }

    private func resolve() async {
        let locale = Locale.current
        do {
            let trailer = try await store.kit.loadTrailer(
                ytId: ytId,
                language: locale.language.languageCode?.identifier ?? "en",
                region: locale.region?.identifier ?? "US"
            )
            if let link = trailer.url, let resolved = URL(string: link) {
                url = resolved
            } else {
                failure = trailer.error ?? "This trailer can't be played."
            }
        } catch {
            failure = error.localizedDescription
        }
    }
}

private struct TrailerSurface: UIViewControllerRepresentable {
    let url: URL
    let title: String
    let onEnded: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let item = AVPlayerItem(url: url)
        let titleItem = AVMutableMetadataItem()
        titleItem.identifier = .commonIdentifierTitle
        titleItem.value = "\(title) · \(tr("Trailer"))" as NSString
        item.externalMetadata = [titleItem]

        let player = AVPlayer(playerItem: item)
        let controller = AVPlayerViewController()
        controller.player = player
        context.coordinator.endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { _ in onEnded() }
        player.play()
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {}

    static func dismantleUIViewController(_ controller: AVPlayerViewController, coordinator: Coordinator) {
        controller.player?.pause()
        controller.player = nil
        if let observer = coordinator.endObserver {
            NotificationCenter.default.removeObserver(observer)
        }
    }

    final class Coordinator {
        var endObserver: NSObjectProtocol?
    }
}

/// The trailer to play, for `fullScreenCover(item:)`.
struct TrailerItem: Identifiable {
    let ytId: String
    var id: String { ytId }
}
