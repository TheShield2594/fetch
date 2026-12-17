import AVKit
import FetchShared
import SwiftUI

/// A title's YouTube trailer, full screen in Apple's player: found through YouTube's own Apple
/// clients (`FetchKit.trailer`), which answer with an HLS stream AVPlayer plays as it is. The
/// first of [ytIds] YouTube can play is the one played (TMDB's best few, then the addon's). A
/// trailer is not watched: nothing here reaches watch progress, Continue Watching or a tracker.
/// It closes by itself at the end, or with Back.
struct TrailerPlayer: View {
    let ytIds: [String]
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
        var reason = "This trailer can't be played."
        for ytId in ytIds {
            do {
                let trailer = try await store.kit.loadTrailer(
                    ytId: ytId,
                    language: locale.language.languageCode?.identifier ?? "en",
                    region: locale.region?.identifier ?? "US"
                )
                if let link = trailer.url, let resolved = URL(string: link) {
                    url = resolved
                    return
                }
                reason = trailer.error ?? reason
            } catch is CancellationError {
                return
            } catch {
                reason = error.localizedDescription
            }
        }
        // None of them plays: say why the last one tried couldn't.
        failure = reason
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
    /// The trailers to try, best first.
    let ytIds: [String]
    var id: String { ytIds.joined(separator: ",") }
}

/// A title page's trailer playing by itself, as on the Android TV (`MetaDetailsViewModel`'s idle
/// timer): once the page's first button has kept focus for the profile's delay, the trailer plays
/// in place of the page, or behind it when the profile plays trailers in the background. Pressing
/// anything stops one playing in place of the page (a background one plays on, paused while the
/// page is scrolled down if the profile says so). It plays once per visit to the page, and is
/// never watched: nothing reaches watch progress or a tracker.
@MainActor
final class AutoTrailer: ObservableObject {
    enum Mode { case off, inPlace, background }

    @Published private(set) var mode: Mode = .off
    /// A background trailer paused while the page is scrolled down.
    @Published private(set) var paused = false
    private(set) var player: AVPlayer?

    private var waiting: Task<Void, Never>?
    private var endObserver: NSObjectProtocol?
    private var failureObserver: NSObjectProtocol?
    private var statusObserver: NSKeyValueObservation?
    private var played = false
    private var pauseOnScroll = true
    private var scrolledDown = false

    /// The page's first button got focus: after the delay, play the first of [ytIds] that YouTube
    /// can play, as [settings] say.
    func focused(kit: FetchKit, ytIds: [String], settings: TrailerAutoplaySummary) {
        waiting?.cancel()
        guard settings.enabled, !played, mode == .off, !ytIds.isEmpty else { return }
        pauseOnScroll = settings.pauseOnScroll
        let background = settings.playInBackground
        let delay = UInt64(max(0, Int(settings.delaySeconds))) * 1_000_000_000
        waiting = Task { [weak self] in
            let locale = Locale.current
            let language = locale.language.languageCode?.identifier ?? "en"
            let region = locale.region?.identifier ?? "US"
            // Found while the delay runs, so it starts on time.
            let lookup = Task { () -> String? in
                for ytId in ytIds {
                    if Task.isCancelled { return nil }
                    if let link = try? await kit.loadTrailer(ytId: ytId, language: language, region: region).url { return link }
                }
                return nil
            }
            try? await Task.sleep(nanoseconds: delay)
            let link = await lookup.value
            guard !Task.isCancelled, let self, let link, let url = URL(string: link) else { return }
            self.start(url: url, background: background)
        }
    }

    /// Focus left the first button, or a button was pressed: a trailer not started yet won't
    /// start, and one playing in place of the page stops.
    func interacted() {
        waiting?.cancel()
        if mode == .inPlace { stop() }
    }

    /// The page is scrolled down past its top (or back up).
    func scrolled(down: Bool) {
        scrolledDown = down
        guard mode == .background else { return }
        let pause = down && pauseOnScroll
        guard pause != paused else { return }
        paused = pause
        if pause { player?.pause() } else { player?.play() }
    }

    /// Stops it, and it won't play again on this visit.
    func stop() {
        waiting?.cancel()
        if mode != .off { played = true }
        player?.pause()
        player = nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = nil
        if let failureObserver { NotificationCenter.default.removeObserver(failureObserver) }
        failureObserver = nil
        statusObserver?.invalidate()
        statusObserver = nil
        paused = false
        mode = .off
    }

    /// The page closed: a timer waiting stops, and so does what plays.
    func pageClosed() {
        stop()
    }

    private func start(url: URL, background: Bool) {
        let item = AVPlayerItem(url: url)
        let player = AVPlayer(playerItem: item)
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.stop() }
        }
        // A trailer that fails, before it starts or as it plays, gives the page back rather than
        // leave it hidden behind a blank picture (as the Android TV's onTrailerPlaybackFailed).
        failureObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.stop() }
        }
        statusObserver = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            guard item.status == .failed else { return }
            Task { @MainActor in self?.stop() }
        }
        self.player = player
        mode = background ? .background : .inPlace
        paused = background && scrolledDown && pauseOnScroll
        if !paused { player.play() }
    }
}

/// A playing trailer's picture, filling its frame, without controls.
struct TrailerVideoLayer: UIViewRepresentable {
    let player: AVPlayer

    func makeUIView(context: Context) -> PlayerView {
        let view = PlayerView()
        view.playerLayer.videoGravity = .resizeAspectFill
        view.playerLayer.player = player
        return view
    }

    func updateUIView(_ view: PlayerView, context: Context) {
        if view.playerLayer.player !== player { view.playerLayer.player = player }
    }

    final class PlayerView: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }
}
