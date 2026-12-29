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
    /// The next of [ytIds] to try.
    @State private var next = 0
    /// Why the last one tried couldn't play.
    @State private var reason = "This trailer can't be played."

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
                .ambientSuspended()
            if let url {
                TrailerSurface(url: url, title: title, onEnded: { dismiss() }, onFailed: {
                    // Found, but it wouldn't load: the next one, if there is one.
                    self.url = nil
                    reason = "This trailer can't be played."
                    Task { await resolve() }
                })
                .id(url)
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

    /// Plays the first of the trailers not tried yet that YouTube can play; says why the last one
    /// couldn't once none is left.
    private func resolve() async {
        let locale = Locale.current
        while next < ytIds.count {
            let ytId = ytIds[next]
            next += 1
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
        failure = reason
    }
}

private struct TrailerSurface: UIViewControllerRepresentable {
    let url: URL
    let title: String
    let onEnded: () -> Void
    /// The trailer failed before it started playing.
    let onFailed: () -> Void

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
        let coordinator = context.coordinator
        coordinator.endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { _ in onEnded() }
        coordinator.failureObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main
        ) { _ in coordinator.failed(onFailed) }
        coordinator.statusObserver = item.observe(\.status, options: [.new]) { item, _ in
            DispatchQueue.main.async {
                switch item.status {
                case .readyToPlay: coordinator.started = true
                case .failed: coordinator.failed(onFailed)
                default: break
                }
            }
        }
        player.play()
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {}

    static func dismantleUIViewController(_ controller: AVPlayerViewController, coordinator: Coordinator) {
        controller.player?.pause()
        controller.player = nil
        coordinator.release()
    }

    final class Coordinator {
        var endObserver: NSObjectProtocol?
        var failureObserver: NSObjectProtocol?
        var statusObserver: NSKeyValueObservation?
        /// It started playing: a failure from here on is the player's to show.
        var started = false
        private var reported = false

        /// Tells [onFailed] once, and only before the trailer started.
        func failed(_ onFailed: () -> Void) {
            guard !started, !reported else { return }
            reported = true
            onFailed()
        }

        func release() {
            if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
            if let failureObserver { NotificationCenter.default.removeObserver(failureObserver) }
            statusObserver?.invalidate()
            endObserver = nil
            failureObserver = nil
            statusObserver = nil
        }
    }
}

/// The trailer to play, for `fullScreenCover(item:)`.
struct TrailerItem: Identifiable {
    /// The trailers to try, best first.
    let ytIds: [String]
    var id: String { ytIds.joined(separator: ",") }
}

/// Whether a trailer may start by itself: not with this Apple TV's Reduce Motion on, or its
/// Auto-Play Video Previews off (both in Settings › Accessibility › Motion), and not with
/// VoiceOver on, which its sound would talk over.
enum TrailerMotion {
    @MainActor static var allowed: Bool {
        !UIAccessibility.isReduceMotionEnabled && UIAccessibility.isVideoAutoplayEnabled && !UIAccessibility.isVoiceOverRunning
    }
}

extension View {
    /// Runs [action] when VoiceOver is turned on while this is on screen.
    @MainActor func onVoiceOverStart(perform action: @escaping () -> Void) -> some View {
        onReceive(NotificationCenter.default.publisher(for: UIAccessibility.voiceOverStatusDidChangeNotification)) { _ in
            if UIAccessibility.isVoiceOverRunning { action() }
        }
    }
}

/// A title page's trailer playing by itself, as on the Android TV (`MetaDetailsViewModel`'s idle
/// timer): once the page's first button has kept focus for the profile's delay, the trailer plays
/// in place of the page, or behind it when the profile plays trailers in the background. Pressing
/// anything stops one playing in place of the page (a background one plays on until Play/Pause,
/// paused while the page is scrolled down if the profile says so). It plays once per visit to the page, and is
/// never watched: nothing reaches watch progress or a tracker. Of the page's trailers, the first
/// YouTube can play is played; one that fails before it starts gives way to the next.
@MainActor
final class AutoTrailer: ObservableObject {
    enum Mode { case off, inPlace, background }

    @Published private(set) var mode: Mode = .off
    /// A background trailer paused while the page is scrolled down.
    @Published private(set) var paused = false
    private(set) var player: AVPlayer?

    private var waiting: Task<Void, Never>?
    /// Finding the next trailer YouTube can play.
    private var lookup: Task<URL?, Never>?
    private var kit: FetchKit?
    /// The trailers not tried yet, best first.
    private var remaining: [String] = []
    private var endObserver: NSObjectProtocol?
    private var failureObserver: NSObjectProtocol?
    private var statusObserver: NSKeyValueObservation?
    private var played = false
    /// The one playing got as far as playing.
    private var started = false
    private var pauseOnScroll = true
    private var scrolledDown = false

    /// The page's first button got focus: after the delay, play the first of [ytIds] that YouTube
    /// can play, as [settings] say.
    func focused(kit: FetchKit, ytIds: [String], settings: TrailerAutoplaySummary) {
        waiting?.cancel()
        lookup?.cancel()
        guard settings.enabled, TrailerMotion.allowed, !played, mode == .off, !ytIds.isEmpty else { return }
        pauseOnScroll = settings.pauseOnScroll
        self.kit = kit
        remaining = ytIds
        let background = settings.playInBackground
        let delay = UInt64(max(0, Int(settings.delaySeconds))) * 1_000_000_000
        // Found while the delay runs, so it starts on time.
        let lookup = Task { await self.nextPlayable() }
        self.lookup = lookup
        waiting = Task { [weak self] in
            try? await Task.sleep(nanoseconds: delay)
            let url = await lookup.value
            guard !Task.isCancelled, TrailerMotion.allowed, let self, let url else { return }
            self.start(url: url, background: background)
        }
    }

    /// The page's trailers changed (TMDB's arrived) while its first button has focus: the wait
    /// starts again with them, unless one already played on this visit.
    func candidatesChanged(kit: FetchKit, ytIds: [String], settings: TrailerAutoplaySummary) {
        guard mode == .off, !played else { return }
        focused(kit: kit, ytIds: ytIds, settings: settings)
    }

    /// Focus left the first button, or a button was pressed: a trailer not started yet won't
    /// start (and no more are looked up), and one playing in place of the page stops.
    func interacted() {
        waiting?.cancel()
        lookup?.cancel()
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
        lookup?.cancel()
        if mode != .off { played = true }
        release()
        paused = false
        mode = .off
    }

    /// The page closed: a timer waiting stops, and so does what plays.
    func pageClosed() {
        stop()
    }

    /// The next of the trailers not tried yet that YouTube can play; nil once none is left.
    private func nextPlayable() async -> URL? {
        let locale = Locale.current
        let language = locale.language.languageCode?.identifier ?? "en"
        let region = locale.region?.identifier ?? "US"
        while !remaining.isEmpty {
            if Task.isCancelled { return nil }
            let ytId = remaining.removeFirst()
            if let link = try? await kit?.loadTrailer(ytId: ytId, language: language, region: region).url,
               let url = URL(string: link) {
                return url
            }
        }
        return nil
    }

    private func release() {
        player?.pause()
        player = nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = nil
        if let failureObserver { NotificationCenter.default.removeObserver(failureObserver) }
        failureObserver = nil
        statusObserver?.invalidate()
        statusObserver = nil
    }

    /// The one playing failed. Before it started, the next one is tried (the page shows
    /// meanwhile); after, or with none left, the page comes back, as on the Android TV
    /// (`onTrailerPlaybackFailed`).
    private func failed() {
        guard mode != .off else { return }
        guard !started, !remaining.isEmpty else {
            stop()
            return
        }
        let background = mode == .background
        release()
        played = true
        paused = false
        mode = .off
        let lookup = Task { await self.nextPlayable() }
        self.lookup = lookup
        waiting = Task { [weak self] in
            let url = await lookup.value
            guard !Task.isCancelled, let self, let url else { return }
            self.start(url: url, background: background)
        }
    }

    private func start(url: URL, background: Bool) {
        let item = AVPlayerItem(url: url)
        let player = AVPlayer(playerItem: item)
        started = false
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.stop() }
        }
        // A trailer that fails gives the page back rather than leave it hidden behind a blank
        // picture, or gives way to the next one if it hadn't started.
        failureObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.failed() }
        }
        statusObserver = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            let status = item.status
            Task { @MainActor in
                if status == .readyToPlay { self?.started = true }
                if status == .failed { self?.failed() }
            }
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
