import AVKit
import FetchShared
import SwiftUI

/// What Home's hero shows: the focused title, as on the Android TV.
struct HeroTitle: Equatable {
    let type: String
    let id: String
    var name: String
    var background: String?
    var logo: String?
    var description: String?
    /// "2019 · 2h 12m · Drama · IMDb 7.8", or where Continue Watching is.
    var facts: String
    /// The age rating badge ("PG-13"), from the title's page.
    var ageRating: String?
    /// MDBList's ratings ("IMDb 7.8", "RT 92%"), when the profile shows them on the hero.
    var ratings: [HeroRating] = []
    /// The title's page has been read for what the card lacks (age rating, art, plot).
    var filled = false
    /// The year [facts] starts with, and the full release date, for a movie's full date.
    var releaseInfo: String?
    var released: String?
    /// A Continue Watching card's: its facts say where the profile is in it.
    var isProgress = false

    var key: String { "\(type):\(id)" }

    init(_ meta: MetaSummary) {
        type = meta.type
        id = meta.id
        name = meta.name
        background = meta.background
        logo = meta.logo
        description = meta.overview
        facts = Self.facts(releaseInfo: meta.releaseInfo, runtime: meta.runtime, genres: meta.genres, imdbRating: meta.imdbRating)
        releaseInfo = meta.releaseInfo
        released = meta.released
    }

    init(_ item: ProgressSummary) {
        type = item.contentType
        id = item.contentId
        name = item.name
        background = item.background
        logo = nil
        description = nil
        facts = Self.progressFacts(item)
        isProgress = true
    }

    /// Where a Continue Watching card is: its shuffled pick, "Shuffle" before one, else its label.
    static func progressFacts(_ item: ProgressSummary) -> String {
        item.shufflePick ? "\(tr("Shuffle")) · S\(item.season) E\(item.episode)"
            : item.shuffle && item.upNext ? tr("Shuffle") : item.label
    }

    /// The card this hero shows was read again (a new Home visit's shuffle pick, or its episodes
    /// loaded): its line follows, keeping the artwork and details already filled in.
    mutating func refresh(from item: ProgressSummary) {
        guard isProgress, item.contentId == id else { return }
        facts = Self.progressFacts(item)
    }

    /// The page's details, keeping what the card already had; TMDB's, when the profile uses TMDB
    /// on Home, take the card's place.
    mutating func fill(from meta: MetaDetail) {
        filled = true
        ageRating = meta.ageRating
        if meta.fromTmdb {
            name = meta.name
            background = meta.background ?? background
            logo = meta.logo ?? logo
            description = meta.overview ?? description
            released = released ?? meta.released
            // A Continue Watching card's facts say where it is; a catalog title's are TMDB's.
            if !isProgress {
                facts = Self.facts(releaseInfo: meta.releaseInfo, runtime: meta.runtime, genres: meta.genres, imdbRating: meta.imdbRating)
                releaseInfo = meta.releaseInfo
            }
            return
        }
        background = background ?? meta.background
        logo = logo ?? meta.logo
        description = description ?? meta.overview
        released = released ?? meta.released
        if facts.isEmpty {
            facts = Self.facts(releaseInfo: meta.releaseInfo, runtime: meta.runtime, genres: meta.genres, imdbRating: meta.imdbRating)
            releaseInfo = meta.releaseInfo
        }
    }

    static func facts(releaseInfo: String?, runtime: String?, genres: [String], imdbRating: String?) -> String {
        var parts: [String] = []
        if let releaseInfo { parts.append(releaseInfo) }
        if let runtime { parts.append(runtime) }
        parts.append(contentsOf: genres.prefix(2))
        if let imdbRating { parts.append("IMDb \(imdbRating)") }
        return parts.joined(separator: " · ")
    }
}

/// One of MDBList's ratings on the hero.
struct HeroRating: Equatable {
    let label: String
    let text: String
}

/// The focused title's backdrop behind Home, full screen and darkened toward the rows.
struct HeroBackdrop: View {
    let title: HeroTitle?
    /// The focused title's trailer, over the picture once it plays.
    var trailer: AVPlayer? = nil
    /// Behind the whole screen; false keeps it to the hero's band, top right (the Android TV's
    /// full-screen hero backdrop switch).
    var fullScreen = true

    var body: some View {
        GeometryReader { geometry in
            Color.black
                .overlay(alignment: .topTrailing) {
                    media
                        .frame(width: fullScreen ? geometry.size.width : geometry.size.width * Self.bandWidth,
                               height: fullScreen ? geometry.size.height : geometry.size.height * Self.bandHeight)
                        .clipped()
                }
        }
        .ignoresSafeArea()
    }

    /// The Android TV's hero media width (0.72 of the screen) and, about, its band's height.
    private static let bandWidth: CGFloat = 0.72
    private static let bandHeight: CGFloat = 0.55

    private var media: some View {
        // Overlays, so the picture (filling, not fitting) never sizes the screen.
        Color.black
            .overlay {
                if let background = title?.background {
                    RemoteImage(url: background, placeholder: "")
                        .id(background)
                        .transition(.opacity)
                }
            }
            .overlay {
                if let trailer {
                    TrailerVideoLayer(player: trailer)
                        .transition(.opacity)
                }
            }
            .animation(.easeInOut(duration: 0.6), value: trailer != nil)
            .overlay {
                LinearGradient(colors: [.black.opacity(0.15), .black.opacity(0.75), .black.opacity(0.95)], startPoint: .top, endPoint: .bottom)
            }
            .overlay {
                LinearGradient(colors: [.black.opacity(0.8), .clear], startPoint: .leading, endPoint: .trailing)
            }
            .clipped()
            .animation(.easeInOut(duration: 0.4), value: title?.background)
    }
}

/// The hero's words over the backdrop: logo or name, facts and a two-line plot.
struct HeroText: View {
    let title: HeroTitle
    @EnvironmentObject private var store: AddonStore

    /// The facts as the profile shows them: without the IMDb rating while MDBList's ratings show
    /// or the profile hides IMDb ratings, and a movie's full release date in place of its year,
    /// as the Android TV does.
    private var shownFacts: String {
        var parts = title.facts.components(separatedBy: " · ")
        if !title.ratings.isEmpty || !store.layout.imdbRatings {
            parts = parts.filter { !$0.hasPrefix("IMDb ") }
        }
        if store.layout.fullReleaseDate, title.type == "movie", let year = title.releaseInfo,
           parts.first == year, let full = ReleaseDate.full(title.released) {
            parts[0] = full
        }
        return parts.filter { !$0.isEmpty }.joined(separator: " · ")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if let logo = title.logo {
                AsyncImage(url: URL(string: logo)) { phase in
                    if let image = phase.image {
                        image.resizable().aspectRatio(contentMode: .fit)
                    } else {
                        Text(verbatim: title.name).font(.title2.bold())
                    }
                }
                .frame(maxWidth: 560, maxHeight: 150, alignment: .leading)
            } else {
                Text(verbatim: title.name).font(.title2.bold()).lineLimit(2)
            }
            if !shownFacts.isEmpty {
                Text(verbatim: shownFacts).font(.callout).foregroundStyle(.secondary)
            }
            // The age rating boxed, then MDBList's ratings: the Android TV's second meta line.
            if title.ageRating != nil || !title.ratings.isEmpty {
                HStack(spacing: 20) {
                    if let age = title.ageRating {
                        Text(verbatim: age)
                            .font(.caption.bold())
                            .padding(.horizontal, 10)
                            .padding(.vertical, 4)
                            .overlay(RoundedRectangle(cornerRadius: 6).stroke(.secondary, lineWidth: 2))
                    }
                    ForEach(title.ratings, id: \.label) { rating in
                        Text(verbatim: rating.label + " " + rating.text).font(.callout)
                    }
                }
                .foregroundStyle(.secondary)
            }
            if let description = title.description {
                Text(verbatim: description)
                    .font(.callout)
                    .lineLimit(2)
                    .frame(maxWidth: 1000, alignment: .leading)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 300, alignment: .bottomLeading)
        .id(title.key)
        .transition(.opacity)
    }
}

/// The Spotlight row: wide cards first on Home while Continue Watching is empty. While focus
/// rests on it untouched, it moves on to the next card every ten seconds, as on the Android TV:
/// not with Reduce Motion on, nor with VoiceOver or Switch Control, where focus would be pulled
/// to another title mid-sentence or as it is being selected, nor once the viewer has moved along it.
struct SpotlightRow: View {
    let titles: [MetaSummary]
    /// How long a card keeps focus before the row moves on.
    let advanceMs: Int64
    /// Set once the viewer moves along the row; Home clears it at the next visit.
    @Binding var moved: Bool
    let focus: (MetaSummary) -> Void
    /// Called when focus leaves the row's card: Home's hero trailer stops.
    var unfocus: ((MetaSummary) -> Void)? = nil
    let open: (MetaSummary) -> Void
    /// The card the row itself moved focus to, to tell its moves from the viewer's.
    @State private var advancedTo: Int?
    @FocusState private var focused: Int?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.accessibilitySwitchControlEnabled) private var switchControl

    private var mayAdvance: Bool { !reduceMotion && !voiceOver && !switchControl && !moved }

    /// Restarts the wait: focus moved, or whether the row may move changed.
    private struct Wait: Equatable {
        let card: Int?
        let mayAdvance: Bool
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text(tr("Spotlight")).font(.headline)
            ScrollViewReader { proxy in
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 40) {
                        ForEach(Array(titles.enumerated()), id: \.offset) { index, meta in
                            card(meta, index: index)
                                .id(index)
                        }
                    }
                    .padding(.vertical, 24)
                }
                .onChange(of: focused) { old, index in
                    // From one card to another, and not by the row: the viewer is choosing.
                    if old != nil, let index, index != advancedTo { moved = true }
                    advancedTo = nil
                    guard let index, titles.indices.contains(index) else { return }
                    withAnimation { proxy.scrollTo(index) }
                }
                // The focused card's title, also when the row changes under a resting focus.
                .onChange(of: focusedTitle) { old, title in
                    if let title {
                        focus(title)
                    } else if let old {
                        unfocus?(old)
                    }
                }
            }
        }
        // Each move, by the remote or by itself, starts the wait again.
        .task(id: Wait(card: focused, mayAdvance: mayAdvance)) {
            guard let index = focused, mayAdvance, titles.count > 1 else { return }
            try? await Task.sleep(nanoseconds: UInt64(advanceMs) * 1_000_000)
            guard !Task.isCancelled, focused == index else { return }
            let next = (index + 1) % titles.count
            advancedTo = next
            focused = next
        }
    }

    private var focusedTitle: MetaSummary? {
        guard let index = focused, titles.indices.contains(index) else { return nil }
        return titles[index]
    }

    private func card(_ meta: MetaSummary, index: Int) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Button { open(meta) } label: {
                RemoteImage(url: meta.background ?? meta.poster, placeholder: meta.name)
                    .frame(width: 480, height: 270)
                    .clipped()
            }
            .buttonStyle(.card)
            .accessibilityLabel(meta.name)
            .focused($focused, equals: index)
            Text(verbatim: meta.name)
                .font(.caption)
                .lineLimit(1)
                .frame(width: 480, alignment: .leading)
        }
    }
}

/// The focused card's trailer behind Home's hero, as the Android TV plays it when the profile
/// turns it on: once focus rests on a card, the first of its trailers YouTube can play starts,
/// muted unless the profile turns it up; the picture shows only once it is playing, and the
/// backdrop comes back when it ends or fails, focus moves, or Home is left. A trailer is not
/// watched: nothing reaches watch progress.
final class HeroTrailerPlayer: ObservableObject {
    /// Set once the trailer is playing.
    @Published private(set) var player: AVPlayer?

    private var pending: AVPlayer?
    private var observers: [NSObjectProtocol] = []
    private var status: NSKeyValueObservation?

    /// Focus rests on [title] (nil: none, or Home left): its trailer, after the settle time.
    /// Run in a task keyed by the title, so a move cancels the wait.
    @MainActor
    func rest(on title: HeroTitle?, kit: FetchKit) async {
        stop()
        guard let title, TrailerMotion.allowed else { return }
        guard kit.heroTrailer.enabled || kit.heroTrailer.inCard else { return }
        try? await Task.sleep(nanoseconds: UInt64(kit.heroTrailerSettleMs) * 1_000_000)
        guard !Task.isCancelled, let ids = try? await kit.loadHeroTrailerIds(type: title.type, id: title.id) else { return }
        let language = Locale.current.language.languageCode?.identifier ?? "en"
        let region = Locale.current.region?.identifier ?? "US"
        for ytId in ids {
            guard !Task.isCancelled else { return }
            if let link = try? await kit.loadTrailer(ytId: ytId, language: language, region: region).url,
               let url = URL(string: link) {
                // Read now, not before the wait: a mute change while looking up must hold.
                let settings = kit.heroTrailer
                guard !Task.isCancelled, TrailerMotion.allowed, settings.enabled || settings.inCard else { return }
                start(url: url, muted: settings.muted)
                return
            }
        }
    }

    /// The profile's mute setting changed: the trailer playing (or about to) follows it.
    @MainActor
    func setMuted(_ muted: Bool) {
        pending?.isMuted = muted
        player?.isMuted = muted
    }

    /// Stops what plays or waits to, and shows the backdrop again.
    @MainActor
    func stop() {
        pending?.pause()
        pending = nil
        player?.pause()
        player = nil
        observers.forEach { NotificationCenter.default.removeObserver($0) }
        observers = []
        status?.invalidate()
        status = nil
    }

    @MainActor
    private func start(url: URL, muted: Bool) {
        let item = AVPlayerItem(url: url)
        let player = AVPlayer(playerItem: item)
        player.isMuted = muted
        pending = player
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.stop() }
        })
        observers.append(center.addObserver(forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.stop() }
        })
        // Shown once it can play, so a slow start keeps the backdrop rather than a black picture.
        status = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            let state = item.status
            Task { @MainActor in
                guard let self, self.pending === player else { return }
                if state == .readyToPlay {
                    self.player = player
                } else if state == .failed {
                    self.stop()
                }
            }
        }
        player.play()
    }
}
