import AVKit
import Combine
import FetchShared
import SwiftUI

/// The YouTube tab, as the Android TV's YouTube screen: Home, Subscriptions, History, Library and
/// Search, each a page of rows; a channel or playlist opens its own page. Shown while the profile
/// is signed in to YouTube (Settings › YouTube) and isn't a kids profile or one with an age limit.
struct YouTubeView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var feed = YouTubeFeeds.shared.HOME
    @State private var query = ""

    private static let feeds: [(String, String)] = [
        (YouTubeFeeds.shared.HOME, "Home"),
        (YouTubeFeeds.shared.SUBSCRIPTIONS, "Subscriptions"),
        (YouTubeFeeds.shared.HISTORY, "History"),
        (YouTubeFeeds.shared.LIBRARY, "Library"),
        (YouTubeFeeds.shared.SEARCH, "Search"),
    ]

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                VStack(alignment: .leading, spacing: 32) {
                    HStack(spacing: 24) {
                        ForEach(Self.feeds, id: \.0) { candidate in
                            Button {
                                feed = candidate.0
                            } label: {
                                Text(tr(candidate.1)).fontWeight(candidate.0 == feed ? .bold : .regular)
                            }
                        }
                    }
                    .padding(.top, 20)
                    if feed == YouTubeFeeds.shared.SEARCH {
                        YouTubeSearchField(query: $query)
                        if !query.trimmingCharacters(in: .whitespaces).isEmpty {
                            YouTubePageView(source: .feed(feed, query: query), path: $path)
                                .id("search|\(query)")
                        }
                    } else {
                        YouTubePageView(source: .feed(feed, query: nil), path: $path)
                            .id(feed)
                    }
                }
                .padding(.horizontal, 64)
            }
            .navigationDestination(for: YouTubeTarget.self) { target in
                ScrollView {
                    VStack(alignment: .leading, spacing: 32) {
                        if let title = target.title {
                            Text(verbatim: title).font(.title2.bold())
                        }
                        YouTubePageView(source: .browse(target.browseId, params: target.params), path: $path)
                    }
                    .padding(.horizontal, 64)
                }
            }
        }
        .onAppear { store.kit.setYouTubeLocale(language: Locale.current.language.languageCode?.identifier ?? "en", region: Locale.current.region?.identifier ?? "") }
    }
}

/// A channel's or playlist's page, pushed on the YouTube tab.
struct YouTubeTarget: Hashable {
    let browseId: String
    let params: String?
    let title: String?
}

/// Search's text field: it searches when the text is entered (Select, or dictation).
private struct YouTubeSearchField: View {
    @Binding var query: String
    @State private var text = ""

    var body: some View {
        TextField(tr("Search"), text: $text)
            .onSubmit { query = text.trimmingCharacters(in: .whitespaces) }
            .frame(maxWidth: 900)
    }
}

/// One YouTube page as rows: a feed of the tab, or a channel's or playlist's page. More rows load as
/// the end comes into view, as YouTube pages them.
struct YouTubePageView: View {
    enum Source: Equatable {
        case feed(String, query: String?)
        case browse(String, params: String?)
    }

    let source: Source
    @Binding var path: NavigationPath
    var kids = false

    @EnvironmentObject private var store: AddonStore
    @State private var shelves: [YouTubeShelfSummary] = []
    @State private var continuation: String?
    @State private var loaded = false
    @State private var loadingMore = false
    @State private var error: String?
    @State private var playing: YouTubeVideoSummary?

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 40) {
            if let error, shelves.isEmpty {
                MessageView(message: error) { Task { await load() } }
            } else if !loaded {
                ProgressView().frame(maxWidth: .infinity).padding(60)
            } else if shelves.isEmpty {
                MessageView(message: "Nothing here yet")
            }
            ForEach(Array(shelves.enumerated()), id: \.offset) { _, shelf in
                shelfRow(shelf)
            }
            if continuation != nil {
                ProgressView()
                    .frame(maxWidth: .infinity)
                    .onAppear { Task { await loadMore() } }
            }
        }
        .task { await load() }
        .fullScreenCover(item: $playing) { video in
            YouTubePlayerView(video: video, kids: kids)
        }
    }

    @ViewBuilder
    private func shelfRow(_ shelf: YouTubeShelfSummary) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            if let title = shelf.title, !title.isEmpty {
                HStack(spacing: 24) {
                    Text(verbatim: title).font(.headline)
                    if let all = shelf.viewAllBrowseId {
                        NavigationLink(value: YouTubeTarget(browseId: all, params: shelf.viewAllParams, title: title)) {
                            Text("View all")
                        }
                    }
                }
            }
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 40) {
                    ForEach(shelf.videos, id: \.videoId) { video in
                        YouTubeVideoCard(video: video, portrait: shelf.isShorts) { playing = video }
                    }
                    ForEach(shelf.links, id: \.browseId) { link in
                        YouTubeLinkCard(link: link) {
                            path.append(YouTubeTarget(browseId: link.browseId, params: link.params, title: YouTubeLinkCard.title(of: link)))
                        }
                    }
                }
                .padding(.vertical, 24)
            }
        }
    }

    private func load() async {
        error = nil
        do {
            let page: YouTubePageSummary
            switch source {
            case let .feed(feed, query): page = try await store.kit.loadYouTubeFeed(feed, query: query)
            case let .browse(id, params): page = try await store.kit.loadYouTubeBrowse(browseId: id, params: params)
            }
            shelves = page.shelves
            continuation = page.continuation
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
        loaded = true
    }

    private func loadMore() async {
        guard let token = continuation, !loadingMore else { return }
        loadingMore = true
        defer { loadingMore = false }
        let feed: String
        switch source {
        case let .feed(key, _): feed = key
        case .browse: feed = YouTubeFeeds.shared.HOME
        }
        if let page = try? await store.kit.loadYouTubeMore(feed, token: token) {
            shelves += page.shelves
            continuation = page.continuation
        } else {
            continuation = nil
        }
    }
}

/// A video's card: its thumbnail with its length and how far it was watched, its title, channel and views.
struct YouTubeVideoCard: View {
    let video: YouTubeVideoSummary
    var portrait = false
    let action: () -> Void
    /// Takes the focus when it appears, as the end card's next video does.
    var takesFocus = false
    var onFocus: () -> Void = {}

    @FocusState private var focused: Bool

    /// "42%", as the bar shows it.
    private var watched: String? {
        video.watchedPercent > 0 ? (Double(min(video.watchedPercent, 100)) / 100).formatted(.percent.precision(.fractionLength(0))) : nil
    }

    var body: some View {
        let size = portrait ? CGSize(width: 220, height: 390) : CGSize(width: 400, height: 225)
        VStack(alignment: .leading, spacing: 10) {
            Button(action: action) {
                ZStack(alignment: .bottomTrailing) {
                    RemoteImage(url: video.thumbnail, placeholder: "play.rectangle")
                        .frame(width: size.width, height: size.height)
                        .clipped()
                    if let duration = video.duration {
                        Text(verbatim: duration)
                            .font(.caption2.bold())
                            .padding(.horizontal, 8).padding(.vertical, 4)
                            .background(.black.opacity(0.75))
                            .clipShape(RoundedRectangle(cornerRadius: 6))
                            .padding(10)
                    }
                    if video.watchedPercent > 0 {
                        ProgressView(value: Double(min(video.watchedPercent, 100)) / 100).tint(.red)
                            .frame(maxWidth: .infinity, alignment: .bottom)
                    }
                }
                .frame(width: size.width, height: size.height)
            }
            .buttonStyle(.card)
            .accessibilityLabel(video.title)
            .accessibilityValue(CardSpeech.value(
                [video.channelName, video.detail, video.duration, watched].compactMap { $0 }.joined(separator: " · ")))
            .focused($focused)
            .onAppear { if takesFocus { focused = true } }
            .onChange(of: focused) { _, now in
                if now { onFocus() }
            }
            Text(verbatim: video.title).font(.caption).lineLimit(2).frame(width: size.width, alignment: .leading)
            if let line = [video.channelName, video.detail].compactMap({ $0 }).joined(separator: " · ").nilIfEmpty {
                Text(verbatim: line).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                    .frame(width: size.width, alignment: .leading)
            }
        }
    }
}

/// A channel or playlist on a row; opens its page.
private struct YouTubeLinkCard: View {
    let link: YouTubeLinkSummary
    let action: () -> Void

    static func title(of link: YouTubeLinkSummary) -> String {
        switch link.kind {
        case YouTubeLinkKinds.shared.WATCH_LATER: tr("Watch later")
        case YouTubeLinkKinds.shared.LIKED: tr("Liked videos")
        default: link.title ?? ""
        }
    }

    var body: some View {
        let round = link.kind == YouTubeLinkKinds.shared.CHANNEL
        VStack(spacing: 10) {
            Button(action: action) {
                RemoteImage(url: link.thumbnail, placeholder: round ? "person.crop.circle" : "list.bullet.rectangle")
                    .frame(width: round ? 225 : 400, height: 225)
                    .clipShape(round ? AnyShape(Circle()) : AnyShape(Rectangle()))
            }
            .buttonStyle(.card)
            .accessibilityLabel(Self.title(of: link))
            .accessibilityValue(CardSpeech.value(link.subtitle))
            Text(verbatim: Self.title(of: link)).font(.caption).lineLimit(2).frame(width: round ? 225 : 400)
            if let subtitle = link.subtitle {
                Text(verbatim: subtitle).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
            }
        }
    }
}

/// Home's "YouTube subscriptions" row, as the Android TV's: the newest videos of the profile's
/// subscriptions, when the profile turned the row on (Settings › YouTube). Nothing otherwise.
struct YouTubeHomeRow: View {
    @EnvironmentObject private var store: AddonStore
    @State private var videos: [YouTubeVideoSummary] = []
    @State private var playing: YouTubeVideoSummary?

    var body: some View {
        Group {
            if !videos.isEmpty {
                PosterRow(title: tr("YouTube subscriptions"), items: videos) { video in
                    YouTubeVideoCard(video: video) { playing = video }
                }
            }
        }
        .task(id: store.currentSlot) {
            videos = (try? await store.kit.loadYouTubeHomeRow()) ?? []
        }
        .fullScreenCover(item: $playing) { video in
            YouTubePlayerView(video: video, kids: false)
        }
    }
}

/// The YouTube Kids tab, for a kids profile whose parent turned it on: YouTube Kids' own tabs and
/// their videos, asked signed out, with no channels, playlists or history.
struct YouTubeKidsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var home: YouTubeKidsSummary?
    @State private var tab = 0
    @State private var videos: [YouTubeVideoSummary] = []
    @State private var error: String?
    @State private var playing: YouTubeVideoSummary?

    private let columns = Array(repeating: GridItem(.fixed(400), spacing: 48), count: 4)

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 32) {
                if let home {
                    HStack(spacing: 24) {
                        ForEach(Array(home.tabs.enumerated()), id: \.offset) { index, name in
                            Button {
                                tab = index
                                Task { await open(index) }
                            } label: {
                                Text(verbatim: name).fontWeight(index == tab ? .bold : .regular)
                            }
                        }
                    }
                    .padding(.top, 20)
                    LazyVGrid(columns: columns, spacing: 56) {
                        ForEach(videos, id: \.videoId) { video in
                            YouTubeVideoCard(video: video) { playing = video }
                        }
                    }
                } else if let error {
                    MessageView(message: error) { Task { await load() } }
                } else {
                    ProgressView().frame(maxWidth: .infinity).padding(60)
                }
            }
            .padding(.horizontal, 64)
        }
        .task { await load() }
        .fullScreenCover(item: $playing) { video in
            YouTubePlayerView(video: video, kids: true, kidsFeed: videos)
        }
    }

    private func load() async {
        error = nil
        do {
            let loaded = try await store.kit.loadYouTubeKidsHome()
            home = loaded
            tab = max(0, Int(loaded.selectedTab))
            videos = loaded.videos
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func open(_ index: Int) async {
        guard let home, index < home.tabParams.count else { return }
        if let loaded = try? await store.kit.loadYouTubeKidsTab(params: home.tabParams[index]) {
            videos = loaded
        }
    }
}

/// A YouTube video full screen in Apple's player, as the trailer plays: from where the profile
/// stopped (or YouTube's own progress), skipping SponsorBlock's segments, and saying where it got
/// to every few seconds (the profile's resume point, and YouTube's watch history). At its end the
/// next video is offered, and plays by itself while autoplay is on. A kids profile's screen time
/// counts it, and ends it, as any title.
struct YouTubePlayerView: View {
    /// The video opened; [current] once another plays after it.
    let video: YouTubeVideoSummary
    let kids: Bool
    /// The YouTube Kids tab it was opened from, which plays on in order.
    var kidsFeed: [YouTubeVideoSummary] = []

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var playback: YouTubePlaybackSummary?
    @State private var failure: String?
    @State private var extras: YouTubeExtrasModel?
    @State private var current: YouTubeVideoSummary?
    /// Goes up with each video started, so it loads afresh.
    @State private var attempt = 0
    /// Videos autoplay started in a row, since one was picked by hand.
    @State private var autoplayed = 0
    @State private var ended = false
    @State private var blocked: ScreenTimeBlock?

    private var playing: YouTubeVideoSummary { current ?? video }

    var body: some View {
        let playing = self.playing
        ZStack {
            Color.black.ignoresSafeArea()
                .ambientSuspended()
            if let blocked {
                ScreenTimeLimitView(block: blocked, onExit: { dismiss() }, onGranted: {
                    self.blocked = nil
                    // The end card is still there to pick from; anything else starts again where it stopped.
                    if !ended { attempt += 1 }
                })
            } else if ended, let extras {
                let autoplay = store.kit.youTubeSettings().autoplay
                YouTubeUpNextView(
                    next: extras.next,
                    related: extras.related,
                    playlistTitle: extras.playlistTitle,
                    autoplay: autoplay,
                    asks: autoplay && extras.next != nil && !store.kit.mayAutoplay(inARow: Int32(autoplayed)),
                    onPlay: { next, automatic in play(next, automatic: automatic) },
                    onClose: { dismiss() }
                )
            } else if let playback, let link = playback.url, let url = URL(string: link) {
                YouTubeSurface(
                    url: url,
                    title: playing.title,
                    startMs: playback.startMs,
                    segments: playback.segments,
                    extras: extras,
                    kit: store.kit,
                    onProgress: { position, duration in
                        store.kit.youTubeReport(videoId: playing.videoId, positionMs: position, durationMs: duration)
                        store.kit.recordScreenTime(positionMs: position)
                        // A kids profile set to stop at its limit stops now, not at the end of the video.
                        if store.kit.screenTimeHardStop, let block = store.kit.screenTimeBlock() {
                            blocked = block
                            self.playback = nil
                        }
                    },
                    onStopped: { position, duration in
                        store.kit.youTubeReport(videoId: playing.videoId, positionMs: position, durationMs: duration)
                        store.kit.recordScreenTime(positionMs: position)
                        store.kit.screenTimeStopped()
                    },
                    onEnded: { finished() }
                )
                .id(attempt)
                .ignoresSafeArea()
            } else if let failure {
                VStack(spacing: 30) {
                    Text(tr(failure)).font(.title3).multilineTextAlignment(.center)
                    Button("Close") { dismiss() }
                }
                .padding(80)
            } else {
                ProgressView()
            }
        }
        .task(id: attempt) { await start() }
    }

    private func start() async {
        let starting = playing
        playback = nil
        extras = nil
        failure = nil
        ended = false
        if let block = store.kit.screenTimeBlock() {
            blocked = block
            return
        }
        do {
            let found = try await store.kit.loadYouTubePlayback(starting, kids: kids)
            guard !Task.isCancelled else { return }
            // Finding the stream takes a while: Play just before bedtime can be ready after it.
            if let block = store.kit.screenTimeBlock() {
                blocked = block
                return
            }
            if found.url == nil {
                failure = found.error ?? "This video can't be played."
            } else {
                extras = YouTubeExtrasModel(video: starting, kids: kids, kidsFeed: kidsFeed, kit: store.kit)
            }
            playback = found
            if found.isHls, let link = found.url, let extras {
                Task { await extras.loadQualities(of: link) }
            }
            await extras?.load()
        } catch is CancellationError {
            return
        } catch {
            failure = error.localizedDescription
        }
    }

    private func play(_ next: YouTubeVideoSummary, automatic: Bool) {
        autoplayed = automatic ? autoplayed + 1 : 0
        current = next
        attempt += 1
    }

    /// The video played to its end: the end card, or back to the page when there's nothing to offer.
    private func finished() {
        if SleepTimer.shared.hasExpired {
            SleepTimer.shared.set(nil)
            dismiss()
            return
        }
        guard let extras, extras.next != nil || !extras.related.isEmpty else {
            dismiss()
            return
        }
        ended = true
    }
}

private struct YouTubeSurface: UIViewControllerRepresentable {
    let url: URL
    let title: String
    let startMs: Int64
    let segments: [YouTubeSegmentSummary]
    let extras: YouTubeExtrasModel?
    let kit: FetchKit
    let onProgress: (Int64, Int64) -> Void
    /// Where it stopped, as it closes.
    let onStopped: (Int64, Int64) -> Void
    let onEnded: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let item = AVPlayerItem(url: url)
        let titleItem = AVMutableMetadataItem()
        titleItem.identifier = .commonIdentifierTitle
        titleItem.value = title as NSString
        item.externalMetadata = [titleItem]
        let player = AVPlayer(playerItem: item)
        let controller = AVPlayerViewController()
        controller.player = player
        let coordinator = context.coordinator
        if startMs > 0 {
            player.seek(to: CMTime(value: startMs, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
        }
        // Skips each SponsorBlock segment once, as playback enters it.
        let ranges = segments.map { (start: Double($0.startMs) / 1000, end: Double($0.endMs) / 1000) }
        coordinator.timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 2), queue: .main) { time in
            let now = time.seconds
            if let segment = ranges.first(where: { now >= $0.start && now < $0.end - 0.5 }) {
                player.seek(to: CMTime(seconds: segment.end, preferredTimescale: 1000))
            }
            coordinator.tick += 1
            // Every ten seconds: the resume point and YouTube's history.
            if coordinator.tick % 20 == 0, let duration = player.currentItem?.duration.seconds, duration.isFinite, duration > 0 {
                onProgress(Int64(now * 1000), Int64(duration * 1000))
            }
        }
        coordinator.endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { _ in
            if let duration = player.currentItem?.duration.seconds, duration.isFinite, duration > 0 {
                onProgress(Int64(duration * 1000), Int64(duration * 1000))
            }
            onEnded()
        }
        coordinator.player = player
        coordinator.onStopped = onStopped
        if let extras { attach(extras, to: controller, coordinator: coordinator) }
        player.play()
        return controller
    }

    /// Captions over the picture, and the transport bar's Captions, Like, Dislike, Subscribe, Save to playlist
    /// and About this video.
    private func attach(_ extras: YouTubeExtrasModel, to controller: AVPlayerViewController, coordinator: Coordinator) {
        guard let overlay = controller.contentOverlayView, let player = controller.player else { return }
        let captions = YouTubeCaptionOverlay(in: overlay)
        coordinator.captions = captions
        coordinator.extras = extras
        coordinator.captionObserver = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 10), queue: .main) { time in
            MainActor.assumeIsolated {
                captions.show(extras.note ?? extras.caption(at: Int64(time.seconds * 1000)))
            }
        }
        let kit = kit
        let title = title
        let refresh = { [weak controller, weak extras] in
            guard let controller, let extras else { return }
            // The time observer doesn't fire while paused: a track change, Off or a note shows now.
            let now = controller.player?.currentTime().seconds ?? 0
            captions.show(extras.note ?? extras.caption(at: Int64((now.isFinite ? now : 0) * 1000)))
            // A page over the paused video, which plays on when it closes.
            let present = { [weak controller] (page: (@escaping () -> Void) -> UIViewController) in
                guard let controller, controller.presentedViewController == nil else { return }
                let wasPlaying = controller.player?.timeControlStatus == .playing
                controller.player?.pause()
                let opened = page { [weak controller] in
                    controller?.dismiss(animated: true)
                    if wasPlaying { controller?.player?.play() }
                }
                controller.present(opened, animated: true)
            }
            controller.transportBarCustomMenuItems = extras.menuItems(
                onSave: { present { extras.saveController(title: title, kit: kit, onClose: $0) } },
                onAbout: { present { extras.aboutController(kit: kit, onClose: $0) } }
            )
        }
        // The size a height caps the picture at, as for any HLS stream (PlayerView).
        extras.applyMaxHeight = { [weak controller] height in
            controller?.player?.currentItem?.preferredMaximumResolution = height > 0
                ? CGSize(width: (Double(height) * 16 / 9).rounded(.up), height: Double(height))
                : .zero
        }
        extras.chooseQuality(extras.qualityChoice)
        coordinator.extrasChanges = extras.objectWillChange
            .receive(on: DispatchQueue.main)
            .sink { _ in MainActor.assumeIsolated { refresh() } }
        refresh()
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {}

    static func dismantleUIViewController(_ controller: AVPlayerViewController, coordinator: Coordinator) {
        // Where it stopped, when closed before the end.
        if let player = coordinator.player, let duration = player.currentItem?.duration.seconds, duration.isFinite, duration > 0 {
            coordinator.onStopped?(Int64(player.currentTime().seconds * 1000), Int64(duration * 1000))
        }
        if let observer = coordinator.timeObserver { coordinator.player?.removeTimeObserver(observer) }
        if let observer = coordinator.captionObserver { coordinator.player?.removeTimeObserver(observer) }
        coordinator.extrasChanges = nil
        coordinator.extras?.close()
        if let observer = coordinator.endObserver { NotificationCenter.default.removeObserver(observer) }
        coordinator.player?.pause()
        controller.player = nil
    }

    final class Coordinator {
        var player: AVPlayer?
        var timeObserver: Any?
        var endObserver: NSObjectProtocol?
        var tick = 0
        var onStopped: ((Int64, Int64) -> Void)?
        var captionObserver: Any?
        var captions: YouTubeCaptionOverlay?
        var extrasChanges: AnyCancellable?
        weak var extras: YouTubeExtrasModel?
    }
}

extension YouTubeVideoSummary: Identifiable {
    public var id: String { videoId }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
