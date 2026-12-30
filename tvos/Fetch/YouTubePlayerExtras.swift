import AVKit
import Combine
import FetchShared
import SwiftUI

/// What the YouTube player offers beside the video, as the Android TV's player has it: YouTube's
/// captions (drawn over the picture, since they come as timed text rather than a track Apple's
/// player knows), the signed-in channel's Like, Dislike, Subscribe and playlists, the description
/// and comments, and what plays next. YouTube Kids gets the captions, and its own feed's next video.
@MainActor
final class YouTubeExtrasModel: ObservableObject {
    let videoId: String
    let kids: Bool
    private let kit: FetchKit
    private let playlistId: String?
    private let playlistIndex: Int32

    @Published private(set) var tracks: [YouTubeCaptionTrackSummary] = []
    @Published private(set) var selectedTrackId: String?
    /// The shown track's cues, by start.
    private(set) var cues: [YouTubeCaptionCueSummary] = []
    /// One of `YouTubeRatings`; nil when there's nothing to rate with.
    @Published private(set) var rating: String?
    /// A rating is on its way to YouTube; the buttons wait for it, so an undo restores a confirmed one.
    @Published private(set) var ratingPending = false
    /// A short message over the picture: a caption track or a rating that didn't work.
    @Published private(set) var note: String?
    /// Return YouTube Dislike's counts, when the profile turned them on.
    @Published private(set) var votes: YouTubeVotesSummary?
    /// YouTube offers a Subscribe button for the video's channel.
    @Published private(set) var canSubscribe = false
    @Published private(set) var subscribed = false
    @Published private(set) var subscribePending = false
    /// The heights the video comes in, tallest first, when it's an HLS stream with two or more;
    /// a single file has one size and nothing to choose.
    @Published private(set) var qualityOptions: [Int] = []
    /// The height picked for this video, or 0 for Auto (the profile's Video quality).
    @Published private(set) var qualityChoice = 0
    /// The profile's Video quality, the most Auto plays.
    let maxVideoHeight: Int
    /// Holds Apple's player under a height.
    var applyMaxHeight: ((Int) -> Void)?
    private var channelName: String?
    /// What plays after this one, and what else the end card offers.
    private(set) var next: YouTubeVideoSummary?
    private(set) var related: [YouTubeVideoSummary] = []
    private(set) var playlistTitle: String?
    private var captionTask: Task<Void, Never>?
    private var noteTask: Task<Void, Never>?
    /// The player has gone: a rating or subscription still on its way has nowhere to show its note.
    private var closed = false

    /// [kidsFeed] is the YouTube Kids tab the video came from: its next videos play after it, in order.
    init(video: YouTubeVideoSummary, kids: Bool, kidsFeed: [YouTubeVideoSummary], kit: FetchKit) {
        videoId = video.videoId
        playlistId = video.playlistId
        playlistIndex = video.playlistIndex
        self.kids = kids
        self.kit = kit
        maxVideoHeight = Int(kit.youTubeSettings().maxVideoHeight)
        if kids, let index = kidsFeed.firstIndex(where: { $0.videoId == video.videoId }) {
            let after = Array(kidsFeed.dropFirst(index + 1).prefix(9))
            next = after.first
            related = Array(after.dropFirst())
        }
    }

    /// Reads the tracks, the rating and what plays next, then shows the track to start with, if any.
    func load() async {
        guard let extras = try? await kit.loadYouTubeExtras(videoId: videoId, playlistId: playlistId, playlistIndex: playlistIndex, kids: kids) else { return }
        tracks = extras.tracks
        rating = extras.likeStatus
        channelName = extras.channelName
        subscribed = extras.subscribed
        canSubscribe = extras.canSubscribe
        if !kids {
            next = extras.next
            related = extras.related
            playlistTitle = extras.playlistTitle
        }
        if let first = extras.defaultTrackId { select(first) }
        // Extra: the counts show when they come.
        if !kids { votes = await kit.loadYouTubeVotes(videoId: videoId) }
    }

    /// Reads [link]'s HLS master playlist for the Quality menu.
    func loadQualities(of link: String) async {
        guard let url = URL(string: link), let answer = try? await URLSession.shared.data(from: url),
              let playlist = String(data: answer.0, encoding: .utf8) else { return }
        qualityOptions = kit.hlsQualityOptions(playlist: playlist).map(\.intValue)
    }

    /// A height from the Quality menu for this video, or 0 for Auto.
    func chooseQuality(_ height: Int) {
        qualityChoice = height
        applyMaxHeight?(Int(kit.hlsMaxHeight(choice: Int32(height), capHeight: Int32(maxVideoHeight))))
    }

    /// Auto, with its cap, and each height, as the Android TV's Quality list.
    private var qualityMenu: UIMenu? {
        guard !qualityOptions.isEmpty else { return nil }
        let auto = UIAction(title: tr("Auto (up to %@p)", String(maxVideoHeight)), state: qualityChoice == 0 ? .on : .off) { [weak self] _ in self?.chooseQuality(0) }
        let rows = qualityOptions.map { height in
            UIAction(title: "\(height)p", state: qualityChoice == height ? .on : .off) { [weak self] _ in self?.chooseQuality(height) }
        }
        return UIMenu(title: tr("Quality"), image: UIImage(systemName: "slider.horizontal.3"), options: .singleSelection, children: [auto] + rows)
    }

    /// Shows track `id`, or turns captions off with nil. Remembered for the next video.
    func select(_ id: String?) {
        captionTask?.cancel()
        selectedTrackId = id
        cues = []
        captionTask = Task {
            do {
                let loaded = try await kit.loadYouTubeCaptions(videoId: videoId, trackId: id)
                guard !Task.isCancelled, selectedTrackId == id else { return }
                cues = loaded
                objectWillChange.send()
            } catch is CancellationError {
                return
            } catch {
                guard selectedTrackId == id else { return }
                show(note: error.localizedDescription)
            }
        }
    }

    /// The caption showing at `ms`, if any.
    func caption(at ms: Int64) -> String? {
        // The last cue to start by `ms`; cues are capped at a minute, so only a few before it can still show.
        var low = 0
        var high = cues.count
        while low < high {
            let mid = (low + high) / 2
            if cues[mid].startMs <= ms { low = mid + 1 } else { high = mid }
        }
        var index = low - 1
        var lines: [String] = []
        while index >= 0, ms - cues[index].startMs <= 60_000 {
            if ms < cues[index].endMs { lines.insert(cues[index].text, at: 0) }
            index -= 1
        }
        return lines.isEmpty ? nil : lines.joined(separator: "\n")
    }

    /// Likes or dislikes the video; the same again clears it. Shown at once, undone if YouTube refuses.
    func rate(_ status: String) {
        guard let before = rating, !ratingPending else { return }
        let after = before == status ? YouTubeRatings.shared.NONE : status
        rating = after
        ratingPending = true
        Task {
            do {
                try await kit.rateYouTube(videoId: videoId, status: after)
            } catch {
                rating = before
                show(note: error.localizedDescription)
            }
            ratingPending = false
        }
    }

    /// Subscribes to the video's channel, or unsubscribes. Shown at once, undone if YouTube refuses.
    func toggleSubscription() {
        guard canSubscribe, !subscribePending else { return }
        let after = !subscribed
        subscribed = after
        subscribePending = true
        Task {
            do {
                try await kit.subscribeYouTube(videoId: videoId, subscribed: after)
                if let channelName {
                    show(note: after ? tr("Subscribed to %@", channelName) : tr("Unsubscribed from %@", channelName))
                } else {
                    show(note: after ? "Subscribed" : "Unsubscribed")
                }
            } catch {
                subscribed = !after
                show(note: error.localizedDescription)
            }
            subscribePending = false
        }
    }

    /// "Like", with the count when the profile shows counts: "Like · 20M".
    private func ratingTitle(_ name: String, _ count: Int64?) -> String {
        guard let count else { return tr(name) }
        return tr(name) + " · " + Self.short(count)
    }

    static func short(_ count: Int64) -> String {
        count.formatted(.number.notation(.compactName))
    }

    func close() {
        closed = true
    }

    func show(note text: String) {
        guard !closed else { return }
        noteTask?.cancel()
        note = tr(text)
        PlayerSpeech.announce(tr(text))
        noteTask = Task {
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            note = nil
        }
    }

    func trackLabel(_ track: YouTubeCaptionTrackSummary) -> String {
        if track.isTranslated { return tr("%@ (auto-translated)", track.name) }
        if track.isAutoGenerated { return tr("%@ (auto-generated)", track.name) }
        return track.name
    }

    /// The transport bar's items: Captions and Quality, then Like, Dislike, Subscribe, Save to playlist and
    /// About this video outside YouTube Kids.
    func menuItems(onSave: @escaping () -> Void, onAbout: @escaping () -> Void) -> [UIMenuElement] {
        var items: [UIMenuElement] = []
        if !tracks.isEmpty {
            let off = UIAction(title: tr("Off"), state: selectedTrackId == nil ? .on : .off) { [weak self] _ in self?.select(nil) }
            let rows = tracks.map { track in
                UIAction(title: trackLabel(track), state: selectedTrackId == track.id ? .on : .off) { [weak self] _ in self?.select(track.id) }
            }
            let title = tracks.first { $0.id == selectedTrackId }.map(trackLabel) ?? tr("Captions")
            items.append(UIMenu(title: title, image: UIImage(systemName: "captions.bubble"), options: .singleSelection, children: [off] + rows))
        }
        if let qualityMenu { items.append(qualityMenu) }
        if kids { return items }
        if let rating {
            let likes = YouTubeRatings.shared
            let waiting: UIMenuElement.Attributes = ratingPending ? .disabled : []
            items.append(UIAction(title: ratingTitle("Like", votes?.likes), image: UIImage(systemName: rating == likes.LIKE ? "hand.thumbsup.fill" : "hand.thumbsup"),
                                  attributes: waiting, state: rating == likes.LIKE ? .on : .off) { [weak self] _ in self?.rate(likes.LIKE) })
            items.append(UIAction(title: ratingTitle("Dislike", votes?.dislikes), image: UIImage(systemName: rating == likes.DISLIKE ? "hand.thumbsdown.fill" : "hand.thumbsdown"),
                                  attributes: waiting, state: rating == likes.DISLIKE ? .on : .off) { [weak self] _ in self?.rate(likes.DISLIKE) })
        }
        if canSubscribe {
            items.append(UIAction(title: subscribed ? tr("Subscribed") : tr("Subscribe"), image: UIImage(systemName: subscribed ? "bell.fill" : "bell"),
                                  attributes: subscribePending ? .disabled : [], state: subscribed ? .on : .off) { [weak self] _ in self?.toggleSubscription() })
        }
        // Signed out there are no playlists to save to; a video that can be rated or subscribed to was asked about signed in.
        if rating != nil || canSubscribe {
            items.append(UIAction(title: tr("Save to playlist"), image: UIImage(systemName: "text.badge.plus")) { _ in onSave() })
        }
        items.append(UIAction(title: tr("About this video"), image: UIImage(systemName: "text.bubble")) { _ in onAbout() })
        return items
    }

    /// The page "About this video" opens.
    func aboutController(kit: FetchKit, onClose: @escaping () -> Void) -> UIViewController {
        let controller = UIHostingController(rootView: YouTubeAboutView(videoId: videoId, kit: kit, onClose: onClose))
        controller.modalPresentationStyle = .fullScreen
        return controller
    }

    /// The page "Save to playlist" opens.
    func saveController(title: String, kit: FetchKit, onClose: @escaping () -> Void) -> UIViewController {
        let controller = UIHostingController(rootView: YouTubeSaveView(videoId: videoId, videoTitle: title, kit: kit, onClose: onClose))
        controller.modalPresentationStyle = .fullScreen
        return controller
    }
}

/// YouTube's "Save" list, as the Android TV's: the signed-in channel's playlists, Watch later first,
/// ticked when they hold the video, and a new one. Menu goes back to the video.
struct YouTubeSaveView: View {
    let videoId: String
    let videoTitle: String
    let kit: FetchKit
    let onClose: () -> Void

    @State private var playlists: [YouTubePlaylistOptionSummary]?
    /// The playlists holding the video now, by id.
    @State private var holding: Set<String> = []
    /// A change YouTube hasn't answered yet; the rows wait for it.
    @State private var busy = false
    @State private var message: String? { didSet { messages += 1 } }
    /// Times [message] was set: the same one is said again for each.
    @State private var messages = 0
    @State private var newTitle = ""
    @State private var privacy = YouTubePrivacies.shared.PRIVATE

    private static let privacies: [(String, String)] = [
        (YouTubePrivacies.shared.PRIVATE, "Private"),
        (YouTubePrivacies.shared.UNLISTED, "Unlisted"),
        (YouTubePrivacies.shared.PUBLIC, "Public"),
    ]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                Text(tr("Save to playlist")).font(.title2.bold())
                Text(verbatim: videoTitle).foregroundStyle(.secondary).lineLimit(2)
                if let message { Text(tr(message)).foregroundStyle(.secondary) }
                if let playlists {
                    if playlists.isEmpty { Text(tr("You don’t have any playlists yet.")).foregroundStyle(.secondary) }
                    ForEach(playlists, id: \.id) { playlist in
                        Button { toggle(playlist) } label: {
                            HStack {
                                Text(verbatim: playlist.title)
                                Spacer()
                                if holding.contains(playlist.id) { Tick() }
                            }
                            .frame(maxWidth: 1000)
                        }
                        .chosen(holding.contains(playlist.id))
                        .disabled(busy)
                    }
                    Text(tr("New playlist")).font(.headline).padding(.top, 20)
                    TextField(tr("Name"), text: $newTitle).frame(maxWidth: 1000)
                    HStack(spacing: 24) {
                        ForEach(Self.privacies, id: \.0) { choice in
                            ChoiceButton(title: tr(choice.1), on: privacy == choice.0) { privacy = choice.0 }
                        }
                    }
                    Button(tr("Create")) { create() }
                        .disabled(busy || newTitle.trimmingCharacters(in: .whitespaces).isEmpty)
                } else if message == nil {
                    Text(tr("Loading your playlists…"))
                }
            }
            .padding(80)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(Color.black.opacity(0.92).ignoresSafeArea())
        .onExitCommand(perform: onClose)
        .announced(message.map { tr($0) } ?? (playlists == nil ? tr("Loading your playlists…") : nil), count: messages)
        .task { await load() }
    }

    private func load() async {
        do {
            let loaded = try await kit.loadYouTubePlaylists(videoId: videoId)
            holding = Set(loaded.filter(\.containsVideo).map(\.id))
            playlists = loaded
        } catch is CancellationError {
            return
        } catch {
            message = error.localizedDescription
        }
    }

    /// Adds the video, or takes it out. Shown at once, undone if YouTube refuses.
    private func toggle(_ playlist: YouTubePlaylistOptionSummary) {
        guard !busy else { return }
        let adding = !holding.contains(playlist.id)
        mark(playlist.id, adding)
        busy = true
        Task {
            do {
                try await kit.setYouTubeInPlaylist(playlistId: playlist.id, videoId: videoId, inPlaylist: adding)
                message = adding ? tr("Saved to %@", playlist.title) : tr("Removed from %@", playlist.title)
            } catch {
                mark(playlist.id, !adding)
                message = error.localizedDescription
            }
            busy = false
        }
    }

    private func mark(_ id: String, _ holds: Bool) {
        if holds { holding.insert(id) } else { holding.remove(id) }
    }

    private func create() {
        guard !busy else { return }
        let title = newTitle.trimmingCharacters(in: .whitespaces)
        busy = true
        Task {
            do {
                try await kit.createYouTubePlaylist(title: title, videoId: videoId, privacy: privacy)
                newTitle = ""
                message = tr("Saved to %@", title)
                await load()
            } catch {
                message = error.localizedDescription
            }
            busy = false
        }
    }
}

/// The end of a video, as on the Android TV: YouTube's Up Next pick (or the playlist's, or the kids
/// feed's next), playing by itself after ten seconds (longer with VoiceOver, which is told what's
/// next) while autoplay is on, and more to pick from.
/// Moving to anything else stops the countdown, as does enough videos in a row ([asks]).
struct YouTubeUpNextView: View {
    let next: YouTubeVideoSummary?
    let related: [YouTubeVideoSummary]
    let playlistTitle: String?
    let autoplay: Bool
    /// "Are you still watching?" instead of the countdown.
    let asks: Bool
    /// The video to play, and whether the countdown started it.
    let onPlay: (YouTubeVideoSummary, Bool) -> Void
    let onClose: () -> Void

    @State private var secondsLeft = PlayerSpeech.linger(10)
    @State private var stopped = false
    @FocusState private var closeFocused: Bool

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 40) {
                Text(heading).font(.title2.bold())
                HStack(alignment: .center, spacing: 60) {
                    if let next {
                        YouTubeVideoCard(video: next, action: { onPlay(next, false) }, takesFocus: true)
                    }
                    VStack(alignment: .leading, spacing: 24) {
                        Text(status).font(.headline)
                        Button(tr("Close"), action: onClose)
                            .focused($closeFocused)
                    }
                }
                if !related.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: 40) {
                            ForEach(related, id: \.videoId) { video in
                                YouTubeVideoCard(video: video, action: { onPlay(video, false) }, onFocus: { stopped = true })
                            }
                        }
                        .padding(.vertical, 24)
                    }
                }
            }
            .padding(80)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .onExitCommand(perform: onClose)
        .onChange(of: closeFocused) { _, focused in
            if focused { stopped = true }
        }
        .task { await countDown() }
        .task {
            // Once the first card has focus and is being read, or the move of focus cuts this off.
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard !Task.isCancelled else { return }
            announceNext()
        }
        .onVoiceOverStart {
            if countsDown { secondsLeft = max(secondsLeft, PlayerSpeech.linger(10)) }
            announceNext()
        }
    }

    /// Not once focus has moved on: what it moved to is being read.
    private func announceNext() {
        guard !stopped else { return }
        PlayerSpeech.announce([heading, next?.title, status].compactMap { $0 }.joined(separator: ". "))
    }

    private var heading: String { playlistTitle.map { tr("Next in %@", $0) } ?? tr("Up next") }

    private var countsDown: Bool { autoplay && !asks && next != nil && !stopped }

    private var status: String {
        if asks && !stopped { return tr("Are you still watching?") }
        return countsDown ? trCount("Playing in %ld seconds", secondsLeft) : tr("Select a video to play")
    }

    private func countDown() async {
        guard let next else { return }
        while countsDown {
            if secondsLeft == 0 {
                onPlay(next, true)
                return
            }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard !Task.isCancelled else { return }
            if countsDown { secondsLeft -= 1 }
        }
    }
}

/// The captions and notes over the picture, in `AVPlayerViewController.contentOverlayView`.
final class YouTubeCaptionOverlay {
    private let label = PaddedLabel()

    init(in overlay: UIView) {
        label.numberOfLines = 0
        label.textAlignment = .center
        label.textColor = .white
        label.font = UIFont.systemFont(ofSize: 44, weight: .semibold)
        label.backgroundColor = UIColor.black.withAlphaComponent(0.6)
        label.layer.cornerRadius = 8
        label.clipsToBounds = true
        label.isHidden = true
        label.translatesAutoresizingMaskIntoConstraints = false
        overlay.addSubview(label)
        NSLayoutConstraint.activate([
            label.centerXAnchor.constraint(equalTo: overlay.centerXAnchor),
            label.bottomAnchor.constraint(equalTo: overlay.bottomAnchor, constant: -90),
            label.widthAnchor.constraint(lessThanOrEqualTo: overlay.widthAnchor, multiplier: 0.8),
        ])
    }

    func show(_ text: String?) {
        guard label.text != text else { return }
        label.text = text
        label.isHidden = text == nil
    }

    private final class PaddedLabel: UILabel {
        private let insets = UIEdgeInsets(top: 8, left: 20, bottom: 8, right: 20)
        override func drawText(in rect: CGRect) { super.drawText(in: rect.inset(by: insets)) }
        override var intrinsicContentSize: CGSize {
            let size = super.intrinsicContentSize
            return CGSize(width: size.width + insets.left + insets.right, height: size.height + insets.top + insets.bottom)
        }
        override func textRect(forBounds bounds: CGRect, limitedToNumberOfLines lines: Int) -> CGRect {
            let rect = super.textRect(forBounds: bounds.inset(by: insets), limitedToNumberOfLines: lines)
            return rect.inset(by: UIEdgeInsets(top: -insets.top, left: -insets.left, bottom: -insets.bottom, right: -insets.right))
        }
    }
}

/// The Android TV's "About this video": the description and numbers, then the comments, more
/// read as the list nears its end.
struct YouTubeAboutView: View {
    let videoId: String
    let kit: FetchKit
    let onClose: () -> Void

    @State private var details: YouTubeDetailsSummary?
    @State private var comments: [YouTubeCommentSummary] = []
    @State private var continuation: String?
    @State private var loadingMore = false
    @State private var failed = false

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 30) {
                if let details {
                    header(details)
                    Text(tr("Comments")).font(.title2.bold()).padding(.top, 20)
                    if let count = details.commentCount {
                        Text(tr("%@ comments", count)).foregroundStyle(.secondary)
                    }
                    if comments.isEmpty {
                        Text(tr("No comments")).foregroundStyle(.secondary)
                    }
                    ForEach(comments, id: \.id) { comment in
                        commentRow(comment)
                            .onAppear { if comment.id == comments.last?.id { Task { await loadMore() } } }
                    }
                    if loadingMore { ProgressView() }
                } else if failed {
                    Text(tr("Couldn't load the description")).font(.title3)
                        .announced(tr("Couldn't load the description"))
                    Button(tr("Retry")) { Task { await load() } }
                } else {
                    Text(tr("Loading…")).font(.title3)
                }
            }
            .padding(80)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(Color.black.opacity(0.92).ignoresSafeArea())
        .onExitCommand(perform: onClose)
        .task { await load() }
    }

    private func header(_ details: YouTubeDetailsSummary) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            if let title = details.title { Text(title).font(.title.bold()) }
            let channel = [details.channelName, details.subscriberCount].compactMap { $0 }.joined(separator: " · ")
            if !channel.isEmpty { Text(channel).font(.headline) }
            let numbers = [details.viewCount, details.published].compactMap { $0 }.joined(separator: " · ")
            if !numbers.isEmpty { Text(numbers).foregroundStyle(.secondary) }
            if !details.description_.isEmpty {
                // Focusable, so the remote can scroll past it.
                Button {} label: { Text(details.description_).font(.body).multilineTextAlignment(.leading) }
                    .buttonStyle(.plain)
            }
        }
    }

    private func commentRow(_ comment: YouTubeCommentSummary) -> some View {
        Button {} label: {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 12) {
                    if comment.isPinned { Label(tr("Pinned"), systemImage: "pin.fill").font(.caption) }
                    Text(comment.author).font(.headline).foregroundStyle(comment.isCreator ? Color.accentColor : .primary)
                    if let published = comment.published { Text(published).font(.caption).foregroundStyle(.secondary) }
                }
                Text(comment.text).font(.body).multilineTextAlignment(.leading)
                if let likes = comment.likeCount {
                    Text(tr("%@ likes", likes)).font(.caption).foregroundStyle(.secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(20)
        }
        .buttonStyle(.plain)
    }

    private func load() async {
        failed = false
        do {
            let loaded = try await kit.loadYouTubeDetails(videoId: videoId)
            details = loaded
            comments = loaded.comments
            continuation = loaded.continuation
        } catch is CancellationError {
            return
        } catch {
            failed = true
        }
    }

    private func loadMore() async {
        guard let token = continuation, !loadingMore else { return }
        loadingMore = true
        defer { loadingMore = false }
        guard let page = try? await kit.loadYouTubeComments(token: token), continuation == token else { return }
        let known = Set(comments.map(\.id))
        comments += page.comments.filter { !known.contains($0.id) }
        continuation = page.continuation
    }
}
